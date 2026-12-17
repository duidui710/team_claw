package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.GatewayInventory.map;

/** Read-side descriptions of published resources. Never part of runtime writes or version calculation. */
final class ConsoleBusinessView {
 static final String FIELD="platformDisplay";
 private ConsoleBusinessView(){}

 static Map<String,Object> unverified(){return Map.of("status","UNVERIFIED","label","归属待核实");}

 static Map<String,Map<String,Object>> index(List<Map<String,Object>> ingresses){
  var result=new HashMap<String,Map<String,Object>>();
  for(var ingress:ingresses){var name=map(ingress.get("metadata")).get("name");if(name instanceof String s)result.put(s,ingress);}
  return result;
 }
 static Map<String,Map<String,Object>> ingresses(GatewayConsoleOperations ops){
  try{return index(ops.ingressResources());}catch(ApiException unavailable){return Map.of();}
 }
 static Map<String,Object> ingress(GatewayConsoleOperations ops,String name){
  try{return ops.inventory.get(ops.inventory.connection.ingress()+name);}
  catch(InterruptedException e){Thread.currentThread().interrupt();return Map.of();}
  catch(Exception unavailable){return Map.of();}
 }

 static boolean owns(ConsolePublishedRoutes.Published owner,Map<String,Object> ingress,String managedBy){
  if(owner==null||ingress==null)return false;
  var metadata=map(ingress.get("metadata"));var labels=map(metadata.get("labels"));
  return owner.uid()!=null&&!owner.uid().isBlank()&&owner.uid().equals(metadata.get("uid"))&&managedBy.equals(labels.get("platform.ciic.com/managed-by"))
      &&owner.capability().equals(labels.get("platform.ciic.com/capability"));
 }

 static Map<String,Object> route(String route,ConsolePublishedRoutes.Published owner,Map<String,Object> ingress,String managedBy,
     List<Map<String,Object>> plugins){
  if(!owns(owner,ingress,managedBy))return unverified();
  var out=new LinkedHashMap<>(identity(owner));
  var iface=owner.iface();var operation=iface.operation();
  out.put("source",iface.protocol().selectsModel()?"市场 · 接口配置 / 调用模型名":
      operation!=null?"市场 · 接口配置 / 授权范围":"市场 · 接口配置 / 对外路径");
  boolean matches=matches(iface.path(),operation,ingress) &&
      (operation==null||!operation.hasSelector()||selectorMatches(route,owner,operation,plugins,managedBy));
  out.put("status",matches?"MATCHED":"MISMATCH");
  if(!"MATCHED".equals(out.get("status")))return out;
  out.put("path",safe("path",iface.path()));
  if(operation!=null){
   out.put("method",operation.method());
   if(operation.hasSelector()){
    String field=operation.jsonField();
    out.put("selector",Map.of("location","MULTIPART".equals(operation.source())?"表单字段":operation.readsBody()?"请求体":"查询参数","field",field,"value",safe(field,operation.jsonValue()),
        "formLabel",iface.protocol().selectsModel()?"调用模型名":"字段值"));
   }
  }
  return out;
 }

 static Map<String,Object> identity(ConsolePublishedRoutes.Published owner){
  var capability=safe("capabilityName",owner.capabilityName());var name=safe("interfaceName",owner.iface().key());
  return Map.of("capabilityName",capability,"interfaceName",name,"label",capability.equals(name)?capability:capability+" / "+name);
 }
 static Object safe(String field,String value){return GatewaySafeView.value(field,value);}

