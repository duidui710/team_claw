package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;

/** Product catalog over published capabilities and administrator-operated live resources.
 * This projection stores no routing configuration and never changes access control on a read. */
@Service
final class MarketCapabilities {
 final CapabilityCatalog catalog;
 final PagedQueries pages;
 final GatewayInventory inventory;
 final NativeConsoleClient nativeApi;
 @org.springframework.beans.factory.annotation.Value("${platform.native.existing-capability-requests.enabled:false}") boolean nativeRequestsEnabled=false;
 @org.springframework.beans.factory.annotation.Value("${platform.native.existing-model-requests.enabled:false}") boolean nativeModelRequestsEnabled=false;
 @org.springframework.beans.factory.annotation.Value("${platform.native.existing-mcp-requests.enabled:false}") boolean nativeMcpRequestsEnabled=false;
 @org.springframework.beans.factory.annotation.Value("${platform.native.shared-auth:false}") boolean sharedNativeAuth=false;
 @org.springframework.beans.factory.annotation.Value("${platform.trial.enabled:false}") boolean trialEnabled=false;
 private static final Set<String> PURPOSES=Arrays.stream(CapturePlans.Protocol.values())
     .map(p->p.purpose).collect(java.util.stream.Collectors.toUnmodifiableSet());
 MarketCapabilities(CapabilityCatalog catalog,PagedQueries pages,GatewayInventory inventory,NativeConsoleClient nativeApi){this.catalog=catalog;this.pages=pages;this.inventory=inventory;this.nativeApi=nativeApi;}

 PagedQueries.Page page(String actor,Map<String,String> input){
  catalog.active(actor);
  var q=pages.normalize(input,Set.of("limit","cursor","q","type","purpose","status","visibility","view"));
  pages.enumeration(q,"type",Set.of("MODEL","HTTP","OCR","WORKFLOW","MCP","HTTP_FAMILY"));
  pages.enumeration(q,"purpose",PURPOSES);
  pages.enumeration(q,"status",Set.of("DRAFT","PUBLISHING","PUBLISHED","UNPUBLISHING","OFFLINE","ARCHIVED"));
  pages.enumeration(q,"visibility",Set.of("PRIVATE","PLATFORM","ORGANIZATIONS"));
  pages.enumeration(q,"view",Set.of("managed"));
  if(q.getOrDefault("q","").length()>100)throw pages.invalid();
  int limit=pages.limit(q);String scope=pages.scope(actor,"market-capabilities",q,limit);
  var position=pages.position(q.get("cursor"),scope);
  var args=new ArrayList<Object>(List.of(actor));
  var where=new StringBuilder("managed".equals(q.get("view"))?pages.owner("c"):CapabilityVisibility.VISIBLE);
  where.append(" AND NOT EXISTS (SELECT 1 FROM native_capability_business_identity n WHERE n.capability_id=c.id)");
  for(String key:List.of("status","visibility"))pages.equal(q,key,"c."+key,where,args);
  if("HTTP_FAMILY".equals(q.get("type")))where.append(" AND c.type IN ('HTTP','OCR','WORKFLOW')");
  else pages.equal(q,"type","c.type",where,args);
  if(q.containsKey("purpose")){
   var protocols=Arrays.stream(CapturePlans.Protocol.values()).filter(p->p.purpose.equals(q.get("purpose"))).map(Enum::name).toList();
   where.append("""
       AND EXISTS (SELECT 1 FROM capability_revision r
         JOIN JSON_TABLE(r.snapshot_json, '$.interfaces[*]' COLUMNS (protocol VARCHAR(64) PATH '$.protocol')) entry
         WHERE r.id=c.active_revision_id AND entry.protocol IN (
       """).append(String.join(",",Collections.nCopies(protocols.size(),"?"))).append("))");
   args.addAll(protocols);
  }
  if(q.containsKey("q")){where.append(" AND LOCATE(LOWER(?),LOWER(c.name))>0");args.add(q.get("q"));}
  var stored=pages.fetch(actor,"market-capabilities",q,"SELECT c.id AS capabilityId,c.owner_id AS ownerId,c.name,c.type,c.visibility,c.status,c.health_state AS healthState,c.active_revision_id AS activeRevisionId,c.version,c.active_operation_id AS operationId,c.created_at AS createdAt,c.created_at AS _page_time,c.id AS _page_id FROM capability c",where.toString(),args,"c.created_at","c.id",false);
  var merged=new ArrayList<Map<String,Object>>();
  for(var item:stored.items())merged.add(stored(actor,item));
  for(var item:nativeEntries(actor))if(matches(item,q)&&after(item,position)){
   var projected=new LinkedHashMap<>(item);
   projected.put("purposes",List.of(legacyPurpose(item.get("type"))));
   merged.add(projected);
  }
  merged.sort(ORDER);
  boolean more=stored.hasMore()||merged.size()>limit;
  var selected=List.copyOf(merged.subList(0,Math.min(limit,merged.size())));
  if(trialEnabled){
   var ids=selected.stream().map(row->row.get("capabilityId").toString()).toList();
   var availability=TrialPermissions.marketAvailability(catalog,ids);
   for(var item:selected){
    var eligible=!"EDIT_CONFIGURATION".equals(item.get("managementMode"))||Boolean.TRUE.equals(item.get("trialSupported"));
    if(!eligible)continue;
    trialAvailability(item,availability);
   }
  }
  String next=more&&!selected.isEmpty()?pages.cursor(position(selected.getLast()),scope):null;
  return new PagedQueries.Page(selected,next,more,limit);
 }

