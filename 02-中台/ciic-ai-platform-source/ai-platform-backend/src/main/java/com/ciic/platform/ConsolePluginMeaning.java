package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.GatewayInventory.map;

/** Explain Wasm resources using verified publication links; never copy runtime values here. */
final class ConsolePluginMeaning {
 private final GatewayConsoleOperations ops;
 private Map<String,ConsolePublishedRoutes.Published> owners;
 private Map<String,Map<String,Object>> ingresses;
 ConsolePluginMeaning(GatewayConsoleOperations ops){this.ops=ops;}

 private Map<String,ConsolePublishedRoutes.Published> owners(){
  if(owners==null)owners=ConsolePublishedRoutes.find(ops,null,null);
  return owners;
 }
 private Map<String,Map<String,Object>> ingresses(){
  if(ingresses==null)ingresses=ConsoleBusinessView.ingresses(ops);
  return ingresses;
 }
 private boolean owns(String route,ConsolePublishedRoutes.Published owner){
  return ConsoleBusinessView.owns(owner,ingresses().get(route),ops.inventory.connection.managedBy);
 }
 record Meaning(String title,String source,boolean shared){}
 static Meaning generated(String name){
  if(name.equals("platform-operation-dispatch"))return new Meaning("按接口匹配请求","发布自动生成 · 根据路径、方法和字段选择接口",true);
  if(name.startsWith("platform-operation-check-"))return new Meaning("接口匹配校验","发布自动生成 · 核对接口匹配字段",false);
  if(name.startsWith("platform-operation-record-"))return new Meaning("接口调用记录","发布自动生成 · 将调用记到所属接口",false);
  if(name.startsWith("platform-upstream-model-"))return new Meaning("上游模型改写","市场 · 接口配置 / 上游模型名",false);
  if(name.equals("platform-boundary-check"))return new Meaning("应用身份边界校验","系统自动维护 · 校验平台身份边界",true);
  if(name.equals("platform-boundary-clean"))return new Meaning("应用身份边界清理","系统自动维护 · 清理内部身份信息",true);
  if(name.startsWith("platform-trial-"))return new Meaning("试用调用采集","系统自动维护 · 独立试用的调用记录",false);
  if(name.equals("platform-frontend-recorder")||name.equals("platform-frontend-recorder-upstream"))
   return new Meaning(name.endsWith("-upstream")?"调用记录 · 上游侧采集":"调用记录 · 客户端侧采集","系统自动维护 · 通用调用采集",true);
  return new Meaning("中台托管插件","发布来源待核实",false);
 }

 Map<String,Object> describe(Map<String,Object> plugin,Map<String,Object> descriptor,Map<String,Object> trial){
  String name=ConsoleManagedPlugins.name(plugin);
  var labels=map(map(plugin.get("metadata")).get("labels"));
  if(!ops.inventory.connection.managedBy.equals(labels.get("platform.ciic.com/managed-by"))&&!name.equals(ops.inventory.connection.authPlugin)&&!ConsolePluginPolicies.template(plugin))return Map.of();
  String mode=Objects.toString(descriptor.get("managementMode"),"");
  if("SCOPED_RULES".equals(mode))return Map.of();
  Meaning meaning=switch(mode){
   case "BUSINESS_POLICY"->new Meaning(Objects.toString(descriptor.get("title")),"市场 · 治理规则 / "+descriptor.get("title"),false);
   case "AUTHORIZATION"->new Meaning("应用访问授权","市场 · 接口授权 / 应用使用权限",true);
   case "TRIAL_TARGET"->new Meaning("模型独立试用目标","市场 · 试用配置 / 模型试用目标",false);
   default->generated(name);
  };
  Object cap=labels.get("platform.ciic.com/capability");
  var spec=map(plugin.get("spec"));var routes=new LinkedHashSet<String>();
  for(var rule:ConsoleBusinessView.rows(spec.get("matchRules")))for(String route:GatewayConsoleOperations.strings(rule.get("ingress")))routes.add(route);
  Object policyRoute=descriptor.get("editTarget");
  var config=map(spec.get("defaultConfig"));
  var dispatch=name.equals("platform-operation-dispatch")?map(config.get("bindings")):Map.<String,Object>of();
  routes.addAll(dispatch.keySet());
  var found=new LinkedHashMap<String,ConsolePublishedRoutes.Published>();
  for(String route:routes){
   if(policyRoute!=null&&!policyRoute.equals(route))continue;
   var owner=owners().get(route);
   if(owner==null&&route.startsWith("platform-probe-trial-")){
    // Match the writer's stable trial name and check the actual trial Ingress label, not the plugin suffix.
    owner=owners().get("platform-route-"+route.substring("platform-probe-trial-".length()));
    var trialLabels=map(map(ingresses().getOrDefault(route,Map.of()).get("metadata")).get("labels"));
    if(owner==null||!owner.capability().equals(trialLabels.get("platform.ciic.com/capability"))||
        !ops.inventory.connection.managedBy.equals(trialLabels.get("platform.ciic.com/managed-by")))continue;
    route=ops.writer.stable(owner.iface());
   }
   if(!owns(route,owner))continue;
   if(!dispatch.isEmpty()){
    var binding=map(dispatch.get(route));var operation=owner.iface().operation();
    if(!ConsoleBusinessView.bindingMatches(binding,owner,operation))continue;
   }else if(!meaning.shared()&&!owner.capability().equals(cap))continue;
   found.put(route,owner);
  }
  if(ConsolePluginPolicies.template(plugin)&&policyRoute instanceof String route){
   var owner=owners().get(route);var linked=map(descriptor.get("platformConfiguration"));
   if(owns(route,owner)&&owner.capability().equals(linked.get("capabilityId")))found.put(route,owner);
  }
  if(!trial.isEmpty())for(var entry:owners().entrySet()){
   var owner=entry.getValue();
   if(owner.capability().equals(trial.get("capability_id"))&&owner.iface().interfaceId().equals(trial.get("interface_id"))&&owns(entry.getKey(),owner))found.put(entry.getKey(),owner);
  }
  boolean single=found.size()==1&&!meaning.shared();
  var result=new LinkedHashMap<String,Object>();
  result.put("status",meaning.shared()?"SHARED":found.isEmpty()?"UNVERIFIED":"LINKED");
  result.put("label",single?meaning.title()+" · "+ConsoleBusinessView.identity(found.values().iterator().next()).get("label"):meaning.title());
  result.put("source",meaning.source());
  result.put("interfaces",found.values().stream().limit(20).map(ConsoleBusinessView::identity).toList());
  result.put("interfaceCount",found.size());
  result.put("shared",meaning.shared());
  return result;
 }
}
