package com.ciic.platform;
import java.util.*;import org.springframework.stereotype.Service;
/** Native UI read models for actual platform-managed Wasm resources; no duplicate runtime plugin is created. */
@Service final class ConsoleManagedPlugins {
 final GatewayConsoleOperations ops;
 final ConsolePluginPolicies policies;
 final ConsoleDirectPolicies directPolicies;
 final TrialGatewayConfiguration trial;
 final ConsoleScopedPluginRules scopedRules;
 ConsoleManagedPlugins(GatewayConsoleOperations ops){this(ops,new TrialGatewayConfiguration(ops.catalog,ops.catalog.db));}
 @org.springframework.beans.factory.annotation.Autowired ConsoleManagedPlugins(GatewayConsoleOperations ops,TrialGatewayConfiguration trial){this.ops=ops;this.trial=trial;policies=new ConsolePluginPolicies(ops);directPolicies=new ConsoleDirectPolicies(ops);scopedRules=new ConsoleScopedPluginRules(ops);}
 List<Map<String,Object>> entries(){return entries(null);}
 List<Map<String,Object>> entries(String target){return entries(target,ops.authPlugins());}
 private List<Map<String,Object>> entries(String target,List<Map<String,Object>> installed){
  var values=new ArrayList<Map<String,Object>>();var names=new HashSet<String>();
  for(var plugin:installed){
   var metadata=GatewayInventory.map(plugin.get("metadata"));
   String pluginName=name(plugin);
   boolean managed=pluginName.startsWith("platform-")&&Objects.equals(GatewayInventory.map(metadata.get("labels")).get("platform.ciic.com/managed-by"),ops.inventory.connection.managedBy);
   // A configured Key plugin may be named key-auth.internal and have only single-route rules.
   boolean routeAuthorization=target!=null&&pluginName.equals(ops.inventory.connection.authPlugin)&&ConsolePublishedRoutes.managed(ops,target);
   if(managed||routeAuthorization||scopedRules.supports(plugin)){values.add(plugin);names.add(pluginName);}
  }
  values.addAll(policies.declarations(names,target));
  values.addAll(directPolicies.templates(target,names));
  return values;
 }
 static String name(Map<String,Object> p){return GatewayInventory.map(p.get("metadata")).get("name").toString();}
 static Map<String,Object> descriptor(Map<String,Object> p,String version){var spec=GatewayInventory.map(p.get("spec"));var out=new LinkedHashMap<String,Object>();out.put("name",name(p));out.put("pluginVersion",Objects.toString(spec.get("sha256"),"managed"));out.put("version",version);out.put("category","custom");out.put("title","中台托管 · "+name(p));out.put("description","实际运行插件。请选择下方明确标注的业务或运行配置入口；系统生成的身份和凭据保持自动管理。");out.put("builtIn",false);out.put("productCovered",false);out.put("phase",spec.getOrDefault("phase","UNSPECIFIED_PHASE"));out.put("priority",spec.getOrDefault("priority",0));out.put("imageRepository",GatewaySafeView.value("url",spec.getOrDefault("url","")));out.put("imageVersion","");out.put("imagePullPolicy",spec.getOrDefault("imagePullPolicy","IfNotPresent"));out.put("readmeUrl","/v1/wasm-plugins/"+name(p)+"/readme");out.put("readOnly",true);return out;}
 static Map<String,Object> instance(Map<String,Object> p,String scope,String target,String version){var spec=GatewayInventory.map(p.get("spec"));Map<String,Object> config=GatewayInventory.map(spec.get("defaultConfig"));boolean enabled=!Boolean.TRUE.equals(spec.get("defaultConfigDisable"));String origin="GLOBAL";Map<String,Object> conditions=Map.of();
  if(!scope.equals("GLOBAL")){for(var raw:(spec.get("matchRules") instanceof List<?> rules?rules:List.of())){var rule=GatewayInventory.map(raw);String selector=scope.equals("ROUTE")?"ingress":"domain";if(!(rule.get(selector) instanceof List<?> values)||!values.contains(target))continue;conditions=rule;config=GatewayInventory.map(rule.get("config"));enabled=!Boolean.TRUE.equals(rule.get("configDisable"));origin=scope;break;}}
  var safe=GatewaySafeView.value("configuration",config);var out=new LinkedHashMap<String,Object>();out.put("pluginName",name(p));out.put("pluginVersion",Objects.toString(spec.get("sha256"),"managed"));out.put("scope",scope);out.put("target",target);out.put("version",version);out.put("enabled",enabled);out.put("configurations",safe);out.put("rawConfigurations",CapabilityModels.encode(safe));out.put("readOnly",true);out.put("configurationOrigin",origin);out.put("scopeConditions",GatewaySafeView.value("conditions",conditions));out.put("scopes",GatewaySafeView.value("scopes",spec.getOrDefault("matchRules",List.of())));return out;}
 String version(Map<String,Object> p){return ConfigurationVersion.of(ops.catalog.vault,Map.of("uid",GatewayInventory.map(p.get("metadata")).getOrDefault("uid",""),"configuration",GatewayConsistency.document(p)));}
 Map<String,Object> envelope(Object data){var out=new LinkedHashMap<String,Object>();out.put("success",true);out.put("data",data);return out;}
 static String scopedRoute(String path){
  var scope=java.util.regex.Pattern.compile("^/v1/routes/([a-z0-9.-]+)/plugin-instances(?:/[^?]*)?(?:\\?.*)?$").matcher(path);
  if(scope.matches())return scope.group(1);
  var query=java.util.regex.Pattern.compile("[?&]platformRoute=([a-z0-9.-]{1,253})(?:&|$)").matcher(path);
  return query.find()?query.group(1):null;
 }
 Optional<Map<String,Object>> read(String path){NativeConsoleClient.safePath(path);String clean=path.split("\\?",2)[0];if(!clean.startsWith("/v1/wasm-plugins")&&!clean.contains("/plugin-instances"))return Optional.empty();var route=scopedRoute(path);var installed=ops.authPlugins();var resources=entries(route,installed);
  var meaning=new ConsolePluginMeaning(ops);
  if(clean.equals("/v1/wasm-plugins")){
   var base=new LinkedHashMap<>(ops.nativeApi.call("GET",path,null).document());
   var list=new ArrayList<Object>((List<?>)base.getOrDefault("data",List.of()));
   for(var p:resources){var descriptor=projectDescriptor(p,meaning);upsert(list,"name",name(p),descriptor,scopedRules.supports(p)||businessPolicy(descriptor)||descriptor.containsKey(ConsoleBusinessView.FIELD));}
   restrictPolicies(list,"name",route);
   if(route!=null)list.replaceAll(item->protectSharedRouteRule(GatewayInventory.map(item),"name",installed,route));
   base.put("data",list);if(base.containsKey("total"))base.put("total",list.size());return Optional.of(base);
  }
  for(var p:resources){String prefix="/v1/wasm-plugins/"+name(p);if(clean.equals(prefix))return Optional.of(envelope(projectDescriptor(p,meaning)));if(clean.equals(prefix+"/config"))return Optional.of(envelope(Map.of("schema",Map.of("jsonSchema",schema(p)),"readOnly",Boolean.TRUE.equals(projectDescriptor(p).get("readOnly")))));if(clean.equals(prefix+"/readme"))return Optional.of(envelope("# "+name(p)+"\n\n"+projectDescriptor(p).get("description")+"\n\n已有复合作用范围在当前配置抽屉编辑 scopedRules。其他业务策略使用 policy，公共采集参数使用 runtime，独立模型试用使用 trialTarget，路由授权使用 accessPolicy。实际运行快照中的凭据保持原值。"));}
  var match=java.util.regex.Pattern.compile("/v1/(global|routes/([^/]+)|domains/([^/]+))/plugin-instances(?:/([^/]+))?").matcher(clean);if(!match.matches())return Optional.empty();String scope=match.group(1).equals("global")?"GLOBAL":match.group(2)!=null?"ROUTE":"DOMAIN",target=scope.equals("GLOBAL")?null:scope.equals("ROUTE")?match.group(2):match.group(3),plugin=match.group(4);
  if(plugin!=null){
   var projected=resources.stream().filter(p->plugin.equals(name(p))).findFirst().map(p->projectInstance(p,scope,target,meaning));
   if(scope.equals("ROUTE")&&routePluginRequiresManagedForm(plugin)&&ConsolePublishedRoutes.managed(ops,target)){
    var raw=projected.orElseGet(()->GatewayInventory.map(ops.nativeApi.call("GET",path,null).document().get("data")));
    return Optional.of(envelope(readOnlyRoutePlugin(raw,ConsolePublishedRoutes.at(ops,target))));
   }
   if(scope.equals("ROUTE")&&hasSharedRouteRule(installed,plugin,target)){
    var raw=projected.orElseGet(()->GatewayInventory.map(ops.nativeApi.call("GET",path,null).document().get("data")));
    return Optional.of(envelope(protectSharedRouteRule(raw,"pluginName",installed,target)));
   }
   return projected.map(this::envelope);
  }
  var base=new LinkedHashMap<>(ops.nativeApi.call("GET",path,null).document());
  var list=new ArrayList<Object>((List<?>)base.getOrDefault("data",List.of()));
  for(var p:resources){var instance=projectInstance(p,scope,target,meaning);upsert(list,"pluginName",name(p),instance,scope.equals("GLOBAL")&&scopedRules.supports(p)||businessPolicy(instance));}
  if(scope.equals("ROUTE")){
   restrictPolicies(list,"pluginName",target);
   list.replaceAll(item->protectSharedRouteRule(GatewayInventory.map(item),"pluginName",installed,target));
   if(ConsolePublishedRoutes.managed(ops,target)){
    var owner=ConsolePublishedRoutes.at(ops,target);
    list.replaceAll(item->readOnlyRoutePlugin(GatewayInventory.map(item),owner));
   }
  }
  base.put("data",list);if(base.containsKey("total"))base.put("total",list.size());return Optional.of(base);
 }
 // Higress can return a rule with extra selectors from a single-route GET, but the
 // corresponding PUT edits only the exact route selector. Don't present one as the other.
 static boolean hasSharedRouteRule(List<Map<String,Object>> installed,String plugin,String route){
  int matching=0;
  for(var document:installed){
   var metadata=GatewayInventory.map(document.get("metadata"));
   if(!plugin.equals(metadata.get("name"))&&!plugin.equals(GatewayInventory.map(metadata.get("labels")).get("higress.io/wasm-plugin-name")))continue;
   var spec=GatewayInventory.map(document.get("spec"));
   if(!(spec.get("matchRules") instanceof List<?> rules))continue;
   for(Object value:rules){
    var rule=GatewayInventory.map(value);
    if(!(rule.get("ingress") instanceof List<?> routes)||!routes.contains(route))continue;
    if(routes.size()!=1||!ConsoleScopedPluginRules.selectors(rule).keySet().equals(Set.of("ingress"))||++matching>1)return true;
   }
  }
  return false;
 }
 private static Map<String,Object> protectSharedRouteRule(Map<String,Object> raw,String identity,List<Map<String,Object>> installed,String route){
  if(Boolean.TRUE.equals(raw.get("readOnly"))||!hasSharedRouteRule(installed,Objects.toString(raw.get(identity),""),route))return raw;
  var view=new LinkedHashMap<>(raw);
  view.put("readOnly",true);
  view.put("description","该插件已有包含此路由的共享或组合规则，不能用单路由表单覆盖。");
  return view;
 }
 boolean routePluginRequiresManagedForm(String plugin){
  return routePluginRequiresManagedForm(plugin,ops.inventory.connection.authPlugin,ops.inventory.connection.capturePlugin);
 }
 static boolean fixedRuntime(String plugin,String authPlugin,String capturePlugin){
  return plugin.equals(authPlugin)||plugin.equals(capturePlugin)||plugin.equals(capturePlugin+"-upstream")||
    nativePlugin(plugin,"key-auth")||nativePlugin(plugin,"ai-proxy")||plugin.startsWith("platform-boundary-")||
    plugin.equals(OperationSelectorNative.DISPATCH)||plugin.startsWith("platform-operation-check-")||
    plugin.startsWith("platform-operation-record-")||plugin.startsWith("platform-upstream-model-");
 }
 static boolean stockStatistics(String plugin){return nativePlugin(plugin,"ai-statistics");}
 private static boolean nativePlugin(String name,String key){
  return name.equals(key)||name.equals(key+".internal")||name.matches(key+"-[0-9][A-Za-z0-9.-]*");
 }
 static ApiException systemPluginProtected(){return new ApiException(409,"SYSTEM_PLUGIN_READ_ONLY","此插件由系统维护，市场只读；请通过应用授权或能力业务表单变更相应业务设置");}
 static boolean routePluginRequiresManagedForm(String plugin,String authPlugin,String capturePlugin){
  return plugin.startsWith("platform-")||plugin.equals(authPlugin)||plugin.equals(capturePlugin)||
    plugin.equals("key-auth")||plugin.equals("key-auth.internal");
 }
 private Map<String,Object> readOnlyRoutePlugin(Map<String,Object> row,ConsolePublishedRoutes.Published owner){
  if(!routePluginRequiresManagedForm(Objects.toString(row.get("pluginName"),""))||
    ops.inventory.connection.authPlugin.equals(row.get("pluginName"))&&"platform-authorization-v1".equals(row.get("configurationFormat")))return row;
  var out=new LinkedHashMap<>(row);
  out.put("readOnly",true);out.put("platformCapabilityRoute",true);
  if(owner!=null)out.put("platformConfiguration",ConsolePublishedRoutes.configuration(owner.capability(),owner.revision(),owner.iface().interfaceId()));
  return out;
 }
 private static boolean businessPolicy(Map<String,Object> value){return "BUSINESS_POLICY".equals(value.get("managementMode"));}
 static void restrictPolicies(List<Object> list,String identity,String target){
  if(target==null)return;
  var selected=new HashMap<String,Object>();
  for(Object item:list){
   var row=GatewayInventory.map(item);
   if(!businessPolicy(row)||!target.equals(row.get("editTarget"))||!(row.get("policyField") instanceof String field))continue;
   var previous=selected.get(field);
   if(previous==null||directoryPriority(row,identity)<directoryPriority(GatewayInventory.map(previous),identity))selected.put(field,item);
  }
  list.removeIf(item->{
   var row=GatewayInventory.map(item);
   return businessPolicy(row)&&(!target.equals(row.get("editTarget"))||selected.getOrDefault(row.get("policyField"),item)!=item);
  });
 }
 private static int directoryPriority(Map<String,Object> row,String identity){
  String name=Objects.toString(row.get(identity),"");
  if("NOT_DEPLOYED".equals(row.get("runtimeState")))return 3;
  if(name.startsWith("platform-limit-statistics-"))return 2;
  if(List.of("platform-gwerror-","platform-limit-tokens-","platform-mcpclean-","platform-ai-loadclean-").stream().anyMatch(name::startsWith))return 1;
  return 0;
 }
 static void upsert(List<Object> list,String identity,String name,Map<String,Object> projection,boolean replace){
  for(int i=0;i<list.size();i++){
   var nativeEntry=GatewayInventory.map(list.get(i));
   if(!name.equals(nativeEntry.get(identity)))continue;
   if(replace){
    var merged=new LinkedHashMap<>(nativeEntry);merged.putAll(projection);
    boolean sharedTitle=projection.containsKey(ConsoleBusinessView.FIELD)||businessPolicy(projection)&&projection.containsKey("platformConfiguration")&&projection.containsKey("title");
    for(String key:List.of("title","category","builtIn"))if(nativeEntry.containsKey(key)&&(!key.equals("title")||!sharedTitle))merged.put(key,nativeEntry.get(key));
    list.set(i,merged);
   }
   return;
  }
  list.add(projection);
 }
 static String policyTitle(String field){return switch(field){case "aiRouting"->"模型部署池与转发";case "aiRouting.sessionAffinity"->"会话粘连";case "aiRouting.loadBalancing"->"空闲优先调度";case "trafficLimits"->"请求与Token速率";case "tokenQuota"->"累计Token配额";case "localRateLimit"->"本地请求限流";case "responseCache"->"响应缓存";case "requestValidation"->"请求格式校验";case "dataMasking"->"请求文本脱敏";case "ipAccess"->"IP访问控制";case "cors"->"浏览器跨域访问";case "requestBlocking"->"请求屏蔽";case "messageTransform"->"请求与响应转换";case "trafficTag"->"流量标签";case "pathRewrite"->"路径与查询改写";case "errorResponse"->"错误应答格式";case "staticResponse"->"静态应答";case "mcpMetadata"->"MCP调用观测";case "restMcp"->"HTTP开放为MCP工具";default->field;};}
 // Match the business form's labels; Higress-owned rules keep their native wording.
 static String businessPolicyTitle(String field,CapturePlans.Protocol protocol){return switch(field){
  case "aiRouting" -> "模型部署池";
  case "aiRouting.sessionAffinity" -> "会话亲和";
  case "trafficLimits" -> protocol==CapturePlans.Protocol.MODEL?"默认请求与 Token 限额":"默认请求限额";
  case "localRateLimit" -> "瞬时流量保护";
  case "tokenQuota" -> "累计Token额度";
  case "responseCache" -> "完整响应缓存";
  case "ipAccess" -> "IP 访问控制";
  case "trafficTag" -> "业务流量标签";
  default -> policyTitle(field);
 };}
 Map<String,Object> schema(Map<String,Object> plugin){
  var direct=directPolicies.bind(plugin,(String)null);
  if(direct!=null)return Map.of("type","object","properties",Map.of("policy",ConsolePluginSchema.record(
      ConsolePluginPolicies.typeAt(direct.field()),policyTitle(direct.field()))));
  if(!scopedRules.strictKind(plugin).isEmpty())return new ScopedGovernance(ops).schema(plugin);
  if(scopedRules.supports(plugin))return Map.of("type","object","title","原位编辑配置中的作用范围规则");
  var properties=new LinkedHashMap<String,Object>();var binding=policies.binding(plugin,null);
  if(binding!=null&&!ConsolePluginSchema.nativeFormSupported(ConsolePluginPolicies.typeAt(binding.field())))return Map.of("type","object","title","完整业务策略请在当前抽屉的YAML视图编辑；保存仍发布同一所属路由");
  if(ConsolePluginRuntime.supports(plugin))properties.put("runtime",Map.of("type","object","title","采集运行参数","properties",Map.of("collector_cluster",Map.of("type","string","title","采集服务集群"),"collector_authority",Map.of("type","string","title","采集请求主机名"),"request_context",Map.of("type","boolean","title","关联请求上下文"),"mcp_session_link",Map.of("type","boolean","title","关联MCP会话"))));
  else if(binding!=null)properties.put("policy",ConsolePluginSchema.record(ConsolePluginPolicies.typeAt(binding.field()),"仅所属路由生效 · "+businessPolicyTitle(binding.field(),binding.iface().protocol())+" · "+binding.route()));
  else if(!new ConsoleTrialPlugin(ops,trial).binding(plugin).isEmpty())properties.put("trialTarget",Map.of("type","object","title","独立模型试用目标","properties",Map.of("upstreamId",Map.of("type","string","title","试用上游资源ID"),"upstreamPath",Map.of("type","string","title","试用上游路径"),"upstreamModel",Map.of("type","string","title","实际模型名称"))));
  else if(name(plugin).equals(ops.inventory.connection.authPlugin)){properties.put("accessRules",new ConsolePluginAccess(ops).schema());properties.put("accessPolicy",Map.of("type","object","title","当前路由应用授权","additionalProperties",true));}
  properties.put("liveConfiguration",Map.of("type","object","title","自动生成的实际运行配置","readOnly",true,"additionalProperties",true));
  return Map.of("type","object","properties",properties,"additionalProperties",false);
 }
 private Map<String,Object> projectDescriptor(Map<String,Object> plugin,ConsolePluginMeaning meaning){
  var out=projectDescriptor(plugin);
  var display=meaning.describe(plugin,out,"TRIAL_TARGET".equals(out.get("managementMode"))?new ConsoleTrialPlugin(ops,trial).binding(plugin):Map.of());
  if(!display.isEmpty()){
   out.put(ConsoleBusinessView.FIELD,display);out.put("title",display.get("label"));
   out.put("description",display.get("source")+"。"+("UNVERIFIED".equals(display.get("status"))?"归属待核实。":"")+out.get("description"));
  }
  return out;
 }
 Map<String,Object> projectDescriptor(Map<String,Object> plugin){
  var result=descriptor(plugin,version(plugin));result.put("runtimeState",ConsolePluginPolicies.template(plugin)?"NOT_DEPLOYED":"DEPLOYED");
  var direct=directPolicies.bind(plugin,(String)null);
  if(direct!=null){
   result.put("title",policyTitle(direct.field()));result.put("readOnly",false);
   result.put("managementMode","BUSINESS_POLICY");result.put("editScope","ROUTE");result.put("editTarget",direct.target().name());result.put("policyField",direct.field());
   result.put("description","仅对所选接口生效。在同一表单编辑规则的启停与参数。");return result;
  }
  if(scopedRules.supports(plugin)){
   var strict=scopedRules.strictKind(plugin);
   result.put("title",strict.isEmpty()?(scopedRules.auth(plugin)?"访问鉴权 · ":"治理配置 · ")+name(plugin):ScopedGovernance.title(strict));
   result.put("readOnly",false);result.put("managementMode","SCOPED_RULES");result.put("editScope","GLOBAL");
   result.put("description","选择已生效的域名、服务、路由或组合范围并编辑规则。规则顺序和其他范围保留。");
   return result;
  }
  if(ConsolePluginPolicies.template(plugin))result.put("title","已关闭策略 · "+name(plugin));
  var binding=policies.binding(plugin,null);
  if(binding!=null){result.put("title",businessPolicyTitle(binding.field(),binding.iface().protocol()));result.put("readOnly",true);result.put("platformConfiguration",ConsolePublishedRoutes.configuration(binding.capability(),binding.revision(),binding.iface().interfaceId()));result.put("managementMode","BUSINESS_POLICY");result.put("editScope","ROUTE");result.put("editTarget",binding.route());result.put("policyField",binding.field());result.put("description","运行配置仅供查看；请从所属能力的业务表单修改并发布。所属路由："+binding.route());}
  else if(ConsolePluginRuntime.supports(plugin)){result.put("title",name(plugin).startsWith("platform-trial-")?"试用调用采集":name(plugin).endsWith("-upstream")?"调用记录 · 上游侧采集":"调用记录 · 客户端侧采集");result.put("readOnly",true);result.put("managementMode","CAPTURE_RUNTIME");result.put("description","调用记录投递与关联参数由平台维护，市场仅供查看。");}
  else if(!new ConsoleTrialPlugin(ops,trial).binding(plugin).isEmpty()){result.put("readOnly",false);result.put("title","模型独立试用目标");result.put("managementMode","TRIAL_TARGET");result.put("editScope","GLOBAL");result.put("description","在全局插件表单原位编辑独立模型试用目标；保存后准备试用修订，正式模型服务不变。");}
  else if(name(plugin).equals(ops.inventory.connection.authPlugin)){result.put("readOnly",false);result.put("title","应用访问授权");result.put("managementMode","AUTHORIZATION");result.put("editScope","GLOBAL");result.put("description","在对应路由原位编辑应用授权。应用Key在访问凭据/应用管理中轮换，认证身份自动同步，不能用底层配置覆盖。");}
  return result;
 }
 private Map<String,Object> projectInstance(Map<String,Object> plugin,String scope,String target,ConsolePluginMeaning meaning){
  var out=projectInstance(plugin,scope,target);
  var descriptor=projectDescriptor(plugin,meaning);
  if(descriptor.containsKey(ConsoleBusinessView.FIELD))out.put(ConsoleBusinessView.FIELD,descriptor.get(ConsoleBusinessView.FIELD));
  return out;
 }
 Map<String,Object> projectInstance(Map<String,Object> plugin,String scope,String target){
  var base=instance(plugin,scope,target,version(plugin));var descriptor=projectDescriptor(plugin);
  for(String key:List.of("managementMode","editScope","editTarget","policyField","runtimeState","description"))if(descriptor.containsKey(key))base.put(key,descriptor.get(key));
  var direct=directPolicies.bind(plugin,scope.equals("GLOBAL")?null:target);
  if(direct!=null&&!scope.equals("DOMAIN")){
   var projected=directPolicies.instance(plugin,direct,instance(plugin,"ROUTE",direct.target().name(),version(plugin)));
   if(scope.equals("GLOBAL")){projected.put("scope","GLOBAL");projected.put("target","");}
   return projected;
  }
  if(scope.equals("GLOBAL")&&scopedRules.supports(plugin))return scopedRules.view(plugin,base);
  var binding=policies.binding(plugin,null);
  if(scope.equals("GLOBAL")&&binding!=null&&descriptor.containsKey("platformConfiguration")){
   var out=policies.decorate(plugin,"ROUTE",binding.route(),instance(plugin,"ROUTE",binding.route(),version(plugin)));
   out.put("scope","GLOBAL");out.put("target","");out.put("effectiveScope","ROUTE");
   out.put("readOnly",true);out.put("platformConfiguration",descriptor.get("platformConfiguration"));return out;
  }

  if(ConsolePluginRuntime.supports(plugin)){
   var settings=Map.of("runtime",ConsolePluginRuntime.parameters(plugin));
   base.put("configurations",settings);base.put("rawConfigurations",CapabilityModels.encode(settings));base.remove("scopes");base.remove("scopeConditions");
   return base;
  }
  if(name(plugin).equals(ops.inventory.connection.authPlugin)&&scope.equals("GLOBAL"))return new ConsolePluginAccess(ops).decorate(plugin,base);
  if(!new ConsoleTrialPlugin(ops,trial).binding(plugin).isEmpty())return new ConsoleTrialPlugin(ops,trial).decorate(plugin,scope,base);
  if(name(plugin).equals(ops.inventory.connection.authPlugin)&&scope.equals("ROUTE")&&target!=null&&!target.startsWith("platform-probe-")){
   var route=GatewayInventory.map(ops.readNative("/v1/routes/"+target).get("data"));if(!route.isEmpty()){
    var document=Map.of("accessPolicy",route.getOrDefault("authConfig",Map.of()),"liveConfiguration",base.get("configurations"));base.put("configurations",GatewaySafeView.value("configuration",document));base.put("rawConfigurations",CapabilityModels.encode(GatewaySafeView.value("configuration",document)));base.put("readOnly",false);base.put("configurationFormat","platform-authorization-v1");base.put("editScope","ROUTE");base.put("version",policies.version(version(plugin),route.get("version")));base.put("publicationRoute",target);return base;
   }
  }
  return policies.decorate(plugin,scope,target,base);
 }
 Optional<Map<String,Object>> write(String actor,String method,String path,Object document){
  String clean=path.split("\\?",2)[0];var match=java.util.regex.Pattern.compile("/v1/(global|routes/([^/]+)|domains/([^/]+))/plugin-instances/([^/]+)").matcher(clean);
  if(!"PUT".equals(method)||!match.matches())return Optional.empty();
  for(var plugin:entries(match.group(2)))if(name(plugin).equals(match.group(4))){
   if(fixedRuntime(name(plugin),ops.inventory.connection.authPlugin,ops.inventory.connection.capturePlugin))throw systemPluginProtected();
   var input=GatewayInventory.map(document);if(input.get("pluginName")!=null&&!name(plugin).equals(input.get("pluginName")))throw CapabilityModels.invalid("插件身份不能改变");
   if(input.get("pluginVersion")!=null&&!Objects.equals(input.get("pluginVersion"),GatewayInventory.map(plugin.get("spec")).getOrDefault("sha256","managed")))throw CapabilityModels.invalid("插件产物版本不能在业务表单替换");
   if(directPolicies.owns(plugin)){
    var direct=directPolicies.bind(plugin,match.group(2));
    if(direct==null||match.group(3)!=null)throw CapabilityModels.invalid("请选择规则所属接口");
    return Optional.of(directPolicies.write(actor,plugin,direct,input));
   }
   if(match.group(1).equals("global")&&scopedRules.supports(plugin))return Optional.of(scopedRules.write(actor,name(plugin),input));
   if(!new ConsoleTrialPlugin(ops,trial).binding(plugin).isEmpty()&&match.group(1).equals("global"))return Optional.of(new ConsoleTrialPlugin(ops,trial).write(actor,plugin,input));
   if(ConsolePluginRuntime.supports(plugin))throw systemPluginProtected();
   if(match.group(1).equals("global")){var binding=policies.binding(plugin,null);if(binding!=null)throw ConsolePublishedRoutes.editInCapability();}
   if(match.group(2)!=null){ConsolePublishedRoutes.requireNativeEdit(ops,match.group(2));return Optional.of(policies.submit(actor,match.group(2),plugin,input,version(plugin)));}
   throw CapabilityModels.invalid("请选择插件标注的编辑范围和所属路由");
  }
  if(match.group(2)!=null&&match.group(4).equals(ops.inventory.connection.authPlugin))ConsolePublishedRoutes.requireNativeEdit(ops,match.group(2));
  return Optional.empty();
 }
 Map<String,Object> writeAuthorization(String actor,Map<String,Object> plugin,String routeName,Map<String,Object> input){
  ops.authorize(actor,routeName);var current=GatewayInventory.map(ops.route(actor,routeName).get("configuration"));String routeVersion=current.get("version").toString();
  if(!policies.version(version(plugin),routeVersion).equals(input.get("version")))throw new ApiException(409,"VERSION_CONFLICT","插件或路由授权已变化，请刷新");
  if(!Boolean.TRUE.equals(input.get("enabled")))throw CapabilityModels.invalid("应用鉴权不能通过关闭插件绕过");
  var desired=ConsoleResourceConfigurations.settings(input.get("rawConfigurations"));
  var live=instance(plugin,"ROUTE",routeName,version(plugin));
  if(!desired.containsKey("accessPolicy")||!Set.of("accessPolicy","liveConfiguration").containsAll(desired.keySet())||desired.containsKey("liveConfiguration")&&!ConsoleReadSnapshot.matches(live.get("configurations"),desired.get("liveConfiguration")))throw CapabilityModels.invalid("只修改accessPolicy业务授权，保留实际运行快照");
  current.put("authConfig",desired.get("accessPolicy"));String idem="native-authorization-"+ops.catalog.vault.fingerprint(CapabilityModels.encode(Arrays.asList(actor,routeName,input)));
  return new ConsoleRouteWrite(ops,ops.writer).submit(actor,routeName,routeVersion,idem,current);
 }
 void protectMutation(String path,Map<String,Object> document){String clean=java.net.URLDecoder.decode(path.split("\\?",2)[0],java.nio.charset.StandardCharsets.UTF_8);String candidate=clean.substring(clean.lastIndexOf('/')+1);if(document!=null&&(clean.equals("/v1/wasm-plugins")||clean.endsWith("/plugin-instances")))candidate=Objects.toString(document.getOrDefault("pluginName",document.get("name")),"");if(candidate.startsWith("platform-")&&(clean.startsWith("/v1/wasm-plugins")||clean.contains("/plugin-instances")))throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","该插件由中台维护，请通过能力治理配置或平台运行配置修改");}
}
