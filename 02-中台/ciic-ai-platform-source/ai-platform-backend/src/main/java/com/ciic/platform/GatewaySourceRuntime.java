package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Higress is authoritative. Last-observed source records are recovery/publication hints, never the live directory. */
final class GatewaySourceRuntime {
 static String upstreamKey(String id){return "upstream:"+id;}
 static String deploymentKey(String iface,String deployment){return "deployment:"+iface+":"+deployment;}
 static String sourceName(CapabilityCatalog c,String id){
  String linked=linkedSource(c,id);
  return linked==null?"platform-upstream-"+id.replace("-",""):linked;
 }
 static String linkedSource(CapabilityCatalog c,String id){
  var rows=c.db.queryForList("SELECT source_name FROM gateway_upstream_source WHERE upstream_id=?",String.class,id);
  return rows.isEmpty()?null:rows.getFirst();
 }
 static Map<String,Object> binding(CapabilityCatalog catalog,String id){return binding(catalog,id,false);}
 static Map<String,Object> binding(CapabilityCatalog catalog,String id,boolean lock){
  var rows=catalog.db.queryForList("SELECT source_name,native_service_name,ai_provider,ai_address_mode,native_target_digest,native_parent_uid,native_entry_scope,native_entry_version FROM gateway_upstream_source WHERE upstream_id=?"+(lock?" FOR SHARE":""),id);
  return rows.isEmpty()?Map.of():rows.getFirst();
 }
 static boolean direct(Map<String,Object> source){return "dns".equals(source.get("type"))||"static".equals(source.get("type"));}
 static String address(Map<String,Object> source){return "static".equals(source.get("type"))?source.get("name")+".static":Objects.toString(source.get("domain"),"");}
 static String destination(CapabilityCatalog c,String id,Map<String,Object> upstream){
  if(upstream.get("native_service_name") instanceof String service)return service+":"+upstream.get("port");
  return sourceName(c,id)+"."+upstream.getOrDefault("discovery_type","dns")+":"+upstream.get("port");
 }
 static Optional<String> httpsVirtualHost(Map<String,Object> upstream){
  if(!"HTTPS".equals(upstream.get("scheme"))||upstream.containsKey("native_service_name")
     ||!"dns".equals(upstream.getOrDefault("discovery_type","dns")))return Optional.empty();
  String host=Objects.toString(upstream.get("host"),"");
  return host.length()<=253&&host.matches("(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?")
    ?Optional.of(host):Optional.empty();
 }
 static String key(CapabilityNativeAdapter n,String name){
  if(name.startsWith("platform-upstream-")){
   var ids=n.catalog.db.queryForList("SELECT id FROM upstream WHERE CONCAT('platform-upstream-',REPLACE(id,'-',''))=?",String.class,name);
   if(!ids.isEmpty())return upstreamKey(ids.getFirst());
  }
  if(name.startsWith("platform-ai-")){
   var rows=n.catalog.db.queryForList("SELECT r.id,r.snapshot_json FROM capability_revision r JOIN capability c ON c.id=r.capability_id WHERE c.status<>'ARCHIVED' ORDER BY r.created_at DESC LIMIT 2001");
   if(rows.size()>2000)throw new ApiException(503,"SOURCE_LOOKUP_TOO_LARGE","来源关联数量超过本期上限");
   for(var row:rows)for(var i:decode(row.get("snapshot_json").toString()).interfaces())if(i.aiRouting()!=null)for(var d:i.aiRouting().deployments())if(AiCallDeployment.service(row.get("id").toString(),i.interfaceId(),d.deploymentId()).equals(name))return deploymentKey(i.interfaceId(),d.deploymentId());
  }
  var mapped=n.catalog.db.queryForList("SELECT upstream_id FROM gateway_upstream_source WHERE source_name=? AND native_service_name IS NULL ORDER BY created_at LIMIT 1",name);
  if(!mapped.isEmpty())return upstreamKey(mapped.getFirst().get("upstream_id").toString());
  return "source:"+name;
 }
 static Map<String,Object> saved(CapabilityCatalog c,String key){return saved(c.db,c.vault,key);}
 static Map<String,Object> saved(org.springframework.jdbc.core.JdbcTemplate db,KeyVault vault,String key){
  var rows=db.queryForList("SELECT encrypted_configuration FROM gateway_source_runtime WHERE resource_key=?",key);
  return rows.isEmpty()?Map.of():GatewayInventory.map(ConsoleRouteOptions.decodeObject(vault.decrypt(rows.getFirst().get("encrypted_configuration").toString(),key)));
 }
 static void save(CapabilityNativeAdapter n,String actor,String name,Map<String,Object> registry){
  String key=key(n,name);var value=new LinkedHashMap<>(registry);
  if(key.startsWith("deployment:"))for(var row:n.catalog.db.queryForList("SELECT r.id,r.snapshot_json FROM capability_revision r JOIN capability c ON c.id=r.capability_id WHERE c.status<>'ARCHIVED' ORDER BY r.created_at DESC LIMIT 2000"))for(var i:decode(row.get("snapshot_json").toString()).interfaces())if(i.aiRouting()!=null)for(var d:i.aiRouting().deployments())if(AiCallDeployment.service(row.get("id").toString(),i.interfaceId(),d.deploymentId()).equals(name))value.putIfAbsent("_platform_definition_id",d.upstreamId());
  n.catalog.db.update("INSERT INTO gateway_source_runtime(resource_key,source_name,encrypted_configuration,updated_by) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE source_name=VALUES(source_name),encrypted_configuration=VALUES(encrypted_configuration),updated_by=VALUES(updated_by)",key,name,n.catalog.vault.encrypt(encode(value),key),actor);
 }
 static boolean applies(Map<String,Object> value,String id){return !value.isEmpty()&&(!value.containsKey("_platform_definition_id")||id.equals(value.get("_platform_definition_id")));}
 static Map<String,Object> upstream(CapabilityNativeAdapter n,String id){return upstream(n,id,null,null);}
 static Map<String,Object> upstream(CapabilityNativeAdapter n,String id,String iface,String deployment){
  var row=new LinkedHashMap<>(n.catalog.db.queryForMap("SELECT * FROM upstream WHERE id=?",id));
  var binding=binding(n.catalog,id);
  if(binding.get("native_service_name") instanceof String service){
   if(deployment!=null)throw new ApiException(422,"AI_POOL_SOURCE_UNSUPPORTED","模型池要求可独立映射模型的固定地址或域名服务");
   int port=((Number)row.get("port")).intValue();
   var actual=builtIn(binding,"."+n.connection.namespace+".svc.cluster.local")
    ?GatewayDiscoveredServices.require(new GatewayInventory(n.connection,null),service,port)
    :GatewayDiscoveredServices.requireExternal(n.connection,linkedActual(n,binding),service,port);
   if(!row.get("scheme").equals(actual.get("protocol")))throw new ApiException(409,"DISCOVERED_SERVICE_PROTOCOL_CHANGED","发现的服务协议已变化，请重新登记");
   row.put("native_service_name",service);
   return row;
  }
  var source=saved(n.catalog,upstreamKey(id));
  String linked=(String)binding.get("source_name");
  if(linked!=null)source=linkedActual(n,binding);
  else{var live=lookup(n,sourceName(n.catalog,id));if(!live.isEmpty())source=live;}
  if(iface!=null&&!(linked!=null&&"static".equals(source.get("type")))){var override=saved(n.catalog,deploymentKey(iface,deployment));if(applies(override,id))source=override;String current=deploymentSource(n,id,iface,deployment);if(current!=null){var live=lookup(n,current);if(!live.isEmpty())source=live;}}
  if(!source.isEmpty()){
   if(!direct(source))throw new ApiException(409,"UPSTREAM_DISCOVERY_CHANGED","此来源需要先选择发现的服务，请重新选择适用的服务资源");
   if(binding.get("ai_provider")!=null){
    String protocol=Objects.toString(source.get("protocol"),row.get("scheme").toString()).toUpperCase(Locale.ROOT);
    if(!"dns".equals(source.get("type"))||!Objects.equals(row.get("host"),address(source))
        ||!(source.get("port") instanceof Number port)||port.intValue()!=((Number)row.get("port")).intValue()
        ||!row.get("scheme").equals(protocol))
     throw new ApiException(409,"AI_PROVIDER_SOURCE_CHANGED","AI 服务提供者的网关地址已变化，请核对登记配置");
    row.put("ai_address_mode",binding.get("ai_address_mode"));
   }
   row.put("discovery_type",source.get("type"));row.put("host",address(source));row.put("port",source.get("port"));if(source.get("protocol") instanceof String protocol&&!protocol.isBlank())row.put("scheme",protocol.toUpperCase(Locale.ROOT));
  }
  return row;
 }
 static Map<String,Object> linkedActual(CapabilityNativeAdapter n,Map<String,Object> binding){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return actual(n,binding.get("source_name").toString());
  var sources=new NativeServiceSources(n);
  return NativeRegistryLink.require(sources,linkedSnapshot(n,sources),binding);
 }
 private static NativeServiceSources.Snapshot linkedSnapshot(CapabilityNativeAdapter n,NativeServiceSources sources){
  var raw=n.request(n.bridge,"GET",null);
  if(raw==null)throw NativeRegistryLink.conflict(NativeRegistryLink.State.MISSING);
  return sources.snapshot(raw);
 }
 static void verifyPublicationLinks(CapabilityNativeAdapter n,Snapshot candidate,Runnable lease){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return;
  var ids=new LinkedHashSet<String>();
  for(var iface:candidate.interfaces())ids.addAll(upstreamIds(iface));
  var sources=new NativeServiceSources(n);
  NativeServiceSources.Snapshot live=null;
  String suffix="."+n.connection.namespace+".svc.cluster.local";
  for(String id:ids){
   var binding=binding(n.catalog,id);
   if(binding.isEmpty()||builtIn(binding,suffix))continue;
   if(live==null){lease.run();live=linkedSnapshot(n,sources);}
   NativeRegistryLink.require(sources,live,binding);
  }
 }
 static Map<String,Object> actual(CapabilityNativeAdapter n,String name){
  var value=lookup(n,name);if(!value.isEmpty())return value;
  throw new ApiException(409,"UPSTREAM_SOURCE_MISSING","所选共享网关来源已经不存在，请刷新后重新选择");
 }
 static Map<String,Object> lookup(CapabilityNativeAdapter n,String name){
  for(var raw:registries(n)){
   var row=GatewayInventory.map(raw);
   if(name.equals(row.get("name")))return row;
  }
  return Map.of();
 }
 private static List<?> registries(CapabilityNativeAdapter n){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return List.of();
  var bridge=n.request(n.bridge,"GET",null);
  return bridge==null?List.of():(List<?>)GatewayInventory.map(bridge.get("spec")).getOrDefault("registries",List.of());
 }
 private static boolean builtIn(Map<String,Object> binding,String suffix){
  return "default".equals(binding.get("source_name"))&&binding.get("native_service_name") instanceof String service&&service.endsWith(suffix);
 }
 record Selection(String target,String uid,Map<String,String> versions,String kubernetesSuffix){
  NativeRegistryLink.State state(Map<String,Object> binding){
   if(builtIn(binding,kubernetesSuffix))return NativeRegistryLink.State.MATCHED;
   String version=versions.get(binding.get("source_name"));
   if(uid==null)return NativeRegistryLink.State.MISSING;
   return NativeRegistryLink.state(binding,new NativeRegistryLink(target,uid,NativeRegistryLink.SCOPE,version==null?"":version),version!=null);
  }
 }
 static Selection selectionSources(CapabilityNativeAdapter n){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return null;
  var sources=new NativeServiceSources(n);var raw=n.request(n.bridge,"GET",null);
  String suffix="."+n.connection.namespace+".svc.cluster.local";
  if(raw==null)return new Selection(sources.target(),null,Map.of(),suffix);
  var snapshot=sources.snapshot(raw);var items=new TreeMap<String,String>();
  for(var row:snapshot.entries())items.put(row.get("name").toString(),sources.version(snapshot.uid(),row));
  return new Selection(sources.target(),snapshot.uid(),Map.copyOf(items),suffix);
 }
 static String deploymentSource(CapabilityNativeAdapter n,String id,String iface,String deployment){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return null;
  for(var row:n.catalog.db.queryForList("SELECT r.id,r.snapshot_json FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id WHERE c.status IN ('PUBLISHED','PUBLISHING','UNPUBLISHING')"))for(var i:decode(row.get("snapshot_json").toString()).interfaces())if(i.interfaceId().equals(iface)&&i.aiRouting()!=null)for(var d:i.aiRouting().deployments())if(d.deploymentId().equals(deployment)&&d.upstreamId().equals(id))return AiCallDeployment.service(row.get("id").toString(),iface,deployment);return null;
 }
 static Map<String,Object> registry(CapabilityNativeAdapter n,String id,String name,Map<String,Object> upstream,String iface,String deployment){
  Map<String,Object> value=saved(n.catalog,upstreamKey(id));
  String linked=linkedSource(n.catalog,id);
  if(iface!=null&&linked!=null&&"static".equals(upstream.get("discovery_type"))){
   var registry=new LinkedHashMap<>(linkedActual(n,binding(n.catalog,id)));
   registry.put("name",name);
   return registry;
  }
  if(iface!=null){var override=saved(n.catalog,deploymentKey(iface,deployment));if(applies(override,id))value=override;}
  var live=lookup(n,name);if(!live.isEmpty())value=live;
  else if(iface!=null){String current=deploymentSource(n,id,iface,deployment);if(current!=null){var previous=lookup(n,current);if(!previous.isEmpty())value=previous;}}
  if(value.isEmpty())return Map.of("name",name,"type","dns","domain",upstream.get("host"),"port",upstream.get("port"));
  var out=new LinkedHashMap<>(value);out.remove("_platform_definition_id");out.put("name",name);return out;
 }
 static Map<String,Object> view(CapabilityCatalog c,String id,Map<String,Object> view){return view(c.db,c.vault,id,view);}
 static Map<String,Object> view(org.springframework.jdbc.core.JdbcTemplate db,KeyVault vault,String id,Map<String,Object> view){
  var cfg=saved(db,vault,upstreamKey(id));
  if(cfg.isEmpty()){var linked=db.queryForList("SELECT r.resource_key,r.encrypted_configuration FROM gateway_source_runtime r JOIN gateway_upstream_source b ON b.source_name=r.source_name WHERE b.upstream_id=? AND b.native_service_name IS NULL ORDER BY r.updated_at DESC LIMIT 1",id);if(!linked.isEmpty()){var value=linked.getFirst();cfg=GatewayInventory.map(ConsoleRouteOptions.decodeObject(vault.decrypt(value.get("encrypted_configuration").toString(),value.get("resource_key").toString())));}}
  if(cfg.isEmpty())return view;
  var out=new LinkedHashMap<>(view);out.put("host",address(cfg));out.put("port",cfg.get("port"));if(cfg.get("protocol") instanceof String protocol&&!protocol.isBlank())out.put("scheme",protocol.toUpperCase(Locale.ROOT));out.put("configurationOrigin","GATEWAY_LAST_OBSERVED");return out;
 }
}
