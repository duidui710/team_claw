package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Original native plugin editors publish the same business policy; generated credentials stay read-only. */
final class ConsolePluginPolicies {
 static final Map<String,String> FIELDS=Map.ofEntries(
  Map.entry("model-pool","aiRouting"),Map.entry("validation","requestValidation"),Map.entry("ip","ipAccess"),Map.entry("block","requestBlocking"),Map.entry("cors","cors"),
  Map.entry("transform","messageTransform"),Map.entry("tag","trafficTag"),Map.entry("error","errorResponse"),
  Map.entry("static","staticResponse"),Map.entry("mcpmeta","mcpMetadata"),Map.entry("mcpclean","mcpMetadata"),
  Map.entry("localrate","localRateLimit"),Map.entry("masking","dataMasking"),Map.entry("pathrewrite","pathRewrite"),
  Map.entry("cache","responseCache"),Map.entry("quota","tokenQuota"),
  Map.entry("ai-session","aiRouting.sessionAffinity"),Map.entry("ai-load","aiRouting.loadBalancing"),Map.entry("ai-loadclean","aiRouting.loadBalancing"),Map.entry("mcprest","restMcp"),Map.entry("gwerror","errorResponse"),Map.entry("limit-requests","trafficLimits"),Map.entry("limit-tokens","trafficLimits"),Map.entry("limit-statistics","trafficLimits"));
 final GatewayConsoleOperations ops;
 ConsolePluginPolicies(GatewayConsoleOperations ops){this.ops=ops;}
 record Binding(String capability,String revision,Interface iface,String field,String route){}
 Binding binding(Map<String,Object> plugin,String route){
  var metadata=GatewayInventory.map(plugin.get("metadata"));String cap=Objects.toString(GatewayInventory.map(metadata.get("labels")).get("platform.ciic.com/capability"),"");
  if(cap.isEmpty())return null;
  var rows=ops.catalog.db.queryForList("""
    SELECT r.id AS revision_id,r.snapshot_json
    FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id
    WHERE c.id=? AND c.status='PUBLISHED'
    """,cap);
  if(rows.isEmpty())return null;
  var active=rows.getFirst();
  String revision=active.get("revision_id").toString();var snapshot=decode(active.get("snapshot_json").toString());
  for(var i:snapshot.interfaces()){
   String name=ops.writer.stable(i);if(route!=null&&!route.equals(name))continue;
   if(ops.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=? AND resource_path=? AND resource_uid IS NOT NULL",Integer.class,cap,ops.writer.connection.ingress()+name)==0)continue;
   String pluginName=ConsoleManagedPlugins.name(plugin);
   for(var entry:FIELDS.entrySet())if(pluginName.equals("platform-"+entry.getKey()+"-"+ops.hashing.digest(i.interfaceId()).substring(0,32)))return new Binding(cap,revision,i,entry.getValue(),name);
   if(pluginName.startsWith("platform-gwerror-")){
    var lifecycle=new PinnedRoutePlugin(ops.writer);
    for(int slot=0;slot<GatewayErrorNative.rules(i.errorResponse()).size();slot++){
     if(pluginName.equals(lifecycle.name("gwerror",i.interfaceId()+":"+slot)))return new Binding(cap,revision,i,"errorResponse",name);
    }
   }
   if(i.aiRouting()!=null&&pluginName.equals("platform-ai-proxy-"+ops.hashing.digest(List.of(revision,i.interfaceId())).substring(0,32)))return new Binding(cap,revision,i,"aiRouting",name);if(pluginName.equals("platform-mcprest-"+ops.hashing.digest(List.of("formal",i.interfaceId())).substring(0,32)))return new Binding(cap,revision,i,"restMcp",name);if(pluginName.equals("platform-transform-"+ops.hashing.digest(List.of("tag-input-strip",i.interfaceId())).substring(0,32)))return new Binding(cap,revision,i,"trafficTag",name);
  }
  return null;
 }
 static final String TEMPLATE="console.ciic.com/policy-template";
 static boolean template(Map<String,Object> resource){return Boolean.TRUE.equals(GatewayInventory.map(GatewayInventory.map(resource.get("metadata")).get("annotations")).get(TEMPLATE));}
 private static final Set<String> AUXILIARY=Set.of("limit-tokens","limit-statistics","mcpclean","gwerror","ai-loadclean","model-pool");
 static boolean canConfigure(Interface iface,String field){
  return switch(field){
   case "responseCache" -> iface.protocol()==CapturePlans.Protocol.MODEL||iface.protocol().isHttp();
   case "staticResponse","pathRewrite" -> iface.protocol().isHttp();
   case "requestValidation","errorResponse" -> iface.protocol()!=CapturePlans.Protocol.MCP_STREAMABLE_HTTP;
   case "tokenQuota" -> iface.protocol()==CapturePlans.Protocol.MODEL;
   case "dataMasking" -> iface.protocol()==CapturePlans.Protocol.MODEL&&iface.aiRouting()!=null;
   case "restMcp","mcpMetadata" -> iface.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP;
   case "aiRouting.sessionAffinity","aiRouting.loadBalancing" -> iface.aiRouting()!=null;
   default -> true;
  };
 }
 List<Map<String,Object>> declarations(Set<String> deployed,String target){
  var result=new ArrayList<Map<String,Object>>();
  var caps=ops.catalog.db.queryForList("""
    SELECT c.id,r.snapshot_json
    FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id
    WHERE c.status='PUBLISHED' ORDER BY c.id LIMIT 2001
    """);
  if(caps.size()>2000)throw new ApiException(503,"NATIVE_VIEW_TOO_LARGE","策略目录超出首期读取上限");
  for(var cap:caps){String id=cap.get("id").toString();var current=decode(cap.get("snapshot_json").toString());var history=ops.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=? AND state='RELEASED' ORDER BY number DESC LIMIT 1000",id);
   for(var iface:current.interfaces()){
    String route=ops.writer.stable(iface);if(target!=null&&!target.equals(route))continue;
    if(ops.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=? AND resource_path=? AND resource_uid IS NOT NULL",Integer.class,id,ops.writer.connection.ingress()+route)==0)continue;
    var now=GatewayInventory.map(ConsoleRouteOptions.decodeObject(encode(iface)));
    for(var entry:FIELDS.entrySet()){
     // A single route-specific catalog entry restores a previously used business policy.
     if(AUXILIARY.contains(entry.getKey())||!canConfigure(iface,entry.getValue()))continue;
     Object installed=valueAt(now,entry.getValue());
     if(effective(installed)&&!entry.getKey().equals("cors"))continue;
     String name="platform-"+entry.getKey()+"-"+ops.hashing.digest(entry.getKey().equals("mcprest")?List.of("formal",iface.interfaceId()):iface.interfaceId()).substring(0,32);
     if(deployed.contains(name))continue;
     boolean previouslyBound=ops.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=? AND resource_path=?",Integer.class,id,ops.writer.connection.wasm()+name)>0;
     if(target==null&&!previouslyBound)continue;
     Object draft=null;for(var row:history){var old=decode(row.get("snapshot_json").toString());for(var previous:old.interfaces())if(iface.interfaceId().equals(previous.interfaceId())){var values=GatewayInventory.map(ConsoleRouteOptions.decodeObject(encode(previous)));draft=valueAt(values,entry.getValue());if(effective(draft))break;draft=null;}if(effective(draft))break;}
     if(target==null&&draft==null)continue;
     if(entry.getKey().equals("cors")&&effective(installed))draft=installed;
     var metadata=Map.<String,Object>of("name",name,"labels",Map.of("platform.ciic.com/capability",id,"platform.ciic.com/managed-by",ops.inventory.connection.managedBy),"annotations",Map.of(TEMPLATE,true));
     var resource=new LinkedHashMap<String,Object>();resource.put("metadata",metadata);resource.put("spec",Map.of("defaultConfigDisable",true,"defaultConfig",Map.of(),"matchRules",List.of()));resource.put("policyDraft",draft);resource.put("policyField",entry.getValue());result.add(resource);
    }
   }
  }
  return result;
 }
 Map<String,Object> policyDocument(Binding binding){return GatewayInventory.map(ConsoleRouteOptions.decodeObject(encode(binding.iface())));}
 Map<String,Object> decorate(Map<String,Object> plugin,String scope,String target,Map<String,Object> instance){
  var binding=scope.equals("ROUTE")?binding(plugin,target):null;if(binding==null)return instance;
  var out=new LinkedHashMap<>(instance);var route=GatewayInventory.map(ops.readNative("/v1/routes/"+binding.route()).get("data"));
  if(binding.field().equals("aiRouting")&&binding.iface().aiRouting()!=null){
   var pool=new AiPoolNative(ops.writer);var expectedServices=new HashSet<String>();
   for(var deployment:binding.iface().aiRouting().deployments())expectedServices.add(pool.target(Map.of("revision_id",binding.revision()),binding.iface(),deployment,pool.upstream(binding.iface(),deployment)));
   var enabledServices=new HashSet<String>();for(var raw:(GatewayInventory.map(plugin.get("spec")).get("matchRules") instanceof List<?> rules?rules:List.of())){var rule=GatewayInventory.map(raw);if(!Boolean.TRUE.equals(rule.get("configDisable"))&&rule.get("service") instanceof List<?> services)for(Object service:services)if(expectedServices.contains(service))enabledServices.add(service.toString());}
   out.put("enabled",enabledServices.containsAll(expectedServices));out.put("configurationOrigin","SERVICE");out.put("scopeConditions",Map.of("service",new TreeSet<>(expectedServices)));
  }
  boolean routeCors=template(plugin)&&binding.field().equals("cors")&&Boolean.TRUE.equals(GatewayInventory.map(route.get("cors")).get("enabled"));
  if(routeCors){out.put("enabled",true);out.put("configurationOrigin","ROUTE");}
  var document=new LinkedHashMap<String,Object>();document.put("policy",template(plugin)?plugin.get("policyDraft"):valueAt(policyDocument(binding),binding.field()));document.put("liveConfiguration",instance.get("configurations"));if(binding.field().equals("staticResponse"))document.put("probeExpectedStatus",binding.iface().probe().expectedStatus());
  out.put("configurations",document);out.put("rawConfigurations",encode(document));out.put("readOnly",true);out.put("platformConfiguration",ConsolePublishedRoutes.configuration(binding.capability(),binding.revision(),binding.iface().interfaceId()));out.put("configurationFormat","platform-governance-v1");out.put("managementMode","BUSINESS_POLICY");out.put("editScope","ROUTE");out.put("protocol",binding.iface().protocol().toString());out.put("capabilityId",binding.capability());out.put("interfaceId",binding.iface().interfaceId());out.put("runtimeState",template(plugin)?"NOT_DEPLOYED":"DEPLOYED");out.put("draftFromHistory",template(plugin));out.put("policyField",binding.field());out.put("publicationRoute",binding.route());out.put("version",version(instance.get("version"),route.get("version")));return out;
 }
 String version(Object plugin,Object route){return ConfigurationVersion.of(ops.catalog.vault,List.of(plugin,route));}
 Map<String,Object> submit(String actor,String target,Map<String,Object> plugin,Map<String,Object> input,String pluginVersion){
  ops.authorize(actor,target);var binding=binding(plugin,target);if(binding==null)throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","该配置是平台基础设施或不属于当前路由，不能覆盖");
  var current=GatewayInventory.map(ops.route(actor,target).get("configuration"));String expected=current.get("version").toString();
  if(!version(pluginVersion,expected).equals(input.get("version")))throw new ApiException(409,"VERSION_CONFLICT","插件或所属能力已变化，请刷新后重新编辑");
  if(input.get("scope")!=null&&!"ROUTE".equals(input.get("scope")))throw invalid("中台业务策略仅在所属路由作用域修改");if(input.get("pluginVersion")!=null&&!Objects.equals(input.get("pluginVersion"),GatewayInventory.map(plugin.get("spec")).getOrDefault("sha256","managed")))throw invalid("插件产物版本由发布器维护，不能在策略表单中替换");
  if(input.get("target")!=null&&!target.equals(input.get("target")))throw invalid("插件生效目标不可在此改变");
  Object raw=input.get("rawConfigurations");Map<String,Object> document;
  try{
   if(!(raw instanceof String text)||text.length()>131072)throw invalid("配置必须为不超过128KiB的JSON或YAML对象");
   var options=new org.yaml.snakeyaml.LoaderOptions();options.setAllowDuplicateKeys(false);options.setMaxAliasesForCollections(0);options.setNestingDepthLimit(32);options.setCodePointLimit(131072);
   Object parsed=new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(options)).load(text);
   if(!(parsed instanceof Map<?,?>))throw invalid("配置须为JSON或YAML对象");document=GatewayInventory.map(parsed);
  }catch(ApiException e){throw e;}catch(Exception e){throw invalid("无法读取插件配置，请检查JSON或YAML格式");}
  if(!document.containsKey("policy")||!(binding.field().equals("staticResponse")?Set.of("policy","liveConfiguration","probeExpectedStatus"):Set.of("policy","liveConfiguration")).containsAll(document.keySet()))throw invalid("配置须包含policy和只读liveConfiguration");
  var live=ConsoleManagedPlugins.instance(plugin,"ROUTE",target,pluginVersion);
  if(document.containsKey("liveConfiguration")&&!ConsoleReadSnapshot.matches(live.get("configurations"),document.get("liveConfiguration")))throw invalid("liveConfiguration是实际运行配置的只读快照，请仅编辑policy；身份、凭据和作用域由发布器维护");
  if(!(input.get("enabled") instanceof Boolean enabled))throw invalid("必须明确插件启用状态");
  Object policy=enabled?document.get("policy"):null;if(enabled&&!(policy instanceof Map<?,?>))throw invalid("启用插件须填写policy对象");
  if(policy instanceof Map<?,?> values){validateFields(values,typeAt(binding.field()));}
  var changes=new LinkedHashMap<String,Object>();changes.put(binding.field(),policy);if(document.containsKey("probeExpectedStatus")){Object expectedStatus=document.get("probeExpectedStatus");validateFields(expectedStatus,Integer.class);if(!(expectedStatus instanceof Number number)||number.intValue()<200||number.intValue()>299)throw invalid("发布预检期望状态须为200至299，与静态应答一致");changes.put("probeExpectedStatus",expectedStatus);}
  String idem="native-policy-"+ops.catalog.vault.fingerprint(encode(Arrays.asList(actor,target,ConsoleManagedPlugins.name(plugin),input)));
  if(binding.field().equals("aiRouting")){if(!enabled)throw invalid("模型池不能单独关闭，请下架能力");var pool=ops.writer.json.convertValue(policy,AiRouting.class);return new ConsoleRouteWrite(ops,ops.writer).submit(actor,target,expected,idem,current,pool);}
  return new ConsoleRouteWrite(ops,ops.writer).submit(actor,target,expected,idem,current,null,changes);
 }
 static boolean effective(Object value){return value!=null&&!(value instanceof Map<?,?> map&&Boolean.FALSE.equals(map.get("enabled")));}
 static Object valueAt(Map<String,Object> value,String field){Object current=value;for(String part:field.split("\\.")){if(!(current instanceof Map<?,?> map))return null;current=map.get(part);}return current;}
 static java.lang.reflect.Type typeAt(String field){java.lang.reflect.Type type=InterfaceInput.class;for(String part:field.split("\\.")){if(!(type instanceof Class<?> c)||!c.isRecord())throw invalid("未知治理字段");var found=Arrays.stream(c.getRecordComponents()).filter(component->component.getName().equals(part)).findFirst().orElseThrow(()->invalid("未知治理字段"));type=found.getGenericType();}return type;}
 static void apply(Map<String,Object> value,Map.Entry<String,Object> policy){if(!FIELDS.containsValue(policy.getKey()))throw invalid("不支持该治理字段");String[] parts=policy.getKey().split("\\.");var current=value;for(int n=0;n<parts.length-1;n++){if(!(current.get(parts[n]) instanceof Map<?,?>))throw invalid("请先通过模型部署定义完整声明AI上游");var child=new LinkedHashMap<>(GatewayInventory.map(current.get(parts[n])));current.put(parts[n],child);current=child;}current.put(parts[parts.length-1],policy.getValue());}
 static void validateFields(Object value,java.lang.reflect.Type type){
  if(value==null)return;
  if(type instanceof Class<?> c&&c.isRecord()){
   if(!(value instanceof Map<?,?> map))throw invalid("治理策略必须为对象");var components=new HashMap<String,java.lang.reflect.Type>();for(var p:c.getRecordComponents())components.put(p.getName(),p.getGenericType());
   for(var entry:map.entrySet()){var field=components.get(entry.getKey());if(field==null)throw invalid("未知治理策略字段："+entry.getKey());validateFields(entry.getValue(),field);}
  }else if(type instanceof Class<?> c){
   if(c==Boolean.class&&!(value instanceof Boolean)||c==String.class&&!(value instanceof String))throw invalid("治理策略字段类型不匹配");
   if(c==Integer.class||c==Long.class){if(!(value instanceof Number n))throw invalid("治理策略字段必须为整数");try{var number=new java.math.BigDecimal(n.toString());if(c==Integer.class)number.intValueExact();else number.longValueExact();}catch(ArithmeticException|NumberFormatException e){throw invalid("治理策略整数无效或超出范围");}}
   if(c.isEnum()&&(!(value instanceof String text)||Arrays.stream(c.getEnumConstants()).noneMatch(v->v.toString().equals(value))))throw invalid("治理策略枚举值无效");
  }else if(type instanceof java.lang.reflect.ParameterizedType p){if(p.getRawType()==List.class){if(!(value instanceof List<?> list))throw invalid("治理策略字段必须为数组");for(var entry:list)validateFields(entry,p.getActualTypeArguments()[0]);}if(p.getRawType()==Map.class){if(!(value instanceof Map<?,?> map))throw invalid("治理策略字段必须为对象");for(var entry:map.values())validateFields(entry,p.getActualTypeArguments()[1]);}}
 }
}