 /** Verify the live ingress representation, not just the annotations or the published snapshot alone. */
 static boolean matches(String path,OperationScope scope,Map<String,Object> ingress){
  var annotations=map(map(ingress.get("metadata")).get("annotations"));
  if(!"false".equals(annotations.get("higress.io/ignore-path-case"))||annotations.containsKey("higress.io/use-regex"))return false;
  var rules=rows(map(ingress.get("spec")).get("rules"));
  if(rules.isEmpty()||rules.stream().anyMatch(r->{var paths=rows(map(r.get("http")).get("paths"));
    return paths.size()!=1||!path.equals(paths.getFirst().get("path"))||!"Exact".equals(paths.getFirst().get("pathType"));}))return false;
  if(scope==null)return !annotations.containsKey(OperationScope.ANNOTATION)&&!annotations.containsKey(OperationScope.MATCH_METHOD)&&!annotations.containsKey(OperationScope.MATCH_HEADER);
  try{
   return scope.equals(OperationScope.decode(Objects.toString(annotations.get(OperationScope.ANNOTATION),"")))
       &&scope.method().equals(annotations.get(OperationScope.MATCH_METHOD))
       &&Objects.equals(scope.hasSelector()?scope.dispatchValue():null,annotations.get(OperationScope.MATCH_HEADER));
  }catch(RuntimeException invalid){return false;}
 }
 /** Check the effective path/method dispatch entry and the enabled per-route verification rule. */
 static boolean selectorMatches(String route,ConsolePublishedRoutes.Published owner,OperationScope scope,List<Map<String,Object>> plugins,String managedBy){
  boolean dispatched=false;
  int applicableGuards=0;
  boolean checked=false;
  for(var plugin:plugins){
   var metadata=map(plugin.get("metadata"));var labels=map(metadata.get("labels"));
   String name=Objects.toString(metadata.get("name"),"");
   if(!managedBy.equals(labels.get("platform.ciic.com/managed-by")))continue;
   var spec=map(plugin.get("spec"));
   if("platform-operation-dispatch".equals(name)){
    var config=map(spec.get("defaultConfig"));var binding=map(map(config.get("bindings")).get(route));
    Object definition=map(map(config.get("dispatch")).get(owner.iface().path())).get(scope.method());
    Object expected=scope.source()==null?scope.jsonField():Map.of("field",scope.jsonField(),"source",scope.source());
    dispatched="operation-selector".equals(labels.get("platform.ciic.com/capability"))&&"AUTHN".equals(spec.get("phase"))
        &&Boolean.FALSE.equals(spec.get("defaultConfigDisable"))&&rows(spec.get("matchRules")).isEmpty()
        &&bindingMatches(binding,owner,scope)&&expected.equals(definition);
   }else if(name.startsWith("platform-operation-check-")){
    for(var rule:rows(spec.get("matchRules"))){
     if(!GatewayConsoleOperations.strings(rule.get("ingress")).contains(route))continue;
     applicableGuards++;
     var config=map(rule.get("config"));
     checked=owner.capability().equals(labels.get("platform.ciic.com/capability"))&&"AUTHN".equals(spec.get("phase"))
         &&Boolean.TRUE.equals(spec.get("defaultConfigDisable"))&&Boolean.FALSE.equals(rule.get("configDisable"))
         &&GatewayConsoleOperations.strings(rule.get("domain")).isEmpty()&&GatewayConsoleOperations.strings(rule.get("service")).isEmpty()
         &&scope.jsonField().equals(config.get("field"))&&scope.jsonValue().equals(config.get("value"))
         &&Objects.equals(scope.source(),config.get("source"));
    }
   }
  }
  return dispatched&&applicableGuards==1&&checked;
 }
 static boolean bindingMatches(Map<String,Object> binding,ConsolePublishedRoutes.Published owner,OperationScope scope){
  return scope!=null&&scope.hasSelector()&&owner.capability().equals(binding.get("capability"))
      &&owner.iface().path().equals(binding.get("path"))&&scope.method().equals(binding.get("method"))
      &&scope.jsonField().equals(binding.get("field"))&&Objects.equals(scope.source(),binding.get("source"));
 }
 static List<Map<String,Object>> rows(Object raw){return raw instanceof List<?> list?list.stream().map(GatewayInventory::map).toList():List.of();}
 static boolean nameMatches(String query,String name,Map<String,Object> display){
  String needle=query.toLowerCase(Locale.ROOT);
  if(name.toLowerCase(Locale.ROOT).contains(needle))return true;
  return List.of("label","capabilityName","interfaceName").stream().anyMatch(k->Objects.toString(display.get(k),"").toLowerCase(Locale.ROOT).contains(needle))
      ||Objects.toString(map(display.get("selector")).get("value"),"").toLowerCase(Locale.ROOT).contains(needle);
 }
}
