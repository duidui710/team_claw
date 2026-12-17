package com.ciic.platform;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Fixed public resource kinds share the native semantic adapters; never enters the data plane. */
@Service final class ConsoleResourceConfigurations {
 final GatewayConsoleOperations ops;final ConsoleAiRoutes ai;final ConsoleMcpRoutes mcp;final ConsoleManagedPlugins plugins;
 @Value("${platform.native.provider-resource-reads:false}") boolean providerResourceReads;
 // Temporary isolation switch. Full Provider lifecycle must be verified before rollout.
 @Value("${platform.native.provider-same-origin-writes:false}") boolean providerSameOriginWrites;
 static final Set<String> PROJECTIONS=Set.of("platformManaged","configuration","aiRouting","publicPath","publicGatewayUrl","upstreamId","routeName","deploymentId","hasCredential","readOnly","configurationOrigin","scopeConditions","scopes","configurationFormat","runtimeState","draftFromHistory","policyField","publicationRoute","effectiveScope","managementMode","editScope","editTarget","editNotice","capabilityId","interfaceId","scopedAuthorization","strictScope","policyType","headersAndQueryOnly","platformConfiguration","platformCapabilityRoute");
 ConsoleResourceConfigurations(GatewayConsoleOperations ops,ConsoleAiRoutes ai,ConsoleMcpRoutes mcp,ConsoleManagedPlugins plugins){this.ops=ops;this.ai=ai;this.mcp=mcp;this.plugins=plugins;}
 void admin(String actor){ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","网关完整配置需要平台管理员权限");}
 Map<String,Object> pluginForm(String actor,String plugin){
  admin(actor);name(plugin);
  var form=readPluginForm(plugin);
  return form.isEmpty()?Map.of("available",false):Map.of("available",true,"schema",form);
 }
 Map<String,Object> readPluginForm(String plugin){
  try{
   var data=GatewayInventory.map(ops.readNative("/v1/wasm-plugins/"+plugin+"/config").get("data"));
   var schema=GatewayInventory.map(GatewayInventory.map(data.get("schema")).get("jsonSchema"));
   return schema.isEmpty()?Map.of():ConsolePluginFormMetadata.forPlugin(plugin,schema);
  }catch(ApiException e){if(e.status==404)return Map.of();throw e;}
 }
 Map<String,Object> services(String actor){admin(actor);var reply=ops.readNative("/v1/services");if(!(reply.get("data") instanceof List<?> rows))throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","原生服务发现列表格式发生变化");return Map.of("items",rows.stream().map(GatewayInventory::map).map(x->GatewaySafeView.value("service",x)).toList(),"readAt",java.time.Instant.now().toString(),"readOnly",true);}
 Map<String,Object> template(String actor,String kind){admin(actor);path(kind,"GLOBAL","");Map<String,Object> value=switch(kind){
  case "certificates"->Map.of("cert","","key","");
  case "domains"->Map.of("enableHttps","off","certIdentifier","","version",0);
  case "ai-providers"->Map.of("type","openai","protocol","openai/v1","rawConfigs",Map.of("type","openai","protocol","openai/v1","openaiCustomUrl","","retryOnFailure",false),"version",0);
  case "ai-routes"->Map.of("domains",List.of(),"pathPredicate",Map.of("matchType","PRE","matchValue","/v1/chat/completions","caseSensitive",true),"modelPredicates",List.of(),"upstreams",List.of(),"fallbackConfig",Map.of("enabled",false,"upstreams",List.of()),"version",0);
  case "mcp-servers"->Map.of("type","DIRECT_ROUTE","description","","domains",List.of(),"services",List.of(),"directRouteConfig",Map.of("transportType","streamable","path","/mcp"),"consumerAuthInfo",Map.of("enable",false,"type","key-auth","allowedConsumers",List.of()),"version",0);
  case "routes"->Map.of("domains",List.of(),"path",Map.of("matchType","EQUAL","matchValue","","caseSensitive",true),"services",List.of(),"authConfig",Map.of("enabled",false),"rewrite",Map.of("enabled",false),"version",0);
  default->throw CapabilityModels.invalid("插件从可用目录按作用域配置");};
  boolean provider=kind.equals("ai-providers");
  return Map.of("configurationFormat","higress-console-2.2.5","configuration",value,"credentialRequired",provider,
      "credentialLabel","上游Token","nameRequired",true,"providerAccessOptions",provider,"providerDisplayNames",provider);
 }
 Map<String,Object> create(String actor,String kind,String idem,String name,Map<String,Object> input,String credential,
                           NativeAiProviderAccess.AddressMode addressMode,CapabilityModels.AuthMode authMode,String trialCredential){
  return create(actor,kind,idem,name,input,credential,addressMode,authMode,trialCredential,null);
 }
 Map<String,Object> create(String actor,String kind,String idem,String name,Map<String,Object> input,String credential,
                           NativeAiProviderAccess.AddressMode addressMode,CapabilityModels.AuthMode authMode,
                           String trialCredential,String displayName){
  if(addressMode==null&&authMode==null&&trialCredential==null&&displayName==null)
   return create(actor,kind,idem,name,input,credential);
  admin(actor);
  if(!kind.equals("ai-providers")||input==null)throw CapabilityModels.invalid("提供者配置无效");
  String label=displayName==null?null:NativeAiProviderAccess.validateDisplayName(displayName);
  if(name==null&&label!=null){
   requireIdempotencyKey(idem);
   name="ai-provider-"+ops.catalog.vault.fingerprint(CapabilityModels.encode(List.of("ai-provider-name",actor,idem))).substring(0,32);
  }
  if(name==null||input.containsKey("name")&&!name.equals(input.get("name")))throw CapabilityModels.invalid("提供者配置无效");
  var mode=authMode==null?CapabilityModels.AuthMode.FIXED_UPSTREAM_CREDENTIAL:authMode;
  var desired=new LinkedHashMap<>(input);
  var raw=new LinkedHashMap<>(GatewayInventory.map(input.get("rawConfigs")));
  if(label!=null)raw.put(NativeAiProviderAccess.DISPLAY_NAME,label);
  if("openai".equals(input.get("type"))){
   var address=NativeAiProviderAccess.parse(Objects.toString(raw.get("openaiCustomUrl"),""),
       addressMode==null?NativeAiProviderAccess.AddressMode.BASE_URL:addressMode);
   return createBoundModel(actor,idem,name,label,mode,address,input,credential,trialCredential);
  }else if(addressMode!=null)throw CapabilityModels.invalid("地址模式仅用于 OpenAI 兼容服务");
  if(label!=null||"openai".equals(input.get("type")))desired.put("rawConfigs",raw);
  if(mode!=CapabilityModels.AuthMode.FIXED_UPSTREAM_CREDENTIAL||trialCredential!=null||credential==null)
   throw CapabilityModels.invalid("请填写固定上游 Token");
  return create(actor,kind,idem,name,desired,credential);
 }
 Map<String,Object> createMarketModel(String actor,String idem,String displayName,String url,
               NativeAiProviderAccess.AddressMode addressMode,CapabilityModels.AuthMode mode,String credential){
  ops.catalog.active(actor);
  requireIdempotencyKey(idem);
  if(displayName==null||mode==null)throw CapabilityModels.invalid("请填写服务名称和上游鉴权方式");
  String label=NativeAiProviderAccess.validateDisplayName(displayName);
  String name="ai-provider-"+ops.catalog.vault.fingerprint(CapabilityModels.encode(List.of("ai-provider-name",actor,idem))).substring(0,32);
  return createBoundModel(actor,idem,name,label,mode,NativeAiProviderAccess.parse(url,addressMode),
    Map.of("type","openai","protocol","openai/v1"),credential,null);
 }
 private Map<String,Object> createBoundModel(String actor,String idem,String name,String label,CapabilityModels.AuthMode mode,
                NativeAiProviderAccess.Address address,Map<String,Object> input,String credential,String trialCredential){
   if(mode!=CapabilityModels.AuthMode.PASS_THROUGH&&trialCredential!=null)
    throw CapabilityModels.invalid("此鉴权方式不需要上游签发的试用 Key");
   String token=null,authorization=null;
   switch(mode){
    case PASS_THROUGH -> {
     if(credential!=null)throw CapabilityModels.invalid("透传模式不接受固定上游 Key");
     authorization=trialCredential;
    }
    case FIXED_UPSTREAM_CREDENTIAL -> {
     token=credential;
     if(token==null||token.isBlank()||token.length()>4089||token.chars().anyMatch(Character::isWhitespace))
      throw CapabilityModels.invalid("请填写有效的固定上游 Key");
     authorization="Bearer "+token;
    }
    case GATEWAY_ONLY -> {
     if(credential!=null)throw CapabilityModels.invalid("仅网关鉴权不接受上游 Key");
    }
   }
   var upstream=address.upstream(label==null?name:label,mode,authorization);
   CapabilityCatalog.validateUpstream(upstream);
   var provider=NativeAiProviderAccess.provider(input,name,address,label,mode,token);
   return sdkMutation(actor,"ai-providers","GLOBAL","",name,"ABSENT",idem,"POST",provider,null,
       new NativeAiProviderAccess.Registration(address,upstream));
 }
 Map<String,Object> create(String actor,String kind,String idem,String name,Map<String,Object> input,String credential){admin(actor);if(name!=null&&input!=null&&input.containsKey("name")&&!name.equals(input.get("name")))throw CapabilityModels.invalid("配置名称与完整配置不一致");var desired=new LinkedHashMap<>(input==null?Map.<String,Object>of():input);if(name!=null)desired.put("name",name);if(credential!=null){if(!kind.equals("ai-providers")||credential.isBlank()||credential.length()>4096||credential.chars().anyMatch(Character::isWhitespace))throw CapabilityModels.invalid("上游Token无效");desired.put("tokens",List.of(credential));var raw=new LinkedHashMap<>(GatewayInventory.map(desired.get("rawConfigs")));raw.put("id",desired.get("name"));desired.put("rawConfigs",raw);}return create(actor,kind,idem,desired);}
 static String path(String kind,String scope,String target){return switch(kind){case "routes"->"/v1/routes";case "ai-providers"->"/v1/ai/providers";case "ai-routes"->"/v1/ai/routes";case "mcp-servers"->"/v1/mcpServer";case "domains"->"/v1/domains";case "certificates"->"/v1/tls-certificates";case "plugins"->{if("GLOBAL".equals(scope)){if(target!=null&&!target.isEmpty())throw CapabilityModels.invalid("全局作用域不能带目标");yield "/v1/global/plugin-instances";}if(!Set.of("ROUTE","DOMAIN").contains(scope)||target==null||!(scope.equals("DOMAIN")?target.matches("(?:\\*\\.)?[A-Za-z0-9][A-Za-z0-9.-]{0,251}"):target.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,252}")))throw CapabilityModels.invalid("请选择插件路由或域名作用域");yield "/v1/"+(scope.equals("ROUTE")?"routes/":"domains/")+target+"/plugin-instances";}default->throw CapabilityModels.invalid("未知配置类别");};}
 static void name(String name){if(name==null||!name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,252}"))throw CapabilityModels.invalid("配置名称无效");}
 static void name(String kind,String value){if(kind.equals("domains")&&value!=null&&value.matches("(?:\\*\\.)?[A-Za-z0-9][A-Za-z0-9.-]{0,251}"))return;name(value);}
 Map<String,Object> readNative(String actor,String path){var a=ai.read(actor,path);if(a.isPresent())return a.get();var m=mcp.read(actor,path);return m.orElseGet(()->plugins.read(path).orElseGet(()->ops.readNative(path)));}
 static Map<String,Object> settings(Object raw){if(raw instanceof Map<?,?>)return GatewayInventory.map(raw);if(raw==null||"".equals(raw))return Map.of();if(!(raw instanceof String text)||text.length()>131072)throw CapabilityModels.invalid("插件配置超过读取上限");try{var options=new org.yaml.snakeyaml.LoaderOptions();options.setAllowDuplicateKeys(false);options.setMaxAliasesForCollections(0);options.setNestingDepthLimit(32);options.setCodePointLimit(131072);Object value=new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(options)).load(text);if(value==null)return Map.of();if(!(value instanceof Map<?,?>))throw CapabilityModels.invalid("插件配置须为对象");return GatewayInventory.map(value);}catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(409,"NATIVE_PLUGIN_FORMAT_CHANGED","插件JSON/YAML无法安全解析");}}
 static Map<String,Object> normalized(String kind,Map<String,Object> raw){var result=new LinkedHashMap<>(raw);if(kind.equals("plugins")){result.put("settings",settings(raw.containsKey("rawConfigurations")?raw.get("rawConfigurations"):raw.get("configurations")));result.remove("rawConfigurations");result.remove("configurations");}return result;}
 static Map<String,Object> editable(String kind,Map<String,Object> raw){var result=normalized(kind,raw);PROJECTIONS.forEach(result::remove);if(kind.equals("mcp-servers")&&Boolean.TRUE.equals(raw.get("platformManaged"))&&raw.containsKey("publicPath"))result.put("publicPath",raw.get("publicPath"));if(kind.equals("plugins")){result.remove("description");result.remove("protocol");}result.remove("version");if(kind.equals("certificates"))return Map.of("cert",Objects.toString(result.get("cert"),""),"key",Objects.toString(result.get("key"),""));return result;}
 String version(String kind,String scope,String target,Map<String,Object> raw){return ConfigurationVersion.of(ops.catalog.vault,Arrays.asList(kind,scope,target,raw));}
 Map<String,Object> current(String actor,String kind,String scope,String target,String name){name(kind,name);String path=path(kind,scope,target)+"/"+name;var reply=readNative(actor,path);var raw=GatewayInventory.map(reply.get("data"));if(raw.isEmpty())throw new ApiException(404,"NOT_FOUND","配置不存在");return raw;}
 static boolean deletable(String kind,String name){return !kind.equals("plugins")&&!name.equals("higress-default-domain")&&!name.startsWith("platform-probe-")&&(!name.startsWith("platform-")||Set.of("routes","ai-routes","mcp-servers").contains(kind)&&name.startsWith("platform-route-"));}
 static boolean canEdit(String kind,Map<String,Object> raw){return !Boolean.TRUE.equals(raw.get("readOnly"))&&!(Set.of("routes","ai-routes","mcp-servers").contains(kind)&&Boolean.TRUE.equals(raw.get("platformManaged")));}
 void guardEdit(String kind,String scope,String target,String name){
  if(Set.of("routes","ai-routes","mcp-servers").contains(kind))ConsolePublishedRoutes.requireNativeEdit(ops,name);
  if(kind.equals("plugins")){
   if(systemPlugin(scope,target,name))throw ConsoleManagedPlugins.systemPluginProtected();
   if(scope.equals("ROUTE")&&plugins.routePluginRequiresManagedForm(name))ConsolePublishedRoutes.requireNativeEdit(ops,target);
  }
  if(kind.equals("ai-providers")&&name.startsWith("platform-model-"))throw ConsolePublishedRoutes.editInCapability();
 }
 boolean systemPlugin(String scope,String target,String name){
  return ConsoleManagedPlugins.fixedRuntime(name,ops.inventory.connection.authPlugin,ops.inventory.connection.capturePlugin)
     || ConsoleManagedPlugins.stockStatistics(name)&&(!scope.equals("ROUTE")||ConsolePublishedRoutes.managed(ops,target));
 }
 Map<String,Object> systemPluginView(String scope,String target,String name,Map<String,Object> raw){
  if(!systemPlugin(scope,target,name)&&!"CAPTURE_RUNTIME".equals(raw.get("managementMode")))return raw;
  var view=new LinkedHashMap<String,Object>();
  for(String key:List.of("pluginName","pluginVersion","version","enabled","scope","target","configurationOrigin","managementMode","description"))
   if(raw.containsKey(key))view.put(key,raw.get(key));
  view.put("readOnly",true);view.put("systemManaged",true);
  // Never expose the generated credential/mapping snapshot of a protected plugin to Market.
  var settings=GatewayInventory.map(raw.get("configurations"));
  if("CAPTURE_RUNTIME".equals(raw.get("managementMode")))view.put("configurations",Map.of("runtime",GatewayInventory.map(settings.get("runtime"))));
  else if(ConsoleManagedPlugins.stockStatistics(name)&&settings.get("use_default_response_attributes") instanceof Boolean enabled)
   view.put("configurations",Map.of("use_default_response_attributes",enabled));
  return view;
 }
 Map<String,Object> view(String kind,String scope,String target,String name,Map<String,Object> raw){var out=new LinkedHashMap<String,Object>();out.put("name",name);out.put("kind",kind);out.put("scope",scope);out.put("target",target==null?"":target);out.put("deletable",deletable(kind,name));out.put("managed",Boolean.TRUE.equals(raw.get("platformManaged"))||name.startsWith("platform-"));out.put("editable",canEdit(kind,raw));for(String key:List.of("platformConfiguration","managementMode","editScope","editTarget","editNotice","description","protocol","policyField","publicationRoute","capabilityId","interfaceId","scopedAuthorization","strictScope","policyType","headersAndQueryOnly","readOnly","systemManaged"))if(raw.containsKey(key))out.put(key,raw.get(key));out.put("configurationFormat","higress-console-2.2.5");out.put("configurationVersion",version(kind,scope,target,raw));out.put("configuration",GatewaySafeView.value("configuration",normalized(kind,raw)));out.put("editableConfiguration",GatewaySafeView.value("configuration",editable(kind,raw)));if(kind.equals("ai-providers"))NativeAiProviderAccess.addView(ops.catalog,name,raw,out);return out;}
 Map<String,Object> read(String actor,String kind,String scope,String target,String name){
  admin(actor);name(kind,name);path(kind,scope,target);
  if(kind.equals("ai-providers")&&providerResourceReads){
   var snapshot=new NativeOpenAiProviders(ops.writer).read(name);
   var projected=ai.providers().get(name);var raw=snapshot.providers().get(name);
   if(projected!=null&&raw!=null)throw providerIdentityConflict();
   if(projected!=null)raw=ai.machineProvider(actor,projected);
   if(raw==null)throw new ApiException(404,"NOT_FOUND","配置不存在");
   var result=view(kind,scope,target,name,raw);
   if(providerSameOriginWrites&&projected==null)
    result.put("configurationVersion",providerMutationVersion(name,snapshot));
   NativeProviderLocation.from(ops.writer.connection.namespace,snapshot.plugin()).locate(raw)
       .ifPresent(location->result.put("nativeResource",location));
   return result;
  }
  var raw=current(actor,kind,scope,target,name);if(kind.equals("plugins"))raw=systemPluginView(scope,target,name,raw);var result=view(kind,scope,target,name,raw);
  if(kind.equals("ai-providers"))NativeProviderLocation.read(ops.writer).locate(raw).ifPresent(location->result.put("nativeResource",location));
  return result;
 }
 private static ApiException providerIdentityConflict(){
  return new ApiException(409,"AI_PROVIDER_IDENTITY_CONFLICT","原生与中台提供者同名");
 }
 private List<?> providerForms(String actor,NativeOpenAiProviders.Snapshot snapshot){
  var list=new ArrayList<>(snapshot.providers().values());
  for(var p:ai.providers().values()){
   if(snapshot.providers().containsKey(p.name()))throw providerIdentityConflict();
   list.add(ai.machineProvider(actor,p));
  }
  return list;
 }
 String businessPluginVersion(String plugin,Map<String,Object> raw,List<Map<String,Object>> scopes){return ConfigurationVersion.of(ops.catalog.vault,Arrays.asList(plugin+"-route",raw,scopes));}
 List<Map<String,Object>> businessPluginScopes(String plugin,String target){var scopes=new ArrayList<>(NativeRequestBlockScope.checked(ops.authPlugins(),target,plugin));if(plugin.equals("cors"))scopes.add(NativeCorsPolicy.routeContext(ops.ingressResources(),target));return scopes;}
 Map<String,Object> businessPluginRead(String actor,String target,String plugin){
  admin(actor);path("plugins","ROUTE",target);
  var nativePolicy=new NativeRoutePolicyStore(ops).read(plugin,target);
  var raw=nativePolicy.map(NativeRoutePolicyStore.Snapshot::configuration).orElseGet(()->current(actor,"plugins","ROUTE",target,plugin));
  var config=settings(raw.containsKey("rawConfigurations")?raw.get("rawConfigurations"):raw.get("configurations"));
  switch(plugin){case "request-block"->NativeRequestBlockScope.checkSettings(config);case "ip-restriction"->NativeIpRestriction.checkSettings(config);case "cors"->NativeCorsPolicy.checkSettings(config);default->throw new IllegalArgumentException("Unknown business plugin");}
  var result=view("plugins","ROUTE",target,plugin,raw);
  if(nativePolicy.isPresent()){
   var policy=nativePolicy.get();result.put("configurationVersion",policy.version(ops.catalog.vault));result.put("nativeResource",policy.location());
  }else result.put("configurationVersion",businessPluginVersion(plugin,raw,businessPluginScopes(plugin,target)));
  return result;
 }
 Map<String,Object> requestBlockRead(String actor,String target){return businessPluginRead(actor,target,"request-block");}
 Map<String,Object> ipRestrictionRead(String actor,String target){return businessPluginRead(actor,target,"ip-restriction");}
 Map<String,Object> corsRead(String actor,String target){return businessPluginRead(actor,target,"cors");}
 Map<String,Object> businessPluginUpdate(String actor,String target,String plugin,String expected,String idem,Map<String,Object> fields){admin(actor);path("plugins","ROUTE",target);if(fields==null||CapabilityModels.encode(fields).length()>262144)throw CapabilityModels.invalid("缺少治理配置或配置过大");return sdkMutation(actor,"plugins","ROUTE",target,plugin,expected,idem,"PUT",fields,plugin);}
 Map<String,Object> requestBlockUpdate(String actor,String target,String expected,String idem,Map<String,Object> fields){return businessPluginUpdate(actor,target,"request-block",expected,idem,fields);}
 Map<String,Object> ipRestrictionUpdate(String actor,String target,String expected,String idem,Map<String,Object> fields){return businessPluginUpdate(actor,target,"ip-restriction",expected,idem,fields);}
 Map<String,Object> corsUpdate(String actor,String target,String expected,String idem,Map<String,Object> fields){return businessPluginUpdate(actor,target,"cors",expected,idem,fields);}
 Map<String,Object> list(String actor,String kind,String scope,String target){
  admin(actor);
  return listResources(actor,kind,scope,target,false);
 }
 Map<String,Object> listResources(String actor,String kind,String scope,String target,boolean keepCatalogCopy){
  String path=path(kind,scope,target);
  var snapshot=kind.equals("ai-providers")&&providerResourceReads?new NativeOpenAiProviders(ops.writer).read(null):null;
  Object data=snapshot!=null?providerForms(actor,snapshot):readNative(actor,path).get("data");
  if(!(data instanceof List<?> rows))throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","原生配置列表格式发生变化");
  var items=new LinkedHashMap<String,Map<String,Object>>();
  var providerLocations=snapshot!=null?NativeProviderLocation.from(ops.writer.connection.namespace,snapshot.plugin()):
      kind.equals("ai-providers")&&!rows.isEmpty()?NativeProviderLocation.read(ops.writer):null;
  if(kind.equals("plugins")){var catalog=readNative(actor,"/v1/wasm-plugins?lang=zh-CN"+(scope.equals("ROUTE")?"&platformRoute="+target:""));if(!(catalog.get("data") instanceof List<?> descriptors))throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","原生插件目录格式发生变化");for(Object item:descriptors){var raw=GatewayInventory.map(item);String name=Objects.toString(raw.get("name"),"");name(name);var view=new LinkedHashMap<String,Object>();view.put("name",name);view.put("title",GatewaySafeView.value("title",raw.getOrDefault("title",name)));view.put("advisory",Boolean.TRUE.equals(raw.get("productCovered"))?"原生控制台标记：不建议单独使用":"");view.put("managed",name.startsWith("platform-"));view.put("editable",!Boolean.TRUE.equals(raw.get("readOnly")));for(String key:List.of("managementMode","editScope","editTarget","description"))if(raw.containsKey(key))view.put(key,raw.get(key));if(keepCatalogCopy&&raw.get("description") instanceof String description)view.put("catalogDescription",description);view.put("configured",false);items.put(name,view);}}
  for(Object item:rows){var raw=GatewayInventory.map(item);String name=Objects.toString(raw.getOrDefault(kind.equals("plugins")?"pluginName":"name",raw.get("name")),"");name(kind,name);var view=new LinkedHashMap<String,Object>(items.getOrDefault(name,Map.of()));view.put("name",name);view.put("managed",Boolean.TRUE.equals(raw.get("platformManaged"))||name.startsWith("platform-"));view.put("editable",canEdit(kind,raw));for(String key:List.of("platformConfiguration","managementMode","editScope","editTarget","description"))if(raw.containsKey(key))view.put(key,raw.get(key));view.put("configured",true);for(String key:List.of("enabled","runtimeState","configurationOrigin","scopeConditions","policyField","policyType","headersAndQueryOnly"))if(raw.get(key)!=null)view.put(key,raw.get(key));view.put("deletable",deletable(kind,name));if(kind.equals("ai-providers")){NativeAiProviderAccess.addView(ops.catalog,name,raw,view);if(providerLocations!=null)providerLocations.locate(raw).ifPresent(location->view.put("nativeResource",location));}items.put(name,view);}
  if(kind.equals("plugins")&&scope.equals("ROUTE")&&ConsolePublishedRoutes.managed(ops,target)){
   var owner=ConsolePublishedRoutes.at(ops,target);
   var reference=owner==null?Map.<String,String>of():ConsolePublishedRoutes.configuration(owner.capability(),owner.revision(),owner.iface().interfaceId());
   protectPluginCatalogRows(items.values(),reference,plugins::routePluginRequiresManagedForm);
  }
  if(kind.equals("plugins"))for(var row:items.values()){
   if(!systemPlugin(scope,target,Objects.toString(row.get("name"),""))&&!"CAPTURE_RUNTIME".equals(row.get("managementMode")))continue;
   row.put("editable",false);row.put("readOnly",true);row.put("systemManaged",true);row.put("managed",true);
  }
  return Map.of("items",new ArrayList<>(items.values()));
 }
 static void protectPluginCatalogRows(Collection<Map<String,Object>> rows,Map<String,String> reference,java.util.function.Predicate<String> managed){
  // Catalog-only entries without an existing instance still need the same ownership checks.
  for(var row:rows)if(!Boolean.TRUE.equals(row.get("configured"))&&managed.test(Objects.toString(row.get("name"),""))){
   row.put("editable",false);row.put("managed",true);row.put("readOnly",true);
   if(!reference.isEmpty())row.put("platformConfiguration",reference);
  }
 }
 Map<String,Object> desired(String kind,Map<String,Object> raw,Map<String,Object> input){if(input==null||CapabilityModels.encode(input).length()>262144)throw CapabilityModels.invalid("缺少配置或配置过大");var before=editable(kind,raw);var allowed=new HashSet<>(before.keySet());allowed.addAll(switch(kind){case "ai-providers"->Set.of("tokens","rawConfigs","type","protocol");case "domains"->Set.of("enableHttps","certIdentifier");default->Set.<String>of();});if(!allowed.containsAll(input.keySet()))throw CapabilityModels.invalid("不能编辑只读投影或未定义字段");var result=new LinkedHashMap<>(GatewayInventory.map(ConsoleMaskedEdit.merge(before,input)));for(String key:List.of("name","pluginName","scope","target","pluginVersion"))if(before.containsKey(key)&&!Objects.equals(before.get(key),result.get(key)))throw CapabilityModels.invalid("配置身份及作用域不可改变");if(raw.containsKey("version"))result.put("version",raw.get("version"));if(kind.equals("plugins")){Object value=result.remove("settings");if(!(value instanceof Map<?,?>))throw CapabilityModels.invalid("插件settings须为对象");result.put("configurations",value);result.put("rawConfigurations",CapabilityModels.encode(value));}return result;}
 Map<String,Object> update(String actor,String kind,String scope,String target,String name,String expected,String idem,Map<String,Object> input){admin(actor);name(kind,name);path(kind,scope,target);if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效幂等标识");
  guardEdit(kind,scope,target,name);
  if(kind.equals("ai-providers")&&providerResourceReads&&providerSameOriginWrites)
   return updateNativeProvider(actor,scope,target,name,expected,idem,input);
  var raw=current(actor,kind,scope,target,name);if(!version(kind,scope,target,raw).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","另一侧配置已变化，请刷新后编辑");if(Boolean.TRUE.equals(raw.get("readOnly")))throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","该配置由平台运行管理维护");var desired=desired(kind,raw,input);if(kind.equals("ai-providers"))NativeAiProviderAccess.protectNativeProvider(ops.catalog,name,raw,desired);if(kind.equals("ai-routes"))NativeAiProviderAccess.protectNativeRoute(ops.catalog,desired);if(kind.equals("certificates")){if(editable(kind,raw).equals(GatewayInventory.map(ConsoleMaskedEdit.merge(editable(kind,raw),input))))return Map.of("state","SUCCEEDED","kind","UNCHANGED_CERTIFICATE");if(!(desired.get("cert") instanceof String cert)||cert.isBlank()||!(desired.get("key") instanceof String key)||key.isBlank())throw CapabilityModels.invalid("替换证书时须同时提供证书与私钥；留空不修改已有证书");desired.put("name",name);}String nativePath=path(kind,scope,target)+"/"+name;
  Optional<Map<String,Object>> operation=kind.equals("routes")?Optional.of(ops.configure(actor,name,Objects.toString(raw.get("version"),""),idem,desired)):kind.equals("plugins")?plugins.write(actor,"PUT",nativePath,desired):kind.equals("mcp-servers")?mcp.write(actor,"PUT","/v1/mcpServer",desired):ai.write(actor,"PUT",nativePath,desired);
  if(operation.isPresent())return operation.get();plugins.protectMutation(nativePath,desired);
  return writeSdk(actor,kind,scope,target,name,expected,idem,desired);
 }
 Map<String,Object> create(String actor,String kind,String idem,Map<String,Object> input){admin(actor);path(kind,"GLOBAL","");if(kind.equals("plugins"))throw CapabilityModels.invalid("插件从可用目录选择并按范围配置");if(input==null||CapabilityModels.encode(input).length()>262144||CapabilityModels.encode(input).contains(GatewaySafeView.HIDDEN))throw CapabilityModels.invalid("新配置不能包含隐藏凭据占位符，且须小于256KiB");if(kind.equals("ai-routes")&&!"PRE".equals(GatewayInventory.map(input.get("pathPredicate")).get("matchType")))throw new ApiException(422,"NATIVE_AI_PATH_TYPE","原生模型路由新建使用前缀匹配；精确入口请通过能力管理发布");String name=Objects.toString(input.get("name"),"");name(kind,name);if(kind.equals("ai-providers"))NativeAiProviderAccess.protectNativeProvider(ops.catalog,name,Map.of(),input);if(name.startsWith("platform-"))throw new ApiException(409,"MANAGED_RESOURCE_PROTECTED","此名称前缀由中台发布流程维护");return sdkMutation(actor,kind,"GLOBAL","",name,"ABSENT",idem,"POST",new LinkedHashMap<>(input));}
 Map<String,Object> delete(String actor,String kind,String scope,String target,String name,String expected,String idem){admin(actor);path(kind,scope,target);name(kind,name);if(kind.equals("plugins")&&systemPlugin(scope,target,name))throw ConsoleManagedPlugins.systemPluginProtected();if(!deletable(kind,name))throw new ApiException(409,"MANAGED_RESOURCE_PROTECTED","此项通过所属业务配置维护，不能独立删除");if(name.startsWith("platform-route-")){var raw=current(actor,kind,scope,target,name);if(!version(kind,scope,target,raw).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","另一侧配置已变化，请刷新后删除");String nativePath=path(kind,scope,target)+"/"+name;return new ConsoleRouteLifecycle(ops).remove(actor,"DELETE",nativePath).orElseThrow(()->new ApiException(409,"MANAGED_RESOURCE_PROTECTED","不能确认业务接口归属"));}return sdkMutation(actor,kind,scope,target,name,expected,idem,"DELETE",Map.of());}
 Map<String,Object> writeSdk(String actor,String kind,String scope,String target,String name,String expected,String idem,Map<String,Object> desired){return sdkMutation(actor,kind,scope,target,name,expected,idem,"PUT",desired);}
 Map<String,Object> sdkMutation(String actor,String kind,String scope,String target,String name,String expected,String idem,String method,Map<String,Object> desired){return sdkMutation(actor,kind,scope,target,name,expected,idem,method,desired,null);}
 Map<String,Object> sdkMutation(String actor,String kind,String scope,String target,String name,String expected,String idem,String method,Map<String,Object> desired,String businessPlugin){
  return sdkMutation(actor,kind,scope,target,name,expected,idem,method,desired,businessPlugin,null);
 }
 private static void requireIdempotencyKey(String idem){
  if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效幂等标识");
 }
 private Map<String,Object> sdkMutation(String actor,String kind,String scope,String target,String name,String expected,String idem,String method,Map<String,Object> desired,String businessPlugin,NativeAiProviderAccess.Registration registration){
  requireIdempotencyKey(idem);if(method.equals("PUT")||kind.equals("plugins"))guardEdit(kind,scope,target,name);
  var c=ops.catalog;
  String id=c.vault.fingerprint(actor+":resource:"+kind+":"+scope+":"+target+":"+name+":"+idem);
  var identity=new ArrayList<Object>(Arrays.asList(method,expected,desired));
  if(businessPlugin!=null)identity.add("business-"+businessPlugin);
  if(registration!=null)identity.add(registration);
  String digest=c.vault.fingerprint(CapabilityModels.encode(identity));
  var result=new LinkedHashMap<String,Object>(Map.of("operationId",id,"state","SUCCEEDED","kind","NATIVE_RESOURCE_CONFIGURATION"));
  if(kind.equals("ai-providers")&&method.equals("POST"))result.put("name",name);
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("resource-"+id.substring(0,40))){
   var rows=c.db.queryForList("SELECT state,request_digest FROM console_native_attempt WHERE id=?",id);
   if(!rows.isEmpty()){
    var attempt=rows.getFirst();
    if(!digest.equals(attempt.get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");
    if("NATIVE_APPLIED".equals(attempt.get("state"))&&registration!=null)
     return completeProviderRegistration(actor,name,idem,id,registration,result);
    if(!"SUCCEEDED".equals(attempt.get("state")))throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果不确定，请核对实际配置");
    return registration==null?result:NativeAiProviderAccess.merge(result,NativeAiProviderAccess.byProvider(c,name));
   }
   if(Set.of("routes","ai-routes","mcp-servers").contains(kind))ops.guardNativeSdkRouteWrite();
   if(businessPlugin!=null){
    var store=new NativeRoutePolicyStore(ops);
    var policy=store.read(businessPlugin,target);
    if(policy.isPresent()){
     var before=policy.get();
     if(!before.version(c.vault).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","另一侧配置已变化，请刷新后编辑");
     var updated=businessSettings(businessPlugin,GatewayInventory.map(before.configuration().get("configurations")),desired);
     var replacement=before.replacement(updated,Boolean.TRUE.equals(desired.get("enabled")));
     recordAttempt(c,id,actor,kind,name,digest,before.resource(),replacement);
     try{lease.renew();store.save(before,replacement);}catch(RuntimeException e){
      c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);throw e;
     }
     c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);
     c.audit(actor,"gateway.configuration.put",id);
     return result;
    }
   }
   Map<String,Object> raw=Map.of();if(method.equals("POST")){var listing=readNative(actor,path(kind,scope,target));if(!(listing.get("data") instanceof List<?> list))throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","无法确认配置名称是否存在");if(list.stream().map(GatewayInventory::map).anyMatch(x->name.equals(x.get("name"))))throw new ApiException(409,"RESOURCE_ALREADY_EXISTS","同名配置已存在");}else{raw=current(actor,kind,scope,target,name);String actual=businessPlugin!=null?businessPluginVersion(businessPlugin,raw,businessPluginScopes(businessPlugin,target)):version(kind,scope,target,raw);if(!actual.equals(expected))throw new ApiException(409,"VERSION_CONFLICT","另一侧配置已变化，请刷新后编辑");}
   if(kind.equals("domains")&&method.equals("DELETE"))requireUnreferencedDomain(name);
   String retiringProvider=null;
   if(kind.equals("ai-providers")&&method.equals("PUT"))NativeAiProviderAccess.protectNativeProvider(c,name,raw,desired);
   if(kind.equals("ai-providers")&&method.equals("DELETE"))
    retiringProvider=NativeAiProviderAccess.archiveForDeletion(c,actor,name,id);
   if(kind.equals("ai-routes")&&!method.equals("DELETE"))NativeAiProviderAccess.protectNativeRoute(c,desired);
   if(kind.equals("plugins")&&Boolean.TRUE.equals(raw.get("readOnly")))throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","该配置由平台运行管理维护");
   if(businessPlugin!=null){var fields=desired;desired=desired(kind,raw,editable(kind,raw));var original=GatewayInventory.map(desired.get("configurations"));var updated=businessSettings(businessPlugin,original,fields);desired.put("configurations",updated);desired.put("rawConfigurations",CapabilityModels.encode(updated));desired.put("enabled",fields.get("enabled"));}
   if(method.equals("PUT")&&kind.equals("plugins")&&businessPlugin==null&&!scope.equals("GLOBAL")){
    var beforeSettings=settings(raw.containsKey("rawConfigurations")?raw.get("rawConfigurations"):raw.get("configurations"));
    var nextSettings=GatewayInventory.map(desired.get("configurations"));
    if(!beforeSettings.equals(nextSettings))ConsolePluginFormMetadata.requireInstanceFields(readPluginForm(name),beforeSettings,nextSettings);
   }
   boolean verifyRoutePlugin=method.equals("PUT")&&kind.equals("plugins")&&scope.equals("ROUTE")&&businessPlugin==null;
   if(verifyRoutePlugin)desired=routePluginPayload(name,raw,desired);
   if(method.equals("PUT")&&kind.equals("plugins")&&name.equals("ip-restriction"))NativeIpRestriction.validateNative(desired);
   if(method.equals("PUT")&&Set.of("ai-routes","mcp-servers").contains(kind)){String detail=path(kind,scope,target)+"/"+name;var original=GatewayInventory.map(ops.nativeApi.call("GET",detail,null).document().get("data"));var confirmed=ops.externalBusiness(kind,original);if(!version(kind,scope,target,confirmed).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","接口授权已变化，请刷新后重新编辑");var replacement=new LinkedHashMap<String,Object>(desired);replacement.put("version",original.get("version"));desired=replacement;}
   if(!method.equals("DELETE")&&Set.of("routes","ai-routes","mcp-servers").contains(kind))ConsoleNativeConsumerGuard.verify(ops,raw,desired,kind.equals("mcp-servers")?"consumerAuthInfo":"authConfig");String nativePath=path(kind,scope,target)+(method.equals("POST")||kind.equals("mcp-servers")&&method.equals("PUT")?"":"/"+name);recordAttempt(c,id,actor,kind,name,digest,raw,desired);
   try{
    lease.renew();
    ops.nativeApi.call(kind.equals("mcp-servers")&&method.equals("POST")?"PUT":method,nativePath,method.equals("DELETE")?null:desired);
    if(verifyRoutePlugin){
     var confirmed=current(actor,kind,scope,target,name);
     if(!Objects.equals(desired.get("enabled"),confirmed.get("enabled"))||
       !Objects.equals(desired.get("configurations"),settings(confirmed.containsKey("rawConfigurations")?confirmed.get("rawConfigurations"):confirmed.get("configurations"))))
      throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","原生回读与提交不一致，请核对实际配置");
    }
    if(method.equals("PUT")&&Set.of("ai-routes","mcp-servers").contains(kind))
     NativeDirectGrantReconciler.reconcile(ops,actor,kind,name);
    NativeAiProviderAccess.detach(c,name,retiringProvider);
   }catch(RuntimeException e){
    c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);
    throw e;
   }
   if(registration!=null){
    c.db.update("UPDATE console_native_attempt SET state='NATIVE_APPLIED' WHERE id=?",id);
    return completeProviderRegistration(actor,name,idem,id,registration,result);
   }
   c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);
   c.audit(actor,"gateway.configuration."+method.toLowerCase(Locale.ROOT),id);
   return result;
  }
 }

 static Map<String,Object> routePluginPayload(String name,Map<String,Object> current,Map<String,Object> desired){
  if(!name.equals(current.get("pluginName"))||Boolean.TRUE.equals(current.get("internal"))||
     !Boolean.FALSE.equals(desired.getOrDefault("internal",false))||!(desired.get("enabled") instanceof Boolean))
   throw CapabilityModels.invalid("只能编辑所选路由的对外插件实例");
  var payload=new LinkedHashMap<String,Object>();
  payload.put("pluginName",name);
  for(String key:List.of("pluginVersion","version"))if(current.get(key)!=null)payload.put(key,current.get(key));
  for(String key:List.of("enabled","configurations","rawConfigurations"))payload.put(key,desired.get(key));
  return payload;
 }

 private void requireUnreferencedDomain(String domain){
  // Ask the official route API with the same domain filter used by Console on deletion.
  // Do not use the Market route projection, which intentionally hides some route types.
  var result=ops.nativeApi.call("GET","/v1/routes?domainName="+
      java.net.URLEncoder.encode(domain,java.nio.charset.StandardCharsets.UTF_8),null);
  if(!(result.document().get("data") instanceof List<?> routes))
   throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","无法确认该域名是否仍被路由使用，未提交删除");
  if(!routes.isEmpty())throw new ApiException(409,"NATIVE_DOMAIN_IN_USE","该域名仍被网关路由使用，请先在相关路由中解除关联，再删除域名");
 }

 private Map<String,Object> updateNativeProvider(String actor,String scope,String target,String name,String expected,String idem,Map<String,Object> input){
  if(!"GLOBAL".equals(scope)||!"".equals(target))throw CapabilityModels.invalid("提供者只支持全局配置");
  if(input==null||CapabilityModels.encode(input).length()>262144)throw CapabilityModels.invalid("缺少配置或配置过大");
  var c=ops.catalog;
  String id=c.vault.fingerprint(CapabilityModels.encode(List.of("provider-same-origin",actor,name,idem)));
  String digest=ConfigurationVersion.of(c.vault,List.of(expected,input));
  var result=Map.<String,Object>of("operationId",id,"state","SUCCEEDED","kind","NATIVE_RESOURCE_CONFIGURATION");
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("resource-"+id.substring(0,40))){
   var rows=c.db.queryForList("SELECT state,request_digest FROM console_native_attempt WHERE id=?",id);
   if(!rows.isEmpty()){
    var attempt=rows.getFirst();
    if(!digest.equals(attempt.get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");
    if(!"SUCCEEDED".equals(attempt.get("state")))throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果不确定，请核对实际配置");
    return result;
   }
   var snapshot=new NativeOpenAiProviders(ops.writer).read(name);
   var raw=snapshot.providers().get(name);
   if(raw==null)throw new ApiException(404,"NOT_FOUND","配置不存在");
   if(ai.providers().containsKey(name))throw providerIdentityConflict();
   if(!providerMutationVersion(name,snapshot).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","另一侧配置已变化，请刷新后编辑");
   var desired=desired("ai-providers",raw,input);
   NativeAiProviderAccess.protectNativeProvider(c,name,raw,desired);
   var store=new NativeProviderSameOriginUpdate(ops.writer);
   var plan=store.prepare(snapshot,name,desired);
   recordAttempt(c,id,actor,"ai-providers",name,digest,Map.of("proxy",plan.before(),"bridge",plan.source()),plan.replacement());
   try{lease.renew();store.apply(plan);}catch(RuntimeException failure){
    c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);
    throw failure;
   }
   c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);
   c.audit(actor,"gateway.configuration.put",id);
   return result;
  }
 }
 private String providerMutationVersion(String name,NativeOpenAiProviders.Snapshot snapshot){
  var plugin=GatewayInventory.map(snapshot.plugin().get("metadata"));
  var bridge=GatewayInventory.map(snapshot.sources().document().get("metadata"));
  return ConfigurationVersion.of(ops.catalog.vault,List.of("provider-same-origin",ops.writer.connection.targetDigest(),name,
       plugin.get("uid"),plugin.get("resourceVersion"),bridge.get("uid"),bridge.get("resourceVersion")));
 }

 private void recordAttempt(CapabilityCatalog c,String id,String actor,String kind,String name,String digest,Map<String,Object> before,Map<String,Object> desired){
  c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",id,actor,"resource:"+kind+":"+ops.hashing.digest(name),digest,c.vault.encrypt(CapabilityModels.encode(before),id+":before"),c.vault.encrypt(CapabilityModels.encode(desired),id+":desired"));
 }
 private static Map<String,Object> businessSettings(String plugin,Map<String,Object> original,Map<String,Object> fields){
  return switch(plugin){case "request-block"->NativeRequestBlockScope.settings(original,fields);case "ip-restriction"->NativeIpRestriction.settings(original,fields);case "cors"->NativeCorsPolicy.settings(original,fields);default->throw new IllegalArgumentException("Unknown business plugin");};
 }

 private Map<String,Object> completeProviderRegistration(String actor,String name,String idem,String id,
              NativeAiProviderAccess.Registration registration,Map<String,Object> result){
  var c=ops.catalog;
  return c.tx.execute(tx->{
   NativeRegistryLink identity=null;
   if(ops.writer.connection.mode==NativeGatewayConnection.Mode.KUBERNETES){
    var sources=new NativeServiceSources(ops.writer);var snapshot=sources.read();
    var row=snapshot.row(NativeAiProviderAccess.source(name));
    var intended=registration.upstream();
    if(!"dns".equals(row.get("type"))||!intended.host().equals(GatewaySourceRuntime.address(row))
       ||!(row.get("port") instanceof Number port)||port.intValue()!=intended.port()
       ||!intended.scheme().equalsIgnoreCase(Objects.toString(row.get("protocol"),"HTTP")))
     throw new ApiException(409,"AI_PROVIDER_SOURCE_UNCONFIRMED","尚未确认提供者对应的原生来源，请先核对实际配置");
    identity=NativeRegistryLink.observed(sources,snapshot.uid(),row);
   }
   var attachment=NativeAiProviderAccess.attach(c,actor,name,idem,registration.address(),registration.upstream(),identity);
   c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);
   c.audit(actor,"gateway.configuration.post",id);
   return NativeAiProviderAccess.merge(result,attachment);
  });
 }
}
