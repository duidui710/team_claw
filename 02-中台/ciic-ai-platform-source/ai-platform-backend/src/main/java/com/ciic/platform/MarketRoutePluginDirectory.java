package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.GatewayInventory.map;

/** Route-scoped market directory and native plugin adapter; Higress itself is unchanged. */
final class MarketRoutePluginDirectory {
 record State(boolean enabled,boolean routeScoped){}
 record Route(String name,Set<String> domains,Set<String> services,boolean annotationCors){
  Route(String name,Set<String> domains,Set<String> services){this(name,domains,services,false);}
 }
 private final ConsoleResourceConfigurations configurations;
 private final GatewayConsoleOperations ops;
 MarketRoutePluginDirectory(ConsoleResourceConfigurations configurations){this.configurations=configurations;this.ops=configurations.ops;}
 record Publication(String revision,CapabilityModels.Snapshot snapshot,CapabilityModels.Interface iface,Route route){}

 Publication publication(String actor,String capability,String iface){
  var cap=ops.catalog.owned(actor,capability,false);
  String revision="PUBLISHED".equals(cap.get("status"))?Objects.toString(cap.get("active_revision_id"),null):null;
  var snapshot=revision==null||iface.isBlank()?null:CapabilityModels.decode(ops.catalog.revisionRow(
    "SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",revision,capability).get("snapshot_json").toString());
  var published=snapshot==null?null:snapshot.interfaces().stream().filter(i->iface.equals(i.interfaceId())).findFirst().orElse(null);
  Route route=null;
  if(published!=null){
   String name=ops.writer.stable(published);
   var binding=ops.catalog.db.queryForList("SELECT resource_uid FROM capability_native_binding WHERE capability_id=? AND resource_path=? AND resource_uid IS NOT NULL",capability,ops.writer.publicationPath(name));
   var ingress=ConsoleBusinessView.ingress(ops,name);
   if(binding.size()==1&&ConsoleBusinessView.owns(new ConsolePublishedRoutes.Published(capability,revision,published,"",binding.getFirst().get("resource_uid").toString()),ingress,ops.inventory.connection.managedBy))route=route(name,ingress);
  }
  return new Publication(revision,snapshot,published,route);
 }