 Map<String,Object> get(String actor,String id){return get(actor,id,false);}

 private Map<String,Object> get(String actor,String id,boolean connectionDetail){
  catalog.active(actor);
  if(nativeId(id)){
   var result=nativeEntries(actor,connectionDetail?id:null).stream().filter(x->id.equals(x.get("capabilityId"))).findFirst().orElseThrow(()->new ApiException(404,"NOT_FOUND","能力不存在"));
   result.put("purposes",List.of(legacyPurpose(result.get("type"))));
   if(trialEnabled&&Boolean.TRUE.equals(result.get("trialSupported"))){
    String iface=nativeInterface(id);
    result.put("trialInterfaceId",iface);
    trialAvailability(result,TrialPermissions.marketAvailability(catalog,List.of(id)));
    result.put("canConfigureTrial",result.get("canManage"));
    var versions=catalog.db.queryForList("SELECT version FROM capability WHERE id=?",Long.class,id);
    result.put("version",versions.isEmpty()?1L:versions.getFirst());
   }
   return result;
  }
  var result=stored(actor,catalog.get(actor,id));
  if(trialEnabled)trialAvailability(result,TrialPermissions.marketAvailability(catalog,List.of(id)));
  result.put("canConfigureTrial",false);
  return result;
 }

 private void trialAvailability(Map<String,Object> item,TrialPermissions.MarketTrialAvailability availability){
  String id=item.get("capabilityId").toString();
  var ready=availability.readyFor(id);
  var preparing=availability.preparingFor(id);
  if(nativeId(id)){
   String iface=nativeInterface(id);
   item.put("canTrial",ready.contains(iface));
   item.put("trialPreparing",preparing.contains(iface));
  }else{
   item.put("canTrial",!ready.isEmpty());
   item.put("trialPreparing",!preparing.isEmpty());
  }
  if(Boolean.TRUE.equals(item.get("canTrial"))&&ready.size()==1)item.put("trialInterfaceId",ready.iterator().next());
 }

