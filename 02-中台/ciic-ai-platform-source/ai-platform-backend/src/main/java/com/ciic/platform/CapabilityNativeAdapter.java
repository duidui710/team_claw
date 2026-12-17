package com.ciic.platform;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;

/** Native control-plane adapter; connection and target identity are deployment configuration. */
@Component
public class CapabilityNativeAdapter {
 private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(CapabilityNativeAdapter.class);
 private static final List<Duration> ROUTE_RECHECK_DELAYS=List.of(
   Duration.ofMillis(350),Duration.ofMillis(650),Duration.ofMillis(900));
 private static final Duration ROUTE_RECHECK_WINDOW=Duration.ofMillis(2200);
 final CapabilityCatalog catalog;final NativeCaptureConfiguration hashing;final boolean enabled;
 final NativeGatewayConnection connection;final String ingress,wasm,bridge;
 @Value("${PLATFORM_CAPTURE_FOUR_VIEWS_ENABLED:false}") boolean captureFourViewsEnabled=false;
 @Value("${PLATFORM_MCP_METADATA_PLUGIN_URL:}") String mcpMetadataPluginUrl="";
 @Value("${PLATFORM_STATIC_RESPONSE_PLUGIN_URL:}") String staticResponsePluginUrl="";
 @Value("${PLATFORM_LOCAL_RATE_LIMIT_PLUGIN_URL:}") String localRateLimitPluginUrl="";
 @Value("${PLATFORM_DATA_MASKING_PLUGIN_URL:}") String dataMaskingPluginUrl="";
 @Value("${PLATFORM_PATH_REWRITE_PLUGIN_URL:}") String pathRewritePluginUrl="";
 @Value("${PLATFORM_GATEWAY_ERROR_PLUGIN_URL:}") String gatewayErrorPluginUrl="";
 @Value("${PLATFORM_ERROR_RESPONSE_PLUGIN_URL:}") String errorResponsePluginUrl="";
 @Value("${PLATFORM_TRAFFIC_TAG_PLUGIN_URL:}") String trafficTagPluginUrl="";
 @Value("${PLATFORM_MESSAGE_TRANSFORM_PLUGIN_URL:}") String messageTransformPluginUrl="";
 @Value("${PLATFORM_CAPTURE_MCP_SESSION_LINK_ENABLED:false}") boolean captureMcpSessionLinkEnabled=false;
 @Value("${PLATFORM_CAPTURE_REQUEST_CONTEXT_ENABLED:false}") boolean captureRequestContextEnabled=false;
 @Value("${platform.native.ai-proxy-plugin-url:}") String aiProxyPluginUrl="";
 @Value("${platform.native.grant-validity-plugin-url:}") String grantValidityPluginUrl="";
 @Value("${platform.native.shared-auth:false}") boolean sharedNativeAuth=false;
 @Value("${platform.native.auth-boundary-plugin-url:}") String authBoundaryPluginUrl="";
 @Value("${platform.native.mcp-rest-plugin-url:}") String mcpRestPluginUrl="";
 @Value("${platform.capability-native.rest-mcp-stage-router-url:}") String restMcpStageRouterUrl="";
 @Value("${platform.capability-native.rest-mcp-stable-ext-auth-url:}") String restMcpStableExtAuthUrl="";
 @Value("${platform.capability-native.rest-mcp-stable-tls-secret:default}") String restMcpStableTlsSecret="default";
 @Value("${platform.native.ai-session-plugin-url:}") String aiSessionPluginUrl="";
 @Value("${platform.native.ai-load-plugin-url:}") String aiLoadPluginUrl="";
 @Value("${PLATFORM_LIMIT_REDIS_HOST:}") String limitRedisHost="";
 @Value("${PLATFORM_LIMIT_REDIS_PORT:6379}") int limitRedisPort=6379;
 @Value("${PLATFORM_LIMIT_REDIS_PASSWORD:}") String limitRedisPassword="";
 @Value("${PLATFORM_LIMIT_REQUEST_PLUGIN_URL:}") String limitRequestPluginUrl="";
 @Value("${PLATFORM_LIMIT_TOKEN_PLUGIN_URL:}") String limitTokenPluginUrl="";
 @Value("${PLATFORM_LIMIT_STATISTICS_PLUGIN_URL:}") String limitStatisticsPluginUrl="";
 @Value("${PLATFORM_IP_ACCESS_PLUGIN_URL:}") String ipAccessPluginUrl="";
 @Value("${PLATFORM_REQUEST_BLOCKING_PLUGIN_URL:}") String requestBlockingPluginUrl="";
 @Value("${PLATFORM_REQUEST_TARGET_BLOCK_PLUGIN_URL:}") String requestTargetBlockPluginUrl="";
 @Value("${PLATFORM_REQUEST_VALIDATION_PLUGIN_URL:}") String requestValidationPluginUrl="";
 @Value("${PLATFORM_UPSTREAM_MODEL_PLUGIN_URL:}") String upstreamModelPluginUrl="";
 @Value("${PLATFORM_NATIVE_MODEL_BALANCER_URL:}") String nativeModelBalancerUrl="";
 @Value("${PLATFORM_NATIVE_MODEL_GATEWAY_LABEL:}") String nativeModelGatewayLabel="";
 @Value("${PLATFORM_MODEL_DISPATCH_REPLICA_ADMINS:}") String modelDispatchReplicaAdmins="";
 @Value("${PLATFORM_OPERATION_SELECTOR_PLUGIN_URL:}") String operationSelectorPluginUrl="";
 @Value("${PLATFORM_SCOPED_GOVERNANCE_PLUGIN_URL:}") String scopedGovernancePluginUrl="";
 @Value("${PLATFORM_RESPONSE_CACHE_PLUGIN_URL:}") String responseCachePluginUrl="";
 @Value("${PLATFORM_TOKEN_QUOTA_PLUGIN_URL:}") String tokenQuotaPluginUrl="";
 @Value("${platform.credential-gateway.auto-enroll:false}") boolean autoCredentialProbe=false;
 @Value("${platform.credential-gateway.probe-route:}") String credentialProbeRoute="";
 @Value("${platform.credential-gateway.probe-path:/_platform/credential-probe}") String credentialProbePath=KubernetesCredentialGateway.PROBE_PATH;
 @Value("${platform.trial.capture-key:}") String trialCaptureKey="";
 @Value("${platform.trial.plugin-url:}") String trialPluginUrl="";
 @Value("${platform.trial.collector-host:}") String trialCollectorHost="";
 @Value("${platform.trial.collector-port:18872}") int trialCollectorPort=18872;
 @Value("${platform.trial.collector-registry:platform-trial-collector}") String trialCollectorRegistry="platform-trial-collector";
 @Value("${platform.trial.websocket-gateway-url:}") String websocketGateway="";
 @org.springframework.beans.factory.annotation.Autowired NativeConsoleClient nativeAiConsole;
 @org.springframework.beans.factory.annotation.Autowired RestMcpFormalObserver restMcpFormalObserver;
 final JsonMapper json=JsonMapper.builder().build();
 @org.springframework.beans.factory.annotation.Autowired
 CapabilityNativeAdapter(CapabilityCatalog c,NativeCaptureConfiguration h,NativeGatewayConnection connection){catalog=c;hashing=h;this.connection=connection;enabled=connection.enabled();ingress=connection.ingress();wasm=connection.wasm();bridge=connection.bridge();}
 CapabilityNativeAdapter(CapabilityCatalog c,NativeCaptureConfiguration h,boolean enabled,String base,String gateway){this(c,h,new NativeGatewayConnection(enabled?NativeGatewayConnection.review(base,gateway):new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.DISABLED,"","","","","","","","","","","","")));}
 public boolean enabled(){return enabled;}
 @SuppressWarnings("unchecked") Map<String,Object> map(Object value){return (Map<String,Object>)value;}
 Map<String,Object> context(Map<String,Object> job){return json.readValue(catalog.vault.decrypt((String)job.get("encrypted_context"),(String)job.get("id")),Map.class);}
 Map<String,Object> request(String path,String method,Object body){
  return nativeResponse(method,()->connection.request(path,method,body==null?null:encode(body)));
 }
 Map<String,Object> journalRequest(boolean legacy,String path,String method,Object body,String capability){
  if(!legacy)return request(path,method,body);
  return nativeResponse(method,()->connection.requestLegacyIngress(path,method,body==null?null:encode(body),capability));
 }
 Map<String,Object> restMcpStageRequest(String key,String path,String method,Object body,String capability){
  return nativeResponse(method,()->connection.requestRestMcpStage(key,path,method,body==null?null:encode(body),capability));
 }
 Map<String,Object> restMcpStablePluginPut(String path,Map<String,Object> target,String capability){
  return nativeResponse("PUT",()->connection.requestRestMcpStablePlugin(path,encode(target),capability));
 }
 Map<String,Object> restMcpStableRouterEnable(String path,Map<String,Object> target,String capability){
  return nativeResponse("PUT",()->connection.requestRestMcpStableRouterEnable(path,encode(target),capability));
 }
 Map<String,Object> readRestMcpStableFilter(RestMcpStableFilter filter){
  return nativeResponse("GET",()->connection.readRestMcpStableFilter(filter));
 }
 void deleteRestMcpStableFilter(RestMcpStableFilter filter,RestMcpStableNativeObjects.Identity current){
  nativeResponse("DELETE",()->connection.deleteRestMcpStableFilter(filter,current));
 }
 Map<String,Object> writeRestMcpStableFilter(RestMcpStableFilter filter,boolean retiring,RestMcpStableNativeObjects.Identity current){
  return nativeResponse("PUT",()->connection.writeRestMcpStableFilter(filter,retiring,current));
 }
 Map<String,Object> readRestMcpStable(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource resource){
  return nativeResponse("GET",()->connection.readRestMcpStable(objects,resource));
 }
 Map<String,Object> writeRestMcpStable(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource resource,
     RestMcpStableNativeObjects.Identity existing){
  return nativeResponse(existing==null?"POST":"PUT",()->connection.writeRestMcpStable(objects,resource,existing));
 }
 Map<String,Object> restoreRestMcpStableEntry(RestMcpStableNativeObjects objects,String previousJob,Map<String,Object> saved,
     RestMcpStableNativeObjects.Identity existing){
  return nativeResponse("PUT",()->connection.restoreRestMcpStableEntry(objects,previousJob,saved,existing));
 }
 void withdrawRestMcpStableEntry(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Identity existing){
  nativeResponse("DELETE",()->connection.withdrawRestMcpStableEntry(objects,existing));
 }
 private Map<String,Object> journalRequest(String key,boolean legacy,String path,String method,Object body,String capability){
  if(RestMcpAggregateStage.stageKey(key))return restMcpStageRequest(key,path,method,body,capability);
  String requestPath="POST".equals(method)&&!legacy?path.substring(0,path.lastIndexOf('/')):path;
  return journalRequest(legacy,requestPath,method,body,capability);
 }
 Map<String,Object> protectedLegacyRead(LegacyMcpProtectedNativeObjects objects,LegacyMcpProtectedNativeObjects.Resource resource){
  return nativeResponse("GET",()->connection.protectedLegacyRead(objects,resource));
 }
 Map<String,Object> protectedLegacyCreate(LegacyMcpProtectedNativeObjects objects,LegacyMcpProtectedNativeObjects.Resource resource){
  return nativeResponse("POST",()->connection.protectedLegacyCreate(objects,resource));
 }
 Map<String,Object> protectedLegacyRetireExtension(LegacyMcpProtectedNativeObjects objects,Map<String,Object> observed,String confirmedUid){
  return nativeResponse("PUT",()->connection.protectedLegacyRetireExtension(objects,observed,confirmedUid));
 }
 void protectedLegacyDeleteInternal(LegacyMcpProtectedNativeObjects objects,Map<String,Object> observed,String confirmedUid){
  nativeResponse("DELETE",()->connection.protectedLegacyDeleteInternal(objects,observed,confirmedUid));
 }
 void protectedLegacyDeleteConfirmed(LegacyMcpProtectedNativeObjects objects,LegacyMcpProtectedNativeObjects.Resource resource,
      LegacyMcpProtectedNativeObjects.Form form,LegacyMcpProtectedNativeObjects.Identity identity){
  var reply=nativeResponse("DELETE",()->{
   var result=connection.protectedLegacyDeleteConfirmed(objects,resource,identity);
   if(result.statusCode()>=200&&result.statusCode()<300&&result.statusCode()!=200)
    throw new NativeResponseFailure("DELETE",result.statusCode(),"HTTP","原生资源尚未确认删除");
   return result;
  });
  if("v1".equals(reply.get("apiVersion"))&&"Status".equals(reply.get("kind"))&&"Success".equals(reply.get("status")))return;
  if(!identity.equals(objects.require(resource,form,reply,identity.uid())))throw LegacyMcpProtectedReleaseBinding.conflict();
 }
 Map<String,Object> updateProviderEndpoint(NativeProviderSameOriginUpdate.Plan plan){
  return nativeResponse("PUT",()->connection.updateProviderEndpoint(plan));
 }
 @FunctionalInterface private interface NativeCall{java.net.http.HttpResponse<String> send()throws java.io.IOException,InterruptedException;}
 private static final class NativeResponseFailure extends ApiException {
  final String method,reason;
  final int nativeStatus;
  NativeResponseFailure(String method,int nativeStatus,String reason,String message){
   super(503,"NATIVE_UNAVAILABLE",message);this.method=method;this.nativeStatus=nativeStatus;this.reason=reason;
  }
 }
 private Map<String,Object> nativeResponse(String method,NativeCall call){
  int status=0;
  try{
   var response=call.send();status=response.statusCode();
   if(status==404&&method.equals("GET"))return null;
   if(status==401)throw new ApiException(503,"NATIVE_IDENTITY_REJECTED","集群访问身份被拒绝");
   if(status==403)throw new ApiException(503,"NATIVE_PERMISSION_DENIED","集群访问权限不足");
   if(status==409||status==422)throw new ApiException(409,"NATIVE_VERSION_CONFLICT","原生资源已变化");
   if(status<200||status>299)throw new NativeResponseFailure(method,status,"HTTP","原生读写尚未完成");
   return response.body().isBlank()?Map.of():json.readValue(response.body(),Map.class);
  }catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","原生操作中断");}
  catch(Exception e){
   String reason=switch(e){
    case HttpConnectTimeoutException ignored -> "CONNECT_TIMEOUT";
    case HttpTimeoutException ignored -> "RESPONSE_TIMEOUT";
    case ConnectException ignored -> "CONNECT_FAILED";
    case javax.net.ssl.SSLException ignored -> "TLS";
    case tools.jackson.core.JacksonException ignored -> "DECODE";
    case java.io.IOException ignored -> "IO";
    default -> "OTHER";
   };
   throw new NativeResponseFailure(method,status,reason,"原生接口不可访问");
  }
 }
 private static void reportCleanupFailure(String key,NativeResponseFailure failure){
  // Only bounded operation categories, never the raw key, native URL, credentials or body.
  String prefix=key.equals("final-boundary:clean")||key.equals("final-boundary:check")?key:key.split(":",2)[0];
  String category=switch(prefix){
   case "final-grants","final-auth","clean-hidden","transform-preview-clean","validation-preview-clean",
        "static-preview-remove","mcp-metadata-preview-remove","mcp-rest-preview-remove","operation-check-remove",
        "upstream-model-remove","final-operation-dispatch","final-boundary:clean","final-boundary:check",
        "ai-retire","ai-retire-sources","confirm-binding","verify-application-auth" -> prefix;
   default -> "other";
  };
  String method=switch(failure.method){case "GET","POST","PUT","DELETE" -> failure.method;default -> "OTHER";};
  LOG.warn("Native cleanup control failure step={} method={} status={} reason={}",category,method,failure.nativeStatus,failure.reason);
 }
 private Map<String,Object> cleanupRead(String key,String path){
  try{return publicationResource(path);}
  catch(NativeResponseFailure failure){reportCleanupFailure(key,failure);throw failure;}
 }

 Map<String,Object> publicationResource(String path){
  return path.startsWith(MarketNativeAiRoute.PATH)?new MarketNativeAiRoute(this).read(path):request(path,"GET",null);
 }
 String publicationPath(String runtime){return MarketNativeAiRoute.runtimeName(runtime)?MarketNativeAiRoute.path(runtime):ingress+runtime;}
 void updateRoute(Map<String,Object> job,String key,Interface i,boolean preview,boolean remove,Runnable lease){
  if(MarketNativeAiRoute.uses(i))new MarketNativeAiRoute(this).step(job,key,i,preview,remove,lease);
  else step(job,key,ingress+(preview?hidden(job,i):stable(i)),c->remove?null:route(job,i,preview),false,lease);
 }
 void bindTarget(){String digest=connection.targetDigest();catalog.tx.executeWithoutResult(s->{var target=catalog.db.queryForList("SELECT target_digest FROM capability_native_target WHERE id=1 FOR UPDATE");if(target.isEmpty()){if(connection.mode==NativeGatewayConnection.Mode.KUBERNETES&&(catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step",Integer.class)>0||catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding",Integer.class)>0))throw new ApiException(409,"NATIVE_TARGET_CONFLICT","旧原生状态需要显式目标迁移");catalog.db.update("INSERT IGNORE INTO capability_native_target(id,target_digest) VALUES(1,?)",digest);}if(!digest.equals(catalog.db.queryForObject("SELECT target_digest FROM capability_native_target WHERE id=1",String.class)))throw new ApiException(409,"NATIVE_TARGET_CONFLICT","原生目标与持久绑定不一致");});}

 Map<String,Object> copy(Map<String,Object> r){return json.readValue(encode(r),Map.class);}
 String digest(Map<String,Object> r){if(r==null)return hashing.digest(null);var m=map(r.get("metadata"));return hashing.digest(Map.of("spec",r.get("spec"),"labels",m.getOrDefault("labels",Map.of()),"annotations",m.getOrDefault("annotations",Map.of())));}
 String uid(Map<String,Object> r){return r==null?null:(String)map(r.get("metadata")).get("uid");}
 static String name(String prefix,String id){return prefix+id.replace("-","");}
 Map<String,String> consoleLabels(String kind,String name,String cap){var labels=new LinkedHashMap<String,String>();labels.put("platform.ciic.com/managed-by",connection.managedBy);labels.put("platform.ciic.com/capability",cap);if(kind.equals("Ingress")&&name.startsWith("platform-route-")){labels.put("higress.io/resource-definer","higress");labels.put("higress.io/domain_higress-default-domain","true");}return labels;}
 private static boolean writesFormalRoutes(Map<String,Object> job){
  return Set.of("RELEASE","GRANT","REVOKE").contains(Objects.toString(job.get("kind"),""));
 }
 private boolean mergeableRoute(Map<String,Object> job,String stepKey,String path){
  return connection.mode==NativeGatewayConnection.Mode.KUBERNETES&&writesFormalRoutes(job)
      &&path.startsWith(ingress+"platform-route-")&&(stepKey.startsWith("stable:")||stepKey.startsWith("call-guide-revision:"));
 }
 void verifyCommittedBindings(Map<String,Object> job){
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return;
  var republished=new LinkedHashMap<String,Interface>();
  Snapshot snapshot=null;
  if(writesFormalRoutes(job)){
   snapshot=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("revision_id")));
   for(var iface:snapshot.interfaces())if(!MarketNativeAiRoute.uses(iface))republished.put(ingress+stable(iface),iface);
  }
  for(var row:catalog.db.queryForList("SELECT resource_path,resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=?",job.get("capability_id"))){
   String path=row.get("resource_path").toString();
   if(path.startsWith(ingress)){
    String name=path.substring(ingress.length());
    if(name.startsWith("mcp-server-")&&LegacyMcpIngress.mountForNativeName(name)!=null){
     verifyCommittedLegacyMount(job.get("capability_id").toString(),path,name,row);
     continue;
    }
   }
   var current=publicationResource(path);
   if(path.startsWith(MarketNativeAiRoute.PATH)){
    new MarketNativeAiRoute(this).verifyBinding(job,path,row,current);
    continue;
   }
   boolean drift=!digest(current).equals(row.get("spec_digest"));
   if(!Objects.equals(uid(current),row.get("resource_uid"))||(!republished.containsKey(path)&&drift
       &&!captureRotation(job,path,row,current,snapshot)))
    throw new ApiException(409,"NATIVE_DRIFT","网关资源缺失、重建或发生外部修改，请核对后重试");
   if(current!=null&&republished.containsKey(path)){
    var base=marketRouteIntent(job.get("capability_id").toString(),path,uid(current));
    if(drift&&base==null)throw new ApiException(409,"NATIVE_DRIFT","网关路由已修改，但无法确认上次市场配置");
    if(base!=null){
     var intent=CallGuidePublication.PHASE.equals(job.get("phase"))
       ?CallGuidePublication.target(this,job,base):route(job,republished.get(path),false);
     NativeRoutePublicationMerge.merge(base,current,intent,"NATIVE_DRIFT");
    }
   }
  }
 }
 private boolean captureRotation(Map<String,Object> job,String path,Map<String,Object> binding,
                                 Map<String,Object> live,Snapshot snapshot){
  if(snapshot==null||!OperationCaptureNative.rotationCandidate(job,wasm,path,null))return false;
  var capture=new OperationCaptureNative(this);
  // A release can also retire recorders for interfaces in its previous snapshot.
  return (capture.scheduledFor(snapshot,path)||capture.previouslyScheduled(job,path))
      &&capture.matchesCommittedRotation(job,path,binding,live);
 }
 private void verifyCommittedLegacyMount(String capability,String path,String name,Map<String,Object> binding){
  // A matching name or platform label does not authorize a special read or adopt a resource.
  var history=catalog.db.queryForList("""
    SELECT s.step_key,s.state,s.shared_resource,s.applied_uid,s.desired_digest
    FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
    WHERE j.capability_id=? AND j.state='SUCCEEDED' AND s.resource_path=?
      AND s.step_key LIKE 'legacy-mcp-ingress:%'
    ORDER BY s.sequence_id DESC LIMIT 1
    """,capability,path);
  if(history.isEmpty()||!legacyReceiptMatches(history.getFirst(),name,binding))throw legacyStageChanged();
  var current=journalRequest(true,path,"GET",null,capability);
  LegacyMcpIngress.verifyOccupant(connection,capability,name,current,legacyBinding(binding),this::digest);
 }
 private static LegacyMcpIngress.Binding legacyBinding(Map<String,Object> row){
  return new LegacyMcpIngress.Binding((String)row.get("resource_uid"),(String)row.get("spec_digest"));
 }
 private static boolean legacyReceiptMatches(Map<String,Object> receipt,String name,Map<String,Object> binding){
  String key=Objects.toString(receipt.get("step_key"),"");
  return key.startsWith(LegacyMcpIngress.JOURNAL_PREFIX)&&key.endsWith(":"+name)
   &&"APPLIED".equals(receipt.get("state"))
   &&(Boolean.FALSE.equals(receipt.get("shared_resource"))||Objects.equals(receipt.get("shared_resource"),0))
   &&Objects.equals(receipt.get("applied_uid"),binding.get("resource_uid"))
   &&Objects.equals(receipt.get("desired_digest"),binding.get("spec_digest"));
 }
 private static ApiException legacyStageChanged(){
  return new ApiException(409,"NATIVE_OWNERSHIP_CONFLICT","无法确认旧版 MCP 网关路由与本次发布一致，未覆盖原生配置。请管理员核对后重试");
 }
 Map<String,Object> marketRouteIntent(String cap,String path,String uid){
  var history=catalog.db.queryForList("""
    SELECT s.job_id,s.step_key,s.encrypted_market_intent,s.encrypted_target,s.desired_digest
    FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
    WHERE j.capability_id=? AND j.kind IN ('RELEASE','GRANT','REVOKE') AND j.state='SUCCEEDED' AND s.resource_path=?
      AND s.applied_uid=? AND s.state='APPLIED' AND (s.step_key LIKE 'stable:%' OR s.step_key LIKE 'call-guide-revision:%')
    ORDER BY s.sequence_id DESC LIMIT 1
    """,cap,path,uid);
  if(history.isEmpty())return null;
  var row=history.getFirst();String key=row.get("job_id")+":"+row.get("step_key");
  var intent=(String)row.get("encrypted_market_intent");
  var doc=json.readValue(catalog.vault.decrypt(intent==null?(String)row.get("encrypted_target"):intent,key),Map.class);
  if(intent==null&&!digest(doc).equals(row.get("desired_digest")))
   throw new ApiException(409,"NATIVE_DRIFT","无法确认上次市场发布的路由配置");
  return doc;
 }
 /** Values from native resources and frozen intent are never serialized as diagnostics. */
 List<String> routeIntentDifferences(String cap,String path,Map<String,Object> live){
  if(live==null||!path.startsWith(ingress+"platform-route-")||uid(live)==null)return List.of();
  var expected=marketRouteIntent(cap,path,uid(live));
  return expected==null?List.of():NativeRoutePublicationMerge.differences(expected,live);
 }
 Map<String,Object> resource(String api,String kind,String name,String cap,Map<String,Object> spec,Map<String,Object> annotations){return Map.of("apiVersion",api,"kind",kind,"metadata",Map.of("name",name,"namespace",connection.namespace,"labels",consoleLabels(kind,name,cap),"annotations",annotations),"spec",spec);}
 void owned(Map<String,Object> r,String cap){if(r==null)return;var labels=map(map(r.get("metadata")).getOrDefault("labels",Map.of()));if(!connection.managedBy.equals(labels.get("platform.ciic.com/managed-by"))||!cap.equals(labels.get("platform.ciic.com/capability")))throw new ApiException(409,"NATIVE_OWNERSHIP_CONFLICT","原生资源不属于该能力");}
 boolean sharedAuthResource(String path,Map<String,Object> resource){return sharedNativeAuth&&connection.mode==NativeGatewayConnection.Mode.KUBERNETES&&"key-auth.internal".equals(connection.authPlugin)&&path.equals(wasm+connection.authPlugin)&&resource!=null&&connection.authPlugin.equals(map(resource.get("metadata")).get("name"))&&connection.namespace.equals(map(resource.get("metadata")).get("namespace"));}
 private boolean nativeFailoverStockResource(String key,String path,Map<String,Object> current){
  return key.startsWith("native-failover-rules:")&&path.startsWith(wasm)&&
    NativeModelFailoverPublication.stockResource(path.substring(wasm.length()),current,connection.namespace);
 }
 void requireSafeAuthSpec(Map<String,Object> spec){
  boolean ordered="AUTHN".equals(spec.get("phase"))&&spec.get("priority") instanceof Number priority&&priority.intValue()==310;
  if(Boolean.TRUE.equals(spec.get("defaultConfigDisable"))||(!sharedNativeAuth&&!"FAIL_CLOSE".equals(spec.get("failStrategy")))||(sharedNativeAuth&&(!"key-auth.internal".equals(connection.authPlugin)||!ordered||!Set.of("FAIL_OPEN","FAIL_CLOSE").contains(Objects.toString(spec.get("failStrategy"),"")))))throw new ApiException(503,"NATIVE_AUTH_UNSAFE","认证配置未满足当前授权保护要求");
 }
 void guardAuthRuleOrder(){var resource=request(wasm+connection.authPlugin,"GET",null);if(resource==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生认证配置不可用");NativeScopedAuthGuard.requireSafeSpec(map(resource.get("spec")));}
 /** Persist an encrypted intent before I/O, then recover ambiguous writes by readback and CAS. */
 void step(Map<String,Object> job,String key,String path,UnaryOperator<Map<String,Object>> desired,boolean shared,Runnable lease){
  if(key.startsWith(LegacyMcpIngress.JOURNAL_PREFIX)||key.startsWith(LegacyMcpAuthJournal.PREFIX)||key.startsWith(LegacyMcpProtectedNativeJournal.PREFIX))
   throw new IllegalArgumentException("Legacy MCP requires its scoped journal");
  if(RestMcpAggregateStage.stageKey(key)&&(!RestMcpAggregateStage.stagePath(this,key,path)||shared
      ||connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!"RELEASE".equals(job.get("kind"))||!"PREPARE".equals(job.get("phase"))
      ||RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))))
   throw RestMcpAggregateStage.drift();
  if(key.startsWith(McpRestNative.FORMAL_CLEANUP)&&(!formalRestFormatter(key,path)||shared
      ||!"RELEASE".equals(job.get("kind"))||!"CLEANUP".equals(job.get("phase"))))throw restFormatterDrift();
  try{step(job,key,path,desired,shared,lease,false,null);}
  catch(NativeResponseFailure failure){
   if("CLEANUP".equals(job.get("phase")))reportCleanupFailure(key,failure);
   throw failure;
  }
 }

 /** Only the dedicated aggregate worker may journal protected creation after deployment verification.
  * Its lease callback also rechecks the persisted claim and pinned batch on each journal boundary. */
 void protectedRestMcpStageStep(Map<String,Object> job,String key,String path,Map<String,Object> target,Runnable lease){
  if(!RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))
    ||!RestMcpReleaseHandoff.VERIFIED.equals(job.get("phase"))||!"RELEASE".equals(job.get("kind"))
    ||!(job.get("lease_token") instanceof String token)||token.isBlank()
    ||!RestMcpAggregateStage.protectedKey(key)||!RestMcpAggregateStage.stagePath(this,key,path))
   throw RestMcpAggregateStage.drift();
  step(job,key,path,ignored->target,false,lease,false,null);
 }

 /** This separate entry point requires the successful complete-list preflight for this attempt. */
 void legacyIngressStep(Map<String,Object> job,String stage,LegacyMcpIngress.Route route,boolean remove,
                        Set<GatewayInventory.VerifiedIngress> observed,Runnable lease){
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!stage.matches("[a-z][a-z0-9-]{0,31}"))
   throw new IllegalArgumentException("Legacy MCP requires a native ingress stage");
  var occupant=observed.stream().filter(o->route.name().equals(o.name())).findFirst().orElse(null);
  step(job,LegacyMcpIngress.JOURNAL_PREFIX+stage+":"+route.name(),ingress+route.name(),
   current->remove?null:route.resource(),false,lease,true,occupant);
 }

 /** Resolve a pending native write from its durable receipt before rechecking the full prefix inventory.
  * The only alternate digest is this stage's sealed target for the same existing UID. */
 Set<GatewayInventory.VerifiedIngress> observeLegacyMutationStage(GatewayInventory inventory,Map<String,Object> job,
      LegacyStageMount pending,List<LegacyStageMount> completed,Runnable lease){
  if(inventory.connection!=connection)throw new IllegalArgumentException("Mismatched legacy MCP connection");
  lease.run();String cap=job.get("capability_id").toString();var all=new ArrayList<>(completed);
  all.add(pending);var bindings=completedLegacyBindings(job,completed);
  String name=pending.route().name(),path=ingress+name;
  if(bindings.containsKey(name))throw legacyStageChanged();
  var binding=legacyMutationBinding(job,cap,path,pending,lease);
  if(binding!=null)bindings.put(name,binding);
  return inventory.ensureLegacyPathsAvailable(cap,new Snapshot(List.of()),all.stream().map(LegacyStageMount::route).toList(),bindings,this::digest);
 }
 private LegacyMcpIngress.Binding legacyMutationBinding(Map<String,Object> job,String cap,String path,LegacyStageMount mount,Runnable lease){
  var route=mount.route();var row=legacyMountReceipt(job,mount);String desired=digest(mount.removed()?null:route.resource());
  if(row!=null&&"APPLIED".equals(row.get("state")))return confirmedLegacyStage(cap,route.name(),path,row,desired);
  var bindings=catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",cap,path);
  var bound=bindings.isEmpty()?null:legacyBinding(bindings.getFirst());
  if(row==null)return bound;
  if(!path.equals(row.get("resource_path"))||!desired.equals(row.get("desired_digest")))throw legacyStageChanged();
  var oldUid=(String)row.get("resource_uid");var before=(String)row.get("baseline_digest");
  // Intent must lead from the last bound state. No special lookup can adopt an unbound object by name.
  if(bound==null?oldUid!=null||!digest(null).equals(before):!Objects.equals(oldUid,bound.uid())||!before.equals(bound.digest()))throw legacyStageChanged();
  if("DELETED".equals(row.get("state"))&&mount.removed()&&oldUid!=null&&row.get("applied_uid")==null)
   return new LegacyMcpIngress.Binding(null,desired);
  if("CREATING".equals(row.get("state"))&&!mount.removed()&&oldUid==null){
   if(row.get("applied_uid") instanceof String created)return new LegacyMcpIngress.Binding(created,desired);
   throw new ApiException(409,"LEGACY_MCP_CREATE_CONFLICT","上次创建未得到网关确认，未重新创建；请管理员核对原生网关");
  }
  if(!"PLANNED".equals(row.get("state"))||row.get("applied_uid")!=null)throw legacyStageChanged();
  if(oldUid!=null&&!mount.removed()){
   lease.run();var live=journalRequest(true,path,"GET",null,cap);
   if(live!=null&&oldUid.equals(uid(live))&&desired.equals(digest(live)))return new LegacyMcpIngress.Binding(oldUid,desired);
  }
  return bound;
 }
 private Map<String,Object> legacyMountReceipt(Map<String,Object> job,LegacyStageMount mount){
  var rows=catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",
    job.get("id"),LegacyMcpIngress.JOURNAL_PREFIX+mount.stage()+":"+mount.route().name());
  return rows.isEmpty()?null:rows.getFirst();
 }
 private Map<String,LegacyMcpIngress.Binding> completedLegacyBindings(Map<String,Object> job,List<LegacyStageMount> completed){
  var expected=new LinkedHashMap<String,LegacyMcpIngress.Binding>();String cap=job.get("capability_id").toString();
  for(var mount:completed){
   var route=mount.route();var row=legacyMountReceipt(job,mount);
   if(row==null||expected.put(route.name(),confirmedLegacyStage(cap,route.name(),ingress+route.name(),row,
     digest(mount.removed()?null:route.resource())))!=null)throw legacyStageChanged();
  }
  return expected;
 }

 /** Verify completed steps and their full combined mount scope before progressing to another phase. */
 record LegacyStageMount(String stage,LegacyMcpIngress.Route route,boolean removed){}
 Set<GatewayInventory.VerifiedIngress> verifyLegacyPublicationStage(GatewayInventory inventory,Map<String,Object> job,
                                    List<LegacyStageMount> completed,Runnable lease){
  if(inventory.connection!=connection||completed.isEmpty())throw new IllegalArgumentException("Missing legacy MCP stage scope");
  lease.run();String cap=job.get("capability_id").toString();
  var expected=completedLegacyBindings(job,completed);
  var observations=inventory.ensureLegacyPathsAvailable(cap,new Snapshot(List.of()),
    completed.stream().map(LegacyStageMount::route).toList(),expected,this::digest);
  for(var mount:completed){
   lease.run();String name=mount.route().name();
   var live=journalRequest(true,ingress+name,"GET",null,cap);
   LegacyMcpIngress.requireSameObservation(connection,cap,name,live,
    observations.stream().filter(o->o.name().equals(name)).findFirst().orElse(null));
   LegacyMcpIngress.verifyOccupant(connection,cap,name,live,expected.get(name),this::digest);
  }
  return observations;
 }
 /** A protected stage is tied to the sealed revision and its current native receipt, not a caller-supplied URL. */
 void verifyLegacyProtectedStage(GatewayInventory inventory,Map<String,Object> job,String stage,
                                  LegacyMcpStageReadiness.Boundary boundary,Runnable lease){
  lease.run();
  String temporaryKey=(String)context(job).get("probeKey");
  var resolver=new LegacyMcpRevision(catalog);
  var frozen=resolver.releaseMounts(job);
  var readiness=new LegacyMcpStageReadiness(connection.legacyMcpReplicas,frozen.routes(),
   new LegacyMcpReadiness(connection.business,Duration.ofSeconds(4)));
  var mount=switch(boundary){case PREVIEW->frozen.routes().preview();case FORMAL->frozen.routes().formal();};
  var completed=List.of(new LegacyStageMount(stage,mount,false));
  var auth=new LegacyMcpAuthJournal(this);var protection=new LegacyMcpProtectionJournal(this);
  var change=switch(boundary){case PREVIEW->LegacyMcpKeyAuth.Change.PREPARE;case FORMAL->LegacyMcpKeyAuth.Change.SWITCH;};
  verifyLegacyPublicationStage(inventory,job,completed,lease);
  var authBefore=auth.verify(job,frozen.routes(),change,lease);
  var before=protection.verify(job,frozen.routes(),LegacyMcpProtectionJournal.Phase.PREPARE,lease);
  readiness.verifyProtected(boundary,temporaryKey,job.get("revision_id").toString(),lease);
  if(!frozen.equals(resolver.releaseMounts(job)))throw legacyStageChanged();
  verifyLegacyPublicationStage(inventory,job,completed,lease);
  LegacyMcpKeyAuth.requireSameObservation(authBefore,auth.verify(job,frozen.routes(),change,lease));
  if(!before.equals(protection.verify(job,frozen.routes(),LegacyMcpProtectionJournal.Phase.PREPARE,lease)))throw legacyStageChanged();
  lease.run();
 }
 private LegacyMcpIngress.Binding confirmedLegacyStage(String capability,String name,String path,Map<String,Object> receipt,String targetDigest){
  var bindings=catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",
    capability,path);
  if(bindings.isEmpty()||!path.equals(receipt.get("resource_path"))||!targetDigest.equals(receipt.get("desired_digest"))
    ||!legacyReceiptMatches(receipt,name,bindings.getFirst()))throw legacyStageChanged();
  return legacyBinding(bindings.getFirst());
 }

 private void step(Map<String,Object> job,String key,String path,UnaryOperator<Map<String,Object>> desired,boolean shared,
                   Runnable lease,boolean strictIngress,GatewayInventory.VerifiedIngress observed){
  step(job,key,path,desired,shared,lease,strictIngress,observed,false);
 }
 private void step(Map<String,Object> job,String key,String path,UnaryOperator<Map<String,Object>> desired,boolean shared,
                   Runnable lease,boolean strictIngress,GatewayInventory.VerifiedIngress observed,boolean orderedFormatter){
  lease.run();String id=(String)job.get("id"),cap=(String)job.get("capability_id");
  var rows=catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  boolean formalFormatter=formalRestFormatter(key,path);
  boolean formatterCleanup=key.startsWith(McpRestNative.FORMAL_CLEANUP);
  if(orderedFormatter&&(!formalFormatter||formatterCleanup||shared||rows.size()!=1||!formatterPut(rows.getFirst())
    ||!digest(ConsolePluginRuntime.preserve(this,desired.apply(null))).equals(rows.getFirst().get("desired_digest"))))throw restFormatterDrift();
  boolean aggregateCreate=RestMcpAggregateStage.stagePath(this,key,path);
  String aggregateIntent=aggregateCreate?digest(ConsolePluginRuntime.preserve(this,desired.apply(null))):null;
  if(aggregateCreate&&digest(null).equals(aggregateIntent))throw RestMcpAggregateStage.drift();
  if(aggregateCreate&&!rows.isEmpty()){
   var recorded=rows.getFirst();
   if(!path.equals(recorded.get("resource_path"))||recorded.get("resource_uid")!=null
     ||!digest(null).equals(recorded.get("baseline_digest"))||!aggregateIntent.equals(recorded.get("desired_digest")))throw RestMcpAggregateStage.drift();
   if("APPLIED".equals(recorded.get("state"))){
    var live=journalRequest(key,false,path,"GET",null,cap);
    lease.run();
    if(!matchesAggregateCreateReceipt(recorded,live))throw RestMcpAggregateStage.drift();
    return;
   }
  }
  boolean logDeleteReceipt=strictIngress||formalFormatter;
  if(!rows.isEmpty()&&formalFormatter){
   var recorded=rows.getFirst();var state=recorded.get("state");
   if(!path.equals(recorded.get("resource_path")))throw restFormatterDrift();
   if("APPLIED".equals(state)||"APPLIED_DELETION".equals(state)){
    var live=journalRequest(false,path,"GET",null,cap);
    lease.run();
    if(!Objects.equals(recorded.get("applied_uid"),uid(live))||!Objects.equals(recorded.get("desired_digest"),digest(live))
      ||(live==null&&recorded.get("resource_uid")!=null&&!confirmedFormatterDeletion(recorded))
      ||(formatterPut(recorded)&&!matchesFormatterPutReceipt(recorded,live))
      ||(recorded.get("rest_formatter_create_version")!=null&&!matchesFormatterWriteReceipt(recorded,live)))throw restFormatterDrift();
    return;
   }
  }
  if(!rows.isEmpty()&&"APPLIED".equals(rows.getFirst().get("state"))){
   if(strictIngress){
    String name=path.substring(ingress.length());
    var binding=confirmedLegacyStage(cap,name,path,rows.getFirst(),digest(desired.apply(null)));
    var live=journalRequest(true,path,"GET",null,cap);
    LegacyMcpIngress.requireSameObservation(connection,cap,name,live,observed);
    LegacyMcpIngress.verifyOccupant(connection,cap,name,live,binding,this::digest);
   }
   return;
  }
  var current=journalRequest(key,strictIngress,path,"GET",null,cap);
  if(formatterCleanup&&(rows.isEmpty()||"PLANNED".equals(rows.getFirst().get("state")))){
   var parents=catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",
     id,formatterParentKey(key));
   if(parents.size()!=1||!path.equals(parents.getFirst().get("resource_path"))
       ||!"APPLIED".equals(parents.getFirst().get("state"))||!matchesFormatterWriteReceipt(parents.getFirst(),current))
    throw restFormatterDrift();
  }
  if(strictIngress)LegacyMcpIngress.requireSameObservation(connection,cap,path.substring(ingress.length()),current,observed);
  if(aggregateCreate){
   if(rows.isEmpty()){
    if(current!=null)throw RestMcpAggregateStage.drift();
   }else{
    var recorded=rows.getFirst();var state=recorded.get("state");
    if("CREATING".equals(state)){
     if(!matchesAggregateCreateReceipt(recorded,current))throw RestMcpAggregateStage.drift();
    }else if(!"PLANNED".equals(state)||current!=null||recorded.get("applied_uid")!=null
      ||recorded.get("rest_mcp_stage_create_version")!=null)throw RestMcpAggregateStage.drift();
   }
  }
  if(shared&&connection.mode==NativeGatewayConnection.Mode.KUBERNETES&&current!=null&&!connection.managedBy.equals(map(map(current.get("metadata")).getOrDefault("labels",Map.of())).get("platform.ciic.com/managed-by"))&&!sharedAuthResource(path,current)&&!nativeFailoverStockResource(key,path,current))
   throw new ApiException(409,"NATIVE_OWNERSHIP_CONFLICT","共享原生资源未明确托管");
  if(!shared)owned(current,cap);
  Map<String,Object> target,record;
  if(rows.isEmpty()){
   String context=id+":"+key;String encryptedIntent=null;
   boolean mergeRoute=!shared&&mergeableRoute(job,key,path);
   var bindings=shared?List.<Map<String,Object>>of():catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",cap,path);
   var binding=bindings.isEmpty()?null:bindings.getFirst();
   boolean drift=binding!=null&&!digest(current).equals(binding.get("spec_digest"));
   if(formalFormatter&&binding==null&&current!=null)throw restFormatterDrift();
   if((binding!=null&&!Objects.equals(binding.get("resource_uid"),uid(current)))||((mergeRoute||strictIngress)&&binding==null&&current!=null))
    throw new ApiException(409,"NATIVE_DRIFT","网关路由缺失、重建或身份无法确认");
   if(drift&&!mergeRoute){
    var capture=new OperationCaptureNative(this);
    boolean rotation=connection.mode==NativeGatewayConnection.Mode.KUBERNETES
        &&(OperationCaptureNative.rotationCandidate(job,wasm,path,key)
           ||(OperationCaptureNative.rotationRetirementCandidate(job,wasm,path,key)
              &&capture.previouslyScheduled(job,path)&&desired.apply(current==null?null:copy(current))==null))
        &&capture.matchesCommittedRotation(job,path,binding,current);
    if(!rotation)throw new ApiException(409,"NATIVE_DRIFT","平台资源发生外部变更");
   }
   if(mergeRoute){
    var base=current==null?null:marketRouteIntent(cap,path,uid(current));
    if(drift&&base==null)throw new ApiException(409,"NATIVE_DRIFT","网关路由已修改，但无法确认上次市场配置");
    // The call-guide edit is a transformation: apply it to market intent, not to the live overlay.
    var intent=desired.apply(base!=null?copy(base):current==null?null:copy(current));
    if(intent==null)throw new IllegalStateException("Route merge requires a desired route");
    encryptedIntent=catalog.vault.encrypt(encode(intent),context);
    target=current==null?intent:NativeRoutePublicationMerge.merge(base==null?current:base,current,intent,"NATIVE_DRIFT");
   }else target=ConsolePluginRuntime.preserve(this,desired.apply(current==null?null:copy(current)));
   if(formatterCleanup&&(target==null||digest(current).equals(digest(target))))throw restFormatterDrift();
   catalog.db.update("INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,baseline_digest,desired_digest,encrypted_baseline,encrypted_target,encrypted_market_intent) VALUES(?,?,?,?,?,?,?,?,?,?)",id,key,path,shared,uid(current),digest(current),digest(target),catalog.vault.encrypt(encode(current),context),catalog.vault.encrypt(encode(target),context),encryptedIntent);
   record=catalog.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  }else{
   record=rows.getFirst();target=json.readValue(catalog.vault.decrypt((String)record.get("encrypted_target"),id+":"+key),Map.class);
   if(aggregateCreate&&!aggregateIntent.equals(digest(target)))throw RestMcpAggregateStage.drift();
   if(strictIngress&&(!path.equals(record.get("resource_path"))||!digest(target).equals(record.get("desired_digest"))
     ||!digest(desired.apply(null)).equals(record.get("desired_digest"))))throw legacyStageChanged();
  }
  String previous=(String)record.get("resource_uid");if(previous!=null&&current!=null&&!previous.equals(uid(current)))throw new ApiException(409,"NATIVE_DRIFT","原生资源已重建");
  boolean deleted=logDeleteReceipt&&"DELETED".equals(record.get("state"));
  boolean formatterUpdate=formalFormatter&&formatterPut(record);
  Object stepState=record.get("state");
  if(formalFormatter){
   if(!digest(target).equals(record.get("desired_digest")))throw restFormatterDrift();
   if(formatterUpdate){
    // A matching GET cannot distinguish our write from an identical administrator edit.
    if("PLANNED".equals(stepState)){
     if(record.get("applied_uid")!=null||record.get("rest_formatter_put_version")!=null
       ||!Objects.equals(record.get("baseline_digest"),digest(current)))throw restFormatterDrift();
     if(orderedFormatter)requireOrderedFormatterBaseline(job,key,record,current);
    }else if(!"UPDATED".equals(stepState)||!matchesFormatterPutReceipt(record,current))throw restFormatterDrift();
   }
   if("CREATING".equals(stepState)&&(previous!=null||target==null||current==null
     ||record.get("applied_uid")==null||!Objects.equals(record.get("applied_uid"),uid(current))))throw restFormatterDrift();
   if(deleted){
    if(!confirmedFormatterDeletion(record))throw restFormatterDrift();
    if(current!=null)throw new ApiException(503,"NATIVE_NOT_APPLIED","网关尚未确认移除 MCP 工具转换配置");
   }else if(previous!=null&&current==null)throw restFormatterDrift();
  }
  if(strictIngress){
   var state=record.get("state");boolean creating="CREATING".equals(state);
   if(!creating&&!deleted&&!"PLANNED".equals(state)||creating&&(previous!=null||target==null)
      ||deleted&&(previous==null||target!=null||record.get("applied_uid")!=null))throw legacyStageChanged();
   if(deleted&&current!=null)throw new ApiException(503,"NATIVE_NOT_APPLIED","网关尚未确认旧版 MCP 路由已删除");
   if(current==null&&(creating||record.get("applied_uid")!=null))throw new ApiException(409,"LEGACY_MCP_CREATE_CONFLICT",
    "无法确认上次创建后旧版 MCP 路由发生了什么，未重新创建；请管理员核对原生网关");
  }
  if(strictIngress&&!deleted&&previous!=null&&current==null)
   throw new ApiException(409,"NATIVE_DRIFT","旧版 MCP 路由已消失且本次写入未确认，不能继续或自动重建");
  boolean confirmCreate=requiresConfirmedCreate(job,key,path);
  if(confirmCreate&&previous==null&&current!=null&&!Objects.equals(record.get("applied_uid"),uid(current)))
   throw new ApiException(409,"NATIVE_CREATE_UNCONFIRMED","无法确认当前原生资源由该次发布创建，请核对网关资源身份");
  String expectedUid=uid(current);
  String formatterPutVersion=formatterUpdate?(String)record.get("rest_formatter_put_version"):null;
  String formatterCreateVersion=formalFormatter?(String)record.get("rest_formatter_create_version"):null;
  if(formatterCreateVersion!=null&&!matchesFormatterWriteReceipt(record,current))throw restFormatterDrift();
  String aggregateCreateVersion=aggregateCreate?(String)record.get("rest_mcp_stage_create_version"):null;
  if(!digest(current).equals(record.get("desired_digest"))){
   if(!digest(current).equals(record.get("baseline_digest")))throw new ApiException(409,"NATIVE_DRIFT","原生配置与持久意图不符");
   lease.run();
   if(target==null){
    if(current!=null){
     journalRequest(strictIngress,path,"DELETE",Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid",uid(current),"resourceVersion",map(current.get("metadata")).get("resourceVersion"))),cap);
     // Only a successful UID/RV-conditional DELETE may make later absence resumable.
     if(logDeleteReceipt&&catalog.db.update("""
         UPDATE capability_native_step SET state='DELETED' WHERE job_id=? AND step_key=? AND state='PLANNED'
           AND resource_uid=? AND desired_digest=? AND applied_uid IS NULL
         """,id,key,previous,digest(null))!=1)throw strictIngress?legacyStageChanged():restFormatterDrift();
    }
    expectedUid=null;
   }else if(current==null){
    if(aggregateCreate){
     catalog.tx.executeWithoutResult(s->{
      lease.run();
      if(catalog.db.update("""
         UPDATE capability_native_step SET state='CREATING' WHERE job_id=? AND step_key=? AND state='PLANNED'
           AND resource_uid IS NULL AND applied_uid IS NULL AND rest_mcp_stage_create_version IS NULL
         """,id,key)!=1)throw RestMcpAggregateStage.drift();
     });
     lease.run();
    }
    if(formalFormatter){
     catalog.tx.executeWithoutResult(s->{
      lease.run();
      if(catalog.db.update("""
         UPDATE capability_native_step SET state='CREATING' WHERE job_id=? AND step_key=? AND state='PLANNED'
           AND resource_uid IS NULL AND applied_uid IS NULL
         """,id,key)!=1)throw restFormatterDrift();
     });
     lease.run();
    }
    if(strictIngress){
     // Mark before sending. A later 404 is not proof the first POST did not create a route.
     if(catalog.db.update("""
        UPDATE capability_native_step SET state='CREATING' WHERE job_id=? AND step_key=? AND state='PLANNED'
         AND resource_uid IS NULL AND applied_uid IS NULL
        """,id,key)!=1)throw legacyStageChanged();
     lease.run();
    }
    var created=journalRequest(key,strictIngress,path,"POST",target,cap);
    expectedUid=uid(created);
    if(confirmCreate){
     if(expectedUid==null)throw new ApiException(503,"NATIVE_CREATE_UNCONFIRMED","网关未返回已创建的原生资源身份");
     if(strictIngress){
      LegacyMcpIngress.readOccupant(connection,cap,path.substring(ingress.length()),created);
      if(!digest(created).equals(record.get("desired_digest"))||catalog.db.update("""
          UPDATE capability_native_step SET applied_uid=? WHERE job_id=? AND step_key=? AND state='CREATING'
            AND resource_uid IS NULL AND applied_uid IS NULL
          """,expectedUid,id,key)!=1)throw legacyStageChanged();
     }else if(aggregateCreate){
      if(!validFormatterReply(target,created,expectedUid,record.get("desired_digest")))throw RestMcpAggregateStage.drift();
      String createdUid=expectedUid, version=resourceVersion(created);
      catalog.tx.executeWithoutResult(s->{
       lease.run();
       if(catalog.db.update("""
          UPDATE capability_native_step SET applied_uid=?,rest_mcp_stage_create_version=?
          WHERE job_id=? AND step_key=? AND state='CREATING' AND resource_uid IS NULL
            AND applied_uid IS NULL AND rest_mcp_stage_create_version IS NULL
          """,createdUid,version,id,key)!=1)throw RestMcpAggregateStage.drift();
      });
      aggregateCreateVersion=version;
     }else if(formalFormatter){
      if(!validFormatterReply(target,created,expectedUid,record.get("desired_digest")))throw restFormatterDrift();
      String createdUid=expectedUid,version=resourceVersion(created);
      catalog.tx.executeWithoutResult(s->{
       lease.run();
       if(catalog.db.update("""
          UPDATE capability_native_step SET applied_uid=?,rest_formatter_create_version=?
          WHERE job_id=? AND step_key=? AND state='CREATING'
            AND resource_uid IS NULL AND applied_uid IS NULL AND rest_formatter_create_version IS NULL
          """,createdUid,version,id,key)!=1)throw restFormatterDrift();
      });
      formatterCreateVersion=version;
     }else catalog.db.update("UPDATE capability_native_step SET applied_uid=? WHERE job_id=? AND step_key=?",expectedUid,id,key);
    }
   }else{
    var replacement=new LinkedHashMap<>(target);var meta=new LinkedHashMap<>(map(target.get("metadata")));
    meta.put("resourceVersion",map(current.get("metadata")).get("resourceVersion"));meta.put("uid",uid(current));
    replacement.put("metadata",meta);
    if(formatterUpdate){
     String before=resourceVersion(current);
     if(before==null)throw restFormatterDrift();
     catalog.tx.executeWithoutResult(s->{
      lease.run();
      if(catalog.db.update("""
         UPDATE capability_native_step SET state='UPDATING' WHERE job_id=? AND step_key=? AND state='PLANNED'
           AND resource_uid=? AND applied_uid IS NULL AND rest_formatter_put_version IS NULL
         """,id,key,previous)!=1)throw restFormatterDrift();
     });
     lease.run();
     var updated=journalRequest(false,path,"PUT",replacement,cap);
     String confirmedVersion=resourceVersion(updated);
     if(confirmedVersion==null||confirmedVersion.equals(before)
       ||!validFormatterReply(target,updated,previous,record.get("desired_digest")))throw restFormatterDrift();
     catalog.tx.executeWithoutResult(s->{
      lease.run();
      if(catalog.db.update("""
         UPDATE capability_native_step SET state='UPDATED',applied_uid=?,rest_formatter_put_version=?
         WHERE job_id=? AND step_key=? AND state='UPDATING' AND resource_uid=? AND applied_uid IS NULL
           AND rest_formatter_put_version IS NULL
         """,previous,confirmedVersion,id,key,previous)!=1)throw restFormatterDrift();
     });
     formatterPutVersion=confirmedVersion;
    }else journalRequest(strictIngress,path,"PUT",replacement,cap);
   }
  }
  var actual=journalRequest(key,strictIngress,path,"GET",null,cap);
  if(strictIngress&&actual!=null)LegacyMcpIngress.readOccupant(connection,cap,path.substring(ingress.length()),actual);
  if(expectedUid!=null&&!expectedUid.equals(uid(actual)))throw new ApiException(409,"NATIVE_DRIFT","网关资源身份在发布期间发生变化");
  if(!digest(actual).equals(record.get("desired_digest")))throw new ApiException(503,"NATIVE_NOT_APPLIED","原生配置尚未生效");
  if(strictIngress)lease.run();
  // Keep the receipts after readback. Compensation must not adopt an administrator's identical edit.
  String appliedState=formalFormatter&&previous!=null&&target==null?"APPLIED_DELETION":"APPLIED";
  String putVersion=formatterPutVersion;
  String createVersion=aggregateCreateVersion;
  if(aggregateCreate&&(expectedUid==null||createVersion==null||!createVersion.equals(resourceVersion(actual))))throw RestMcpAggregateStage.drift();
  if(formatterUpdate&&!Objects.equals(putVersion,resourceVersion(actual)))throw restFormatterDrift();
  if(formatterCreateVersion!=null&&!formatterCreateVersion.equals(resourceVersion(actual)))throw restFormatterDrift();
  catalog.tx.executeWithoutResult(s->{
   if(formalFormatter||aggregateCreate)lease.run();
   if(aggregateCreate){
    if(catalog.db.update("""
       UPDATE capability_native_step SET state='APPLIED' WHERE job_id=? AND step_key=? AND state='CREATING'
         AND resource_uid IS NULL AND applied_uid=? AND rest_mcp_stage_create_version=?
       """,id,key,uid(actual),createVersion)!=1)throw RestMcpAggregateStage.drift();
   }else if(formatterUpdate){
    if(catalog.db.update("""
       UPDATE capability_native_step SET state='APPLIED' WHERE job_id=? AND step_key=? AND state='UPDATED'
         AND resource_uid=? AND applied_uid=? AND rest_formatter_put_version=?
       """,id,key,previous,uid(actual),putVersion)!=1)throw restFormatterDrift();
   }else catalog.db.update("UPDATE capability_native_step SET state=?,applied_uid=? WHERE job_id=? AND step_key=?",appliedState,uid(actual),id,key);
   if(!shared&&!aggregateCreate)catalog.db.update("INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE resource_uid=VALUES(resource_uid),spec_digest=VALUES(spec_digest)",cap,path,uid(actual),digest(actual));
  });
 }
 /** Persist the full old formatter identity before an Ingress can be normalized. */
 private boolean reserveOrderedFormatter(Map<String,Object> job,String key,String path,Map<String,Object> target,
                                          RestMcpOrderedRouteStage.Layout old,Runnable lease){
  if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
   throw new IllegalStateException("Native formatter planning inside SQL transaction");
  String id=(String)job.get("id"),cap=(String)job.get("capability_id");
  String context=id+":"+key;
  if(!formalRestFormatter(key,path)||!(wasm+old.formatter()).equals(path))throw restFormatterDrift();
  target=ConsolePluginRuntime.preserve(this,target);
  String wanted=digest(target);
  lease.run();
  var rows=catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  if(!rows.isEmpty()){
   var row=rows.getFirst();var state=row.get("state");
   if(!path.equals(row.get("resource_path"))||!wanted.equals(row.get("desired_digest"))||!formatterPut(row))throw restFormatterDrift();
   if(Set.of("UPDATED","APPLIED").contains(state))return false;
   if(!"PLANNED".equals(state)||row.get("applied_uid")!=null||row.get("rest_formatter_put_version")!=null)throw restFormatterDrift();
   requireOrderedFormatterBaseline(job,key,row,journalRequest(false,path,"GET",null,cap));
   return true;
  }
  var live=journalRequest(false,path,"GET",null,cap);
  owned(live,cap);
  String baseline=digest(live),uid=uid(live);
  if(!validFormatterReply(target,live,uid,baseline)||baseline.equals(wanted)
      ||map(live.get("metadata")).get("deletionTimestamp")!=null)throw restFormatterDrift();
  var spec=map(live.get("spec"));
  if(!(spec.get("matchRules") instanceof List<?> rules)||rules.size()!=1)throw restFormatterDrift();
  var rule=map(rules.getFirst());
  if(!(rule.get("ingress") instanceof List<?> routes)||!routes.contains(old.name())||!Boolean.FALSE.equals(rule.get("configDisable"))
      ||!(rule.get("config") instanceof Map<?,?>)||!old.digest().equals(RestMcpFormalObserver.formatterDigest(map(rule.get("config")))))
   throw restFormatterDrift();
  var bindings=catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",cap,path);
  if(bindings.size()!=1||!uid.equals(bindings.getFirst().get("resource_uid"))||!baseline.equals(bindings.getFirst().get("spec_digest")))
   throw restFormatterDrift();
  lease.run();
  if(catalog.db.update("""
     INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,baseline_digest,
       desired_digest,encrypted_baseline,encrypted_target) VALUES(?,?,?,FALSE,?,?,?,?,?)
     """,id,key,path,uid,baseline,wanted,catalog.vault.encrypt(encode(live),context),catalog.vault.encrypt(encode(target),context))!=1)
   throw restFormatterDrift();
  return true;
 }
 private void requireOrderedFormatterBaseline(Map<String,Object> job,String key,Map<String,Object> row,Map<String,Object> live){
  var baseline=json.readValue(catalog.vault.decrypt((String)row.get("encrypted_baseline"),job.get("id")+":"+key),Map.class);
  String version=resourceVersion(baseline);
  if(version==null||!version.equals(resourceVersion(live))
    ||!validFormatterReply(baseline,live,(String)row.get("resource_uid"),row.get("baseline_digest"))
    ||map(live.get("metadata")).get("deletionTimestamp")!=null)throw restFormatterDrift();
 }

 /** Worker SWITCH for a single, exact, unchanged entry. Production admission remains closed. */
 void switchOrderedRestMcp(Map<String,Object> job,Interface old,Interface next,Runnable lease){
  if(!"SWITCH".equals(job.get("phase")))throw RestMcpRouteJournal.conflict();
  var change=orderedRestMcpChange(job,old,next);
  var plugin=new McpRestNative(this);
  String key="mcp-rest:formal:"+next.key(),path=wasm+change.next().formatter();
  // The ordered transition proves the exact formal mount at each stage. The independent
  // preview formatter owns the hidden route; sharing it would fail that proof (and let
  // a preview response say nothing about which formatter served the formal path).
  var target=plugin.formatterResource(job,next,"formal",formalNames(next));
  switchOrderedRestMcp(job,change,key,path,target,lease);
 }
 private RestMcpOrderedRouteStage.Change orderedRestMcpChange(Map<String,Object> job,Interface old,Interface next){
  if(!orderedRestMcpPair(old,next)||!(job.get("previous_revision_id") instanceof String revision)||revision.isBlank()
     ||connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)
   throw RestMcpRouteJournal.conflict();
  var oldJob=new LinkedHashMap<>(job);oldJob.put("revision_id",revision);
  var formal=new RestMcpFormalPublication(this);
  if(!formal.usesObserver(oldJob,old)||!formal.usesObserver(job,next)
    ||formalNames(old).size()!=1||formalNames(next).size()!=1)throw RestMcpFormalObserver.unavailable();
  var stage=new RestMcpOrderedRouteStage(this);var plugin=new McpRestNative(this);
  return new RestMcpOrderedRouteStage.Change(orderedRestMcpLayout(oldJob,old,plugin),orderedRestMcpLayout(job,next,plugin),stage.formalTarget(job,next));
 }
 void switchOrderedRestMcp(Map<String,Object> job,RestMcpOrderedRouteStage.Change change,String key,String path,
                           Map<String,Object> target,Runnable lease){
  var stage=new RestMcpOrderedRouteStage(this);
  boolean untouched=reserveOrderedFormatter(job,key,path,target,change.old(),lease);
  if(untouched)stage.normalize(job,change,lease);
  stage.requireCurrentForwardRoute(job,change,untouched,lease);
  step(job,key,path,c->target,false,lease,false,null,true);
  stage.applyTarget(job,change,lease);
 }
 private RestMcpOrderedRouteStage.Layout orderedRestMcpLayout(Map<String,Object> job,Interface i,McpRestNative plugin){
  String rewrite=McpRestNative.perToolPaths(i.restMcp())?null:i.upstreamPath();
  return new RestMcpOrderedRouteStage.Layout(stable(i),i.path(),rewrite,plugin.name(i,"formal",job),
    RestMcpFormalObserver.formatterDigest(plugin.config(job,i)));
 }
 private static boolean orderedRestMcpPair(Interface old,Interface next){
  return old.restMcp()!=null&&next.restMcp()!=null&&old.interfaceId().equals(next.interfaceId())&&old.path().equals(next.path())
    &&McpRestNative.perToolPaths(old.restMcp())!=McpRestNative.perToolPaths(next.restMcp());
 }

 private boolean formalRestFormatter(String key,String path){
  return path.startsWith(wasm+"platform-mcprest-")&&(key.startsWith("mcp-rest:formal:")
    ||key.startsWith(McpRestNative.FORMAL_CLEANUP)||key.startsWith("mcp-rest-remove:"));
 }
 private boolean formatterPut(Map<String,Object> record){
  return record.get("resource_uid")!=null&&!digest(null).equals(record.get("desired_digest"))&&!unchangedStep(record);
 }
 private boolean matchesFormatterPutReceipt(Map<String,Object> record,Map<String,Object> live){
  return record.get("rest_formatter_put_version") instanceof String version&&version.equals(resourceVersion(live))
    &&Objects.equals(record.get("resource_uid"),record.get("applied_uid"))
    &&Objects.equals(record.get("applied_uid"),uid(live))&&Objects.equals(record.get("desired_digest"),digest(live));
 }
 private boolean matchesFormatterWriteReceipt(Map<String,Object> record,Map<String,Object> live){
  if(formatterPut(record))return matchesFormatterPutReceipt(record,live);
  return record.get("resource_uid")==null&&record.get("rest_formatter_create_version") instanceof String version
    &&version.equals(resourceVersion(live))&&Objects.equals(record.get("applied_uid"),uid(live))
    &&Objects.equals(record.get("desired_digest"),digest(live));
 }
 private static String formatterParentKey(String cleanupKey){
  return "mcp-rest:formal:"+cleanupKey.substring(McpRestNative.FORMAL_CLEANUP.length());
 }
 static String resourceVersion(Map<String,Object> r){
  if(r==null||!(r.get("metadata") instanceof Map<?,?> meta))return null;
  return meta.get("resourceVersion") instanceof String text&&text.matches("[\\x21-\\x7e]{1,256}")?text:null;
 }
 private boolean validFormatterReply(Map<String,Object> target,Map<String,Object> reply,String uid,Object desiredDigest){
  if(uid==null||uid.isBlank()||resourceVersion(reply)==null||!(reply.get("spec") instanceof Map<?,?>))return false;
  var want=map(target.get("metadata"));var got=map(reply.get("metadata"));
  return uid.equals(got.get("uid"))&&got.getOrDefault("labels",Map.of()) instanceof Map<?,?>
    &&got.getOrDefault("annotations",Map.of()) instanceof Map<?,?>
    &&Objects.equals(target.get("apiVersion"),reply.get("apiVersion"))&&Objects.equals(target.get("kind"),reply.get("kind"))
    &&Objects.equals(want.get("name"),got.get("name"))&&Objects.equals(want.get("namespace"),got.get("namespace"))
    &&Objects.equals(desiredDigest,digest(reply));
 }
 private boolean confirmedFormatterDeletion(Map<String,Object> record){
  var state=record.get("state");
  return ("DELETED".equals(state)||"APPLIED_DELETION".equals(state))&&record.get("resource_uid")!=null
    &&record.get("applied_uid")==null&&digest(null).equals(record.get("desired_digest"));
 }
 private static ApiException restFormatterDrift(){
  return new ApiException(409,"NATIVE_DRIFT","无法确认网关上的 MCP 工具转换配置未被修改或删除，本次未继续。请管理员核对网关配置。");
 }
 /** Gives a read-only preparation check the strict creation receipt, not the encrypted target. */
 RestMcpAggregateStage.ResourceReceipt requireRestMcpStageReceipt(Map<String,Object> job,String key,String path,
                                                                Map<String,Object> target,String hidden,
                                                                RestMcpStableEntry.Projection stable,Runnable lease){
  if(!RestMcpAggregateStage.stagePath(this,key,path))throw RestMcpAggregateStage.drift();
  lease.run();
  var rows=catalog.db.queryForList("""
     SELECT resource_path,state,shared_resource,resource_uid,baseline_digest,desired_digest,applied_uid,rest_mcp_stage_create_version
       FROM capability_native_step WHERE job_id=? AND step_key=?
     """,job.get("id"),key);
  if(rows.size()!=1)throw RestMcpAggregateStage.drift();
  var row=rows.getFirst();
  if(!path.equals(row.get("resource_path"))||!"APPLIED".equals(row.get("state"))
      ||!(Boolean.FALSE.equals(row.get("shared_resource"))||Objects.equals(row.get("shared_resource"),0))
      ||row.get("resource_uid")!=null||!digest(null).equals(row.get("baseline_digest"))
      ||!digest(ConsolePluginRuntime.preserve(this,target)).equals(row.get("desired_digest")))throw RestMcpAggregateStage.drift();
  var live=restMcpStageRequest(key,path,"GET",null,(String)job.get("capability_id"));
  lease.run();
  var expected=map(target.get("metadata"));
  if(stable!=null&&RestMcpAggregateStage.protectedKey(key)&&path.startsWith(wasm)){
   var creation=new RestMcpAggregateStage.ResourceReceipt((String)expected.get("name"),
     (String)row.get("applied_uid"),(String)row.get("rest_mcp_stage_create_version"));
   if(creation.uid()==null||creation.version()==null)throw RestMcpAggregateStage.drift();
   new RestMcpStablePluginJournal(this).requirePreparedHead(job,creation,(String)row.get("desired_digest"),hidden,stable,live);
   lease.run();
   return creation;
  }
  if(!matchesAggregateCreateReceipt(row,live))throw RestMcpAggregateStage.drift();
  var metadata=map(live.get("metadata"));
  if(!Objects.equals(expected.get("namespace"),metadata.get("namespace"))||!Objects.equals(expected.get("name"),metadata.get("name"))
      ||!Objects.equals(target.get("kind"),live.get("kind"))||!Objects.equals(target.get("apiVersion"),live.get("apiVersion"))
      ||metadata.get("deletionTimestamp")!=null)throw RestMcpAggregateStage.drift();
  return new RestMcpAggregateStage.ResourceReceipt((String)metadata.get("name"),uid(live),resourceVersion(live));
 }
 private boolean matchesAggregateCreateReceipt(Map<String,Object> record,Map<String,Object> live){
  return record.get("rest_mcp_stage_create_version") instanceof String version&&version.equals(resourceVersion(live))
    &&record.get("applied_uid") instanceof String id&&id.equals(uid(live))&&Objects.equals(record.get("desired_digest"),digest(live));
 }
 private boolean requiresConfirmedCreate(Map<String,Object> job,String key,String path){
  return strictLegacyIngress(key,path)||formalRestFormatter(key,path)||RestMcpAggregateStage.stagePath(this,key,path)||mergeableRoute(job,key,path)||(path.startsWith(wasm)&&key.startsWith(RequestTargetBlockNative.KIND+":"));
 }
 private boolean strictLegacyIngress(String key,String path){
  return path.startsWith(ingress)&&key.startsWith(LegacyMcpIngress.JOURNAL_PREFIX);
 }
 static boolean isReleasePreparation(Map<String,Object> job){
  return "RELEASE".equals(job.get("kind"))&&"PREPARE".equals(job.get("phase"));
 }
 boolean preparationHasNoNativeWrites(Map<String,Object> job){
  return isReleasePreparation(job)&&catalog.db.queryForObject("""
      SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND baseline_digest<>desired_digest
      """,Integer.class,job.get("id"))==0;
 }
 private static boolean unchangedStep(Map<String,Object> record){
  return Objects.equals(record.get("baseline_digest"),record.get("desired_digest"));
 }
 private static ApiException formatterRollbackConflict(){
  return new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","无法确认 MCP 工具转换配置的写入结果，未自动恢复。请管理员核对网关配置。");
 }
 private Map<String,Map<String,Object>> formatterRollbackHeads(List<Map<String,Object>> records,String cap,Runnable lease){
  var heads=new HashMap<String,Map<String,Object>>();
  for(var tail:records){
   String tailKey=(String)tail.get("step_key");
   if(!tailKey.startsWith(McpRestNative.FORMAL_CLEANUP))continue;
   String key=formatterParentKey(tailKey),path=(String)tail.get("resource_path");
   var parent=records.stream().filter(row->key.equals(row.get("step_key"))).findFirst().orElseThrow(CapabilityNativeAdapter::formatterRollbackConflict);
   if(!formalRestFormatter(tailKey,path)||!path.equals(parent.get("resource_path"))
     ||records.stream().filter(row->path.equals(row.get("resource_path"))).count()!=2
     ||((Number)parent.get("sequence_id")).longValue()>=((Number)tail.get("sequence_id")).longValue()
     ||!Objects.equals(parent.get("desired_digest"),tail.get("baseline_digest"))
     ||parent.get("applied_uid")==null||!Objects.equals(parent.get("applied_uid"),tail.get("resource_uid")))
    throw formatterRollbackConflict();
   if("COMPENSATED".equals(tail.get("state"))&&"COMPENSATED".equals(parent.get("state")))continue;
   Object parentState=parent.get("state");
   if(!Set.of("APPLIED","RESTORING","RESTORED").contains(parentState)||!formatterPut(tail))throw formatterRollbackConflict();
   // A confirmed reverse write, not the forward head, is authoritative on rollback re-entry.
   if("APPLIED".equals(parentState)){
    lease.run();
    requireFormatterRollbackHead(parent,tail,journalRequest(false,path,"GET",null,cap));
   }
   heads.put(key,tail);
  }
  return heads;
 }
 private void requireFormatterRollbackHead(Map<String,Object> parent,Map<String,Object> tail,Map<String,Object> live){
  Object state=tail.get("state");
  boolean valid="PLANNED".equals(state)?tail.get("applied_uid")==null&&tail.get("rest_formatter_put_version")==null
     &&matchesFormatterWriteReceipt(parent,live)
    : ("UPDATED".equals(state)||"APPLIED".equals(state))&&matchesFormatterPutReceipt(tail,live);
  if(!valid)throw formatterRollbackConflict();
 }
 /** Restore an existing formatter directly from the newest forward receipt. The caller
  * must put any dependent route into a safe state before invoking this conditional write.
  * The reverse response is committed before readback so observation failures are retryable.
  */
 private void restoreFormatterPut(Map<String,Object> job,Map<String,Object> record,Map<String,Object> head,Runnable lease){
  if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
   throw new IllegalStateException("Native formatter restore inside SQL transaction");
  String id=(String)job.get("id"),cap=(String)job.get("capability_id");
  String key=(String)record.get("step_key"),path=(String)record.get("resource_path");
  String expectedUid=(String)record.get("resource_uid"),baselineDigest=(String)record.get("baseline_digest");
  var baseline=json.readValue(catalog.vault.decrypt((String)record.get("encrypted_baseline"),id+":"+key),Map.class);
  if(!validFormatterReply(baseline,baseline,expectedUid,baselineDigest))throw formatterRollbackConflict();
  owned(baseline,cap);
  Object state=record.get("state");
  String version;
  lease.run();
  if("RESTORED".equals(state)){
   version=(String)record.get("rest_formatter_restore_version");
   if(version==null||!expectedUid.equals(record.get("restored_uid")))throw formatterRollbackConflict();
  }else{
   // An attempt without a receipt may have reached Kubernetes. Never infer authorship
   // from matching content and never repeat it, even if the old configuration is live.
   if(!Set.of("UPDATED","APPLIED").contains(state)||record.get("rest_formatter_restore_version")!=null)
    throw formatterRollbackConflict();
   var live=journalRequest(false,path,"GET",null,cap);
   if(head!=null)requireFormatterRollbackHead(record,head,live);
   else if(!matchesFormatterPutReceipt(record,live))throw formatterRollbackConflict();
   if(map(live.get("metadata")).get("deletionTimestamp")!=null)throw formatterRollbackConflict();
   var target=copy(baseline);var meta=map(target.get("metadata"));
   String before=resourceVersion(live);
   meta.put("resourceVersion",before);meta.put("uid",expectedUid);
   meta.remove("creationTimestamp");meta.remove("managedFields");target.remove("status");
   lease.run();
   if(catalog.db.update("""
       UPDATE capability_native_step SET state='RESTORING' WHERE job_id=? AND step_key=? AND state=?
       AND restored_uid IS NULL AND rest_formatter_restore_version IS NULL
       """,id,key,state)!=1)throw formatterRollbackConflict();
   lease.run();
   var reply=journalRequest(false,path,"PUT",target,cap);
   version=resourceVersion(reply);
   if(version==null||version.equals(before)||!validFormatterReply(target,reply,expectedUid,baselineDigest))
    throw formatterRollbackConflict();
   lease.run();
   if(catalog.db.update("""
       UPDATE capability_native_step SET state='RESTORED',restored_uid=?,rest_formatter_restore_version=?
       WHERE job_id=? AND step_key=? AND state='RESTORING' AND rest_formatter_restore_version IS NULL
       """,expectedUid,version,id,key)!=1)throw formatterRollbackConflict();
  }
  var actual=journalRequest(false,path,"GET",null,cap);
  if(!version.equals(resourceVersion(actual))||!validFormatterReply(baseline,actual,expectedUid,baselineDigest))
   throw formatterRollbackConflict();
  catalog.tx.executeWithoutResult(s->{
   lease.run();
   var bindings=catalog.db.queryForList("""
      SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=? FOR UPDATE
      """,cap,path);
   if(bindings.size()!=1||!expectedUid.equals(bindings.getFirst().get("resource_uid")))throw formatterRollbackConflict();
   Object digest=bindings.getFirst().get("spec_digest");
   if(!baselineDigest.equals(digest)&&!Objects.equals(digest,record.get("desired_digest"))
       &&(head==null||!Objects.equals(digest,head.get("desired_digest"))))throw formatterRollbackConflict();
   if(catalog.db.update("""
       UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state='RESTORED'
       AND restored_uid=? AND rest_formatter_restore_version=?
       """,id,key,expectedUid,version)!=1)throw formatterRollbackConflict();
   if(head!=null&&catalog.db.update("""
       UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state=?
       """,id,head.get("step_key"),head.get("state"))!=1)throw formatterRollbackConflict();
   catalog.db.update("UPDATE capability_native_binding SET spec_digest=? WHERE capability_id=? AND resource_path=? AND resource_uid=?",
       baselineDigest,cap,path,expectedUid);
  });
 }

 private record OrderedRollback(RestMcpOrderedRouteStage.Change change,Map<String,Object> parent,Map<String,Object> head) {}
 private Set<String> rollbackOrderedRestMcp(Map<String,Object> job,List<Map<String,Object>> records,
                                           Map<String,Map<String,Object>> heads,Runnable lease){
  var staged=records.stream().map(row->row.get("step_key").toString()).filter(key->key.startsWith(RestMcpRouteJournal.PREFIX)).toList();
  if(staged.isEmpty())return Set.of();
  if(!"RELEASE".equals(job.get("kind"))||!(job.get("previous_revision_id") instanceof String prior)
     ||!(job.get("revision_id") instanceof String target))throw RestMcpRouteJournal.conflict();
  var previous=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
    String.class,prior,job.get("capability_id")));
  var next=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
    String.class,target,job.get("capability_id")));
  var handled=new HashSet<String>();var actions=new ArrayList<OrderedRollback>();
  var byKey=records.stream().collect(java.util.stream.Collectors.toMap(row->row.get("step_key").toString(),row->row));
  for(var iface:next.interfaces()){
   String name=stable(iface);
   if(!staged.contains(RestMcpRouteJournal.PREFIX+"normalize:"+name))continue;
   var old=previous.interfaces().stream().filter(i->orderedRestMcpPair(i,iface)).findFirst().orElseThrow(RestMcpRouteJournal::conflict);
   var change=orderedRestMcpChange(job,old,iface);
   var routeKeys=RestMcpOrderedRouteStage.scopedKeys(change);
   String formatterKey="mcp-rest:formal:"+iface.key(),cleanupKey=McpRestNative.FORMAL_CLEANUP+iface.key();
   var parent=byKey.get(formatterKey);var head=heads.get(formatterKey);
   if(parent==null||!(wasm+change.next().formatter()).equals(parent.get("resource_path"))||!formatterPut(parent)
      ||byKey.containsKey(cleanupKey)&&head==null&&!("COMPENSATED".equals(parent.get("state"))
        &&"COMPENSATED".equals(byKey.get(cleanupKey).get("state"))))throw RestMcpRouteJournal.conflict();
   for(var claimed:records){
    Object path=claimed.get("resource_path"),key=claimed.get("step_key");
    if((ingress+name).equals(path)&&!routeKeys.contains(key)
       ||parent.get("resource_path").equals(path)&&!formatterKey.equals(key)&&!cleanupKey.equals(key))
     throw RestMcpRouteJournal.conflict();
   }
   handled.addAll(routeKeys);handled.add(formatterKey);handled.add(cleanupKey);
   actions.add(new OrderedRollback(change,parent,head));
  }
  if(!handled.containsAll(staged))throw RestMcpRouteJournal.conflict();
  for(var action:actions)restoreOrderedRestMcp(job,action.change(),action.parent(),action.head(),lease);
  return handled;
 }

 void restoreOrderedRestMcp(Map<String,Object> job,RestMcpOrderedRouteStage.Change change,
                           Map<String,Object> parent,Map<String,Object> head,Runnable lease){
  String key=(String)parent.get("step_key"),path=(String)parent.get("resource_path"),cap=(String)job.get("capability_id");
  if(!path.equals(wasm+change.old().formatter())||!formalRestFormatter(key,path)||!formatterPut(parent))throw formatterRollbackConflict();
  var stage=new RestMcpOrderedRouteStage(this);
  Object state=parent.get("state");
  boolean untouched="PLANNED".equals(state);
  boolean forward=Set.of("UPDATED","APPLIED").contains(state);
  if(!untouched&&!forward&&!Set.of("RESTORED","COMPENSATED").contains(state))throw formatterRollbackConflict();
  if(untouched&&(head!=null||parent.get("applied_uid")!=null||parent.get("rest_formatter_put_version")!=null))throw formatterRollbackConflict();
  boolean normalized=stage.normalizationApplied(job,change,lease);
  if(!normalized&&!untouched)throw formatterRollbackConflict();
  if(forward){
   lease.run();
   var current=journalRequest(false,path,"GET",null,cap);
   if(head!=null)requireFormatterRollbackHead(parent,head,current);
   else if(!matchesFormatterPutReceipt(parent,current))throw formatterRollbackConflict();
   stage.prepareRestore(job,change,lease);
  }
  if(forward||"RESTORED".equals(state)){
   restoreFormatterPut(job,parent,head,lease);
   parent=catalog.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job.get("id"),key);
  }
  requireOrderedRestoredFormatter(job,key,path,parent,untouched,lease);
  if(normalized){
   stage.restore(job,change,lease);
   requireOrderedRestoredFormatter(job,key,path,parent,untouched,lease);
  }
 }
 private void requireOrderedRestoredFormatter(Map<String,Object> job,String key,String path,Map<String,Object> row,
                                             boolean untouched,Runnable lease){
  lease.run();
  var current=journalRequest(false,path,"GET",null,(String)job.get("capability_id"));
  if(untouched){requireOrderedFormatterBaseline(job,key,row,current);return;}
  var baseline=json.readValue(catalog.vault.decrypt((String)row.get("encrypted_baseline"),job.get("id")+":"+key),Map.class);
  if(!"COMPENSATED".equals(row.get("state"))||!(row.get("rest_formatter_restore_version") instanceof String version)
     ||!version.equals(resourceVersion(current))||!Objects.equals(row.get("restored_uid"),row.get("resource_uid"))
     ||!validFormatterReply(baseline,current,(String)row.get("restored_uid"),row.get("baseline_digest"))
     ||map(current.get("metadata")).get("deletionTimestamp")!=null)throw formatterRollbackConflict();
 }

 void rollback(Map<String,Object> job,Runnable lease){
  if(LegacyMcpProtectedReleaseAdmission.PROFILE.equals(job.get("execution_profile")))
   throw LegacyMcpProtectedReleaseBinding.conflict();
  if(RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile")))throw RestMcpAggregateStage.drift();
  rollbackJournal(job,lease,false);
 }
 void rollbackRestMcpPreparation(Map<String,Object> job,Runnable lease){
  if(!RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))
    ||!Set.of(RestMcpReleaseHandoff.VERIFIED,RestMcpReleaseHandoff.PREPARED).contains(job.get("phase")))
   throw RestMcpAggregateStage.drift();
  rollbackJournal(job,lease,true);
 }
 private void rollbackJournal(Map<String,Object> job,Runnable lease,boolean aggregateOnly){
  String id=(String)job.get("id"),cap=(String)job.get("capability_id");
  var records=catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? ORDER BY sequence_id DESC",id);
  if(aggregateOnly && records.stream().anyMatch(row -> {
   String key=(String)row.get("step_key"),path=(String)row.get("resource_path");
   return !RestMcpStablePluginJournal.promotionKey(key)
     &&(!RestMcpAggregateStage.protectedKey(key)||!RestMcpAggregateStage.stagePath(this,key,path));
  }))throw RestMcpAggregateStage.drift();
  if(enabled)bindTarget();
  var promoted=aggregateOnly?new RestMcpStablePluginJournal(this).compensatePreparation(job,records,lease):Set.<String>of();
  // A whole-object restore could reinstall a withdrawn Key. Legacy auth must have scoped compensation.
  if(records.stream().anyMatch(row->row.get("step_key").toString().startsWith(LegacyMcpAuthJournal.PREFIX)
      ||row.get("step_key").toString().startsWith(LegacyMcpProtectionJournal.PREFIX)
      ||row.get("step_key").toString().startsWith(LegacyMcpProtectedNativeJournal.PREFIX)))
   throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","旧版 MCP 鉴权需要按范围核对与恢复；未重新发放已撤除的临时 Key");
  var nativeAi=new MarketNativeAiRoute(this);
  for(var row:records)if(row.get("resource_path").toString().startsWith(MarketNativeAiRoute.PATH)
      &&Set.of("AI_WRITING","AI_RESTORING").contains(row.get("state"))
      &&!nativeAi.unmodifiedRerankCreate(job,row,lease))throw MarketNativeAiRoute.conflict();
  var formatterHeads=formatterRollbackHeads(records,cap,lease);
  var handled=rollbackOrderedRestMcp(job,records,formatterHeads,lease);
  boolean switchedMigration=ModelScopeMigration.applies(job)&&records.stream().anyMatch(r->r.get("step_key").toString().startsWith("stable:"));
  for(var record:records){
   if("COMPENSATED".equals(record.get("state"))||handled.contains(record.get("step_key"))||promoted.contains(record.get("step_key")))continue;
   lease.run();
   String key=(String)record.get("step_key"),path=(String)record.get("resource_path");
   if(path.startsWith(MarketNativeAiRoute.PATH)){
    new MarketNativeAiRoute(this).rollback(job,record,lease);
    continue;
   }
   if(key.startsWith("model-dispatch:")){
    // A compensated declaration is not yet a restored route in each worker.
    // Observe its original destinations and mappings before removing or reverting the new filter.
    var routeStep="stable:"+key.substring("model-dispatch:".length());
    for(var routeRecord:records)if(routeStep.equals(routeRecord.get("step_key"))){
     var routePath=routeRecord.get("resource_path").toString();
     if(!routePath.startsWith(MarketNativeAiRoute.PATH))throw ModelDispatchReplicaWitness.unavailable();
     new LegacyModelDispatchRetirement(this).requireRollbackRoute(routePath,lease);
    }
   }
   // Restore the formatter once, at the original step's position: the route must be restored
   // first. Never reinstall an intermediate preview rule or mistake a new rollback RV for a PUT receipt.
   if(key.startsWith(McpRestNative.FORMAL_CLEANUP))continue;
   var formatterHead=formatterHeads.get(key);
   // step() never issues a write when the baseline equals the desired digest.
   // Do not rebind the resource or treat a later administrator edit as our change.
   boolean formalFormatter=formalRestFormatter(key,path);
   boolean aggregateStage=RestMcpAggregateStage.stageKey(key);
   if(formalFormatter&&formatterPut(record)&&!"PLANNED".equals(record.get("state"))){
    restoreFormatterPut(job,record,formatterHead,lease);
    continue;
   }
   if((isReleasePreparation(job)||formalFormatter)&&unchangedStep(record)){
    catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED',restored_uid=NULL WHERE job_id=? AND step_key=?",id,key);
    continue;
   }
   // Keep the staged dispatcher while a replica can still be using the scoped route.
   if(switchedMigration&&"prepare-operation-dispatch".equals(key))
    verifyRestoredGrants(job,ModelScopeMigration.replicas(catalog.modelScopeMigrationGateways),lease);
   boolean strictIngress=strictLegacyIngress(key,path);
   if((strictIngress||formalFormatter)&&"CREATING".equals(record.get("state"))&&record.get("applied_uid")==null)
    throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","上次创建未得到网关确认，不能仅凭当前资源状态继续恢复");
   var current=journalRequest(key,strictIngress,path,"GET",null,cap);var baseline=json.readValue(catalog.vault.decrypt((String)record.get("encrypted_baseline"),id+":"+key),Map.class);
   String baselineDigest=(String)record.get("baseline_digest");
   if(formatterHead!=null)requireFormatterRollbackHead(record,formatterHead,current);
   else if(formalFormatter&&formatterPut(record)){
    var state=record.get("state");
    boolean unwritten="PLANNED".equals(state)&&record.get("applied_uid")==null
      &&record.get("rest_formatter_put_version")==null&&Objects.equals(record.get("resource_uid"),uid(current))
      &&Objects.equals(baselineDigest,digest(current));
    if(!unwritten)throw formatterRollbackConflict();
   }
   if(aggregateStage){
    var state=record.get("state");
    boolean valid=RestMcpAggregateStage.stagePath(this,key,path)&&baseline==null&&record.get("resource_uid")==null;
    boolean unwritten="PLANNED".equals(state)&&current==null&&record.get("applied_uid")==null
      &&record.get("rest_mcp_stage_create_version")==null;
    boolean acknowledged=("APPLIED".equals(state)||"CREATING".equals(state))&&record.get("applied_uid")!=null
      &&record.get("rest_mcp_stage_create_version")!=null&&(current==null||matchesAggregateCreateReceipt(record,current));
    if(!valid||!unwritten&&!acknowledged)throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT",
      "无法确认本次准备的 MCP 网关资源由市场创建且未被改动，未自动清理。请管理员核对网关配置。");
   }
   String expectedDigest=baselineDigest;
   var restored=catalog.db.queryForList("SELECT restored_uid FROM capability_native_step WHERE job_id=? AND resource_path=? AND state='COMPENSATED' AND sequence_id>? AND (?=FALSE OR baseline_digest<>desired_digest) ORDER BY sequence_id LIMIT 1",id,path,record.get("sequence_id"),isReleasePreparation(job));
   String expectedUid=restored.isEmpty()?(String)record.get("applied_uid"):(String)restored.getFirst().get("restored_uid");
   if(expectedUid==null&&baseline!=null)expectedUid=(String)record.get("resource_uid");
   boolean dispatchRollback=key.startsWith("model-dispatch:") ||
     key.startsWith("model-dispatch-remove:")&&baseline!=null && "RELEASE".equals(job.get("kind"));
   boolean dispatchRestored=dispatchRollback&&"RESTORED".equals(record.get("state"));
   if(dispatchRestored){
    expectedUid=(String)record.get("restored_uid");
    if(!Objects.equals(expectedUid,uid(current))||!baselineDigest.equals(digest(current)))
     throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","待观察的模型分流配置已被改动");
   }
   if(expectedUid==null&&current!=null&&baseline==null&&requiresConfirmedCreate(job,key,path))
    throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","无法确认当前原生资源由该次发布创建，不能自动删除");
   if(expectedUid!=null&&current!=null&&!expectedUid.equals(uid(current)))throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","网关资源已重建，不能恢复旧配置");
   if(strictIngress&&current!=null)LegacyMcpIngress.readOccupant(connection,cap,path.substring(ingress.length()),current);
   // Never recreate a missing prefix during compensation without a fresh whole-prefix authorization.
   if(baseline!=null&&current==null){
    if(formalRestFormatter(key,path)&&!confirmedFormatterDeletion(record))
     throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","网关上的 MCP 工具转换配置已缺失，且无法确认由市场删除，未自动重建。请管理员核对网关配置。");
    if(strictIngress||(mergeableRoute(job,key,path)&&!Objects.equals(record.get("desired_digest"),digest(null))))
     throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","网关路由已被删除，不能自动重建");
   }

   if(!digest(current).equals(baselineDigest)){
    Map<String,Object> restore=baseline;
    Object forwardDigest=formatterHead!=null&&!"PLANNED".equals(formatterHead.get("state"))
     ?formatterHead.get("desired_digest"):record.get("desired_digest");
    if(!digest(current).equals(forwardDigest)
        && !("probe-auth".equals(key)&&new MarketNativeAiRoute(this).probeAuthAfterPreviewRollback(job,record,current))
        && !("switch-auth".equals(key)&&(nativeAi.switchAuthAfterRerankRollback(job,record,current,lease)
          ||nativeAi.switchAuthAfterSplitGrantRollback(job,record,baseline,current,lease)))
        && !(baseline==null&&current!=null&&new OperationCaptureNative(this).matchesUnpublishedRotation(job,record,current))){
     if(current==null||baseline==null||!"APPLIED".equals(record.get("state"))||!mergeableRoute(job,key,path)||expectedUid==null)
      throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","恢复时检测到外部改动");
     var applied=json.readValue(catalog.vault.decrypt((String)record.get("encrypted_target"),id+":"+key),Map.class);
     restore=NativeRoutePublicationMerge.merge(applied,current,baseline,"ROLLBACK_NATIVE_CONFLICT");
     expectedDigest=digest(restore);
    }
    lease.run();
    if(restore==null){
     if(current!=null)journalRequest(key,strictIngress,path,"DELETE",Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid",uid(current),"resourceVersion",map(current.get("metadata")).get("resourceVersion"))),cap);
     expectedUid=null;
    }else{
     var target=copy(restore);var meta=map(target.get("metadata"));
     meta.remove("resourceVersion");meta.remove("uid");meta.remove("creationTimestamp");meta.remove("managedFields");target.remove("status");
     if(current==null)expectedUid=uid(request(path.substring(0,path.lastIndexOf('/')),"POST",target));
     else{
      meta.put("resourceVersion",map(current.get("metadata")).get("resourceVersion"));meta.put("uid",uid(current));
      journalRequest(strictIngress,path,"PUT",target,cap);
     }
    }
   }
   var actual=journalRequest(key,strictIngress,path,"GET",null,cap);
   if(expectedUid!=null&&!expectedUid.equals(uid(actual)))throw new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","网关资源身份在恢复期间发生变化");
   if(!digest(actual).equals(expectedDigest))throw new ApiException(503,"ROLLBACK_NOT_APPLIED","恢复配置未确认");
   if(dispatchRollback&&!dispatchRestored){
    // Save the confirmed rollback identity before a replica observation which can time out.
    catalog.tx.executeWithoutResult(tx->{
     lease.run();
     if(catalog.db.update("UPDATE capability_native_step SET state='RESTORED',restored_uid=? WHERE job_id=? AND step_key=? AND state=?",
        uid(actual),id,key,record.get("state"))!=1)throw ModelDispatchReplicaWitness.unavailable();
    });
   }
   if(key.startsWith("model-dispatch:")){
    var dispatch=new LegacyModelDispatchRetirement(this);
    String iface=key.substring("model-dispatch:".length());
    if(actual==null)dispatch.requireDetached(iface,lease);
    else dispatch.witnessMounted(iface,actual,lease);
   }else if(key.startsWith("model-dispatch-remove:") && actual!=null && "RELEASE".equals(job.get("kind"))) {
    // A rollback of a downgrade first reloads the former dispatcher over the
    // compatible dual route, then restores the narrower provider projection.
    new LegacyModelDispatchRetirement(this).witnessMounted(key.substring("model-dispatch-remove:".length()),actual,lease);
   }
   catalog.tx.executeWithoutResult(s->{
    if(formalFormatter||aggregateStage||dispatchRollback)lease.run();
    catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED',restored_uid=? WHERE job_id=? AND step_key=?",uid(actual),id,key);
    if(formatterHead!=null)catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=?",id,formatterHead.get("step_key"));
    if(!aggregateStage&&!Boolean.TRUE.equals(record.get("shared_resource"))&&!Objects.equals(record.get("shared_resource"),1))
     catalog.db.update("INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE resource_uid=VALUES(resource_uid),spec_digest=VALUES(spec_digest)",cap,path,uid(actual),digest(actual));
   });
  }
  if(!aggregateOnly&&!"TRIAL_PREPARE".equals(job.get("kind"))&&job.get("previous_revision_id")!=null
      &&!(isReleasePreparation(job)&&records.stream().allMatch(CapabilityNativeAdapter::unchangedStep)))
   verifyRestoredGrants(job,List.of(),lease);
 }
 void verifyRestoredGrants(Map<String,Object> job,List<String> replicas,Runnable lease){
  var previous=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",
      String.class,job.get("previous_revision_id")));
  var verify=new LinkedHashMap<>(job);
  verify.put("revision_id",job.get("previous_revision_id"));
  var grants=catalog.db.queryForList("""
      SELECT g.* FROM capability_grant g JOIN application a ON a.id=g.app_id
      WHERE g.capability_id=? AND g.state IN ('ACTIVE','REVOKING') AND a.status IN ('ACTIVE','ROTATING_KEY')
      """,job.get("capability_id"));
  for(var grant:grants){
   var scope=json.readValue((String)grant.get("scope_json"),List.class);
   var credentials=catalog.db.queryForList("""
       SELECT c.id,c.encrypted_value FROM application a JOIN credential c ON c.id=a.current_credential_id
       WHERE a.id=? AND c.state='ACTIVE'
       """,grant.get("app_id"));
   if(credentials.isEmpty())throw new ApiException(503,"ROLLBACK_KEY_NOT_READY","旧服务调用尚未确认");
   var credential=credentials.getFirst();
   String appKey=catalog.vault.decrypt((String)credential.get("encrypted_value"),(String)credential.get("id"));
   for(var iface:previous.interfaces())if(scope.contains(iface.interfaceId())){
    lease.run();
    if(replicas.isEmpty())probe(verify,iface,false,appKey,true);
    else verifyMigrationReplicas(verify,iface,false,appKey,replicas,lease);
   }
  }
 }
 // Old workers may already have created preview resources. Never create or probe
 // them on the new path; the journal is the authority for retiring them.
 boolean hasPublicationStep(Map<String,Object> job,String key){
  return Objects.equals(1,catalog.db.queryForObject(
    "SELECT EXISTS(SELECT 1 FROM capability_native_step WHERE job_id=? AND step_key=?)",Integer.class,job.get("id"),key));
 }
 boolean hasLegacyPublicationPreview(Map<String,Object> job){return hasPublicationStep(job,"probe-auth");}
 String legacyPreviewStep(Interface i){return "hidden:"+(i.aiRouting()==null?i.interfaceId():i.key());}
 List<Interface> preflightInterfaces(Snapshot snapshot){
  var out=new ArrayList<Interface>();
  for(var i:snapshot.interfaces())if(i.aiRouting()==null)out.add(i);else for(var d:i.aiRouting().deployments()){
   var single=new AiDeployment(d.deploymentId(),d.upstreamId(),d.upstreamPath(),d.upstreamModel(),100);
   out.add(new Interface(i.interfaceId(),i.key()+"-"+d.deploymentId(),i.path(),i.protocol(),null,null,i.probe(),new AiRouting(i.aiRouting().logicalModel(),List.of(single)),null,null,null,null,i.requestValidation(),null,null,i.messageTransform()).withOperation(i.operation()));
  }
  return out;
 }
 List<String> formalNames(Interface i){var failover=new NativeModelFailoverPublication(this);if(failover.declared(i))return failover.routes(i);var out=new ArrayList<String>();out.add(stable(i));if(AiSessionNative.enabled(i))for(var d:i.aiRouting().deployments())out.add(new AiSessionNative(this).routeName(i,d));if(AiDynamicNative.enabled(i))for(var d:i.aiRouting().deployments())out.add(new AiDynamicNative(this).routeName(i,d));return out;}
 String stable(Interface i){return stableName(i);}
 static String stableName(Interface i){return MarketNativeAiRoute.uses(i)
   ?MarketNativeAiRoute.mount(name("market-model-",i.interfaceId().replaceFirst("^interface-","")))
   :name("platform-route-",i.interfaceId());}
 String hidden(Map<String,Object> job,Interface i){if(MarketNativeAiRoute.uses(i))return MarketNativeAiRoute.mount("market-probe-"+hashing.digest(List.of(job.get("id"),i.interfaceId())).substring(0,32));return name("platform-probe-",(String)job.get("id"))+"-"+hashing.digest(i.key()).substring(0,6);}
 String hiddenPath(Map<String,Object> job,Interface i){
  boolean nativeAi=MarketNativeAiRoute.uses(i);
  String segment=nativeAi?MarketNativeAiRoute.previewSegment(i.key(),i.interfaceId()):i.key();
  return "/_platform_preflight/"+job.get("id")+"/"+segment+(nativeAi?Objects.toString(i.protocol().path,""):i.aiRouting()==null?"":"/v1/chat/completions");
 }
 Map<String,Object> route(Map<String,Object> job,Interface i,boolean probe){if(MarketNativeAiRoute.uses(i))throw MarketNativeAiRoute.conflict();if(i.aiRouting()!=null)return new OperationSelectorNative(this).route(i,ConsoleRouteOptions.apply(this,job,i,new AiPoolNative(this).route(job,i,probe),probe));var u=GatewaySourceRuntime.upstream(this,i.upstreamId());var a=new LinkedHashMap<String,Object>();a.put("higress.io/destination",GatewaySourceRuntime.destination(catalog,i.upstreamId(),u));if(McpRestNative.perToolPaths(i.restMcp())||!probe&&i.pathRewrite()!=null){a.put("higress.io/enable-rewrite","false");}else{a.put("higress.io/enable-rewrite","true");a.put("higress.io/rewrite-path",i.upstreamPath());}a.put("higress.io/ignore-path-case","false");a.put("higress.io/proxy-next-upstream","off");a.put(CallGuidePublication.RESPONSE_HEADER,"X-Platform-Revision "+job.get("revision_id"));if("HTTPS".equals(u.get("scheme")))a.put("higress.io/backend-protocol","HTTPS");
  if(NativeAiProviderAccess.rewritesInAiProxy(u,i.protocol(),probe?hiddenPath(job,i):i.path())){
   // The AI proxy has already mapped this request path before Envoy applies the Ingress rewrite.
   a.put("higress.io/enable-rewrite","false");
   a.remove("higress.io/rewrite-path");
  }
  GatewaySourceRuntime.httpsVirtualHost(u).ifPresent(host->a.put("higress.io/upstream-vhost",host));
  if("GATEWAY_ONLY".equals(u.get("auth_mode")))a.put("higress.io/request-header-control-remove","Authorization");if("FIXED_UPSTREAM_CREDENTIAL".equals(u.get("auth_mode")))a.put("higress.io/request-header-control-update","Authorization "+catalog.vault.decrypt((String)u.get("encrypted_credential"),i.upstreamId()));
  if(!probe)RouteCors.annotations(i.cors(),a);
  if(probe&&i.restMcp()!=null){a.put("higress.io/destination",McpRestNative.PROBE_REGISTRY+".dns:9");a.remove("higress.io/backend-protocol");a.remove("higress.io/request-header-control-update");a.put("higress.io/request-header-control-remove","Authorization");}
  var path=Map.of("path",probe?hiddenPath(job,i):i.path(),"pathType","Exact","backend",Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",connection.bridgeName)));
  var route=new OperationSelectorNative(this).route(i,ConsoleRouteOptions.apply(this,job,i,resource("networking.k8s.io/v1","Ingress",probe?hidden(job,i):stable(i),(String)job.get("capability_id"),Map.of("ingressClassName",connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(path))))),a),probe));
  return new RestMcpFormalPublication(this).markRoute(job,i,probe,route);
 }
 List<Map<String,Object>> grants(Map<String,Object> job){return catalog.db.queryForList("SELECT g.* FROM capability_grant g JOIN application a ON a.id=g.app_id WHERE g.capability_id=? AND g.state IN ('ACTIVE','APPLYING') AND a.status IN ('ACTIVE','ROTATING_KEY')",job.get("capability_id"));}
 Set<String> allowed(Interface i,List<Map<String,Object>> grants){var out=new TreeSet<String>();for(var g:grants){var scope=json.readValue((String)g.get("scope_json"),List.class);if(scope.contains(i.interfaceId()))out.add(NativeCredentialGateway.consumer((String)g.get("app_id")));}return out;}
 record ProbeIdentity(String consumer,String key){}
 String probeConsumer(Map<String,Object> job){return name("platform-probe-",(String)job.get("id"));}
 ProbeIdentity probeIdentity(Map<String,Object> job,Interface i){
  if(i.aiRouting()==null&&i.restMcp()==null&&i.upstreamId()!=null){
   String key=NativeAiProviderAccess.probeKey(catalog,i.upstreamId());
   if(key!=null)return new ProbeIdentity(NativeServiceCredentials.name(catalog,key),key);
  }
  if(MarketNativeAiRoute.uses(i)&&MarketTrialConsumer.allowed(catalog,i))
   return new ProbeIdentity(MarketTrialConsumer.NAME,MarketTrialConsumer.key(catalog));
  return new ProbeIdentity(probeConsumer(job),(String)context(job).get("probeKey"));
 }
 String credentialProbeScope(){return autoCredentialProbe?(credentialProbeRoute.isBlank()?"platform-probe-credentials":credentialProbeRoute):"";}
 private void verifyAuthScope(Map<String,Object> job,Map<String,Object> live,Set<String> routes){
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return;
  // Native AI deletes remove their exact key-auth rule through the Console API.
  // Only a journaled deletion permits that difference from the preceding auth step.
  var removed=MarketNativeAiRoute.deletedRoutes(this,job);
  if(!NativeSharedRouteRules.select(live,removed).isEmpty())throw NativeSharedRouteRules.conflict();
  routes=new LinkedHashSet<>(routes);routes.removeAll(removed);
  var current=NativeSharedRouteRules.select(live,routes);
  var history=catalog.db.queryForList("""
    SELECT s.job_id,s.step_key,s.desired_digest,s.encrypted_target,s.applied_uid
    FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
    WHERE j.capability_id=? AND s.resource_path=? AND s.state='APPLIED'
      AND ((j.id=? AND s.step_key IN ('probe-auth','switch-auth','verify-formal-auth','final-auth','offline-auth'))
        OR (j.state='SUCCEEDED' AND ((j.kind IN ('RELEASE','GRANT','REVOKE') AND s.step_key='final-auth')
          OR (j.kind='UNPUBLISH' AND s.step_key='offline-auth'))))
    ORDER BY s.sequence_id DESC LIMIT 1
    """,job.get("capability_id"),wasm+connection.authPlugin,job.get("id"));
  if(history.isEmpty()){
   // An initial release must not claim an existing native rule for its route names.
   if(!current.isEmpty())throw NativeSharedRouteRules.conflict();
   return;
  }
  var row=history.getFirst();
  if(!Objects.equals(uid(live),row.get("applied_uid")))throw NativeSharedRouteRules.conflict();
  var base=json.readValue(catalog.vault.decrypt((String)row.get("encrypted_target"),row.get("job_id")+":"+row.get("step_key")),Map.class);
  if(!digest(base).equals(row.get("desired_digest")))throw NativeSharedRouteRules.conflict();
  if(!MarketNativeAiRoute.authRulesEquivalent(NativeSharedRouteRules.select(base,routes),current))throw NativeSharedRouteRules.conflict();
 }
 private Set<String> publicationAuthRoutes(Map<String,Object> job,Snapshot snapshot){
  // Only the candidate and successfully published configurations establish which rules
  // this workflow may update. Another draft must not claim a native rule by name.
  var names=new LinkedHashSet<String>();
  for(var i:snapshot.interfaces())names.addAll(formalNames(i));
  for(var r:catalog.db.queryForList("""
    SELECT r.snapshot_json FROM capability_revision r WHERE r.capability_id=?
    AND EXISTS (SELECT 1 FROM capability_job j WHERE j.capability_id=r.capability_id
      AND j.revision_id=r.id AND j.kind='RELEASE' AND j.state='SUCCEEDED')
    """,job.get("capability_id")))
   for(var i:decode(r.get("snapshot_json").toString()).interfaces())names.addAll(formalNames(i));
  return names;
 }
 private void verifyReleaseAuthBeforePreparation(Map<String,Object> job,Snapshot snapshot,Runnable lease){
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!isReleasePreparation(job)
      ||catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,job.get("id"))!=0)return;
  lease.run();
  var live=request(wasm+connection.authPlugin,"GET",null);
  if(live==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生全局Key认证配置缺失");
  verifyAuthScope(job,live,publicationAuthRoutes(job,snapshot));
 }
 void auth(Map<String,Object> job,Snapshot snapshot,boolean probing,Runnable lease,String stepKey){
  boolean allowStrictProbe="verify-formal-auth".equals(stepKey);
  boolean unpublish="UNPUBLISH".equals(job.get("kind"));
  String temporary=probeConsumer(job);
  var identities=new LinkedHashMap<String,ProbeIdentity>();
  if(probing)for(var i:snapshot.interfaces())identities.put(i.interfaceId(),probeIdentity(job,i));
  var grants=grants(job);
  var names=publicationAuthRoutes(job,snapshot);
  var hiddenNames=new HashSet<String>();
  if(hasLegacyPublicationPreview(job))for(var p:preflightInterfaces(snapshot))hiddenNames.add(hidden(job,p));
  var removed=MarketNativeAiRoute.deletedRoutes(this,job);
  step(job,stepKey,wasm+connection.authPlugin,current->{
   if(current==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生全局Key认证配置缺失");
   verifyAuthScope(job,current,names);
   var target=copy(current);var spec=map(target.get("spec"));var config=map(spec.get("defaultConfig"));
   var consumers=new ArrayList<Map<String,Object>>();
   for(var value:(List<?>)config.getOrDefault("consumers",List.of()))if(!temporary.equals(map(value).get("name")))consumers.add(map(value));
   var marketTrials=new HashMap<String,MarketTrialConsumer.Identity>();
   if(!unpublish)for(var i:snapshot.interfaces()){
    var identity=MarketTrialConsumer.formal(catalog,i);
    if(identity==null)continue;
    marketTrials.put(i.interfaceId(),identity);
    NativeServiceCredentials.install(config,consumers,identity.consumer(),identity.key());
   }
   for(var probe:new LinkedHashSet<>(identities.values())){
    if(MarketTrialConsumer.NAME.equals(probe.consumer()))continue;
    if(NativeServiceCredentials.shared(probe.consumer()))NativeServiceCredentials.install(config,consumers,probe.consumer(),probe.key());
    else consumers.add(NativeServiceCredentials.consumer(probe.consumer(),probe.key()));
   }
   for(var g:grants){
    String app=(String)g.get("app_id"),consumer=NativeCredentialGateway.consumer(app);
    if(consumers.stream().anyMatch(c->consumer.equals(c.get("name"))))continue;
    var keys=catalog.db.queryForList("SELECT id,encrypted_value FROM credential WHERE app_id=? AND state IN ('ACTIVE','RETIRING')",app);
    if(keys.isEmpty())throw new ApiException(409,"APPLICATION_KEY_CONFLICT","应用尚无生效Key");
    var values=keys.stream().map(c->"Bearer "+catalog.vault.decrypt((String)c.get("encrypted_value"),(String)c.get("id"))).toList();
    if(consumers.stream().anyMatch(c->((List<?>)c.getOrDefault("credentials",List.of())).stream().anyMatch(values::contains)))throw new ApiException(409,"APPLICATION_KEY_NATIVE_CONFLICT","该Key已属于其他原生消费者，不能重复注册");
    consumers.add(Map.of("name",consumer,"credentials",values,"in_header",true,"in_query",false,"keys",List.of("Authorization")));
   }
   if(sharedNativeAuth)requireSafeAuthSpec(spec);else spec.put("failStrategy","FAIL_CLOSE");
   if(!unpublish)NativeScopedAuthGuard.requireSafeSpec(spec);
   config.put("consumers",consumers);
   var rules=new ArrayList<Object>();
   for(var value:(List<?>)spec.getOrDefault("matchRules",List.of())){
    var routes=(List<?>)map(value).getOrDefault("ingress",List.of());
    boolean own=routes.stream().anyMatch(route->names.contains(route)||(route.toString().startsWith(temporary)||hiddenNames.contains(route)));
    if(own&&routes.stream().anyMatch(route->!names.contains(route)&&!route.toString().startsWith(temporary)&&!hiddenNames.contains(route)))throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","认证规则混合其他路由");
    if(!own)rules.add(value);
   }
   if(!unpublish)for(var i:snapshot.interfaces()){
    var allow=allowed(i,grants);
    var market=marketTrials.get(i.interfaceId());
    if(market!=null)allow.add(market.consumer());
    var probe=identities.get(i.interfaceId());
    if(probe!=null&&(allowStrictProbe||!NativeAiProviderAccess.strict(catalog,i.upstreamId())))allow.add(probe.consumer());
    if(allow.isEmpty())allow.add("platform-deny-ungranted");
    var mounts=formalNames(i);
    if(MarketNativeAiRoute.uses(i)&&mounts.size()>1){
     // The Console may replace its own exact singleton without touching the managed internal routes.
     rules.add(MarketNativeAiRoute.authRule(List.of(mounts.getFirst()),allow));
     rules.add(MarketNativeAiRoute.authRule(mounts.subList(1,mounts.size()),allow));
    }else rules.add(MarketNativeAiRoute.authRule(mounts,allow));
   }
   if(!unpublish){
    var declared=snapshot.interfaces().stream().flatMap(i->formalNames(i).stream()).toList();
    for(String route:names)if(!declared.contains(route)&&!removed.contains(route))rules.add(MarketNativeAiRoute.authRule(List.of(route),List.of("platform-deny-ungranted")));
   }
   spec.put("matchRules",rules);
   if(!probing)NativeServiceCredentials.pruneUnused(spec,credentialProbeScope());
   return target;
  },true,lease);
 }
 void registries(Map<String,Object> job,Snapshot snapshot,Runnable lease){step(job,"registries",bridge,current->{if(current==null)throw new ApiException(503,"NATIVE_REGISTRY_UNAVAILABLE","原生来源缺失");var target=copy(current);var spec=map(target.get("spec"));var registries=new ArrayList<Object>((List<?>)spec.getOrDefault("registries",List.of()));for(var i:snapshot.interfaces()){if(i.aiRouting()!=null){new AiPoolNative(this).registries(job,i,registries);continue;}String name=GatewaySourceRuntime.sourceName(catalog,i.upstreamId());var u=GatewaySourceRuntime.upstream(this,i.upstreamId());if(u.containsKey("native_service_name"))continue;boolean bound=catalog.db.queryForObject("SELECT COUNT(*) FROM gateway_upstream_source WHERE upstream_id=?",Integer.class,i.upstreamId())>0;var entry=bound&&connection.mode==NativeGatewayConnection.Mode.KUBERNETES?NativeRegistryLink.require(new NativeServiceSources(this),new NativeServiceSources(this).snapshot(current),GatewaySourceRuntime.binding(catalog,i.upstreamId())):GatewaySourceRuntime.registry(this,i.upstreamId(),name,u,null,null);var existing=registries.stream().map(this::map).filter(r->name.equals(r.get("name"))).findFirst();if(existing.isPresent()&&!hashing.digest(existing.get()).equals(hashing.digest(entry)))throw new ApiException(409,"NATIVE_REGISTRY_CONFLICT","平台上游来源被修改");if(existing.isEmpty())registries.add(entry);}spec.put("registries",registries);return target;},true,lease);}
 @Value("${PLATFORM_NATIVE_CAPTURE_PLUGIN_URL:}") String nativeCaptureArtifactUrl="";
 @Value("${PLATFORM_NATIVE_CAPTURE_PLUGIN_VERIFICATION_FILE:}") String nativeCaptureVerificationFile="";
 String nativeCaptureVerificationUrl(String url){return NativeRouteCapture.verificationUrl(url,nativeCaptureArtifactUrl,nativeCaptureVerificationFile);}
 void verifyRequestContextArtifact(){var current=request(wasm+connection.capturePlugin,"GET",null);if(current==null)throw new ApiException(503,"NATIVE_CAPTURE_UNAVAILABLE","统一采集插件缺失");try{new TrialPluginArtifact().verify(nativeCaptureVerificationUrl(String.valueOf(map(current.get("spec")).get("url"))),"request-context-get-v1");}catch(ApiException e){throw new ApiException(503,"CAPTURE_CONTEXT_ARTIFACT_INVALID","采集插件不支持GET请求上下文或未通过固定摘要校验");}}
 void verifyFourViewsArtifact(){new FourViewsNative(this).verify();}
 void verifyMcpSessionArtifact(){var current=request(wasm+connection.capturePlugin,"GET",null);if(current==null)throw new ApiException(503,"NATIVE_CAPTURE_UNAVAILABLE","统一采集插件缺失");try{new TrialPluginArtifact().verify(nativeCaptureVerificationUrl(String.valueOf(map(current.get("spec")).get("url"))),"mcp-session-link-v1");}catch(ApiException e){throw new ApiException(503,"CAPTURE_MCP_ARTIFACT_INVALID","采集插件不支持MCP会话关联");}}
 void capture(Map<String,Object> job,Snapshot snapshot,Runnable lease){
  new OperationCaptureNative(this).sync(job,snapshot,lease);
  if(snapshot.interfaces().stream().allMatch(i->i.operation()!=null)
      &&catalog.db.queryForObject("SELECT COUNT(*) FROM capability_path_claim WHERE capability_id=?",Integer.class,job.get("capability_id"))==0)return;
  step(job,"capture",wasm+connection.capturePlugin,current->{
   if(current==null)throw new ApiException(503,"NATIVE_CAPTURE_UNAVAILABLE","统一采集插件缺失");var labels=map(map(current.get("metadata")).getOrDefault("labels",Map.of()));if(!connection.managedBy.equals(labels.get("platform.ciic.com/managed-by")))throw new ApiException(409,"NATIVE_CAPTURE_OWNERSHIP_CONFLICT","统一采集插件不属于平台");
   var target=copy(current);var spec=map(target.get("spec"));var config=map(spec.get("defaultConfig"));config.put("request_context",captureRequestContextEnabled);config.put("mcp_session_link",captureMcpSessionLinkEnabled);if(captureFourViewsEnabled){config.put("four_views",true);config.remove("capture_role");config.remove("accept_signed_scope");spec.put("phase","AUTHN");spec.put("priority",2000);}
   var noUpstream=new TreeMap<String,Object>(map(config.getOrDefault("no_upstream_interfaces",Map.of())));var requestLimits=new TreeMap<String,Object>(map(config.getOrDefault("request_body_limits",Map.of())));var responseLimits=new TreeMap<String,Object>(map(config.getOrDefault("response_body_limits",Map.of())));
   var localReplies=new TreeMap<String,Object>(map(config.getOrDefault("local_mcp_reply_details",Map.of())));
   var cacheDetails=new TreeMap<String,Object>(map(config.getOrDefault("response_cache_details",Map.of())));
   var routes=new TreeMap<String,Object>(map(config.getOrDefault("routes",Map.of())));var mcp=new TreeMap<String,Object>(map(config.getOrDefault("mcp_routes",Map.of())));var capabilities=new TreeMap<String,Object>(map(config.getOrDefault("capabilities",Map.of())));var revisions=new TreeMap<String,Object>(map(config.getOrDefault("revisions",Map.of())));
   for(var claim:catalog.db.queryForList("SELECT path FROM capability_path_claim WHERE capability_id=?",job.get("capability_id"))){String path=(String)claim.get("path");if(capabilities.containsKey(path)&&!job.get("capability_id").equals(capabilities.get(path)))throw new ApiException(409,"NATIVE_CAPTURE_SCOPE_CONFLICT","采集路径属于其他能力");Object oldInterface=routes.get(path);if(oldInterface!=null){requestLimits.remove(oldInterface);responseLimits.remove(oldInterface);noUpstream.remove(oldInterface);localReplies.remove(oldInterface);}cacheDetails.remove(path);routes.remove(path);mcp.remove(path);capabilities.remove(path);revisions.remove(path);}
   if(!"UNPUBLISH".equals(job.get("kind")))for(var i:snapshot.interfaces()){if(i.operation()!=null)continue;if(captureFourViewsEnabled&&i.messageTransform()!=null){if(MessageTransformNative.requestBody(i.messageTransform()))requestLimits.put(i.interfaceId(),MessageTransformNative.limit(i.messageTransform()));if(MessageTransformNative.responseBody(i.messageTransform()))responseLimits.put(i.interfaceId(),MessageTransformNative.limit(i.messageTransform()));}if(captureFourViewsEnabled&&i.dataMasking()!=null){int limit=DataMaskingNative.limit(i.dataMasking());requestLimits.put(i.interfaceId(),Math.min(limit,((Number)requestLimits.getOrDefault(i.interfaceId(),limit)).intValue()));responseLimits.put(i.interfaceId(),Math.min(limit,((Number)responseLimits.getOrDefault(i.interfaceId(),limit)).intValue()));}if(captureFourViewsEnabled&&i.errorResponse()!=null)responseLimits.put(i.interfaceId(),ErrorResponseNative.limit(i.errorResponse()));if(i.staticResponse()!=null){noUpstream.put(i.interfaceId(),true);requestLimits.put(i.interfaceId(),StaticResponseNative.limit(i.staticResponse()));}if(i.responseCache()!=null)cacheDetails.put(i.path(),new ResponseCacheNative(this).detail(i));routes.put(i.path(),i.interfaceId());capabilities.put(i.path(),job.get("capability_id"));revisions.put(i.path(),job.get("revision_id"));if(i.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP)mcp.put(i.path(),true);if(i.restMcp()!=null)localReplies.put(i.interfaceId(),new McpRestNative(this).localDetails(job,i,"formal"));}
   if(routes.size()>64)throw new ApiException(409,"CAPTURE_PLAN_CAPACITY_CONFLICT","隔离采集候选最多64个受管路径");
   var consumers=new TreeMap<String,Object>(map(config.getOrDefault("consumers",Map.of())));var activeGrants=grants(job);pruneCaptureConsumers(job,activeGrants,consumers);for(var g:activeGrants)if(!"UNPUBLISH".equals(job.get("kind")))consumers.put(NativeCredentialGateway.consumer((String)g.get("app_id")),g.get("app_id"));if(captureFourViewsEnabled){config.put("no_upstream_interfaces",noUpstream);config.put("request_body_limits",requestLimits);config.put("response_body_limits",responseLimits);}config.put("local_mcp_reply_details",localReplies);config.put("response_cache_details",cacheDetails);config.put("routes",routes);config.put("mcp_routes",mcp);config.put("capabilities",capabilities);config.put("revisions",revisions);config.put("consumers",consumers);spec.put("defaultConfigDisable",false);return target;
  },true,lease);
  if(captureFourViewsEnabled)new FourViewsNative(this).sync(job,lease);
 }
 private void pruneCaptureConsumers(Map<String,Object> job,List<Map<String,Object>> active,Map<String,Object> consumers){
  String kind=Objects.toString(job.get("kind"),"");
  if(!Set.of("UNPUBLISH","REVOKE").contains(kind)||consumers.isEmpty())return;
  String cap=job.get("capability_id").toString();
  var retained=new HashSet<>(catalog.db.queryForList("SELECT DISTINCT g.app_id FROM capability_grant g JOIN capability c ON c.id=g.capability_id WHERE c.id<>? AND c.status IN ('PUBLISHED','PUBLISHING','UNPUBLISHING') AND g.state IN ('ACTIVE','APPLYING','REVOKING')",String.class,cap));
  if(!"UNPUBLISH".equals(kind))for(var grant:active)retained.add(grant.get("app_id").toString());
  for(String app:catalog.db.queryForList("SELECT DISTINCT app_id FROM capability_grant WHERE capability_id=?",String.class,cap)){
   if(!retained.contains(app))consumers.remove(NativeCredentialGateway.consumer(app),app);
  }
 }
 int probe(Map<String,Object> job,Interface i,boolean hidden,String key,boolean revision){
  try{
   if(i.restMcp()!=null){
    int code=new McpRestNative(this).probe(job,i,hidden,key);
    if(revision&&code!=200)throw new ApiException(503,"ROUTE_NOT_EFFECTIVE","MCP接口尚未确认新修订");
    return code;
   }
   String path=hidden?hiddenPath(job,i):i.path();
   var check=i.probe();
   if(i.protocol().realtime()){
    var r=connection.probeSocket(websocketGateway,path,OperationScope.probeValue(check,"model"),key);
    if(revision)verifyProbeResponse(r.status(),check.expectedStatus(),r.headers().firstValue("X-Platform-Revision").orElse(null),
        (String)job.get("revision_id"),"RELEASE".equals(job.get("kind")));
    return r.status();
   }
   boolean mcp=i.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP;
   var wire=InterfaceContracts.wire(i.protocol(),check.body().getBytes(java.nio.charset.StandardCharsets.UTF_8),
       OperationScope.probeValue(check,"model"),true);
   var r=connection.probe(path,check.method(),wire,key,mcp);
   if(revision){
    boolean releasing="RELEASE".equals(job.get("kind"));
    if(releasing){
     long recheckUntil=System.nanoTime()+ROUTE_RECHECK_WINDOW.toNanos();
     for(var delay:ROUTE_RECHECK_DELAYS){
      if(!unmatchedGatewayRoute(r.statusCode(),r.headers())||recheckUntil-System.nanoTime()<delay.toNanos())break;
      // Recheck only this route. A prior successful interface check need not run again.
      Thread.sleep(delay);
      r=connection.probe(path,check.method(),wire,key,mcp);
     }
    }
    verifyProbeResponse(r.statusCode(),check.expectedStatus(),
      r.headers().firstValue("X-Platform-Revision").orElse(null),(String)job.get("revision_id"),releasing);
   }
   return r.statusCode();
  }catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"PROBE_INTERRUPTED","调用确认中断");}
  catch(Exception e){
   // Keep the failure diagnosable without logging exception messages, URLs, bodies or keys.
   if(LOG.isDebugEnabled()){
    var causes=new ArrayList<String>();
    for(Throwable cause=e;cause!=null&&causes.size()<4;cause=cause.getCause())causes.add(cause.getClass().getSimpleName());
    LOG.debug("Native route probe unavailable phase={} hidden={} checkRevision={} causes={}",job.get("phase"),hidden,revision,causes);
   }
   throw new ApiException(503,"PROBE_UNAVAILABLE","调用确认未完成");
  }
 }
 static boolean unmatchedGatewayRoute(int status,HttpHeaders headers){
  return status==404&&"0".equals(headers.firstValue("Content-Length").orElse(null))
    &&headers.firstValue("X-Platform-Revision").isEmpty()
    &&headers.firstValue("X-Envoy-Upstream-Service-Time").isEmpty()
    &&headers.allValues("Server").stream().anyMatch(server->"istio-envoy".equalsIgnoreCase(server)||"envoy".equalsIgnoreCase(server));
 }
 static void verifyProbeResponse(int status,int expected,String responseRevision,String revision,boolean release){
  // A configured route adds its revision even to an upstream error response.
  if(release&&status==404&&responseRevision==null)
   throw new ApiException(503,"RELEASE_ROUTE_PENDING","上线检查尚未确认路由生效");
  if(status!=expected)throw new ApiException(503,"PROBE_HTTP_"+status,"上线检查收到 HTTP "+status);
  if(!Objects.equals(responseRevision,revision))
   throw new ApiException(503,"ROUTE_NOT_EFFECTIVE","上线检查尚未确认新版本");
 }
 void verifyMigrationReplicas(Map<String,Object> job,Interface iface,boolean hidden,String key,List<String> origins,Runnable lease){
  String path=hidden?hiddenPath(job,iface):iface.path();
  var check=iface.probe();
  try{
   for(String origin:origins){
    lease.run();
    var response=connection.probeUrl(origin+path,check.method(),check.body(),key,iface.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP);
    verifyProbeResponse(response.statusCode(),check.expectedStatus(),
      response.headers().firstValue("X-Platform-Revision").orElse(null),(String)job.get("revision_id"),true);
   }
  }catch(InterruptedException e){
   Thread.currentThread().interrupt();
   throw new ApiException(503,"PROBE_INTERRUPTED","网关副本检查中断");
  }catch(java.io.IOException e){
   throw new ApiException(503,"PROBE_UNAVAILABLE","网关副本尚未通过发布检查");
  }
 }
 void verifyPublicationReplicas(Map<String,Object> job,Interface iface,NativePublicationReplicaGate.Stage stage,Runnable lease){
  connection.publicationReplicas.verify(stage,iface.path(),probeIdentity(job,iface).key(),(String)job.get("revision_id"),
    iface.probe().expectedStatus(),lease,connection::publicationGet);
 }
 void phase(Map<String,Object> job,String phase,Runnable lease){
  lease.run();
  if("RELEASE".equals(job.get("kind"))&&!phase.equals(job.get("phase")))
   catalog.db.update("UPDATE capability_job SET phase=?,error_code=NULL WHERE id=?",phase,job.get("id"));
  else catalog.db.update("UPDATE capability_job SET phase=? WHERE id=?",phase,job.get("id"));
  job.put("phase",phase);
 }
 void verifyPublishedCapture(Map<String,Object> job,Interface iface,String key,Runnable lease){
  var now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
  String revision=job.get("revision_id").toString();
  var probe=iface.probe();
  var expected=new TrialPermissions.Admission(KeyVault.id("call"),now.toString(),"internal-publication-check",PublicationCaptureCheck.USER,
      job.get("capability_id").toString(),iface.interfaceId(),revision,iface.path(),iface.protocol(),4096);
  Map<String,String> headers;
  try{headers=new TrialGatewayContext(trialCaptureKey).publishedHeaders(expected,iface.path(),probe.method(),"",now);}
  catch(IllegalArgumentException failure){throw new ApiException(503,"RELEASE_CAPTURE_UNAVAILABLE","新版采集验证签名不可用");}
  var check=new PublicationCaptureCheck(catalog.db);
  lease.run();
  check.register(job.get("id").toString(),expected);
  try{
   var wire=InterfaceContracts.wire(iface.protocol(),probe.body().getBytes(java.nio.charset.StandardCharsets.UTF_8),
       OperationScope.probeValue(probe,"model"),true);
   var result=connection.probeUrl(connection.gateway+iface.path(),probe.method(),wire,key,false,headers);
   var revisions=result.headers().allValues("X-Platform-Revision");
   verifyProbeResponse(result.statusCode(),probe.expectedStatus(),revisions.size()==1?revisions.getFirst():null,revision,true);
   check.await(expected.callId(),lease);
  }catch(InterruptedException failure){
   Thread.currentThread().interrupt();throw new ApiException(503,"PROBE_INTERRUPTED","新版采集验证中断");
  }catch(java.io.IOException failure){throw new ApiException(503,"PROBE_UNAVAILABLE","新版正式路由验证未完成");}
  finally{check.remove(expected.callId());}
 }
 void verifyFormalInterface(Map<String,Object> job,Interface i,Runnable lease,Runnable migrationProbe){
  lease.run();
  boolean observed=new RestMcpFormalPublication(this).verify(job,i,lease);
  // The receipt proves the effective route, formatter and artifact. A redundant
  // keyed initialize against the shared Service could hit a different gateway
  // and, before its formatter has loaded, reach the business REST destination.
  if(migrationProbe!=null)migrationProbe.run();
  else if(!observed){
   String key=probeIdentity(job,i).key();
   if(PublicationCaptureCheck.applies(job,i,connection.mode))verifyPublishedCapture(job,i,key,lease);
   else probe(job,i,false,key,true);
  }
  int denied=probe(job,i,false,null,false);
  if(denied!=401&&denied!=403)throw new ApiException(503,"AUTH_NOT_EFFECTIVE","未鉴权请求未拒绝");
 }
 boolean at(Map<String,Object> job,String stage){var stages=List.of("PREPARE","VERIFY_PREPARED","SWITCH","VERIFY","CLEANUP");return stages.indexOf((String)job.get("phase"))<=stages.indexOf(stage);}
 public void execute(Map<String,Object> job,Runnable lease){
  bindTarget();
  if (CallGuidePublication.PHASE.equals(job.get("phase"))) {
   CallGuidePublication.apply(this, job, lease);
   return;
  }
  boolean publishing=!"UNPUBLISH".equals(job.get("kind"));
  var snapshot=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("revision_id")));
  LegacyMcpRevision.requireExactWorkerCompatible(snapshot);
  var previous=publishing&&job.get("previous_revision_id")!=null
      ? decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("previous_revision_id")))
      : new Snapshot(List.of());
  if("RELEASE".equals(job.get("kind")))McpRestNative.requireSafeSequentialPublication(previous,snapshot);
  if(publishing)for(var i:snapshot.interfaces())EntryProtectionNative.verifyExactRuntime(connection.mode,i.requestBlocking());
  if(publishing)guardAuthRuleOrder();
  var nativeAi=new MarketNativeAiRoute(this);
  var aiInterfaces=java.util.stream.Stream.concat(snapshot.interfaces().stream(),previous.interfaces().stream())
      .filter(MarketNativeAiRoute::uses).toList();
  if(!aiInterfaces.isEmpty()){
   nativeAi.verifyConsoleTarget();
   for(var i:snapshot.interfaces())if(MarketNativeAiRoute.uses(i))nativeAi.verifyReady(job,i,lease);
  }
  if("PREPARE".equals(job.get("phase"))&&catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,job.get("id"))==0)verifyCommittedBindings(job);
  if(publishing)new OperationCaptureNative(this).verify(snapshot);
  if(publishing&&captureFourViewsEnabled)verifyFourViewsArtifact();
  if(publishing&&captureMcpSessionLinkEnabled)verifyMcpSessionArtifact();
  if(publishing&&captureRequestContextEnabled)verifyRequestContextArtifact();
  if("RELEASE".equals(job.get("kind")))GatewaySourceRuntime.verifyPublicationLinks(this,snapshot,lease);
  boolean replicaGate="RELEASE".equals(job.get("kind"))&&connection.publicationReplicas.enabled();
  if(replicaGate){
   if(snapshot.interfaces().isEmpty())throw NativePublicationReplicaGate.unsupported();
   for(var i:snapshot.interfaces()){
    lease.run();
    if(!NativePublicationReplicaGate.plainGet(i)||NativeAiProviderAccess.strict(catalog,i.upstreamId()))throw NativePublicationReplicaGate.unsupported();
    connection.publicationReplicas.requireSafe(i,GatewaySourceRuntime.upstream(this,i.upstreamId()),
       !ConsoleRouteOptions.get(catalog,(String)job.get("revision_id"),i.interfaceId()).isEmpty());
   }
  }
  verifyReleaseAuthBeforePreparation(job,snapshot,lease);
  if(!"UNPUBLISH".equals(job.get("kind"))&&snapshot.interfaces().stream().anyMatch(i->i.aiRouting()!=null)&&aiProxyPluginUrl.isBlank())throw new ApiException(503,"AI_PROXY_ARTIFACT_UNCONFIGURED","AI代理插件固定产物地址未配置");if(!"UNPUBLISH".equals(job.get("kind")))for(var i:snapshot.interfaces())if(AiSessionNative.enabled(i))new AiSessionNative(this).verifyArtifact(i);if(!"UNPUBLISH".equals(job.get("kind")))for(var i:snapshot.interfaces())if(AiDynamicNative.enabled(i))new AiDynamicNative(this).verifyConfiguration(i);if(!"UNPUBLISH".equals(job.get("kind"))&&snapshot.interfaces().stream().anyMatch(i->i.trafficLimits()!=null))new TrafficLimitNative(this).verifyConfiguration();if(!"UNPUBLISH".equals(job.get("kind")))for(var i:snapshot.interfaces())if(i.responseCache()!=null)new ResponseCacheNative(this).verifyArtifact(i);if(!"UNPUBLISH".equals(job.get("kind"))&&snapshot.interfaces().stream().anyMatch(TokenQuotaNative::enabled))new TokenQuotaNative(this).verifyArtifact();if(!"UNPUBLISH".equals(job.get("kind")))for(var i:snapshot.interfaces())if(RequestValidationNative.effective(i)!=null){var validator=new RequestValidationNative(this);validator.verifyConfiguration();}if(!"UNPUBLISH".equals(job.get("kind")))for(var i:snapshot.interfaces()){new EntryProtectionNative(this).verifyConfiguration(i);if(i.messageTransform()!=null)new MessageTransformNative(this).verifyConfiguration();if(i.trafficTag()!=null)new TrafficTagNative(this).verifyConfiguration();if(i.errorResponse()!=null)new ErrorResponseNative(this).verifyConfiguration(i.errorResponse());if(i.localRateLimit()!=null)new LocalRateLimitNative(this).verify();if(i.dataMasking()!=null)new DataMaskingNative(this).verify();if(i.pathRewrite()!=null||PathRewriteNative.aiRerank(i))new PathRewriteNative(this).verify();if(i.staticResponse()!=null)new StaticResponseNative(this).verifyArtifact();if(i.mcpMetadata()!=null)new McpMetadataNative(this).verifyConfiguration();if(i.restMcp()!=null)new McpRestNative(this).verifyConfiguration();}if(!"UNPUBLISH".equals(job.get("kind")))new GatewayInventory(connection,null).ensurePathsAvailable((String)job.get("capability_id"),snapshot);String probeKey=(String)context(job).get("probeKey");var validity=new GrantValidityNative(this);if(!"UNPUBLISH".equals(job.get("kind"))&&validity.required(job))validity.digest();
  var selector=new OperationSelectorNative(this);
  String kind=job.get("kind").toString();
  boolean applying=!"UNPUBLISH".equals(kind);
  boolean migration=ModelScopeMigration.applies(job);
  var replicas=migration?ModelScopeMigration.replicas(catalog.modelScopeMigrationGateways):List.<String>of();
  var upstreamModels=new UpstreamModelNative(this);
  var modelDispatch=new LegacyModelDispatchRetirement(this);
  var nativeFailover=new NativeModelFailoverPublication(this);
  if("RELEASE".equals(kind))for(var old:previous.interfaces())if(old.nativeModelTargets()!=null){
   var next=snapshot.interfaces().stream().filter(now->now.interfaceId().equals(old.interfaceId())).findFirst().orElse(null);
   nativeFailover.requireCompatibleRevision(old,next,lease);
   modelDispatch.requireCompatibleRevision(old,next,lease);
  }
  if(!"UNPUBLISH".equals(job.get("kind"))&&snapshot.interfaces().stream().anyMatch(UpstreamModelNative::enabled))
   upstreamModels.verifyConfiguration();
  boolean bodyDispatch=snapshot.interfaces().stream().anyMatch(OperationSelectorNative::usesSelector)
      || previous.interfaces().stream().anyMatch(OperationSelectorNative::usesSelector);
  if(applying&&bodyDispatch)selector.verify(snapshot.interfaces().stream().anyMatch(i->i.protocol().multipart()||i.protocol().realtime()));

  if("UNPUBLISH".equals(job.get("kind"))){
   var converted=new HashSet<String>();
   for(var i:snapshot.interfaces())if(i.restMcp()!=null){
    connection.restMcpRoutes.requireRetirementWitness();
    RestMcpRouteWitness.requireRetirementScope(ConsoleRouteOptions.get(catalog,job.get("revision_id").toString(),i.interfaceId()));
    converted.add(i.interfaceId());
   }
   phase(job,"REMOVE_ROUTES",lease);
   new TrialGatewayNative(this).retire(job,converted,lease);
   for(var i:snapshot.interfaces()){
    boolean dispatchMounted=modelDispatch.installed(i);
    if(dispatchMounted)modelDispatch.requireCompatibleRevision(i,null,lease);
    nativeFailover.remove(job,i,lease);
    updateRoute(job,"offline:"+i.interfaceId(),i,false,true,lease);
    if(dispatchMounted)modelDispatch.requireSettledRoute(i,List.of(),lease);
    if(converted.contains(i.interfaceId())){
     phase(job,"VERIFY_RETIRED",lease);
     // Verify before removing the local formatter or the authorization that protects a lagging route.
     connection.witnessRestMcpRetired(i.path(),lease);
    }
    selector.removeGuard(job,i,false,lease);
    upstreamModels.remove(job,i,lease);
    if(i.nativeModelTargets()!=null)modelDispatch.remove(job,i,lease);
    new AiSessionNative(this).remove(job,i,lease);
    new AiDynamicNative(this).remove(job,i,lease);
    new TrafficLimitNative(this).remove(job,i,lease);
    new LocalRateLimitNative(this).remove(job,i,lease);
    new DataMaskingNative(this).remove(job,i,lease);
    new PathRewriteNative(this).remove(job,i,lease);
    new ResponseCacheNative(this).remove(job,i,lease);
    new TokenQuotaNative(this).remove(job,i,lease);
    new RequestValidationNative(this).remove(job,i,lease);
    new EntryProtectionNative(this).remove(job,i,lease);
    new MessageTransformNative(this).remove(job,i,lease);
    new TrafficTagNative(this).remove(job,i,lease);
    new ErrorResponseNative(this).remove(job,i,lease);
    new StaticResponseNative(this).remove(job,i,lease);
    new McpMetadataNative(this).remove(job,i,lease);
    new McpRestNative(this).remove(job,i,lease);
   }
   for(var i:snapshot.interfaces())if(!converted.contains(i.interfaceId())){
    lease.run();
    int code=probe(job,i,false,probeKey,false);
    if(code!=404&&code!=403&&code!=401)throw new ApiException(503,"ROUTE_STILL_ACTIVE","路由仍可访问");
   }
   auth(job,snapshot,false,lease,"offline-auth");
   capture(job,snapshot,lease);
   validity.apply(job,snapshot,false,lease,"offline-grants");
   new NativeAuthBoundary(this).capability(job,snapshot,false,true,lease,"offline-boundary");
   new AiPoolNative(this).retireUnused(job,lease);
   if(bodyDispatch)selector.dispatch(job,new Snapshot(List.of()),List.of(),lease,"offline-operation-dispatch");
   return;
  }
  if(at(job,"PREPARE")){
   phase(job,"PREPARE",lease);
   if(applying&&bodyDispatch)selector.dispatch(job,migration?snapshot:previous,List.of(),lease,"prepare-operation-dispatch");
   new NativeAuthBoundary(this).capability(job,snapshot,true,false,lease,"prepare-boundary");
   registries(job,snapshot,lease);
   for(var i:snapshot.interfaces())if(i.aiRouting()!=null)new AiPoolNative(this).prepare(job,i,lease);
   if("RELEASE".equals(kind))new OperationCaptureNative(this).prepareNewMounts(job,snapshot,previous,lease);
  }
  // VERIFY_PREPARED is accepted solely as a resume point for already queued jobs.
  if(at(job,"SWITCH")){
   GatewaySourceRuntime.verifyPublicationLinks(this,snapshot,lease);
   phase(job,"SWITCH",lease);
   if(applying&&bodyDispatch&&!migration)selector.dispatch(job,snapshot,List.of(),lease,"switch-operation-dispatch");
   validity.apply(job,snapshot,true,lease,"switch-grants");auth(job,snapshot,true,lease,"switch-auth");capture(job,snapshot,lease);  for(var old:previous.interfaces()){
   var replacement=snapshot.interfaces().stream().filter(i->i.interfaceId().equals(old.interfaceId())).findFirst();
   if(replacement.isPresent()&&!stable(old).equals(stable(replacement.get()))) {
    updateRoute(job,"replace-mount:"+old.interfaceId(),old,false,true,lease);
    new UpstreamModelNative(this).remove(job,old,lease);
    selector.removeGuard(job,old,false,lease);
   }
  }
  for(var i:snapshot.interfaces()){
   var orderedPrevious="RELEASE".equals(kind)?previous.interfaces().stream().filter(old->orderedRestMcpPair(old,i)).findFirst():Optional.<Interface>empty();
   if(orderedPrevious.isEmpty()&&i.restMcp()!=null)new McpRestNative(this).apply(job,i,lease);
   if(applying)selector.guard(job,i,false,lease);upstreamModels.apply(job,i,lease);
   if(PathRewriteNative.aiRerank(i))new PathRewriteNative(this).apply(job,i,lease);
   if(orderedPrevious.isPresent())switchOrderedRestMcp(job,orderedPrevious.get(),i,lease);
   else updateRoute(job,"stable:"+i.interfaceId(),i,false,false,lease);
   if("RELEASE".equals(kind)&&nativeFailover.selected(i))nativeFailover.prepare(job,i,lease);
   if("RELEASE".equals(kind)&&(modelDispatch.pendingRemoval(job,i)||modelDispatch.installed(i))){
    modelDispatch.requireSettledRoute(i,NativeModelSplit.upstreams(i),lease);
    modelDispatch.remove(job,i,lease);
   }
   if("RELEASE".equals(kind)&&nativeFailover.selected(i))nativeFailover.activate(job,i,lease);
   new AiSessionNative(this).apply(job,i,lease);new AiDynamicNative(this).apply(job,i,lease);new TrafficLimitNative(this).apply(job,i,lease);new LocalRateLimitNative(this).apply(job,i,lease);new DataMaskingNative(this).apply(job,i,lease);if(!PathRewriteNative.aiRerank(i))new PathRewriteNative(this).apply(job,i,lease);new ResponseCacheNative(this).apply(job,i,lease);new TokenQuotaNative(this).apply(job,i,lease);new RequestValidationNative(this).apply(job,i,lease);new EntryProtectionNative(this).apply(job,i,lease);new MessageTransformNative(this).apply(job,i,lease);new TrafficTagNative(this).apply(job,i,lease);new ErrorResponseNative(this).apply(job,i,lease);new StaticResponseNative(this).apply(job,i,lease);new McpMetadataNative(this).apply(job,i,lease);if(i.restMcp()==null)new McpRestNative(this).remove(job,i,lease);}
  if(job.get("previous_revision_id")!=null&&!job.get("previous_revision_id").equals(job.get("revision_id"))){var old=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("previous_revision_id")));var current=snapshot.interfaces().stream().map(Interface::interfaceId).toList();for(var i:old.interfaces())if(!current.contains(i.interfaceId())){boolean dispatchMounted=modelDispatch.installed(i);nativeFailover.remove(job,i,lease);updateRoute(job,"removed:"+i.interfaceId(),i,false,true,lease);if(dispatchMounted)modelDispatch.requireSettledRoute(i,List.of(),lease);selector.removeGuard(job,i,false,lease);upstreamModels.remove(job,i,lease);if(i.nativeModelTargets()!=null)modelDispatch.remove(job,i,lease);new AiSessionNative(this).remove(job,i,lease);new AiDynamicNative(this).remove(job,i,lease);new TrafficLimitNative(this).remove(job,i,lease);new LocalRateLimitNative(this).remove(job,i,lease);new DataMaskingNative(this).remove(job,i,lease);new PathRewriteNative(this).remove(job,i,lease);new ResponseCacheNative(this).remove(job,i,lease);new TokenQuotaNative(this).remove(job,i,lease);new RequestValidationNative(this).remove(job,i,lease);new EntryProtectionNative(this).remove(job,i,lease);new MessageTransformNative(this).remove(job,i,lease);new TrafficTagNative(this).remove(job,i,lease);new ErrorResponseNative(this).remove(job,i,lease);new StaticResponseNative(this).remove(job,i,lease);new McpMetadataNative(this).remove(job,i,lease);new McpRestNative(this).remove(job,i,lease);}}}
  if(at(job,"VERIFY")){
   phase(job,"VERIFY",lease);
   // The native AI declaration carries only permanent authorization. Grant the
   // upstream-issued check key on the actual mount, then retire it in CLEANUP.
   if(snapshot.interfaces().stream().anyMatch(i->NativeAiProviderAccess.strict(catalog,i.upstreamId())))
    auth(job,snapshot,true,lease,"verify-formal-auth");
   for(var i:snapshot.interfaces()){
    if(replicaGate){
     lease.run();
     new RestMcpFormalPublication(this).verify(job,i,lease);
     verifyPublicationReplicas(job,i,NativePublicationReplicaGate.Stage.FORMAL,lease);
    }else verifyFormalInterface(job,i,lease,migration&&OperationSelectorNative.usesSelector(i)
      ? ()->verifyMigrationReplicas(job,i,false,probeIdentity(job,i).key(),replicas,lease) : null);
   }
  }
  phase(job,"CLEANUP",lease);
  if("RELEASE".equals(kind))new OperationCaptureNative(this).retireObsolete(job,snapshot,lease);
  validity.apply(job,snapshot,false,lease,"final-grants");
  auth(job,snapshot,false,lease,"final-auth");
  if(hasLegacyPublicationPreview(job))for(var i:preflightInterfaces(snapshot)){
   String written=legacyPreviewStep(i),cleanup="clean-"+written;
   if(hasPublicationStep(job,cleanup)||hasPublicationStep(job,written)&&(
       !MarketNativeAiRoute.uses(i)||publicationResource(publicationPath(hidden(job,i)))!=null))
    updateRoute(job,cleanup,i,true,true,lease);
   new MessageTransformNative(this).cleanPreview(job,i,lease);
   new StaticResponseNative(this).cleanPreview(job,i,lease);
   new McpMetadataNative(this).cleanPreview(job,i,lease);
   new McpRestNative(this).cleanPreview(job,i,lease);
   if(applying)selector.removeGuard(job,i,true,lease);
   upstreamModels.cleanPreview(job,i,lease);
  }
  if(applying&&bodyDispatch)selector.dispatch(job,snapshot,List.of(),lease,"final-operation-dispatch");
  new NativeAuthBoundary(this).capability(job,snapshot,false,false,lease,"final-boundary");
  var formalRest=new RestMcpFormalPublication(this);
  if(hasLegacyPublicationPreview(job))for(var i:snapshot.interfaces())formalRest.verifyAfterPreviewRetired(job,i,lease);
  for(var i:snapshot.interfaces()){
   lease.run();
   if(replicaGate)verifyPublicationReplicas(job,i,NativePublicationReplicaGate.Stage.RETIRE,lease);
   else {
    var identity=probeIdentity(job,i);
    // A publish check may use the same upstream-issued identity as the online trial.
    // Only verify retirement of a credential which is not meant to keep this scope.
    var trial=MarketTrialConsumer.formal(catalog,i);
    if(trial!=null&&trial.consumer().equals(identity.consumer())&&trial.key().equals(identity.key()))continue;
    int denied=probe(job,i,false,identity.key(),false);
    if(denied!=401&&denied!=403){
     LOG.debug("Native temporary key retirement not verified get={} status={}","GET".equals(i.probe().method()),denied);
     throw new ApiException(503,"PROBE_KEY_STILL_ACTIVE","临时凭据拒绝尚未确认");
    }
   }
  }
  for (var grant : grants(job)) {
   var scope = json.readValue((String) grant.get("scope_json"), List.class);
   String app = (String) grant.get("app_id");
   var credentials = catalog.db.queryForList("""
       SELECT c.id, c.encrypted_value FROM application a
       JOIN credential c ON c.id = a.current_credential_id
       WHERE a.id = ? AND c.state = 'ACTIVE'
       """, app);
   if (credentials.isEmpty()) throw new ApiException(503, "APPLICATION_KEY_NOT_READY", "应用Key尚未确认");
   var credential = credentials.getFirst();
   String appKey = catalog.vault.decrypt((String) credential.get("encrypted_value"), (String) credential.get("id"));
   for (var iface : snapshot.interfaces()) {
    if (!scope.contains(iface.interfaceId())) continue;
    lease.run();
    if (validity.required(job) && !validity.permits(job, iface, app, java.time.Instant.now())) {
     if (probe(job, iface, false, appKey, false) != 403) throw new ApiException(503, "GRANT_NOT_EFFECTIVE", "授权期限拒绝尚未确认");
    } else if (NativeAiProviderAccess.strict(catalog, iface.upstreamId())) {
     // A platform application Key is not an upstream-issued Key. Do not use the
     // business response to prove gateway authorization, or substitute the trial Key.
     verifyScopedGrant(iface, app, appKey);
    } else if (iface.localRateLimit() != null || iface.trafficLimits() != null || iface.responseCache() != null || TokenQuotaNative.enabled(iface)) {
     verifyGovernedGrant(job, iface, app, appKey);
    } else {
     probe(job, iface, false, appKey, true);
    }
   }
  }
  new AiPoolNative(this).retireUnused(job,lease);
  // A manual mutation after a journaled step must also block the final pointer commit.
  // Ordered routes retain their old binding until the worker commits the revision. Their
  // exact PUT receipt is re-read immediately before the worker's success transaction.
  var pending=new RestMcpRouteJournal(this).pendingBindings(job);
  var bindings=catalog.db.queryForList("SELECT resource_path,resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=?",job.get("capability_id"));
  for(var binding:bindings){
   String path=(String)binding.get("resource_path");
   if(pending.containsKey(path))continue;
   lease.run();var actual=cleanupRead("confirm-binding",path);
   if(!Objects.equals(uid(actual),binding.get("resource_uid"))||!digest(actual).equals(binding.get("spec_digest")))
    throw new ApiException(409,"NATIVE_DRIFT","发布确认时检测到原生资源变更");
  }
 }
 private void verifyGovernedGrant(Map<String,Object> job,Interface iface,String app,String key){
  if(!sharedNativeAuth||!autoCredentialProbe){
   int status=probe(job,iface,false,key,false);
   if(status!=iface.probe().expectedStatus()&&status!=429)throw grantNotEffective();
   return;
  }
  verifyScopedGrant(iface, app, key);
 }
 void verifyScopedGrant(Interface iface,String app,String key){
  if(!sharedNativeAuth||!autoCredentialProbe)throw grantNotEffective();
  // Check the actual allowlist on every branch as well as the application's Key.
  // The formal route was already checked independently with a suitable identity.
  var plugin=cleanupRead("verify-application-auth",wasm+connection.authPlugin);
  if(plugin==null)throw grantNotEffective();
  var spec=map(plugin.get("spec"));requireSafeAuthSpec(spec);NativeScopedAuthGuard.requireSafeSpec(spec);
  String consumer=NativeCredentialGateway.consumer(app);
  for(String route:formalNames(iface)){
   var auth=GatewayNativeProjection.auth(route,List.of(),List.of(),List.of(plugin));
   if(!Boolean.TRUE.equals(auth.get("enabled"))||!GatewayConsoleOperations.strings(auth.get("allowedConsumers")).contains(consumer))throw grantNotEffective();
  }
  try{new TrialGatewayReadiness(this).verify(key);}
  catch(ApiException unavailable){throw grantNotEffective();}
 }
 private static ApiException grantNotEffective(){return new ApiException(503,"GRANT_NOT_EFFECTIVE","应用授权尚未生效");}
}