 Map<String,Object> read(String actor,String capability,String iface){
  var publication=publication(actor,capability,iface);
  var published=publication.iface();var route=publication.route();
  var source=configurations.listResources(actor,"plugins",route==null?"GLOBAL":"ROUTE",route==null?"":route.name(),true);
  var rows=new LinkedHashMap<String,Map<String,Object>>();
  // Keep stock identity and copy even when the market adapter projects a resource of the same name.
  var original=ops.nativeApi.call("GET","/v1/wasm-plugins?lang=zh-CN",null).document().get("data");
  if(!(original instanceof List<?> descriptors))throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","无法读取 Higress 插件目录");
  for(var item:descriptors){
   var descriptor=map(item);String name=Objects.toString(descriptor.get("name"),"");ConsoleResourceConfigurations.name(name);
   var row=row(name,Objects.toString(descriptor.get("title"),name),Objects.toString(descriptor.get("description"),""));
   row.put("higressListed",true);
   if(descriptor.get("category") instanceof String category)row.put("nativeCategory",category);
   rows.put(name,row);
  }
  boolean canEdit=route!=null;
  for(var raw:ConsoleBusinessView.rows(source.get("items"))){
   String name=Objects.toString(raw.get("name"));
   String key=rows.containsKey(name)?name:identity(name);
   var row=rows.computeIfAbsent(key,k->row(key,display(key,raw),description(key,raw)));
   if(key.equals(name)&&!Boolean.TRUE.equals(row.get("higressListed"))&&raw.get("catalogDescription") instanceof String description){
    row.put("description",description);row.put("title",display(key,raw));
   }
   if(key.equals(name)&&Boolean.TRUE.equals(raw.get("editable"))&&!Boolean.TRUE.equals(raw.get("readOnly"))&&canEdit
     &&raw.get("managementMode")==null&&!name.startsWith("platform-")
     &&"ROUTE".equals(Objects.toString(raw.get("editScope"),"ROUTE"))
     &&route.name().equals(Objects.toString(raw.get("editTarget"),route.name())))row.put("editable",true);
  }
  // These are plugin identities, not one catalog entry for every generated Wasm resource.
  for(String key:List.of("platform-operation-dispatch","platform-operation-check","platform-operation-record","platform-upstream-model"))
   rows.computeIfAbsent(key,k->row(k,display(k,Map.of()),description(k,Map.of())));
  var installed=route==null?List.<Map<String,Object>>of():ops.authPlugins();
  if(route!=null)for(var p:installed){
   String name=ConsoleManagedPlugins.name(p),key=rows.containsKey(name)?name:identity(name);
   if(!rows.containsKey(key))key=rows.keySet().stream().filter(k->name.startsWith(k+"-")&&name.substring(k.length()+1).matches("[0-9][0-9.A-Za-z-]*")&&name.substring(k.length()+1).contains(".")).max(Comparator.comparingInt(String::length)).orElse(name);
   var state=applies(name,map(p.get("spec")),route);
   if(state==null&&!rows.containsKey(key))continue;
   var current=rows.computeIfAbsent(key,k->row(k,display(k,Map.of()),description(k,Map.of())));
   if(state==null)continue;
   current.put("configured",true);
   if(state.enabled()||!current.containsKey("enabled"))current.put("enabled",state.enabled());
   if(!state.routeScoped()&&!Boolean.TRUE.equals(current.get("routeScoped")))current.put("routeScoped",false);
   else if(state.routeScoped())current.put("routeScoped",true);
  }
  for(var row:rows.values()){
   // A global, domain or service configuration is not editable as if it were this route's rule.
   if(Boolean.FALSE.equals(row.remove("routeScoped"))){row.put("editable",false);row.put("inherited",true);}
  }
  if(route!=null&&route.annotationCors()&&rows.containsKey("cors")){
   var cors=rows.get("cors");cors.put("configured",true);cors.put("enabled",true);cors.put("editable",false);
  }
  for(var e:MarketRoutePolicy.KEYS.entrySet()){
   String field=e.getKey(),key=e.getValue();
   if(key.startsWith("platform-"))rows.computeIfAbsent(key,k->row(k,display(k,Map.of()),description(k,Map.of())));
   var row=rows.get(key);if(row==null)continue;
   row.put("policyField",field);
   if(route==null||!MarketRoutePolicy.supports(published,field))continue;
   var value=MarketRoutePolicy.current(published,field);
   // A native rule attached independently by an administrator is not an empty market policy.
   if(Boolean.TRUE.equals(row.get("inherited"))||!ConsolePluginPolicies.effective(value)&&Boolean.TRUE.equals(row.get("configured")))continue;
   if(ConsoleManagedPlugins.hasSharedRouteRule(installed,key,route.name()))continue;
   boolean configured=field.equals("upstreamModel")?UpstreamModelNative.enabled(published):ConsolePluginPolicies.effective(value);
   if(configured){row.put("configured",true);row.putIfAbsent("enabled",true);}
   row.put("marketPolicy",true);row.put("editable",true);
  }
  return Map.of("items",List.copyOf(rows.values()),"routeState",route!=null?"AVAILABLE":published!=null?"UNAVAILABLE":"UNPUBLISHED","target",route==null?"":route.name());
 }