 /** Internal identity only. Always resolve from the current native directory, not SQL route copies. */
 record NativeReference(String id,String kind,String name,String physicalName,String uid,String type,String displayName,String visibility){}
 record NativeTrialSource(NativeReference reference,CapabilityModels.Interface declaration,String trialModel){}
 private record NativeResource(NativeReference reference,Map<String,Object> raw){}
 List<NativeReference> nativeReferences(String actor){
  return nativeReferences(actor,live());
 }
 List<NativeReference> captureReferences(String administrator){
  return nativeReferences(administrator,live().stream().filter(raw->!"MCP".equals(raw.get("type"))||nativeStreamable(raw)).toList());
 }
 private List<NativeReference> nativeReferences(String actor,List<Map<String,Object>> live){
  catalog.active(actor);boolean admin=catalog.access.isAdmin(actor);var linked=legacyLinks();var result=new ArrayList<NativeReference>();
  for(var raw:live){
   var link=linked.getOrDefault(raw.get("physicalName"),Map.of());
   if(!NativeDirectoryIdentity.mayInspectLink(actor,admin,link,liveState(raw,link)))continue;
   var view=project(raw,link,admin);String uid=Objects.toString(raw.get("uid"),"");
   if(!"CONNECTED".equals(view.get("availabilityState"))||uid.isBlank())continue;
   result.add(new NativeReference(view.get("capabilityId").toString(),raw.get("kind").toString(),raw.get("name").toString(),raw.get("physicalName").toString(),uid,raw.get("type").toString(),view.get("name").toString(),view.get("visibility").toString()));
  }
  return result;
 }
 NativeReference nativeReference(String actor,String id){
  return nativeResource(actor,id).reference();
 }
 private NativeResource nativeResource(String actor,String id){
  catalog.active(actor);if(!nativeId(id))throw new ApiException(404,"NOT_FOUND","能力不存在");
  boolean admin=catalog.access.isAdmin(actor);var linked=legacyLinks();
  for(var raw:live()){
   var link=linked.getOrDefault(raw.get("physicalName"),Map.of());
   if(!NativeDirectoryIdentity.mayInspectLink(actor,admin,link,liveState(raw,link)))continue;
   var projected=project(raw,link,admin);if(!id.equals(projected.get("capabilityId")))continue;
   String state=liveState(raw,link);
   if(!"CONNECTED".equals(state))throw NativeDirectoryIdentity.unavailable(state);
   String uid=Objects.toString(raw.get("uid"),"");
   var reference=new NativeReference(id,raw.get("kind").toString(),raw.get("name").toString(),raw.get("physicalName").toString(),uid,raw.get("type").toString(),projected.get("name").toString(),projected.get("visibility").toString());
   return new NativeResource(reference,raw);
  }
  throw new ApiException(404,"NOT_FOUND","能力不存在");
 }

 NativeTrialSource nativeTrialSource(String actor,String id,String iface){
  if(!trialEnabled)throw new ApiException(503,"TRIAL_INVOCATION_UNAVAILABLE","当前环境尚未启用试用");
  if(!nativeInterface(id).equals(iface))throw new ApiException(404,"NOT_FOUND","接口不存在");
  var value=nativeResource(actor,id);
  if(!supportsNativeTrial(value.raw()))throw new ApiException(409,"TRIAL_CAPABILITY_UNAVAILABLE","当前接口类型未开放网页试用");
  var protocol=switch(value.reference().type()){
   case "MODEL" -> CapturePlans.Protocol.MODEL;
   case "MCP" -> CapturePlans.Protocol.MCP_STREAMABLE_HTTP;
   default -> CapturePlans.Protocol.HTTP;
  };
  var path=GatewayInventory.map(((List<?>)value.raw().get("paths")).getFirst()).get("path").toString();
  var model=protocol==CapturePlans.Protocol.MODEL?TrialModelRequest.nativeModel(value.raw().get("modelPredicates")):null;
  return new NativeTrialSource(value.reference(),new CapabilityModels.Interface(iface,"native",path,protocol,null,null,null),model);
 }

 private String nativeInterface(String capability){return "nativeiface_"+catalog.vault.fingerprint(capability+":0").substring(0,32);}

 List<Map<String,Object>> interfaces(String actor,String id){
  if(!nativeId(id)){
   var published=catalog.publishedInterfaces(actor,id);
   var trial=trialEnabled?TrialPermissions.marketAvailability(catalog,List.of(id)):null;
   var result=new ArrayList<Map<String,Object>>();
   for(var row:published){
    var item=new LinkedHashMap<>(row);
    item.put("canTrial",trial!=null&&trial.readyFor(id).contains(row.get("interfaceId")));
    item.put("trialPreparing",trial!=null&&trial.preparingFor(id).contains(row.get("interfaceId")));
    result.add(item);
   }
   return result;
  }
  var resource=get(actor,id,true);
  var result=new ArrayList<Map<String,Object>>();int index=0;
  for(Object raw:(List<?>)resource.getOrDefault("paths",List.of())){
   var path=GatewayInventory.map(raw);var entry=new LinkedHashMap<String,Object>();
   entry.put("interfaceId","nativeiface_"+catalog.vault.fingerprint(id+":"+index).substring(0,32));
   entry.put("key",index++==0?"默认接口":"接口"+index);entry.put("path",path.getOrDefault("path",""));
   describeNativeConnection(resource,entry);
   entry.put("domains",resource.getOrDefault("domains",List.of()));entry.put("methods",resource.getOrDefault("methods",List.of()));
   entry.put("canApply",resource.get("canApply"));
   boolean trialInterface=Objects.equals(entry.get("interfaceId"),resource.get("trialInterfaceId"));
   entry.put("canTrial",trialInterface&&Boolean.TRUE.equals(resource.get("canTrial")));
   entry.put("trialPreparing",trialInterface&&Boolean.TRUE.equals(resource.get("trialPreparing")));
   entry.put("accessMode",resource.get("accessMode"));
   entry.put("accessSummary",resource.get("accessSummary"));
   if(resource.containsKey("modelPredicates"))entry.put("modelPredicates",resource.get("modelPredicates"));
   result.add(entry);
  }
  return result;
 }

