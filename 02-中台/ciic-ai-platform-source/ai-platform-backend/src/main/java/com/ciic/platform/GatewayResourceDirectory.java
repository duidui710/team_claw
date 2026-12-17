package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** The product's live directory. Physical diagnostics and saved drafts are not live business resources. */
@Service final class GatewayResourceDirectory {
 final ConsoleResourceConfigurations configurations;
 final ConsoleServiceSources sources;
 final GatewayPublicationLookup publications;
 GatewayResourceDirectory(ConsoleResourceConfigurations configurations,ConsoleServiceSources sources,GatewayPublicationLookup publications){this.configurations=configurations;this.sources=sources;this.publications=publications;}
 Map<String,Object> sources(String actor,boolean business){
  var items=new ArrayList<Object>();
  var catalog=configurations.ops.catalog;
  var connection=configurations.ops.writer.connection;
  boolean admin=catalog.access.isAdmin(actor);
  boolean clusterDiscovery=connection.mode==NativeGatewayConnection.Mode.KUBERNETES;
  String kubernetesSuffix="%."+connection.namespace+".svc.cluster.local";
  var visible=sources.visible(actor);
  var visibleNames=new HashSet<String>();
  for(var row:visible){
   String name=Objects.toString(row.get("name"),"");
   boolean internal=internalSource(name), external=GatewayDiscoveredServices.external(row);
   if(business&&internal)continue;
   visibleNames.add(name);
   var copy=new LinkedHashMap<>(row);
   copy.put("platformRuntime",internal);
   copy.put("requiresDiscoveredService",external);
   copy.put("canRegisterForCapability",!internal&&(GatewaySourceRuntime.direct(row)||external&&admin&&!connection.registryOrigin.isBlank()));
   if(internal)copy.put("registrationRestriction","平台运行组件");
   else if(external&&admin&&connection.registryOrigin.isBlank())copy.put("registrationRestriction","服务发现目录尚未配置");
   var registrations=catalog.db.queryForList("""
    SELECT u.id AS upstreamId,u.name,u.auth_mode AS authMode,u.version,u.encrypted_credential IS NOT NULL AS hasCredential,
      b.source_name,b.native_target_digest,b.native_parent_uid,b.native_entry_scope,b.native_entry_version,
      (SELECT k.phase FROM upstream_service_key_change k WHERE k.upstream_id=u.id) AS serviceKeyState,
      (SELECT k.error_code FROM upstream_service_key_change k WHERE k.upstream_id=u.id) AS serviceKeyIssue
    FROM upstream u LEFT JOIN gateway_upstream_source b ON b.upstream_id=u.id
    WHERE (b.source_name=? AND (b.native_service_name IS NULL OR b.native_service_name NOT LIKE ?)
           OR b.upstream_id IS NULL AND CONCAT('platform-upstream-',REPLACE(u.id,'-',''))=?)
      AND (u.owner_id=? OR ?=TRUE) AND NOT EXISTS(SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id)
    ORDER BY u.created_at DESC,u.id DESC
    """,name,kubernetesSuffix,name,actor,admin);
   copy.put("registrations",registrations.stream().map(v->{
    var item=new LinkedHashMap<>(v);
    if(clusterDiscovery&&v.get("source_name")!=null){
     var link=new NativeRegistryLink(connection.targetDigest(),Objects.toString(GatewayInventory.map(row.get("nativeIdentity")).get("uid"),""),NativeRegistryLink.SCOPE,Objects.toString(row.get("version"),""));
     item.put("associationState",NativeRegistryLink.state(v,link,true));
     item.put("canConfirmAssociation",!internal&&(GatewaySourceRuntime.direct(row)||external&&admin&&!connection.registryOrigin.isBlank()));
    }
    List.of("source_name","native_target_digest","native_parent_uid","native_entry_scope","native_entry_version").forEach(item::remove);
    return item;
   }).toList());
   items.add(GatewaySafeView.value("source",copy));
  }
  if(clusterDiscovery){
   var unlisted=catalog.db.queryForList("""
    SELECT u.id AS upstreamId,u.name,u.auth_mode AS authMode,u.version,b.source_name,b.native_parent_uid
    FROM gateway_upstream_source b JOIN upstream u ON u.id=b.upstream_id
    WHERE (u.owner_id=? OR ?=TRUE) AND b.ai_provider IS NULL
      AND (b.native_service_name IS NULL OR b.native_service_name NOT LIKE ?)
      AND NOT EXISTS(SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id)
    ORDER BY u.name,u.id
    """,actor,admin,kubernetesSuffix);
   for(var binding:unlisted){
    String source=binding.get("source_name").toString();
    if(visibleNames.contains(source)||internalSource(source))continue;
    var link=new LinkedHashMap<>(binding);
    link.remove("source_name");link.remove("native_parent_uid");
    link.put("associationState",admin?"MISSING":"NOT_VISIBLE");
    items.add(Map.of("name",source,"upstreamId",binding.get("upstreamId"),"displayName",binding.get("name"),"type","unresolved",
     "editable",false,"canRegisterForCapability",false,"registrations",List.of(link)));
   }
  }
  if(clusterDiscovery&&(admin||business)){
   var registered=catalog.db.queryForList("""
    SELECT u.id AS upstreamId,u.name,u.auth_mode AS authMode,u.version,u.host,u.port,u.scheme,u.encrypted_credential IS NOT NULL AS hasCredential,
      (SELECT k.phase FROM upstream_service_key_change k WHERE k.upstream_id=u.id) AS serviceKeyState,
      (SELECT k.error_code FROM upstream_service_key_change k WHERE k.upstream_id=u.id) AS serviceKeyIssue
    FROM gateway_upstream_source b JOIN upstream u ON u.id=b.upstream_id
    WHERE b.source_name='default' AND b.native_service_name LIKE ?
      AND (u.owner_id=? OR ?=TRUE)
      AND NOT EXISTS(SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id)
    """,kubernetesSuffix,actor,admin);
   if(business){
    for(var service:registered){
     items.add(Map.of("name",service.get("name"),"upstreamId",service.get("upstreamId"),"type","Kubernetes",
      "domain",service.get("host"),"port",service.get("port"),"protocol",service.get("scheme"),
      "editable",false,"canRegisterForCapability",false,"registrations",List.of(service)));
    }
   }else items.add(Map.of("name","default","type","Kubernetes","builtIn",true,"editable",false,"canRegisterForCapability",true,"requiresDiscoveredService",true,"registrations",registered));
  }
  return Map.of("items",items,"canCreate",true,"canDiscoverClusterServices",admin&&clusterDiscovery,"readAt",java.time.Instant.now().toString());
 }
 Map<String,Object> register(String actor,String name,String idem,String displayName,CapabilityModels.AuthMode authMode,String credential,String expected){
  if(internalSource(name))throw CapabilityModels.invalid("平台运行组件不能登记为业务能力上游");
  requireIdempotency(idem);
  var catalog=configurations.ops.catalog;
  ConsoleServiceSources.name(name);
  try(var lease=new NativeMutationLease(catalog.db,catalog.tx).acquire("console-source-"+catalog.vault.fingerprint(name).substring(0,40))){
   var source=sources.registrationSource(actor,name,expected);
   var input=directRegistration(source.row(),displayName==null||displayName.isBlank()?source.displayName():displayName,authMode,credential);
   return link(catalog,actor,name,null,idem,input,source.identity());
  }
 }
 static void requireIdempotency(String idem){if(idem==null||idem.isBlank()||idem.length()>150)throw CapabilityModels.invalid("需要有效幂等标识");}
 Map<String,Object> confirm(String actor,String name,String upstream,String expected){
  if(!sources.nativeSources()||internalSource(name))throw CapabilityModels.invalid("该来源不能从此入口重新关联");
  var c=configurations.ops.catalog;
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("console-source-"+c.vault.fingerprint(name).substring(0,40))){
   var source=sources.registrationSource(actor,name,expected);
   return c.tx.execute(tx->{
    c.actorLock(actor);
    var current=c.upstreamGet(actor,upstream);
    if(Boolean.TRUE.equals(current.get("archived"))||current.get("archived") instanceof Number n&&n.intValue()!=0)throw CapabilityModels.invalid("已归档的接入配置不能重新关联");
    var rows=c.db.queryForList("SELECT b.*,u.port,u.scheme FROM gateway_upstream_source b JOIN upstream u ON u.id=b.upstream_id WHERE b.upstream_id=? FOR UPDATE",upstream);
    if(rows.isEmpty()||!name.equals(rows.getFirst().get("source_name"))||rows.getFirst().get("ai_provider")!=null)
     throw new ApiException(409,"SOURCE_REGISTRATION_CONFLICT","该接入配置不属于所选来源");
    var binding=rows.getFirst();var identity=source.identity();
    if(NativeRegistryLink.state(binding,identity,true)==NativeRegistryLink.State.MATCHED)return c.upstreamGet(actor,upstream);
    if(binding.get("native_service_name") instanceof String service){
     if(!GatewayDiscoveredServices.external(source.row()))throw CapabilityModels.invalid("原生来源不再是适用的注册中心");
     var target=GatewayDiscoveredServices.requireExternal(configurations.ops.writer.connection,source.row(),service,((Number)binding.get("port")).intValue());
     if(!binding.get("scheme").equals(target.get("protocol")))throw new ApiException(409,"DISCOVERED_SERVICE_PROTOCOL_CHANGED","发现服务协议已变化，请新建接入配置");
    }else CapabilityCatalog.validateUpstream(directRegistration(source.row(),"关联校验",CapabilityModels.AuthMode.GATEWAY_ONLY,null));
    identity.confirm(c,upstream);
    c.audit(actor,"gateway.source.confirm-association",upstream);
    return c.upstreamGet(actor,upstream);
   });
  }
 }
 static CapabilityModels.UpstreamInput directRegistration(Map<String,Object> source,String name,CapabilityModels.AuthMode authMode,String credential){
  if(!GatewaySourceRuntime.direct(source))throw CapabilityModels.invalid("此来源需要先选择发现的服务才能接入能力");
  String protocol=Objects.toString(source.get("protocol"),"");if(protocol.isBlank())protocol="http";
  Integer port=source.get("port") instanceof Number value?value.intValue():null;
  return new CapabilityModels.UpstreamInput(name,GatewaySourceRuntime.address(source),port,protocol.toUpperCase(Locale.ROOT),authMode==null?CapabilityModels.AuthMode.GATEWAY_ONLY:authMode,credential);
 }
 List<Map<String,Object>> discovered(String actor,String source){
  sources.administrator(actor);
  return source==null?GatewayDiscoveredServices.kubernetes(configurations.ops.inventory):
   GatewayDiscoveredServices.external(configurations.ops.writer.connection,externalSource(source));
 }
 Map<String,Object> registerDiscovered(String actor,String source,String service,int port,String idem,String name,CapabilityModels.AuthMode authMode,String credential,String expected){
  sources.administrator(actor);
  requireIdempotency(idem);
  if(source==null){
   var target=GatewayDiscoveredServices.require(configurations.ops.inventory,service,port);
   return linkDiscovered(actor,"default",service,port,idem,name,authMode,credential,target,null);
  }
  var catalog=configurations.ops.catalog;
  ConsoleServiceSources.name(source);
  try(var lease=new NativeMutationLease(catalog.db,catalog.tx).acquire("console-source-"+catalog.vault.fingerprint(source).substring(0,40))){
   var selected=sources.registrationSource(actor,source,expected);
   if(internalSource(source)||!GatewayDiscoveredServices.external(selected.row()))throw CapabilityModels.invalid("此连接不是可登记的注册中心");
   var target=GatewayDiscoveredServices.requireExternal(configurations.ops.writer.connection,selected.row(),service,port);
   lease.renew();
   return linkDiscovered(actor,source,service,port,idem,name,authMode,credential,target,selected.identity());
  }
 }
 private Map<String,Object> externalSource(String source){
  var raw=sources.current(source);
  if(internalSource(source)||!GatewayDiscoveredServices.external(raw))throw CapabilityModels.invalid("此连接不是可登记的注册中心");
  return raw;
 }
 private Map<String,Object> linkDiscovered(String actor,String source,String service,int port,String idem,String name,CapabilityModels.AuthMode authMode,String credential,Map<String,Object> target,NativeRegistryLink identity){
  var input=new CapabilityModels.UpstreamInput(name==null||name.isBlank()?service:name,service,port,target.get("protocol").toString(),authMode==null?CapabilityModels.AuthMode.GATEWAY_ONLY:authMode,credential);
  return link(configurations.ops.catalog,actor,source,service,idem,input,identity);
 }
 static Map<String,Object> link(CapabilityCatalog catalog,String actor,String source,String service,String idem,CapabilityModels.UpstreamInput input){
  return link(catalog,actor,source,service,idem,input,null);
 }
 static Map<String,Object> link(CapabilityCatalog catalog,String actor,String source,String service,String idem,CapabilityModels.UpstreamInput input,NativeRegistryLink identity){
  return catalog.tx.execute(tx->{
   var upstream=catalog.upstream(actor,input,"source-registration:"+idem);
   String id=upstream.get("upstreamId").toString();
   var old=catalog.db.queryForList("SELECT * FROM gateway_upstream_source WHERE upstream_id=? FOR UPDATE",id);
   if(!old.isEmpty()&&(!source.equals(old.getFirst().get("source_name"))||!Objects.equals(service,old.getFirst().get("native_service_name"))||(identity!=null&&NativeRegistryLink.state(old.getFirst(),identity,true)!=NativeRegistryLink.State.MATCHED))){
    throw new ApiException(409,"SOURCE_REGISTRATION_CONFLICT","相同幂等标识已用于另一来源");
   }
   if(old.isEmpty()){
    if(identity==null)catalog.db.update("INSERT INTO gateway_upstream_source(upstream_id,source_name,native_service_name,created_by) VALUES(?,?,?,?)",id,source,service,actor);
    else identity.insert(catalog,id,source,service,actor);
   }
   catalog.audit(actor,"gateway.source.register-for-capability",id);
   return catalog.upstreamGet(actor,id);
  });
 }
 static List<Map<String,Object>> rows(Map<String,Object> reply){
  if(!(reply.get("data") instanceof List<?> list))throw new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","网关目录响应格式发生变化");
  return list.stream().map(GatewayInventory::map).toList();
 }
 Map<String,Object> routes(String actor,String type){
  configurations.admin(actor);
  if(!Set.of("ALL","HTTP","MODEL","MCP").contains(type))throw CapabilityModels.invalid("请选择有效的路由目录类别");
  var result=new ArrayList<Map<String,Object>>();
  var unavailable=new ArrayList<String>();
  for(var category:List.of("HTTP","MODEL","MCP")){
   if(!"ALL".equals(type)&&!category.equals(type))continue;
   try{result.addAll(routesOfType(actor,category));}
   catch(ApiException e){
    // The combined view must not silently report an unreadable category as empty.
    // Keep admin/validation errors and all typed failures explicit.
    if(!"ALL".equals(type)||"HTTP".equals(category)||!(e.status==503||"NATIVE_CONSOLE_OPERATION_FAILED".equals(e.code)))throw e;
    unavailable.add(category);
   }
  }
  sortRoutes(result);
  return Map.of("items",List.copyOf(result),"unavailableTypes",List.copyOf(unavailable),"readAt",java.time.Instant.now().toString());
 }
 private List<Map<String,Object>> routesOfType(String actor,String type){
  var ops=configurations.ops;
  if("HTTP".equals(type)){
   if(ops.inventory.connection.mode==NativeGatewayConnection.Mode.KUBERNETES)
    return nativeHttpRows(ops.inventory.ordinaryIngresses(actor),ConsolePublishedRoutes.find(ops,null,null),ops.inventory.connection.managedBy);
   return routeRows(rows(configurations.readNative(actor,"/v1/routes")),List.of(),List.of());
  }
  var api=ops.nativeApi;
  // Native typed objects and verified Market projections use separate names/identities.
  if("MODEL".equals(type)){
   var ai=nativeTypedRows(rows(api.call("GET","/v1/ai/routes",null).document()));
   for(String name:configurations.ai.published().keySet())ai.add(configurations.ai.project(actor,name));
   var routes=routeRows(List.of(),ai,List.of());
   for(var row:routes){
    if(!"AiRoute".equals(row.get("nativeKind")))continue;
    var link=publications.nativeAiReference(row.get("name").toString());
    if(link.isEmpty())continue;
    row.put("managed",true);
    row.put("ownershipState","VERIFIED");
    row.put("capabilityId",link.get("capabilityId"));
    row.put("platformConfiguration",link);
   }
   return routes;
  }
  var mcp=nativeTypedRows(MarketCapabilities.readMcpPages(page->
    api.call("GET",ConsoleMcpRoutes.nativePagePath(Map.of(),page),null).document()));
  for(String name:configurations.mcp.published().keySet())mcp.add(configurations.mcp.projected(configurations.mcp.configuration(actor,name)));
  return routeRows(List.of(),List.of(),mcp);
 }
 static List<Map<String,Object>> nativeHttpRows(List<NativeIngressPreview.Ordinary> ingresses,
     Map<String,ConsolePublishedRoutes.Published> owners,String managedBy){
  var result=new ArrayList<Map<String,Object>>();
  for(var entry:ingresses){
   var facts=entry.facts();var resource=entry.resource();var identity=GatewayInventory.map(facts.get("identity"));
   String name=identity.get("name").toString();var owner=owners.get(name);
   boolean owned=ConsoleBusinessView.owns(owner,resource,managedBy);
   if(owned&&(owner.iface().protocol()==CapturePlans.Protocol.MODEL||owner.iface().protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP))continue;
   var row=routeIdentity("HTTP",name,owner!=null||name.startsWith("platform-route-"),
       owned?ConsolePublishedRoutes.configuration(owner.capability(),owner.revision(),owner.iface().interfaceId()):Map.of(),owned);
   row.put("configurationVersion","");
   // A native resource version is not the legacy Console editor's concurrency token.
   row.put("nativeIdentity",identity);
   var paths=((List<?>)facts.get("paths")).stream().map(GatewayInventory::map).toList();
   row.put("paths",paths.stream().map(path->Map.of("host",path.get("host"),"path",path.get("path"))).toList());
   String destination=facts.get("destination").toString();
   if(destination.isBlank()){
    var targets=new LinkedHashSet<String>();
    for(var path:paths)if(!path.get("kubernetesBackend").toString().isBlank())targets.add(path.get("kubernetesBackend").toString());
    String fallback=facts.get("defaultKubernetesBackend").toString();
    if(!fallback.isBlank())targets.add(fallback);
    destination=String.join(", ",targets);
   }
   row.put("destination",destination);result.add(row);
  }
  sortRoutes(result);return List.copyOf(result);
 }
 private static void sortRoutes(List<Map<String,Object>> result){
  result.sort(Comparator.<Map<String,Object>,String>comparing(x->x.get("name").toString())
      .thenComparing(x->x.get("type").toString()).thenComparing(x->x.get("nativeKind").toString()));
 }
 private static ArrayList<Map<String,Object>> nativeTypedRows(List<Map<String,Object>> rows){
  var result=new ArrayList<Map<String,Object>>();
  for(var raw:rows){
   var nativeRow=new LinkedHashMap<>(raw);
   nativeRow.remove("platformManaged");
   nativeRow.remove("platformConfiguration");
   nativeRow.remove(ConsoleBusinessView.FIELD);
   result.add(nativeRow);
  }
  return result;
 }
 static List<Map<String,Object>> routeRows(List<Map<String,Object>> http,List<Map<String,Object>> ai,List<Map<String,Object>> mcp){
  var result=new ArrayList<Map<String,Object>>();
  // The HTTP adapter already removes published typed projections; an unrelated native
  // AI/MCP object with the same name must not hide an ordinary Ingress.
  for(var row:http)if(!internal(row.get("name").toString()))result.add(route("HTTP",row));
  addTypedRows(result,"MODEL",ai);
  addTypedRows(result,"MCP",mcp);
  sortRoutes(result);
  return result;
 }
 private static void addTypedRows(List<Map<String,Object>> result,String type,List<Map<String,Object>> rows){
  var marketNames=new HashSet<String>();
  var nativeNames=new HashSet<String>();
  for(var raw:rows){
   String name=Objects.toString(raw.get("name"),"");
   var names=Boolean.TRUE.equals(raw.get("platformManaged"))?marketNames:nativeNames;
   if(name.isBlank()||!names.add(name))throw new ApiException(409,"DIRECTORY_IDENTITY_CONFLICT","同类网关资源身份不明确，请刷新重试");
  }
  for(var raw:rows){
   var row=route(type,raw);
   if(Boolean.FALSE.equals(row.get("managed"))&&marketNames.contains(row.get("name")))row.put("legacyEditorAmbiguous",true);
   result.add(row);
  }
 }
 static boolean internalSource(String name){return Set.of("platform-capture-agent.internal","platform-credential-probe","platform-trial-collector","platform-governance-redis",McpRestNative.PROBE_REGISTRY).contains(name)
  ||name.startsWith("platform-trial-collector-")
  ||name.startsWith("llm-")&&name.endsWith(".internal")||name.matches("platform-ai-[a-f0-9]{32}");}
 static boolean internal(String name){return name.endsWith(".internal")||name.startsWith("platform-probe-")||name.startsWith("platform-route-ai-");}
 static Map<String,Object> route(String type,Map<String,Object> raw){
  String name=raw.get("name").toString();
  boolean managed=Boolean.TRUE.equals(raw.get("platformManaged"));
  var display=GatewayInventory.map(raw.get(ConsoleBusinessView.FIELD));
  var reference=GatewayInventory.map(raw.get("platformConfiguration"));
  boolean linked=managed&&List.of("MATCHED","MISMATCH").contains(Objects.toString(display.get("status"),""))
      && reference.get("capabilityId") instanceof String capability&&!capability.isBlank()
      && reference.get("interfaceId") instanceof String iface&&!iface.isBlank();
  var out=routeIdentity(type,name,managed,reference,linked);
  Object predicate=raw.get(type.equals("MODEL")?"pathPredicate":"path");if(type.equals("MCP")){var direct=GatewayInventory.map(raw.get("directRouteConfig"));predicate=Map.of("matchValue",Objects.toString(raw.get("publicPath"),Objects.toString(direct.get("path"),Objects.toString(raw.get("path"),""))));}
  String path=Objects.toString(GatewayInventory.map(predicate).get("matchValue"),"");
  out.put("paths",List.of(Map.of("host",String.join(", ",GatewayConsoleOperations.strings(raw.get("domains"))),"path",path)));
  var targets=new ArrayList<String>();for(var s:(List<?>)raw.getOrDefault(type.equals("MODEL")?"upstreams":"services",List.of())){var v=GatewayInventory.map(s);targets.add(Objects.toString(v.getOrDefault("provider",v.get("name")),""));}
  out.put("destination",String.join(", ",targets));out.put("configurationVersion",raw.getOrDefault("version",""));return out;
 }
 private static Map<String,Object> routeIdentity(String type,String name,boolean managed,Map<String,?> reference,boolean linked){
  var out=new LinkedHashMap<String,Object>();out.put("name",name);out.put("type",type);
  out.put("managed",managed); // A reservation protects editing; it does not prove live ownership.
  out.put("ownershipState",linked?"VERIFIED":managed?"UNVERIFIED":"UNLINKED");
  out.put("nativeKind",type.equals("HTTP")||managed?"Ingress":type.equals("MODEL")?"AiRoute":"McpServer");
  if(linked){out.put("capabilityId",reference.get("capabilityId"));out.put("platformConfiguration",reference);}
  out.put("kind",type.equals("MODEL")?"ai-routes":type.equals("MCP")?"mcp-servers":"routes");
  return out;
 }
}
