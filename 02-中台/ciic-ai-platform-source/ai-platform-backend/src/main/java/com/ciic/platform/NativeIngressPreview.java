package com.ciic.platform;

import java.util.*;

/** Allowlisted read-side projection; deliberately not a draft or an ownership claim. */
final class NativeIngressPreview {
 private NativeIngressPreview(){}
 static void requireName(String name){
  if(!validName(name))
   throw CapabilityModels.invalid("网关路由名称无效");
  if(GatewayResourceDirectory.internal(name))throw new ApiException(409,"NATIVE_ROUTE_PREVIEW_UNSUPPORTED","内部路由或外部原生 AI/MCP 资源需按对应资源类型核对");
 }
 private static boolean validName(String name){return name!=null&&name.length()<=253&&Arrays.stream(name.split("\\.",-1)).allMatch(NativeGatewayConnection::dns);}
 static Map<String,Object> view(Map<String,Object> resource,String gateway,String namespace,String ingressClass,String name){
  if(resource==null)throw new ApiException(404,"NATIVE_ROUTE_MISSING","网关路由已不存在，请刷新核对");
  var meta=GatewayInventory.map(resource.get("metadata"));
  var spec=GatewayInventory.map(resource.get("spec"));
  var annotations=GatewayInventory.map(meta.get("annotations"));
  String uid=Objects.toString(meta.get("uid"),""), version=Objects.toString(meta.get("resourceVersion"),"");
  if(!"networking.k8s.io/v1".equals(resource.get("apiVersion"))||!"Ingress".equals(resource.get("kind"))||
      !name.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))||uid.isBlank()||version.isBlank()||
      meta.get("deletionTimestamp")!=null||spec.isEmpty())
   throw new ApiException(409,"NATIVE_IDENTITY_UNAVAILABLE","无法核实当前网关路由的身份或版本，请刷新核对");
  String declared=Objects.toString(spec.get("ingressClassName"),""), legacy=Objects.toString(annotations.get("kubernetes.io/ingress.class"),"");
  if(!declared.isBlank()&&!ingressClass.equals(declared)||!legacy.isBlank()&&!ingressClass.equals(legacy))
   throw new ApiException(409,"NATIVE_ROUTE_OUT_OF_SCOPE","此路由指向另一个网关类");
  var paths=new ArrayList<Map<String,Object>>();
  for(var entry:list(spec.get("rules"))){
   var rule=GatewayInventory.map(entry);
   for(var entryPath:list(GatewayInventory.map(rule.get("http")).get("paths"))){
    var path=GatewayInventory.map(entryPath);
    paths.add(Map.of("host",shown("host",rule.get("host")),"path",shown("path",path.get("path")),
        "pathType",shown("pathType",path.get("pathType")),"kubernetesBackend",service(path.get("backend"))));
   }
  }
  // The Higress destination annotation may override the Kubernetes service. Display
  // the two declarations separately; a preview does not prove actual traffic routing.
  String destination=shown("destination",annotations.get("higress.io/destination"));
  String rewrite=shown("rewrite",annotations.getOrDefault("higress.io/rewrite-path",annotations.get("nginx.ingress.kubernetes.io/rewrite-target")));
  var notices=new ArrayList<String>();
  notices.add("这里只读取当前路由，不创建市场草稿、不建立关联，也不写网关。");
  if(declared.isBlank()&&legacy.isBlank())notices.add("资源未显式声明网关类，不能仅凭此页面确认由哪个网关实际接管。");
  if(GatewayInventory.map(meta.get("labels")).containsKey("platform.ciic.com/capability"))notices.add("资源带有市场管理标记；是否关联请以市场发布记录核对结果为准。");
  if(annotations.keySet().stream().anyMatch(key->key.startsWith("higress.io/")||key.startsWith("nginx.ingress.kubernetes.io/")))
   notices.add("路由存在原生注解，预览不会把未识别的设置转换成市场值。");
  notices.add("共享插件、鉴权、服务来源和域名策略不在这份路由预览内，当前不能无损导入。");
  return Map.of("identity",Map.of("gateway",gateway,"namespace",namespace,"kind","Ingress","name",name,"uid",uid,"resourceVersion",version),
      "paths",List.copyOf(paths),"destination",destination,"defaultKubernetesBackend",service(spec.get("defaultBackend")),
      "rewrite",rewrite,"ingressClass",declared.isBlank()?legacy:declared,
      "notices",List.copyOf(notices),"readOnly",true);
 }
 record Ordinary(Map<String,Object> resource,Map<String,Object> facts){}
 static List<Ordinary> ordinary(List<Map<String,Object>> resources,String gateway,String namespace,String ingressClass){
  var result=new ArrayList<Ordinary>();var names=new HashSet<String>();
  for(var resource:resources){
   var metadata=GatewayInventory.map(resource.get("metadata"));
   String name=Objects.toString(metadata.get("name"),"");
   if(!validName(name)||GatewayResourceDirectory.internal(name))continue;
   // IngressList items may omit TypeMeta; the caller has verified the list envelope.
   var typed=new LinkedHashMap<>(resource);
   typed.putIfAbsent("apiVersion","networking.k8s.io/v1");typed.putIfAbsent("kind","Ingress");
   Map<String,Object> facts;
   try{facts=view(typed,gateway,namespace,ingressClass,name);}
   catch(ApiException e){if(Set.of("NATIVE_IDENTITY_UNAVAILABLE","NATIVE_ROUTE_OUT_OF_SCOPE").contains(e.code))continue;throw e;}
   if(!names.add(name))throw new ApiException(409,"DIRECTORY_IDENTITY_CONFLICT","网关返回重复的原生路由，请重新读取");
   result.add(new Ordinary(typed,facts));
  }
  return result;
 }
 static Map<String,Object> search(List<Map<String,Object>> resources,String gateway,String namespace,String ingressClass,String query){
  String term=searchTerm(query);
  var matches=new ArrayList<Map<String,Object>>();
  for(var entry:ordinary(resources,gateway,namespace,ingressClass)){
   var route=entry.facts();String name=Objects.toString(GatewayInventory.map(route.get("identity")).get("name"),"");
   List<?> paths=list(route.get("paths"));
   if(!term.isEmpty()&&!contains(name,term)&&!paths.stream().anyMatch(value->{
    var path=GatewayInventory.map(value);
    return contains(path.get("host"),term)||contains(path.get("path"),term);
   }))continue;
   matches.add(Map.of("identity",route.get("identity"),"paths",paths));
  }
  matches.sort(Comparator.comparing(row->GatewayInventory.map(row.get("identity")).get("name").toString()));
  return Map.of("items",List.copyOf(matches.subList(0,Math.min(50,matches.size()))),"matched",matches.size(),"readOnly",true);
 }
 static String searchTerm(String query){
  String value=Objects.toString(query,"").trim();
  if(value.length()>253||value.codePoints().anyMatch(Character::isISOControl))throw CapabilityModels.invalid("请输入有效的路由名、域名或调用路径");
  return value.toLowerCase(Locale.ROOT);
 }
 private static boolean contains(Object value,String term){return Objects.toString(value,"").toLowerCase(Locale.ROOT).contains(term);}
 static Map<String,Object> requireSelection(Map<String,Object> route,String uid,String version){
  if(uid==null&&version==null)return route;
  if(uid==null||uid.isBlank()||uid.length()>128||version==null||version.isBlank()||version.length()>128)
   throw CapabilityModels.invalid("请同时提供原生路由的身份和版本");
  var identity=GatewayInventory.map(route.get("identity"));
  if(!uid.equals(identity.get("uid"))||!version.equals(identity.get("resourceVersion")))
   throw new ApiException(409,"NATIVE_ROUTE_SELECTION_CHANGED","路由在查找后已修改或被同名替换，请重新查找后再查看");
  return route;
 }
 private static List<?> list(Object raw){return raw instanceof List<?> values?values:List.of();}
 private static String shown(String field,Object raw){return raw instanceof String value?Objects.toString(GatewaySafeView.value(field,value),""):"";}
 private static String service(Object raw){
  var backend=GatewayInventory.map(raw);
  var service=GatewayInventory.map(backend.get("service"));
  String name=Objects.toString(service.get("name"),"");
  if(!NativeGatewayConnection.dns(name))return "";
  var port=GatewayInventory.map(service.get("port"));
  if(port.get("number") instanceof Number n&&n.longValue()>0&&n.longValue()<=65535)return name+":"+n.longValue();
  String portName=Objects.toString(port.get("name"),"");
  return NativeGatewayConnection.dns(portName)?name+":"+portName:"";
 }
}
