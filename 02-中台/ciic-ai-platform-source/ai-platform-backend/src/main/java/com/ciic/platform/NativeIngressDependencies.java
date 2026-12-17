package com.ciic.platform;

import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Read-only dependency evidence for a selected plain Ingress. Never grants import or publish permission. */
@Service
final class NativeIngressDependencies {
 private static final Pattern DIRECT=Pattern.compile("([a-z0-9][a-z0-9.-]{0,62})\\.(dns|static):([1-9][0-9]{0,4})");
 private final GatewayInventory inventory;
 private final CapabilityCatalog catalog;
 NativeIngressDependencies(GatewayInventory inventory,CapabilityCatalog catalog){this.inventory=inventory;this.catalog=catalog;}

 Map<String,Object> plugins(String actor,String name,String uid,String version){
  inventory.authorizeIngressRead(actor);
  return inventory.readIngress(()->{
   var connection=inventory.connection;
   var route=selected(name,uid,version);
   var first=plugins(route);
   var second=plugins(route);
   selected(name,uid,version);
   if(!first.members().equals(second.members())||!first.plugins().equals(second.plugins()))throw changed();
   return Map.of("identity",route.identity(),"plugins",second.plugins(),"catalogResourceVersion",second.version(),"readOnly",true);
  });
 }
 NativeIngressPluginBindings.Catalog plugins(Selected route)throws Exception{
  var connection=inventory.connection;
  var document=inventory.get(connection.wasm().replaceFirst("/$",""));
  return NativeIngressPluginBindings.inspect(document,connection.namespace,route.identity().get("name").toString(),
    route.hosts(),route.hostUncertain(),route.destination(),connection.authPlugin);
 }

 Map<String,Object> upstream(String actor,String name,String uid,String version){
  inventory.authorizeIngressRead(actor);
  return inventory.readIngress(()->{
   var route=selected(name,uid,version);
   var first=source(route);
   var rows=registrations(first.target().source());
   var second=source(route);
   var bindings=registrations(second.target().source());
   selected(name,uid,version);
   if(!first.equals(second)||!rows.equals(bindings))throw changed();
   var candidates=projectRegistrations(second.row(),second.link(),bindings);
   return Map.of("identity",route.identity(),"destination",route.destination(),"source",Map.of("name",second.target().source(),"type",second.target().type(),
    "bridgeName",inventory.connection.bridgeName,"bridgeUid",second.link().parentUid(),"bridgeResourceVersion",second.bridgeVersion(),"entryVersion",second.link().version()),
    "registrations",candidates,"readOnly",true);
  });
 }
 record Source(Target target,Map<String,Object> row,NativeRegistryLink link,String bridgeVersion){}
 Source source(Selected route)throws Exception{
  var connection=inventory.connection;
  var target=directTarget(route.resource(),connection.bridgeName);
  var bridge=readBridge();
  var row=bridge.row(target.source());
  if(row.isEmpty())throw new ApiException(409,"NATIVE_HTTP_SOURCE_MISSING","目标服务来源不在当前网关，请核对原生转发目标");
  if(!target.type().equals(row.get("type"))||!(row.get("port") instanceof Number port)||port.doubleValue()!=target.port())
   throw new ApiException(409,"NATIVE_HTTP_SOURCE_TARGET_MISMATCH","路由目标的发现方式或端口与当前原生服务来源不一致");
  String rv=Objects.toString(bridgeVersion(bridge),"");
  if(rv.isBlank())throw new ApiException(503,"NATIVE_HTTP_SOURCE_VERSION_UNAVAILABLE","无法读取原生服务来源版本，请稍后重新核对");
  return new Source(target,row,new NativeRegistryLink(connection.targetDigest(),bridge.uid(),NativeRegistryLink.SCOPE,
      NativeServiceSources.version(catalog.vault,connection.targetDigest(),bridge.uid(),row)),rv);
 }
 private NativeServiceSources.Snapshot readBridge()throws Exception{
  var connection=inventory.connection;
  return NativeServiceSources.snapshot(inventory.get(connection.bridge(),true),connection.bridgeName,connection.namespace);
 }
 private static Object bridgeVersion(NativeServiceSources.Snapshot value){return GatewayInventory.map(value.document().get("metadata")).get("resourceVersion");}
 List<Map<String,Object>> registrations(String name){
  var rows=catalog.db.queryForList("""
    SELECT u.id,u.name,u.version,u.host,u.port,u.scheme,u.auth_mode,b.native_target_digest,b.native_parent_uid,
      b.native_entry_scope,b.native_entry_version,
      EXISTS (SELECT 1 FROM upstream_service_key_change k WHERE k.upstream_id=u.id AND k.phase IN ('INSTALLING','VERIFYING','REVERTING')) AS key_busy
    FROM gateway_upstream_source b JOIN upstream u ON u.id=b.upstream_id
    WHERE b.source_name=? AND b.native_service_name IS NULL AND b.ai_provider IS NULL
      AND NOT EXISTS (SELECT 1 FROM upstream_retirement r WHERE r.upstream_id=u.id)
    ORDER BY u.id LIMIT 101
    """,name);
  if(rows.size()>100)throw new ApiException(503,"NATIVE_HTTP_UPSTREAM_LIST_INCOMPLETE","已登记配置过多，不能完整核对");
  return rows;
 }
 static List<Map<String,Object>> projectRegistrations(Map<String,Object> nativeSource,NativeRegistryLink source,List<Map<String,Object>> rows){
  var expected=GatewayResourceDirectory.directRegistration(nativeSource,"原生目标",null,null);
  return rows.stream().map(row->{
   var state=NativeRegistryLink.state(row,source,true);
   String displayState=state.name();
   if(state==NativeRegistryLink.State.MATCHED){
    if(!(row.get("port") instanceof Number p)||!Objects.equals(expected.port(),p.intValue())||!Objects.equals(expected.host(),row.get("host"))||!Objects.equals(expected.scheme(),row.get("scheme")))
     displayState="ENDPOINT_MISMATCH";
    else if(Boolean.TRUE.equals(row.get("key_busy"))||row.get("key_busy") instanceof Number busy&&busy.intValue()!=0)displayState="KEY_CHANGE_IN_PROGRESS";
   }
   // An existing upstream credential can be acknowledged by mode only, not read or copied.
   return Map.of("upstreamId",row.get("id"),"name",row.get("name"),"version",row.get("version"),"authMode",row.get("auth_mode"),"state",displayState);
  }).toList();
 }