 static void describeNativeConnection(Map<String,Object> resource,Map<String,Object> entry){
  boolean mcp="MCP".equals(resource.get("type"));
  if(mcp&&!nativeStreamable(resource)){
   boolean legacy="LEGACY_SSE".equals(resource.get("nativeMcpConnection"));
   entry.put("purpose","TOOLS");entry.put("protocol",legacy?"MCP_HTTP_SSE":"MCP_UNCONFIRMED");
   entry.put("protocolLabel",legacy?"MCP HTTP+SSE（旧版）":"MCP（连接方式未确认）");
   entry.put("connectionHint",legacy?"请选择支持旧版 HTTP+SSE 的 MCP 客户端。先用 GET 打开此连接，再向连接返回的消息地址发送 POST；结果会回到原连接。":"暂时无法确认此服务的连接方式和调用地址，请联系平台管理员核对网关配置。");
   entry.put("path",legacy?resource.getOrDefault("nativeMcpEntry",""):"");
   if(legacy)entry.put("connectionMethod","GET");
   return;
  }
  var protocol=mcp?CapturePlans.Protocol.MCP_STREAMABLE_HTTP:
   "MODEL".equals(resource.get("type"))?CapturePlans.Protocol.MODEL:CapturePlans.Protocol.HTTP;
  entry.put("protocol",protocol.name());entry.put("purpose",protocol.purpose);entry.put("protocolLabel",protocol.label);
  entry.put("callGuide",PublishedCallGuide.forNative(protocol,GatewayConsoleOperations.strings(resource.get("methods")),
   TrialModelRequest.nativeModel(resource.get("modelPredicates"))));
 }

 private static boolean nativeStreamable(Map<String,Object> row){return "STREAMABLE".equals(row.get("nativeMcpConnection"));}

