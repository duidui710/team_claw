package com.ciic.platform;

import java.util.Map;
import java.util.List;
import java.util.Objects;

/** Read-only projection and verification of native dependencies for a legacy MCP publication. */
final class LegacyMcpPublication {
 private static final String CONFIG="higress-config";
 private static final List<String> IDENTITY_FIELDS=List.of("native_target_digest","native_parent_uid",
  "native_entry_scope","native_entry_version");
 private final GatewayInventory inventory;

 LegacyMcpPublication(GatewayInventory inventory){this.inventory=Objects.requireNonNull(inventory);}

 record NativeSuffix(String configUid,String path) {}
 record Source(String upstreamId,String sourceName,String serviceName,NativeRegistryLink identity) {}
 private record ObservedSource(Source identity,Map<String,Object> registry) {}
 /** Internal immutable intent. Contains no upstream credentials, native configuration or session URL. */
 record BoundPlan(Plan route,Source source) {}
 record Plan(LegacyMcpRoute publicRoute,NativeSuffix nativeSuffix) {
  /** Hidden validation is also a complete old-protocol mount, not an exact GET-only path. */
  LegacyMcpRoute preview(String previewName){
   var route=publicRoute;
   String base="/".equals(route.upstreamPrefix())?"":route.upstreamPrefix();
   return LegacyMcpRoute.forPublication(previewName,base+route.sseSuffix(),nativeSuffix.path());
  }
 }

 Plan freeze(String publicName,String upstreamGetPath){
  var setting=current();
  return new Plan(LegacyMcpRoute.forPublication(publicName,upstreamGetPath,setting.path()),setting);
 }

 void verify(Plan frozen){
  if(!frozen.nativeSuffix().equals(current()))throw new ApiException(409,"LEGACY_MCP_SSE_SETTING_CHANGED",
   "网关的旧版 MCP SSE 路径或配置身份已变化。请核对上游连接并重新确认发布");
 }

 /** Pass the current Market association loaded for upstreamId, under the revision's market-side lock. */
 BoundPlan freezeBound(String publicName,String upstreamGetPath,String upstreamId,Map<String,Object> binding,KeyVault vault){
  var source=observeSource(upstreamId,binding,vault);
  return new BoundPlan(freeze(publicName,upstreamGetPath),source.identity());
 }

 /** Re-read, never silently refresh the approved intent after an administrator confirms a newer link. */
 void verifyBound(BoundPlan frozen,String upstreamId,Map<String,Object> binding,KeyVault vault){
  verifiedSource(frozen,upstreamId,binding,vault);
 }

 /** Use the exact registry observation whose identity was verified, not a second lookup by name. */
 LegacyMcpIngress.Routes render(BoundPlan frozen,String upstreamId,Map<String,Object> binding,KeyVault vault,
                                Map<String,Object> upstream,String capability,String revision,String previewName){
  var live=verifiedSource(frozen,upstreamId,binding,vault);
  var target=LegacyMcpIngress.verifiedDirectTarget(live.identity(),live.registry(),upstream);
  return new LegacyMcpIngress(inventory.connection).routes(frozen.route(),target,capability,revision,previewName);
 }

 /** This path never returns an Ingress to the sealed business origin. */
 LegacyMcpProtectedReleaseBinding bindProtected(BoundPlan frozen,String upstreamId,Map<String,Object> binding,KeyVault vault,
                                  Map<String,Object> upstream,LegacyMcpProtectedReleaseBinding.Scope scope,
                                  LegacyMcpProtectedReleaseBinding.Owner owner){
  var live=verifiedSource(frozen,upstreamId,binding,vault);
  return LegacyMcpProtectedReleaseBinding.freeze(scope,frozen,
   LegacyMcpIngress.verifiedDirectTarget(live.identity(),live.registry(),upstream),owner);
 }

 private ObservedSource verifiedSource(BoundPlan frozen,String upstreamId,Map<String,Object> binding,KeyVault vault){
  var expected=frozen.source();
  if(!expected.upstreamId().equals(upstreamId)||!expected.sourceName().equals(binding.get("source_name"))
      ||!Objects.equals(expected.serviceName(),binding.get("native_service_name"))
      ||!expected.identity().target().equals(binding.get("native_target_digest"))
      ||!expected.identity().parentUid().equals(binding.get("native_parent_uid"))
      ||!expected.identity().scope().equals(binding.get("native_entry_scope"))
      ||!expected.identity().version().equals(binding.get("native_entry_version")))throw sourceChanged();
  var live=observeSource(upstreamId,binding,vault);
  if(!expected.equals(live.identity()))throw sourceChanged();
  verify(frozen.route());
  return live;
 }