 record Target(String source,String type,int port){}
 static Target directTarget(Map<String,Object> route,String bridge){
  var spec=GatewayInventory.map(route.get("spec"));
  var annotations=GatewayInventory.map(GatewayInventory.map(route.get("metadata")).get("annotations"));
  if(!(annotations.get("higress.io/destination") instanceof String value)||spec.containsKey("defaultBackend"))throw unsupportedTarget();
  var matcher=DIRECT.matcher(value);
  if(!matcher.matches()||!NativeGatewayConnection.dns(matcher.group(1))||GatewayResourceDirectory.internalSource(matcher.group(1)))throw unsupportedTarget();
  var resource=Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",bridge));
  if(!(spec.get("rules") instanceof List<?> rules)||rules.isEmpty())throw unsupportedTarget();
  for(var raw:rules){
   var rule=GatewayInventory.map(raw);
   if(!(GatewayInventory.map(rule.get("http")).get("paths") instanceof List<?> paths)||paths.isEmpty())throw unsupportedTarget();
   for(var path:paths)if(!resource.equals(GatewayInventory.map(path).get("backend")))throw unsupportedTarget();
  }
  int port=Integer.parseInt(matcher.group(3));if(port>65535)throw unsupportedTarget();
  return new Target(matcher.group(1),matcher.group(2),port);
 }
 record Selected(Map<String,Object> resource,Map<String,Object> identity,Set<String> hosts,boolean hostUncertain,String destination){}
 Selected selected(String name,String uid,String version)throws Exception{
  NativeIngressPreview.requireName(name);
  if(uid==null||version==null)throw CapabilityModels.invalid("请先预览并选定原生路由的身份和版本");
  var connection=inventory.connection;
  var resource=inventory.get(connection.ingress()+name,true);
  var view=NativeIngressPreview.requireSelection(NativeIngressPreview.view(resource,connection.clusterId,connection.namespace,connection.ingressClass,name),uid,version);
  if("".equals(view.get("ingressClass")))throw new ApiException(409,"NATIVE_ROUTE_CLASS_UNVERIFIED","路由未显式声明所属网关类，无法核对依赖");
  var hosts=new HashSet<String>();boolean uncertain=false;
  var rules=GatewayInventory.map(resource.get("spec")).get("rules");
  if(rules instanceof List<?> list)for(var item:list){
   if(GatewayInventory.map(item).get("host") instanceof String host&&host.matches("[a-z0-9.-]+"))hosts.add(host);
   else uncertain=true;
  }
  return new Selected(resource,GatewayInventory.map(view.get("identity")),hosts,uncertain||hosts.isEmpty()||GatewayInventory.map(resource.get("spec")).containsKey("defaultBackend"),view.get("destination").toString());
 }
 static ApiException changed(){return new ApiException(409,"NATIVE_HTTP_DEPENDENCIES_CHANGED","核对期间网关或市场依赖发生变化，请重试；不使用之前的结果");}
 private static ApiException unsupportedTarget(){return new ApiException(409,"NATIVE_HTTP_TARGET_UNSUPPORTED","目前仅能核对原生 McpBridge 下明确端口的单一 DNS 或静态来源，未推断其他目标的市场上游");}
}