 Map<String,Object> stored(String actor,Map<String,Object> row){
  var result=new LinkedHashMap<>(row);String id=row.get("capabilityId").toString();
  var owner=catalog.db.queryForList("SELECT username,role FROM platform_user WHERE id=?",row.get("ownerId"));
  String role=owner.isEmpty()?"USER":owner.getFirst().get("role").toString();
  result.put("ownerRole",role);result.put("ownerName",role.equals("PLATFORM_ADMIN")?"平台管理员":owner.isEmpty()?"能力提供者":owner.getFirst().get("username"));
  result.put("canManage",catalog.access.isAdmin(actor)||actor.equals(row.get("ownerId")));
  result.put("managementMode","RELEASE_REVISION");result.put("accessMode","APPLICATION_KEY");result.put("accessSummary","为应用申请接口授权后，使用应用Key调用");
  result.put("canApply","PUBLISHED".equals(row.get("status"))&&row.get("activeRevisionId")!=null);
  var revisions=row.get("activeRevisionId")==null?List.<String>of():
      catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,row.get("activeRevisionId"));
  result.put("purposes",revisions.isEmpty()?List.of(legacyPurpose(row.get("type"))):
      CapabilityModels.decode(revisions.getFirst()).interfaces().stream().map(i->i.protocol().purpose).distinct().toList());
  result.put("canTrial",false);
  return result;
 }

 /** Load external resources only when a native adapter was enabled; market-owned products are stored separately. */
 List<Map<String,Object>> live(){
  if(inventory.connection.mode==NativeGatewayConnection.Mode.DISABLED)return List.of();
  try{
   var physical=new HashMap<String,Map<String,Object>>();
   for(var r:inventory.list(inventory.connection.ingress().replaceAll("/$","")))physical.put(GatewayInventory.map(r.get("metadata")).get("name").toString(),r);
   var ai=GatewayResourceDirectory.rows(nativeApi.call("GET","/v1/ai/routes",null).document());
   var mcp=readMcpPages(page->nativeApi.call("GET","/v1/mcpServer?pageNum="+page+"&pageSize=100",null).document());
   List<Map<String,Object>> auth=null;
   try{auth=inventory.list(inventory.connection.wasm().replaceAll("/$",""));}catch(InterruptedException e){Thread.currentThread().interrupt();}catch(Exception ignored){}
   var result=new ArrayList<Map<String,Object>>();
   for(var raw:GatewayResourceDirectory.rows(nativeApi.call("GET","/v1/routes",null).document())){
    String name=Objects.toString(raw.get("name"),"");
    if(!GatewayResourceDirectory.internal(name))addLive(result,"HTTP",raw,physical);
   }
   for(var raw:ai)addLive(result,"MODEL",raw,physical);
   for(var raw:mcp)addLive(result,"MCP",raw,physical);
   var identities=new HashSet<String>();
   for(var row:result){
    if(!identities.add(row.get("physicalName").toString()))throw new ApiException(409,"DIRECTORY_IDENTITY_CONFLICT","多个目录条目指向同一网关资源，请刷新重试");
    applyLiveAuth(row,physical,auth);
   }
   return result;
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"CATALOG_UNAVAILABLE","能力目录读取中断，请重试");}catch(Exception e){throw new ApiException(503,"CATALOG_UNAVAILABLE","暂时无法读取能力目录，请重试");}
 }
 static void applyLiveAuth(Map<String,Object> row,Map<String,Map<String,Object>> physical,List<Map<String,Object>> plugins){
  if("MCP".equals(row.get("type"))&&!"DIRECT_ROUTE".equals(row.get("nativeMcpType")))return;
  String target=Objects.toString(row.get("physicalName"),""),state="UNKNOWN";
  if(plugins!=null)try{
   state=NativeGrantEffectiveView.effective("app-"+"0".repeat(32),target,Objects.toString(row.get("uid"),""),Objects.toString(row.get("kind"),""),List.copyOf(physical.values()),plugins);
   if("MODEL".equals(row.get("type"))&&target.startsWith("ai-route-")&&target.endsWith(".internal")){
    String fallback=target.substring(0,target.length()-".internal".length())+".fallback.internal";
    if(physical.containsKey(fallback)&&!GatewayNativeProjection.auth(target,List.of(),List.of(),plugins).equals(GatewayNativeProjection.auth(fallback,List.of(),List.of(),plugins)))state="UNKNOWN";
   }
  }catch(RuntimeException ignored){state="UNKNOWN";}
  String access=Set.of("ALLOWED","DENIED").contains(state)?"RESTRICTED":"UNRESTRICTED".equals(state)?"UNRESTRICTED":"UNKNOWN";
  row.put("applicationAuthState",access);row.put("applicationAuthEnabled","RESTRICTED".equals(access));row.put("configurationEditBlocked",plugins==null||!NativeScopedAuthGuard.canEditSdk(plugins));
 }
 static List<Map<String,Object>> readMcpPages(java.util.function.IntFunction<Map<String,Object>> read){
  var result=new ArrayList<Map<String,Object>>();var names=new HashSet<String>();
  for(int page=1;page<=1000;page++){
   var document=read.apply(page);var batch=GatewayResourceDirectory.rows(document);
   for(var item:batch){String name=Objects.toString(item.get("name"),"");if(name.isBlank()||!names.add(name))throw new ApiException(409,"CATALOG_CHANGED","服务目录正在变化，请刷新后重试");result.add(item);}
   Object rawTotal=document.get("total");if(rawTotal instanceof Number total&&result.size()>=total.longValue())return result;
   if(batch.isEmpty()||batch.size()<100){if(rawTotal instanceof Number total&&result.size()<total.longValue())throw new ApiException(503,"CATALOG_INCOMPLETE","服务目录读取不完整，请重试");return result;}
  }
  throw new ApiException(503,"CATALOG_TOO_LARGE","服务目录超过读取上限");
 }
 static void addLive(List<Map<String,Object>> result,String type,Map<String,Object> raw,Map<String,Map<String,Object>> physical){
  String name=Objects.toString(raw.get("name"),"");
  if(name.isBlank()||Boolean.TRUE.equals(raw.get("platformManaged")))return;
  if(GatewayResourceDirectory.internal(name)&&!(type.equals("MCP")&&"MCP".equals(NativeDirectoryIdentity.ingressType(name))))return;
  String physicalName=NativeDirectoryIdentity.ingressName(type,name);
  var ingress=physical.getOrDefault(physicalName,Map.of());
  var meta=GatewayInventory.map(ingress.get("metadata"));
  if(GatewayInventory.map(meta.get("labels")).containsKey("platform.ciic.com/capability"))return;
  var row=new LinkedHashMap<String,Object>();row.put("name",name);row.put("type",type);row.put("physicalName",physicalName);
  row.put("uid",meta.getOrDefault("uid",""));row.put("createdAt",meta.getOrDefault("creationTimestamp",Instant.EPOCH.toString()));
  var auth=GatewayInventory.map(raw.get(type.equals("MCP")?"consumerAuthInfo":"authConfig"));
  row.put("applicationAuthEnabled",Boolean.TRUE.equals(auth.get(type.equals("MCP")?"enable":"enabled"))&&(!type.equals("HTTP")||GatewayConsoleOperations.strings(auth.get("allowedCredentialTypes")).contains("key-auth")));
  row.put("configurationVersion",raw.getOrDefault("version",""));
  row.put("kind",type.equals("MODEL")?"ai-routes":type.equals("MCP")?"mcp-servers":"routes");
  if(type.equals("MCP")){
   row.put("nativeMcpType",Objects.toString(raw.get("type"),""));
   var connection=NativeMcpConnection.read(raw,ingress,physicalName);
   row.put("nativeMcpConnection",connection.kind().name());row.put("nativeMcpEntry",connection.entry());
   if(NativeMcpConnection.needsLegacyDetail(raw,ingress,physicalName))
    row.put("nativeMcpDetailVersion",Objects.toString(meta.get("resourceVersion"),""));
  }
  Object predicate=raw.get(type.equals("MODEL")?"pathPredicate":"path");
  if(type.equals("MCP"))predicate=Map.of("matchValue",row.get("nativeMcpEntry"));
  var path=GatewayInventory.map(predicate);row.put("paths",List.of(Map.of("path",path.getOrDefault("matchValue",""),"pathType",path.getOrDefault("matchType",""))));
  row.put("domains",GatewayConsoleOperations.strings(raw.get("domains")));row.put("methods",GatewayConsoleOperations.strings(raw.get("methods")));
  if(type.equals("MODEL")&&raw.get("modelPredicates") instanceof List<?> list)row.put("modelPredicates",list.stream().map(GatewayInventory::map).map(x->Map.of("matchType",x.getOrDefault("matchType",""),"matchValue",x.getOrDefault("matchValue",""))).toList());
  result.add(row);
 }

 /** Read at most one exact legacy detail, only from the selected and visible current interface.
  * Any unavailable or replaced route keeps the safe "unconfirmed" view rather than guessing. */
 private void resolveLegacyMcp(Map<String,Object> raw,Map<String,Object> view){
  String version=Objects.toString(raw.get("nativeMcpDetailVersion"),"");
  if(version.isBlank())return;
  String name=Objects.toString(raw.get("name"),""),physical=Objects.toString(raw.get("physicalName"),"");
  if(name.length()>253||!Arrays.stream(name.split("\\.",-1)).allMatch(NativeGatewayConnection::dns)
     ||!physical.equals("mcp-server-"+name+".internal"))return;
  try{
   var detail=GatewayInventory.map(nativeApi.call("GET","/v1/mcpServer/"+name,null).document().get("data"));
   var current=inventory.get(inventory.connection.ingress()+physical,true);
   var connection=NativeMcpConnection.verifiedLegacyDetail(detail,current,name,physical,
    Objects.toString(raw.get("uid"),""),version);
   if(connection.kind()==NativeMcpConnection.Kind.LEGACY_SSE){
    view.put("nativeMcpConnection",connection.kind().name());view.put("nativeMcpEntry",connection.entry());
   }
  }catch(InterruptedException e){Thread.currentThread().interrupt();}catch(Exception ignored){ /* No address without verification. */ }
 }

 List<Map<String,Object>> nativeEntries(String actor){return nativeEntries(actor,null);}

 private List<Map<String,Object>> nativeEntries(String actor,String connectionId){
  boolean admin=catalog.access.isAdmin(actor);
  var linked=legacyLinks();
  var result=new ArrayList<Map<String,Object>>();var found=new HashSet<String>();
  for(var raw:live()){
   var link=linked.getOrDefault(raw.get("physicalName"),Map.of());
   if(!link.isEmpty())found.add(link.get("id").toString());
   if(!NativeDirectoryIdentity.mayInspectLink(actor,admin,link,liveState(raw,link)))continue;
   var view=project(raw,link,admin);
   if(Objects.equals(connectionId,view.get("capabilityId"))&&"CONNECTED".equals(view.get("availabilityState")))
    resolveLegacyMcp(raw,view);
   result.add(view);
  }
  // Keep removed/replaced linked resources visible to their administrators without showing them as available.
  for(var link:linked.values())if(!found.contains(link.get("id"))&&(admin||actor.equals(link.get("owner_id")))){
   var raw=new LinkedHashMap<String,Object>();raw.put("name",link.get("route_name"));raw.put("type",link.get("capability_type"));raw.put("paths",List.of());raw.put("missing",true);
   result.add(project(raw,link,admin));
  }
  return result;
 }
 private Map<String,Map<String,Object>> legacyLinks(){
  var result=new LinkedHashMap<String,Map<String,Object>>();
  for(var link:catalog.db.queryForList("SELECT * FROM gateway_catalog_link"))result.put(link.get("route_name").toString(),link);
  return result;
 }
 static String liveState(Map<String,Object> raw,Map<String,Object> link){
  return NativeDirectoryIdentity.state(Objects.toString(raw.get("physicalName"),""),Objects.toString(raw.get("type"),""),
      Objects.toString(raw.get("uid"),""),Boolean.TRUE.equals(raw.get("missing")),link);
 }
 Map<String,Object> project(Map<String,Object> raw,Map<String,Object> link,boolean admin){
  String id=link.isEmpty()?"nativecap_"+catalog.vault.fingerprint(raw.get("kind")+":"+raw.get("name")+":"+raw.getOrDefault("uid","")).substring(0,32):link.get("id").toString();
  String state=liveState(raw,link);boolean connected="CONNECTED".equals(state);
  var result=new LinkedHashMap<String,Object>();
  result.put("capabilityId",id);result.put("name",nativeDisplayName(raw,link));
  result.put("type",link.getOrDefault("capability_type",raw.get("type")));result.put("visibility",link.getOrDefault("visibility","PLATFORM"));
  result.put("ownerId",link.getOrDefault("owner_id",""));result.put("ownerName","平台管理员");result.put("ownerRole","PLATFORM_ADMIN");
  result.put("status",state.equals("CONNECTED")?"PUBLISHED":"OFFLINE");result.put("healthState",state.equals("CONNECTED")?"NOT_CHECKED":state.equals("MISSING")?"UNAVAILABLE":"NEEDS_REVIEW");
  boolean canApply=nativeApplicationRequestAvailable(nativeRequestsEnabled,sharedNativeAuth,nativeModelRequestsEnabled,nativeMcpRequestsEnabled,raw,state);
  result.put("availabilityState",state);result.put("canManage",admin);result.put("canApply",canApply);result.put("canTrial",false);
  result.put("trialSupported","CONNECTED".equals(state)&&supportsNativeTrial(raw));
  result.put("canEditConfiguration",admin&&connected&&!Boolean.TRUE.equals(raw.get("configurationEditBlocked")));
  result.put("administratorAccessListing",connected&&admin);
  result.put("grantManagementEnabled",connected&&nativeRequestsEnabled&&sharedNativeAuth&&nativeGrantTypeSupported(nativeModelRequestsEnabled,nativeMcpRequestsEnabled,raw));
  result.put("grantValiditySupported",canApply&&!catalog.existingGrantValidityPluginUrl.isBlank());
  boolean unknown=!connected||"UNKNOWN".equals(raw.get("applicationAuthState"));
  result.put("managementMode","EDIT_CONFIGURATION");result.put("accessMode",unknown?"ACCESS_REVIEW":canApply?"APPLICATION_KEY":"EXISTING_CREDENTIAL");
  result.put("accessSummary",switch(state){
   case "MISSING" -> "原关联网关资源已不存在，旧关联不会自动恢复。";
   case "REPLACED" -> "网关出现了同名的新资源。它不是原关联对象，不会继承旧关联或授权。";
   case "TYPE_MISMATCH" -> "网关资源类型和旧关联不一致，无法使用旧关联编辑、授权或试用。";
   case "IDENTITY_UNAVAILABLE" -> "暂时无法确认网关资源身份，请刷新后重新核对。";
   default -> unknown?"访问权限暂无法确认，请联系平台管理员核实。":canApply?"为应用申请接口授权后，使用应用Key调用":"使用管理员分配的调用凭据；如需开通或变更权限，请联系平台管理员";
  });
  result.put("createdAt",link.containsKey("created_at")?pages.instant(link.get("created_at")).toString():raw.getOrDefault("createdAt",Instant.EPOCH.toString()));
  for(String field:List.of("paths","domains","methods"))result.put(field,connected?raw.getOrDefault(field,List.of()):List.of());
  result.put("endpointBaseUrl",inventory.publicUrl);
  if(connected&&"MCP".equals(raw.get("type")))for(String field:List.of("nativeMcpConnection","nativeMcpEntry"))
   if(raw.containsKey(field))result.put(field,raw.get(field));
  if(connected&&raw.containsKey("modelPredicates"))result.put("modelPredicates",raw.get("modelPredicates"));
  if(admin&&connected){var ref=new LinkedHashMap<String,Object>();ref.put("name",raw.get("name"));ref.put("kind",raw.get("kind"));ref.put("type",raw.get("type"));if(!Objects.toString(raw.get("uid"),"").isBlank())ref.put("pluginTarget",raw.get("physicalName"));result.put("configurationResource",ref);}
  return result;
 }
 static boolean supportsNativeTrial(Map<String,Object> raw){
  var methods=GatewayConsoleOperations.strings(raw.get("methods"));
  return ("HTTP".equals(raw.get("type"))||"MODEL".equals(raw.get("type"))||"MCP".equals(raw.get("type"))&&nativeStreamable(raw))
   &&(methods.isEmpty()||methods.contains("POST"))&&raw.get("paths") instanceof List<?> paths&&paths.size()==1
   &&GatewayInventory.map(paths.getFirst()).get("path") instanceof String path&&path.startsWith("/");
 }
 static boolean nativeApplicationRequestAvailable(boolean enabled,boolean shared,boolean modelEnabled,boolean mcpEnabled,Map<String,Object> raw,String state){
  return enabled&&shared&&"CONNECTED".equals(state)&&nativeGrantTypeSupported(modelEnabled,mcpEnabled,raw)&&Boolean.TRUE.equals(raw.get("applicationAuthEnabled"))&&!Objects.toString(raw.get("uid"),"").isBlank()&&raw.get("paths") instanceof List<?> paths&&paths.size()==1;
 }
 static boolean nativeGrantTypeSupported(boolean modelEnabled,boolean mcpEnabled,Map<String,Object> raw){
  return "HTTP".equals(raw.get("type"))||modelEnabled&&"MODEL".equals(raw.get("type"))
   ||mcpEnabled&&"MCP".equals(raw.get("type"))&&"DIRECT_ROUTE".equals(raw.get("nativeMcpType"))&&nativeStreamable(raw);
 }
 static boolean nativeId(String id){return id!=null&&(id.startsWith("nativecap_")||id.startsWith("gatewaycap-"));}
 static String nativeDisplayName(Map<String,Object> raw,Map<String,Object> link){return displayName(Objects.toString(raw.getOrDefault("name",link.getOrDefault("route_name","")),""));}
 static String displayName(String name){return name.replaceFirst("（已有网关(?:接口|模型|能力|服务)）$","");}
 static boolean matches(Map<String,Object> item,Map<String,String> q){
  if("managed".equals(q.get("view"))&&!Boolean.TRUE.equals(item.get("canManage")))return false;
  for(String k:List.of("status","visibility"))if(q.containsKey(k)&&!q.get(k).equals(item.get(k)))return false;
  String type=q.get("type"),actualType=Objects.toString(item.get("type"),"");
  if(type!=null&&!("HTTP_FAMILY".equals(type)?Set.of("HTTP","OCR","WORKFLOW").contains(actualType):type.equals(actualType)))return false;
  if(q.containsKey("purpose")&&!q.get("purpose").equals(legacyPurpose(actualType)))return false;
  return !q.containsKey("q")||item.get("name").toString().toLowerCase(Locale.ROOT).contains(q.get("q").toLowerCase(Locale.ROOT));
 }
 static String legacyPurpose(Object type){
  return "MODEL".equals(type)?"CHAT":"MCP".equals(type)?"TOOLS":"BUSINESS";
 }
 static PagedQueries.Position position(Map<String,Object> item){return new PagedQueries.Position(Instant.parse(item.get("createdAt").toString()),item.get("capabilityId").toString());}
 static boolean after(Map<String,Object> item,PagedQueries.Position last){if(last==null)return true;var p=position(item);return p.time().isBefore(last.time())||p.time().equals(last.time())&&p.id().compareTo(last.id())<0;}
 static final Comparator<Map<String,Object>> ORDER=Comparator.<Map<String,Object>,Instant>comparing(x->position(x).time()).thenComparing(x->position(x).id()).reversed();
}