 private String nativeTarget(String actor,String capability,String iface,String name){
  ConsoleResourceConfigurations.name(name);
  var directory=read(actor,capability,iface);
  var entry=ConsoleBusinessView.rows(directory.get("items")).stream().filter(row->name.equals(row.get("name"))).findFirst().orElse(Map.of());
  String target=directory.get("target").toString();
  if(target.isBlank()||!Boolean.TRUE.equals(entry.get("editable"))||Boolean.TRUE.equals(entry.get("marketPolicy")))
   throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","此插件不能在该接口独立配置");
  return target;
 }
 Map<String,Object> nativeConfiguration(String actor,String capability,String iface,String name){
  String target=nativeTarget(actor,capability,iface,name);
  var raw=configurations.current(actor,"plugins","ROUTE",target,name);
  var schema=configurations.readPluginForm(name);
  if(schema.isEmpty())throw new ApiException(422,"PLUGIN_FORM_UNAVAILABLE","该插件没有可用的配置表单");
  var view=configurations.view("plugins","ROUTE",target,name,raw);
  if(!Boolean.TRUE.equals(view.get("editable"))||view.get("managementMode")!=null||Boolean.TRUE.equals(view.get("readOnly")))
   throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","此插件不能在该接口独立配置");
  view.put("formSchema",schema);
  return view;
 }
 Map<String,Object> saveNative(String actor,String capability,String iface,String name,String expected,String idem,Map<String,Object> input){
  if(expected==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");
  var view=nativeConfiguration(actor,capability,iface,name);
  if(!expected.equals(view.get("configurationVersion")))throw new ApiException(409,"VERSION_CONFLICT","插件已更新，请重新打开配置");
  String target=view.get("target").toString();
  var raw=configurations.current(actor,"plugins","ROUTE",target,name);
  var desired=configurations.desired("plugins",raw,input);
  configurations.plugins.protectMutation(ConsoleResourceConfigurations.path("plugins","ROUTE",target)+"/"+name,desired);
  var publication=publication(actor,capability,iface);
  if(publication.route()==null||!target.equals(publication.route().name()))throw new ApiException(409,"VERSION_CONFLICT","接口已更新，请重新打开配置");
  return configurations.writeSdk(actor,"plugins","ROUTE",target,name,expected,idem,desired);
 }

 private static Map<String,Object> row(String key,String title,String description){
  return new LinkedHashMap<>(Map.of("name",key,"title",title,"description",description,"configured",false,"editable",false));
 }
 static String identity(String name){
  var managed=java.util.regex.Pattern.compile("^platform-(.+)-[0-9a-f]{32}$").matcher(name);
  if(managed.matches()){
   var field=ConsolePluginPolicies.FIELDS.get(managed.group(1));
   if(field!=null)return MarketRoutePolicy.KEYS.getOrDefault(field,"platform-"+managed.group(1));
   if(managed.group(1).equals("request-target-block"))return "request-block";
  }
  if(name.equals("key-auth.internal"))return "key-auth";
  if(name.equals("ai-proxy.internal"))return "ai-proxy";
  if(name.equals("model-router.internal"))return "model-router";
  if(name.equals("model-mapper.internal"))return "model-mapper";
  for(String prefix:List.of("platform-operation-check","platform-operation-record","platform-upstream-model","platform-trial"))
   if(name.startsWith(prefix+"-"))return prefix;
  return name;
 }
 private static String display(String key,Map<String,Object> raw){
  return switch(key){
   case "platform-operation-dispatch"->"按接口匹配请求";
   case "platform-operation-check"->"接口匹配校验";
   case "platform-operation-record"->"接口调用记录";
   case "platform-upstream-model"->"上游模型映射";
   case "platform-trial"->"试用调用采集";
   case "platform-limit-requests"->"默认调用限额";
   case "platform-localrate"->"本地限流";
   case "platform-quota"->"Token 额度";
   case "platform-validation"->"市场请求校验";
   case "platform-masking"->"市场数据脱敏";
   case "platform-transform"->"市场请求与响应转换";
   case "platform-pathrewrite"->"市场路径改写";
   case "platform-error"->"市场错误应答";
   case "platform-static"->"市场静态应答";
   case "platform-cache"->"市场响应缓存";
   case "platform-tag"->"市场流量标签";
   case "platform-mcpmeta"->"MCP 调用信息";
   default->Objects.toString(raw.get("title"),key);
  };
 }
 private String description(String key,Map<String,Object> raw){
  var capture=ops.inventory.connection.capturePlugin;
  if(key.equals(capture))return "记录客户端请求和最终响应。";
  if(key.equals(capture+"-upstream"))return "记录上游请求和响应，与客户端侧合为一次调用记录。";
  return switch(key){
   case "platform-operation-dispatch"->"根据请求路径、方法和字段选择接口。";
   case "platform-operation-check"->"核对请求字段是否与选中接口的匹配条件一致。";
   case "platform-operation-record"->"将调用记录关联到所属接口。";
   case "platform-upstream-model"->"转发时替换请求中的模型名；调用模型名和授权不变。";
   case "platform-boundary-check"->"校验通过 Key 认证后的应用身份。";
   case "platform-boundary-clean"->"清理外部请求传入的内部身份字段。";
   case "platform-trial"->"记录独立试用入口的调用。";
   default->Objects.toString(raw.get("catalogDescription"),"");
  };
 }
 static Route route(String name,Map<String,Object> ingress){
  var spec=map(ingress.get("spec"));var services=new HashSet<String>();var domains=new HashSet<String>();
  var annotations=map(map(ingress.get("metadata")).get("annotations"));
  for(String value:Objects.toString(annotations.get("higress.io/destination"),"").split("[,\\s]+")){
   String service=value.replaceFirst("^\\d+%","").split(":",2)[0];if(!service.isBlank())services.add(service);
  }
  for(var rule:ConsoleBusinessView.rows(spec.get("rules"))){
   if(rule.get("host") instanceof String host&&!host.isBlank())domains.add(host);
   for(var path:ConsoleBusinessView.rows(map(rule.get("http")).get("paths")))
    if(map(map(path.get("backend")).get("service")).get("name") instanceof String service)services.add(service);
  }
  if(domains.isEmpty())domains.add("higress-default-domain");
  Object enabledCors=annotations.get("higress.io/enable-cors");
  return new Route(name,domains,services,enabledCors!=null&&!"false".equalsIgnoreCase(enabledCors.toString()));
 }
 static State applies(String plugin,Map<String,Object> spec,Route route){
  for(var rule:ConsoleBusinessView.rows(spec.get("matchRules"))){
   var routes=GatewayConsoleOperations.strings(rule.get("ingress"));
   var domains=GatewayConsoleOperations.strings(rule.get("domain"));
   var services=GatewayConsoleOperations.strings(rule.get("service"));
   if(routes.isEmpty()&&domains.isEmpty()&&services.isEmpty())continue;
   if(!routes.isEmpty()&&!routes.contains(route.name())||!domains.isEmpty()&&domains.stream().noneMatch(d->route.domains().contains(d)||d.startsWith("*.")&&route.domains().stream().anyMatch(h->h.endsWith(d.substring(1))))||!services.isEmpty()&&Collections.disjoint(services,route.services()))continue;
   return new State(!Boolean.TRUE.equals(rule.get("configDisable")),routes.size()==1&&domains.isEmpty()&&services.isEmpty());
  }
  if(Boolean.TRUE.equals(spec.get("defaultConfigDisable")))return null;
  var defaults=map(spec.get("defaultConfig"));
  if(defaults.isEmpty())return null;
  if(plugin.equals(OperationSelectorNative.DISPATCH)&&!map(defaults.get("bindings")).containsKey(route.name()))return null;
  // The provider catalog and local consumer registration are not an active route rule by themselves.
  if(identity(plugin).equals("ai-proxy")||identity(plugin).equals("key-auth")&&Boolean.FALSE.equals(defaults.get("global_auth")))return null;
  return new State(true,false);
 }
}