 private ObservedSource observeSource(String upstreamId,Map<String,Object> binding,KeyVault vault){
  var connection=inventory.connection;
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)throw registryUnavailable();
  if(!(binding.get("source_name") instanceof String name)||name.isBlank()||upstreamId==null||upstreamId.isBlank())
   throw NativeRegistryLink.conflict(NativeRegistryLink.State.UNVERIFIED);
  for(String key:IDENTITY_FIELDS)if(!(binding.get(key) instanceof String value)||value.isBlank())
   throw NativeRegistryLink.conflict(NativeRegistryLink.State.UNVERIFIED);
  String target=connection.targetDigest();
  if(!target.equals(binding.get("native_target_digest"))||!NativeRegistryLink.SCOPE.equals(binding.get("native_entry_scope")))
   throw NativeRegistryLink.conflict(NativeRegistryLink.State.TARGET_CHANGED);
  Object service=binding.get("native_service_name");
  if(service!=null&&(!(service instanceof String value)||value.isBlank()))
   throw NativeRegistryLink.conflict(NativeRegistryLink.State.UNVERIFIED);
  var raw=readNative(connection.bridge(),LegacyMcpPublication::registryUnavailable);
  var live=NativeServiceSources.snapshot(raw,connection.bridgeName,connection.namespace);
  var row=live.row(name);
  var identity=new NativeRegistryLink(target,live.uid(),NativeRegistryLink.SCOPE,
   NativeServiceSources.version(vault,target,live.uid(),row));
  var state=NativeRegistryLink.state(binding,identity,!row.isEmpty());
  if(state!=NativeRegistryLink.State.MATCHED)throw NativeRegistryLink.conflict(state);
  return new ObservedSource(new Source(upstreamId,name,(String)service,identity),row);
 }

 private NativeSuffix current(){
  var connection=inventory.connection;
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)throw unavailable();
  return read(readNative(connection.systemConfig(),LegacyMcpPublication::unavailable),connection.namespace);
 }

 private Map<String,Object> readNative(String path,java.util.function.Supplier<ApiException> unavailable){
  try{return inventory.get(path,true);}
  catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable.get();}
  catch(Exception e){throw unavailable.get();}
 }

 static NativeSuffix read(Map<String,Object> raw,String namespace){
  if(raw==null||!"v1".equals(raw.get("apiVersion"))||!"ConfigMap".equals(raw.get("kind")))throw unavailable();
  var meta=GatewayInventory.map(raw.get("metadata"));
  if(!CONFIG.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))||meta.get("deletionTimestamp")!=null
      ||!(meta.get("uid") instanceof String uid)||uid.isBlank()
      ||!(meta.get("resourceVersion") instanceof String version)||version.isBlank())throw unavailable();
  var yaml=GatewayInventory.map(raw.get("data")).get("higress");
  if(!(yaml instanceof String text)||text.isBlank())throw unavailable();
  Map<String,Object> config;
  try{config=ConsoleResourceConfigurations.settings(text);}
  catch(ApiException e){throw unavailable();}  // Do not surface the original configuration or parser details.
  var section=GatewayInventory.map(config.get("mcpServer"));
  if(!Boolean.TRUE.equals(section.get("enable")))throw unavailable();
  var suffix=section.get("sse_path_suffix");
  if(!(suffix instanceof String path)||!LegacyMcpRoute.safePath(path)||path.endsWith("/"))throw unavailable();
  return new NativeSuffix(uid,path);
 }

 private static ApiException sourceChanged(){return new ApiException(409,"LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",
  "所选上游服务来源已重新关联或变更。请核对上游服务后创建并确认新的发布版本");}
 private static ApiException registryUnavailable(){return new ApiException(503,"NATIVE_REGISTRY_UNAVAILABLE",
  "暂时无法确认旧版 MCP 上游服务的原生身份，未继续发布");}
 private static ApiException unavailable(){return new ApiException(503,"LEGACY_MCP_SSE_SETTING_UNAVAILABLE",
   "暂时无法确认网关的旧版 MCP SSE 路径，不能继续发布。请联系管理员核对原生设置");}
}
