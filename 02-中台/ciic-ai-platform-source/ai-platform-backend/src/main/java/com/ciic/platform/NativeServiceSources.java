package com.ciic.platform;

import java.util.*;

/** Market representation of one entry in Higress's shared, native discovery resource. */
final class NativeServiceSources {
 private static final Set<String> TYPES=Set.of("dns","static","nacos","nacos2","nacos3","consul","eureka","zookeeper");
 private static final Set<String> DIRECT=Set.of("name","type","domain","port","protocol","sni","proxyName");
 private static final Set<String> OPTIONS=Set.of("nacosNamespaceId","nacosNamespace","nacosGroups","nacosAddressServer","nacosRefreshInterval","nacosTimeout","consulDatacenter","consulNamespace","consulServiceTag","consulRefreshInterval","zkServicesPath","enableMCPServer","mcpServerBaseUrl","mcpServerExportDomains","enableScopeMcpServers","allowMcpServers");
 private final CapabilityNativeAdapter api;
 NativeServiceSources(CapabilityNativeAdapter api){this.api=api;}
 record Snapshot(Map<String,Object> document,String uid,List<Map<String,Object>> entries,Set<String> proxies){
  Map<String,Object> row(String name){return entries.stream().filter(row->name.equals(row.get("name"))).findFirst().orElse(Map.of());}
 }
 record Write(String parentUid,Map<String,Object> row){}
 Snapshot read(){return snapshot(api.request(api.connection.bridge(),"GET",null));}
 Snapshot snapshot(Map<String,Object> doc){return snapshot(doc,api.connection.bridgeName,api.connection.namespace);}
 static Snapshot snapshot(Map<String,Object> doc,String bridgeName,String namespace){
  if(doc==null)throw new ApiException(503,"NATIVE_REGISTRY_UNAVAILABLE","无法读取原生服务来源配置");
  var meta=GatewayInventory.map(doc.get("metadata"));
  if(!"networking.higress.io/v1".equals(doc.get("apiVersion"))||!"McpBridge".equals(doc.get("kind"))||
      !bridgeName.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))||
      meta.get("deletionTimestamp")!=null||
      !(meta.get("uid") instanceof String uid)||uid.isBlank()||!(meta.get("resourceVersion") instanceof String version)||version.isBlank()||
      !(doc.get("spec") instanceof Map<?,?>))throw shape();
  var spec=GatewayInventory.map(doc.get("spec"));
  var entries=entries(spec.get("registries"));
  var proxies=entries(spec.get("proxies"));
  var names=new HashSet<String>();
  for(var proxy:proxies)names.add(proxy.get("name").toString());
  return new Snapshot(doc,uid,entries,Set.copyOf(names));
 }
 private static List<Map<String,Object>> entries(Object value){
  if(value==null)return List.of();
  if(!(value instanceof List<?> list))throw shape();
  var names=new HashSet<String>();var items=new ArrayList<Map<String,Object>>();
  for(var valueItem:list){
   if(!(valueItem instanceof Map<?,?> row)||!(row.get("name") instanceof String name)||name.isBlank()||!names.add(name))throw shape();
   items.add(GatewayInventory.map(row));
  }
  return List.copyOf(items);
 }
 private static ApiException shape(){return new ApiException(503,"NATIVE_SOURCE_SHAPE_CHANGED","原生服务来源配置格式或身份发生变化");}
 String target(){return api.connection.targetDigest();}
 String version(String uid,Map<String,Object> row){
  return version(api.catalog.vault,target(),uid,row);
 }
 static String version(KeyVault vault,String target,String uid,Map<String,Object> row){
  return ConfigurationVersion.of(vault,List.of(target,uid,NativeRegistryLink.SCOPE,row));
 }
 Map<String,Object> project(Snapshot snapshot,Map<String,Object> row){
  var fields=new LinkedHashMap<String,Object>();
  for(String key:DIRECT)if(row.containsKey(key))fields.put(key,row.get(key));
  var props=new LinkedHashMap<String,Object>();
  for(String key:OPTIONS)if(row.containsKey(key))props.put(key,row.get(key));
  fields.put("properties",props);
  if(row.get("vport") instanceof Map<?,?> value){var out=new LinkedHashMap<>(GatewayInventory.map(value));if(out.containsKey("default"))out.put("defaultValue",out.remove("default"));fields.put("vport",out);}
  if(registeredCredential(row))fields.put("authN",Map.of("enabled",true));
  fields.put("version",version(snapshot.uid(),row));
  return fields;
 }
 static boolean registeredCredential(Map<String,Object> row){return row.containsKey("authSecretName")||row.containsKey("nacosSecretKey")||row.containsKey("nacosAccessKey");}
 Map<String,Object> prepare(Snapshot snapshot,String name,Map<String,Object> submitted){
  var before=snapshot.row(name);
  var view=before.isEmpty()?Map.<String,Object>of():project(snapshot,before);
  var next=new LinkedHashMap<>(before);
  for(String key:submitted.keySet())if(!DIRECT.contains(key)&&!Set.of("properties","authN","vport","version").contains(key))throw CapabilityModels.invalid("来源配置包含不支持的字段");
  for(String key:DIRECT)if(submitted.containsKey(key))set(next,key,submitted.get(key));
  if(!(next.get("type") instanceof String type)||!TYPES.contains(type)||!name.equals(next.get("name")))throw CapabilityModels.invalid("服务发现方式或标识无效");
  if(!(next.get("domain") instanceof String domain)||domain.isBlank())throw CapabilityModels.invalid("请填写服务来源地址");
  if(!(next.get("port") instanceof Number port)||port.doubleValue()!=port.intValue()||port.intValue()<1||port.intValue()>65535)throw CapabilityModels.invalid("服务端口须为1至65535的整数");
  for(String field:List.of("protocol","sni","proxyName"))if(next.containsKey(field)&&!(next.get(field) instanceof String))throw CapabilityModels.invalid("来源连接参数类型不正确");
  if(!Objects.equals(before.get("proxyName"),next.get("proxyName"))&&next.get("proxyName") instanceof String proxy&&!snapshot.proxies().contains(proxy))
   throw new ApiException(409,"SOURCE_PROXY_MISSING","所选出站代理已经不存在，请刷新后重新选择");
  if(submitted.containsKey("properties")){
   if(!(submitted.get("properties") instanceof Map<?,?> input))throw CapabilityModels.invalid("来源发现参数应为对象");
   for(var entry:input.entrySet()){
    String field=entry.getKey().toString();if(!OPTIONS.contains(field))throw CapabilityModels.invalid("来源配置包含不支持的发现参数");
    set(next,field,entry.getValue());
   }
  }
  if(submitted.containsKey("vport")){
   if(submitted.get("vport")==null)next.remove("vport");
   else {
    if(!(submitted.get("vport") instanceof Map<?,?> input)||!Set.of("defaultValue","services").containsAll(input.keySet()))throw CapabilityModels.invalid("服务端口覆盖配置无效");
    var vport=new LinkedHashMap<>(GatewayInventory.map(before.get("vport")));
    if(input.containsKey("defaultValue"))set(vport,"default",input.get("defaultValue"));
    if(input.containsKey("services"))set(vport,"services",input.get("services"));
    if(vport.isEmpty())next.remove("vport");else next.put("vport",vport);
   }
  }
  if(submitted.containsKey("authN")){
   if(!(submitted.get("authN") instanceof Map<?,?> auth))throw CapabilityModels.invalid("注册中心认证配置无效");
   var recorded=GatewayInventory.map(view.get("authN"));
   if(!auth.equals(recorded)&&!(auth.equals(Map.of("enabled",false))&&recorded.isEmpty()))
    throw new ApiException(409,"NATIVE_SOURCE_CREDENTIAL_EDIT_UNAVAILABLE","注册中心凭据尚未迁移到市场，请勿在此提交凭据；原有认证保持不变");
  }
  return next;
 }
 private static void set(Map<String,Object> map,String key,Object value){if(value==null||"".equals(value))map.remove(key);else map.put(key,value);}
 Write write(Snapshot before,String name,Map<String,Object> replacement){
  var old=before.row(name);
  if(old.equals(replacement))return new Write(before.uid(),old);
  var next=api.copy(before.document());var list=new ArrayList<>(before.entries());
  if(old.isEmpty())list.add(replacement);else if(replacement.isEmpty())list.remove(old);else list.set(list.indexOf(old),replacement);
  GatewayInventory.map(next.get("spec")).put("registries",list);
  // Use the original resourceVersion, not one refreshed after checking the entry and proxy reference.
  var persisted=snapshot(api.request(api.connection.bridge(),"PUT",next));
  if(!before.uid().equals(persisted.uid())||!version(before.uid(),replacement).equals(version(persisted.uid(),persisted.row(name))))
   throw new ApiException(503,"NATIVE_SOURCE_NOT_CONFIRMED","原生服务来源写入结果尚未确认，请检查实际配置");
  return new Write(persisted.uid(),persisted.row(name));
 }
 void restore(String name,Write written,Map<String,Object> previous){
  var actual=read();
  if(!written.parentUid().equals(actual.uid())||!version(actual.uid(),written.row()).equals(version(actual.uid(),actual.row(name))))
   throw new ApiException(409,"NATIVE_DRIFT","服务来源已经发生变化，不能覆盖管理员的配置");
  write(actual,name,previous);
 }
}
