package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Persistent runtime parameters, shared by both editors and the existing publisher. */
final class ConsolePluginRuntime {
 static final Set<String> FIELDS=Set.of("collector_cluster","collector_authority","mcp_session_link","request_context");
 final GatewayConsoleOperations ops;
 ConsolePluginRuntime(GatewayConsoleOperations ops){this.ops=ops;}
 static boolean supports(Map<String,Object> plugin){
  var spec=GatewayInventory.map(plugin.get("spec"));var cfg=GatewayInventory.map(spec.get("defaultConfig"));
  return ConsoleManagedPlugins.name(plugin).startsWith("platform-")&&cfg.containsKey("collector_cluster")&&cfg.containsKey("collector_authority");
 }
 static Map<String,Object> parameters(Map<String,Object> plugin){var result=new LinkedHashMap<String,Object>();var cfg=GatewayInventory.map(GatewayInventory.map(plugin.get("spec")).get("defaultConfig"));for(String key:FIELDS)if(cfg.containsKey(key))result.put(key,cfg.get(key));return result;}
 static void validate(Map<String,Object> values){
  if(!FIELDS.containsAll(values.keySet())||!values.containsKey("collector_cluster")||!values.containsKey("collector_authority"))throw invalid("请填写采集服务集群与请求主机名；身份及路由映射由平台维护");
  String cluster=Objects.toString(values.get("collector_cluster"),""),host=Objects.toString(values.get("collector_authority"),"");
  if(!cluster.matches("outbound\\|[1-9][0-9]{0,4}\\|\\|[A-Za-z0-9_.-]{1,253}")||Integer.parseInt(cluster.split("\\|",-1)[1])>65535)throw invalid("采集集群格式为outbound|端口||服务名，端口为1至65535");
  if(!host.matches("[A-Za-z0-9][A-Za-z0-9.:-]{0,252}"))throw invalid("采集请求主机名无效");
  for(String key:List.of("mcp_session_link","request_context"))if(values.containsKey(key)&&!(values.get(key) instanceof Boolean))throw invalid("采集开关必须为布尔值");
 }
 static void apply(Map<String,Object> target,Map<String,Object> values){
  var spec=GatewayInventory.map(target.get("spec"));var cfg=GatewayInventory.map(spec.get("defaultConfig"));cfg.putAll(values);
  if(spec.get("matchRules") instanceof List<?> rules)for(var raw:rules){var rule=GatewayInventory.map(raw);var config=GatewayInventory.map(rule.get("config"));if(config.containsKey("collector_cluster"))config.putAll(values);}
 }
 static Map<String,Object> preserve(CapabilityNativeAdapter n,Map<String,Object> target){
  if(target==null||!"WasmPlugin".equals(target.get("kind"))||!supports(target))return target;
  var rows=n.catalog.db.queryForList("SELECT configuration_json FROM plugin_runtime_configuration WHERE plugin_name=?",ConsoleManagedPlugins.name(target));
  if(!rows.isEmpty()){target=n.copy(target);var values=GatewayInventory.map(ConsoleRouteOptions.decodeObject(rows.getFirst().get("configuration_json").toString()));validate(values);apply(target,values);}return target;
 }
 Map<String,Object> decorate(Map<String,Object> plugin,String scope,Map<String,Object> instance){
  var result=new LinkedHashMap<>(instance);result.put("managementMode","CAPTURE_RUNTIME");result.put("editScope","GLOBAL");result.put("editNotice","公共采集参数在此编辑，保存后热更新当前插件；路由、签名和正文关联由平台自动维护。业务重新发布会保留运行参数。");
  if(!scope.equals("GLOBAL"))return result;
  result.put("readOnly",false);result.put("configurationFormat","platform-runtime-v1");
  var document=Map.of("runtime",parameters(plugin),"liveConfiguration",instance.get("configurations"));result.put("configurations",document);result.put("rawConfigurations",encode(document));return result;
 }
 Map<String,Object> write(String actor,Map<String,Object> plugin,Map<String,Object> input,String expected){
  ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","运行配置需要平台管理员权限");
  if(!Objects.equals(expected,input.get("version")))throw new ApiException(409,"VERSION_CONFLICT","运行插件已变化，请刷新后编辑");
  if(!"GLOBAL".equals(input.get("scope"))||!Objects.equals(input.get("enabled"),!Boolean.TRUE.equals(GatewayInventory.map(plugin.get("spec")).get("defaultConfigDisable"))))throw invalid("运行配置不能关闭采集或改变作用域");
  var document=ConsoleResourceConfigurations.settings(input.get("rawConfigurations"));
  if(!document.containsKey("runtime")||!Set.of("runtime","liveConfiguration").containsAll(document.keySet()))throw invalid("请修改runtime运行参数，保留liveConfiguration快照");
  var current=ConsoleManagedPlugins.instance(plugin,"GLOBAL",null,expected);
  if(document.containsKey("liveConfiguration")&&!ConsoleReadSnapshot.matches(current.get("configurations"),document.get("liveConfiguration")))throw invalid("路由、凭据等派生参数请使用相应业务配置入口");
  var values=GatewayInventory.map(document.get("runtime"));validate(values);String name=ConsoleManagedPlugins.name(plugin),path=ops.writer.wasm+name;
  String requestDigest=ops.catalog.vault.fingerprint(actor+":plugin-runtime:"+name+":"+encode(Arrays.asList(expected,values)));
  // A restored configuration may legitimately be changed in exactly the same way again.
  // Track each submission separately, while still blocking an unresolved earlier attempt.
  String id=ops.catalog.vault.fingerprint("plugin-runtime-attempt:"+UUID.randomUUID());
  try(var lease=new NativeMutationLease(ops.catalog.db,ops.catalog.tx).acquire("runtime-"+id.substring(0,40))){
   var previous=ops.catalog.db.queryForList("SELECT state FROM console_native_attempt WHERE actor_id=? AND route_name=? AND request_digest=? AND state<>'SUCCEEDED' LIMIT 1",actor,"plugin-runtime:"+name,requestDigest);
   if(!previous.isEmpty())throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次运行配置结果未确认，请刷新核对");
   var fresh=ops.writer.request(path,"GET",null);if(fresh==null||!new ConsoleManagedPlugins(ops).version(fresh).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","运行插件已变化，请刷新后编辑");
   var desired=ops.writer.copy(fresh);apply(desired,values);var c=ops.catalog;
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",id,actor,"plugin-runtime:"+name,requestDigest,c.vault.encrypt(encode(fresh),id+":before"),c.vault.encrypt(encode(desired),id+":desired"));
   try{lease.renew();ops.writer.request(path,"PUT",desired);var actual=ops.writer.request(path,"GET",null);if(!ops.writer.digest(actual).equals(ops.writer.digest(desired)))throw new ApiException(503,"NATIVE_NOT_APPLIED","运行配置回读不一致");
    c.tx.executeWithoutResult(tx->{c.db.update("INSERT INTO plugin_runtime_configuration(plugin_name,configuration_json,updated_by) VALUES(?,?,?) ON DUPLICATE KEY UPDATE configuration_json=VALUES(configuration_json),updated_by=VALUES(updated_by)",name,encode(values),actor);c.db.update("UPDATE capability_native_binding SET spec_digest=? WHERE resource_path=? AND resource_uid=?",ops.writer.digest(actual),path,ops.writer.uid(actual));c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);c.audit(actor,"gateway.plugin.runtime.configure",name);});
    return Map.of("state","SUCCEEDED","operationId",id,"kind","PLUGIN_RUNTIME_CONFIGURATION");
   }catch(RuntimeException e){c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);throw e;}
  }
 }
}
