package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** A market save changes one published interface field, without reading or submitting an author's draft. */
final class MarketRoutePolicy {
 static final String MODEL_MAPPING = "platform-upstream-model";
 // Directory identities for market-authored plugins. One form owns all the runtime components of a compound policy.
 static final Map<String,String> KEYS = Map.ofEntries(
  Map.entry("ipAccess","ip-restriction"),Map.entry("requestBlocking","request-block"),Map.entry("cors","cors"),
  Map.entry("trafficLimits","platform-limit-requests"),Map.entry("localRateLimit","platform-localrate"),
  Map.entry("tokenQuota","platform-quota"),Map.entry("requestValidation","platform-validation"),
  Map.entry("dataMasking","platform-masking"),Map.entry("messageTransform","platform-transform"),
  Map.entry("pathRewrite","platform-pathrewrite"),Map.entry("errorResponse","platform-error"),
  Map.entry("staticResponse","platform-static"),Map.entry("responseCache","platform-cache"),
  Map.entry("trafficTag","platform-tag"),Map.entry("mcpMetadata","platform-mcpmeta"),Map.entry("upstreamModel",MODEL_MAPPING));
 private final GatewayConsoleOperations ops;
 private final MarketRoutePluginDirectory directory;
 MarketRoutePolicy(ConsoleResourceConfigurations configurations){this.ops=configurations.ops;this.directory=new MarketRoutePluginDirectory(configurations);}
 private void requireMarketPolicy(String actor,String cap,String iface,String plugin){
  if(ConsoleBusinessView.rows(directory.read(actor,cap,iface).get("items")).stream().noneMatch(row->
    plugin.equals(row.get("name"))&&Boolean.TRUE.equals(row.get("marketPolicy"))))
   throw new ApiException(409,"MANAGED_PLUGIN_PROTECTED","此插件不能在该接口独立配置");
 }

 static boolean supports(Interface iface,String field){
  if(!KEYS.containsKey(field))return false;
  if(field.equals("upstreamModel"))return UpstreamModelNative.supports(iface);
  return ConsolePluginPolicies.canConfigure(iface,field);
 }
 static Object current(Interface iface,String field){
  return ConsolePluginPolicies.valueAt(GatewayInventory.map(ConsoleRouteOptions.decodeObject(encode(iface))),field);
 }
 Map<String,Object> read(String actor,String cap,String id,String plugin){
  var published=directory.publication(actor,cap,id);
  if(published.route()==null)throw new ApiException(409,"NOT_PUBLISHED","当前接口没有可编辑的已发布路由");
  var iface=published.iface();String field=field(iface,plugin);
  requireMarketPolicy(actor,cap,id,plugin);
  var view=new LinkedHashMap<String,Object>();
  view.put("configurationVersion",published.revision());view.put("configuration",current(iface,field));
  if(field.equals("staticResponse")&&iface.probe()!=null&&iface.probe().expectedStatus()!=null)view.put("probe",Map.of("expectedStatus",iface.probe().expectedStatus()));
  return view;
 }
 static String field(Interface iface,String plugin){
  return KEYS.entrySet().stream().filter(e->e.getValue().equals(plugin)&&supports(iface,e.getKey())).map(Map.Entry::getKey).findFirst()
   .orElseThrow(()->new ApiException(409,"MANAGED_PLUGIN_PROTECTED","此插件不能在该接口独立配置"));
 }
 static List<InterfaceInput> replace(Snapshot snapshot,String id,String field,Object configuration,Integer status,tools.jackson.databind.ObjectMapper json){
  return snapshot.interfaces().stream().map(iface->{
   var values=new LinkedHashMap<String,Object>(GatewayInventory.map(ConsoleRouteOptions.decodeObject(encode(iface))));
   values.remove("interfaceId");
   values.remove("nativeAiProvider");
   if(iface.interfaceId().equals(id)){
    values.put(field,configuration);
    if(status!=null){
     var probe=new LinkedHashMap<>(GatewayInventory.map(values.get("probe")));
     probe.put("expectedStatus",status);values.put("probe",probe);
    }
   }
   return json.convertValue(values,InterfaceInput.class);
  }).toList();
 }
 Map<String,Object> save(String actor,String cap,String id,String plugin,String expected,String idem,Object configuration,Integer probe){
  if(expected==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");
  if(idem==null||idem.isBlank()||idem.length()>200||encode(configuration).length()>131072)throw invalid("插件配置或保存标识无效");
  var c=ops.catalog;
  String command="market.plugin:"+cap+":"+id+":"+plugin;
  String digest=c.vault.fingerprint(encode(Arrays.asList(expected,configuration,probe)));
  return c.tx.execute(tx->{
   var capRow=c.owned(actor,cap,true);
   String previous=c.replay(actor,command,idem,digest);if(previous!=null)return c.operation(actor,previous);
   c.idle(capRow);
   if(!expected.equals(capRow.get("active_revision_id")))throw new ApiException(409,"VERSION_CONFLICT","接口已更新，请重新打开插件配置");
   var published=directory.publication(actor,cap,id);
   if(published.route()==null)throw new ApiException(409,"NOT_PUBLISHED","当前接口没有可编辑的已发布路由");
   var iface=published.iface();String field=field(iface,plugin);
   requireMarketPolicy(actor,cap,id,plugin);
   ConsolePluginPolicies.validateFields(configuration,ConsolePluginPolicies.typeAt(field));
   if(probe!=null&&(!field.equals("staticResponse")||probe<200||probe>299))throw invalid("发布检查状态码无效");
   if(Objects.equals(current(iface,field),configuration)&&(probe==null||Objects.equals(probe,iface.probe().expectedStatus())))return Map.of("state","SUCCEEDED");
   var inputs=replace(published.snapshot(),id,field,configuration,probe,ops.writer.json);
   String ref="market-plugin-"+ops.hashing.digest(List.of(actor,command,idem));
   var revision=c.createRevision(actor,cap,((Number)capRow.get("version")).longValue(),ref+"-revision",inputs);
   String next=revision.get("revisionId").toString();
   c.validateRevision(actor,cap,next,((Number)revision.get("version")).longValue());
   var updated=c.owned(actor,cap,true);
   var operation=c.release(actor,cap,next,((Number)updated.get("version")).longValue(),ref+"-release",true,false);
   c.remember(actor,command,idem,digest,operation.get("operationId").toString());
   c.audit(actor,"market.plugin.save",cap);
   return operation;
  });
 }
}
