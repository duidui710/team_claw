package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
/** Native model trial form edits the same immutable target and preparation job as the market. */
final class ConsoleTrialPlugin {
 final GatewayConsoleOperations ops;final TrialGatewayConfiguration gateway;
 ConsoleTrialPlugin(GatewayConsoleOperations ops,TrialGatewayConfiguration gateway){this.ops=ops;this.gateway=gateway;}
 Map<String,Object> binding(Map<String,Object> plugin){
  String name=ConsoleManagedPlugins.name(plugin);if(!name.startsWith("platform-ai-proxy-"))return Map.of();
  Object cap=GatewayInventory.map(GatewayInventory.map(plugin.get("metadata")).get("labels")).get("platform.ciic.com/capability");if(cap==null)return Map.of();
  for(var row:ops.catalog.db.queryForList("SELECT r.* FROM interface_trial_gateway t JOIN trial_gateway_revision r ON r.id=t.current_revision_id WHERE t.capability_id=?",cap)){
   String iface=row.get("interface_id").toString();if(name.equals("platform-ai-proxy-"+ops.hashing.digest(List.of("trial-model",iface)).substring(0,32)))return row;
  }return Map.of();
 }
 String version(Map<String,Object> plugin,Map<String,Object> row){return ops.catalog.vault.fingerprint(encode(Arrays.asList(new ConsoleManagedPlugins(ops).version(plugin),row.get("id"),ops.catalog.db.queryForObject("SELECT version FROM capability WHERE id=?",Long.class,row.get("capability_id")))));}
 Map<String,Object> decorate(Map<String,Object> plugin,String scope,Map<String,Object> instance){var row=binding(plugin);if(row.isEmpty())return instance;var out=new LinkedHashMap<>(instance);out.put("managementMode","TRIAL_TARGET");out.put("editScope","GLOBAL");out.put("editNotice","独立模型试用目标。保存后创建试用修订并准备网关；正式模型路由不变。");if(!scope.equals("GLOBAL"))return out;
  var cfg=GatewayInventory.map(ConsoleRouteOptions.decodeObject(row.get("snapshot_json").toString()));var target=new LinkedHashMap<String,Object>();for(String key:List.of("upstreamId","upstreamPath","upstreamModel"))if(cfg.containsKey(key))target.put(key,cfg.get(key));
  var document=Map.of("trialTarget",target,"liveConfiguration",instance.get("configurations"));out.put("configurations",document);out.put("rawConfigurations",encode(document));out.put("readOnly",false);out.put("version",version(plugin,row));out.put("configurationFormat","platform-trial-target-v1");return out;
 }
 Map<String,Object> write(String actor,Map<String,Object> plugin,Map<String,Object> input){
  var row=binding(plugin);if(row.isEmpty())throw invalid("试用插件没有当前目标关联");if(!version(plugin,row).equals(input.get("version")))throw new ApiException(409,"VERSION_CONFLICT","试用或能力已变化，请刷新后编辑");
  var doc=ConsoleResourceConfigurations.settings(input.get("rawConfigurations"));var live=ConsoleManagedPlugins.instance(plugin,"GLOBAL",null,new ConsoleManagedPlugins(ops).version(plugin));
  if(!doc.containsKey("trialTarget")||!Set.of("trialTarget","liveConfiguration").containsAll(doc.keySet())||doc.containsKey("liveConfiguration")&&!ConsoleReadSnapshot.matches(live.get("configurations"),doc.get("liveConfiguration")))throw invalid("仅修改trialTarget，实际运行快照保持不变");
  if(!Objects.equals(input.get("enabled"),live.get("enabled")))throw invalid("试用启停请通过能力试用策略管理");
  var values=GatewayInventory.map(doc.get("trialTarget"));if(!Set.of("upstreamId","upstreamPath","upstreamModel").containsAll(values.keySet()))throw invalid("未知试用目标字段");var target=ops.writer.json.convertValue(values,TrialGatewayConfiguration.Input.class);
  String cap=row.get("capability_id").toString(),iface=row.get("interface_id").toString(),idem="native-trial-"+ops.catalog.vault.fingerprint(encode(Arrays.asList(actor,input)));
  var c=ops.catalog.get(actor,cap);var configured=gateway.configure(actor,cap,iface,((Number)c.get("version")).longValue(),idem,target);
  var current=ops.catalog.get(actor,cap);return gateway.prepare(actor,cap,iface,configured.get("revisionId").toString(),((Number)current.get("version")).longValue(),idem+"-prepare");
 }
}
