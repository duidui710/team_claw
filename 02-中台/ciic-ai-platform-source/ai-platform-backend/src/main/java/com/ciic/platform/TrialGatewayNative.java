package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Trial targets use the existing encrypted intent and compensation journal. */
final class TrialGatewayNative {
 final CapabilityNativeAdapter n;
 TrialGatewayNative(CapabilityNativeAdapter nativeApi){n=nativeApi;}
 void prepare(Map<String,Object> job,Runnable lease){
  var context=n.context(job);if(Boolean.TRUE.equals(context.get("trialActive")))new TrialPluginArtifact().verify(n.trialPluginUrl);
  n.bindTarget();n.guardAuthRuleOrder();String revision=(String)context.get("trialRevisionId"),deny=(String)context.get("denyConsumer");
  var r=n.catalog.db.queryForMap("SELECT * FROM trial_gateway_revision WHERE id=? AND capability_id=?",revision,job.get("capability_id"));
  if(!Objects.equals(job.get("revision_id"),r.get("capability_revision_id")))throw new ApiException(409,"TRIAL_TARGET_CONFLICT","试用目标发布版本不符");
  var cfg=n.json.readValue(r.get("snapshot_json").toString(),Map.class);String iface=(String)r.get("interface_id");
  var formal=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("revision_id")));
  var original=formal.interfaces().stream().filter(i->iface.equals(i.interfaceId())).findFirst().orElseThrow();
  McpRestNative.requireSharedUpstream(original);
  var binding=new Interface(iface,original.key(),(String)context.getOrDefault("trialPath","/_platform_trial/"+revision),CapturePlans.Protocol.valueOf(cfg.get("protocol").toString()),(String)cfg.get("upstreamId"),(String)cfg.get("upstreamPath"),original.probe(),null).withRestMcp(omitRedundantRestUpstreams(original.upstreamId(),original.restMcp()));
  String routeName=routeName(iface);
  boolean active=Boolean.TRUE.equals(context.get("trialActive"));
  boolean mcp=binding.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP;
  boolean captureUpstream=mcp||binding.protocol()==CapturePlans.Protocol.HTTP||binding.protocol().selectsModel();
  if(active&&captureUpstream)new TrialPluginArtifact().verify(n.trialPluginUrl,"four-views-buffer-v1");
  if(active&&mcp)new TrialPluginArtifact().verify(n.trialPluginUrl,"mcp-session-link-v1");
  if(active&&binding.protocol().realtime())new TrialPluginArtifact().verify(n.trialPluginUrl,"trial-signed-target-v1");
  if(cfg.get("logicalModel")!=null&&n.aiProxyPluginUrl.isBlank())throw new ApiException(503,"AI_PROXY_ARTIFACT_UNCONFIGURED","模型试用映射需要固定版本AI代理产物");
  n.phase(job,"PREPARE_TRIAL",lease);
  new NativeAuthBoundary(n).trial(job,routeName,n.hidden(job,binding),true,lease);
  n.registries(job,new Snapshot(List.of(binding)),lease);
  n.step(job,"trial-deny-auth",n.wasm+n.connection.authPlugin,current->{
   if(current==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生认证配置缺失");
   var target=n.copy(current);var spec=n.map(target.get("spec"));NativeScopedAuthGuard.requireSafeSpec(spec);if(n.sharedNativeAuth)n.requireSafeAuthSpec(spec);else if(!"FAIL_CLOSE".equals(spec.get("failStrategy"))||Boolean.TRUE.equals(spec.get("defaultConfigDisable")))throw new ApiException(503,"TRIAL_AUTH_UNSAFE","准备路由要求已有认证插件故障拒绝");var config=n.map(spec.get("defaultConfig"));
   if(((List<?>)config.getOrDefault("consumers",List.of())).stream().anyMatch(c->deny.equals(n.map(c).get("name"))))throw new ApiException(409,"TRIAL_AUTH_CONFLICT","准备路由拒绝身份发生碰撞");
   var rules=new ArrayList<Object>();for(var value:(List<?>)spec.getOrDefault("matchRules",List.of())){
    var rule=n.map(value);var routes=(List<?>)rule.getOrDefault("ingress",List.of());
    if(routes.contains(routeName)){if(routes.size()!=1)throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","试用认证规则混合其他路由");}else rules.add(value);
   }
   rules.add(Map.of("ingress",List.of(routeName),"configDisable",false,"config",Map.of("allow",List.of(deny))));spec.put("matchRules",rules);return target;
  },true,lease);
  new McpRestNative(n).prepareTrial(job,binding,routeName,lease);
  new NativeAuthBoundary(n).trial(job,routeName,n.hidden(job,binding),false,lease);
  verify(job,lease);
  new UpstreamModelNative(n).trial(job,original,routeName,lease);
  n.step(job,"trial-route",n.ingress+routeName,current->{
   var resource=n.copy(n.route(job,binding,false));var metadata=n.map(resource.get("metadata"));metadata.put("name",routeName);
   var annotations=n.map(metadata.get("annotations"));
   annotations.merge("higress.io/request-header-control-remove","X-Platform-Trial-Context,X-Platform-Trial-Signature",(configured,internal)->configured+","+internal);
   return resource;
  },false,lease);
  modelMapping(job,cfg,iface,routeName,lease);
  if(active)activate(job,r,context,routeName,captureUpstream,lease);
  n.phase(job,"READBACK_TRIAL",lease);
  verify(job,lease);
  if(active&&captureUpstream){
   lease.run();
   verifyTrialRecorder(binding.path());
  }
 }
 void verifyTrialRecorder(String path){
  // The scoped recorder rejects unsigned requests before the auth filter or any upstream call.
  try{
   var response=n.connection.probeContent(path,"GET","",null);
   if(response.status()==403&&"{\"code\":\"INVALID_TRIAL_CONTEXT\"}".equals(response.body().strip()))return;
  }catch(InterruptedException e){Thread.currentThread().interrupt();}
  catch(java.io.IOException|java.io.UncheckedIOException ignored){ }
  throw new ApiException(503,"TRIAL_CAPTURE_WARMING","试用采集正在加载，请等待准备完成");
 }
 void modelMapping(Map<String,Object> job,Map<String,Object> cfg,String iface,String route,Runnable lease){
  String name=modelPlugin(iface);
  if(cfg.get("logicalModel")==null){if(n.request(n.wasm+name,"GET",null)!=null)n.step(job,"trial-model-remove",n.wasm+name,current->null,false,lease);return;}
  String up=(String)cfg.get("upstreamId");var u=n.catalog.db.queryForMap("SELECT auth_mode,encrypted_credential FROM upstream WHERE id=?",up);String token=n.catalog.vault.decrypt((String)u.get("encrypted_credential"),up);if(!"FIXED_UPSTREAM_CREDENTIAL".equals(u.get("auth_mode"))||(!token.startsWith("Bearer ")||token.substring(7).isBlank()))throw new ApiException(503,"TRIAL_MODEL_TARGET_INVALID","模型试用目标凭据无效");
  var provider=Map.of("type","openai","apiTokens",List.of(token.substring(7)),"modelMapping",Map.of(cfg.get("logicalModel"),cfg.get("upstreamModel")));var spec=Map.<String,Object>of("url",n.aiProxyPluginUrl,"priority",100,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.of(route),"configDisable",false,"config",Map.of("provider",provider))));n.step(job,"trial-model-mapping",n.wasm+name,current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,(String)job.get("capability_id"),spec,Map.of()),false,lease);
 }
 void activate(Map<String,Object> job,Map<String,Object> revision,Map<String,Object> context,String route,boolean upstreamCapture,Runnable lease){
  String sha;
  try{var url=java.net.URI.create(n.trialPluginUrl);String path=url.getPath();if(!Set.of("http","https","file").contains(url.getScheme())||(!"file".equals(url.getScheme())&&url.getHost()==null)||url.getUserInfo()!=null||url.getQuery()!=null||url.getFragment()!=null||!path.matches(".*/[a-f0-9]{64}\\.wasm"))throw new IllegalArgumentException();sha=path.substring(path.length()-69,path.length()-5);
   if(!n.trialCollectorHost.matches("[A-Za-z0-9.-]{1,253}")||n.trialCollectorPort<1||n.trialCollectorPort>65535)throw new IllegalArgumentException();
  }catch(Exception e){throw new ApiException(503,"TRIAL_CAPTURE_UNCONFIGURED","试用需固定摘要插件及已部署的采集来源");}
  String registry=n.trialCollectorRegistry;
  if(!NativeGatewayConnection.dns(registry)||!registry.startsWith("platform-trial-"))throw new ApiException(503,"TRIAL_CAPTURE_UNCONFIGURED","试用采集服务名称无效");
  n.step(job,"trial-collector",n.bridge,current->{var target=n.copy(current);var spec=n.map(target.get("spec"));var entries=new ArrayList<Object>((List<?>)spec.getOrDefault("registries",List.of()));var entry=Map.of("name",registry,"type","dns","domain",n.trialCollectorHost,"port",n.trialCollectorPort);var existing=entries.stream().map(n::map).filter(x->registry.equals(x.get("name"))).findFirst();if(existing.isPresent()&&!n.hashing.digest(existing.get()).equals(n.hashing.digest(entry)))throw new ApiException(409,"TRIAL_COLLECTOR_CONFLICT","试用采集来源发生变化");if(existing.isEmpty())entries.add(entry);spec.put("registries",entries);return target;},true,lease);
  String path=(String)context.getOrDefault("trialPath","/_platform_trial/"+revision.get("id")),iface=(String)revision.get("interface_id"),identity=nativeResourceIdentity(iface);
  String plugin=recorderPlugin(iface);
  var cfg=new LinkedHashMap<String,Object>(Map.<String,Object>of("routes",Map.of(path,iface),"capabilities",Map.of(path,job.get("capability_id")),"revisions",Map.of(path,job.get("revision_id")),"trial_context_keys",Map.of(path,context.get("signingKey")),"collector_cluster","outbound|"+n.trialCollectorPort+"||"+registry+".dns","collector_authority",n.trialCollectorHost));
  var targetConfig=tools.jackson.databind.json.JsonMapper.builder().build().readValue(revision.get("snapshot_json").toString(),Map.class);boolean mcp="MCP_STREAMABLE_HTTP".equals(targetConfig.get("protocol"));
  if(upstreamCapture)cfg.put("four_views",true);
  if(mcp){cfg.put("mcp_session_link",true);cfg.put("mcp_routes",Map.of(path,true));var formal=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("revision_id")));var original=formal.interfaces().stream().filter(i->iface.equals(i.interfaceId())).findFirst().orElseThrow();if(original.restMcp()!=null)cfg.put("local_mcp_reply_details",Map.of(iface,new McpRestNative(n).localDetails(job,original,"trial")));}
  n.step(job,"trial-capture",n.wasm+plugin,current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",plugin,(String)job.get("capability_id"),Map.of("url",n.trialPluginUrl,"sha256",sha,"phase","AUTHN","priority",400,"failStrategy","FAIL_OPEN","defaultConfigDisable",true,"defaultConfig",cfg,"matchRules",List.of(Map.of("ingress",List.of(route),"configDisable",false,"config",cfg)),"vmConfig",Map.of("env",captureEnvironment())),Map.of()),false,lease);
  String observer=mcpObserver(iface);
  if(upstreamCapture){var upstreamConfig=new LinkedHashMap<String,Object>(cfg);upstreamConfig.put("capture_role","upstream");upstreamConfig.put("accept_signed_scope",true);var upstreamSpec=Map.<String,Object>of("url",n.trialPluginUrl,"sha256",sha,"phase","STATS","priority",-100,"failStrategy","FAIL_OPEN","defaultConfigDisable",true,"defaultConfig",upstreamConfig,"matchRules",List.of(Map.of("ingress",List.of(route),"configDisable",false,"config",upstreamConfig)),"vmConfig",Map.of("env",captureEnvironment()));n.step(job,"trial-mcp-upstream",n.wasm+observer,current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",observer,(String)job.get("capability_id"),upstreamSpec,Map.of()),false,lease);}
  else if(n.request(n.wasm+observer,"GET",null)!=null)n.step(job,"trial-mcp-upstream-remove",n.wasm+observer,current->null,false,lease);
  verify(job,lease);
  String dedicated=n.name("platform-trial-",identity);
  String token=(String)context.get("gatewayKey");
  boolean shared=Boolean.TRUE.equals(context.get("sharedServiceKey"));
  boolean market=Boolean.TRUE.equals(context.get("marketTrialConsumer"));
  String consumer=market?MarketTrialConsumer.NAME:shared?NativeServiceCredentials.name(n.catalog,token):dedicated;
  String readiness=n.credentialProbeScope();
  n.step(job,"trial-active-auth",n.wasm+n.connection.authPlugin,current->{
   if(current==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生认证配置不可用");
   var target=n.copy(current);var spec=n.map(target.get("spec"));NativeScopedAuthGuard.requireSafeSpec(spec);
   if(n.sharedNativeAuth)n.requireSafeAuthSpec(spec);
   else if(!"FAIL_CLOSE".equals(spec.get("failStrategy"))||Boolean.TRUE.equals(spec.get("defaultConfigDisable")))throw new ApiException(503,"TRIAL_AUTH_UNSAFE","试用认证必须故障拒绝");
   var config=n.map(spec.get("defaultConfig"));
   var consumers=new ArrayList<Map<String,Object>>();
   for(var raw:(List<?>)config.getOrDefault("consumers",List.of()))if(!dedicated.equals(n.map(raw).get("name")))consumers.add(n.map(raw));
   if(shared||market)NativeServiceCredentials.install(config,consumers,consumer,token);
   else consumers.add(NativeServiceCredentials.consumer(consumer,token));
   config.put("consumers",consumers);
   var rules=new ArrayList<Object>();
   for(var raw:(List<?>)spec.getOrDefault("matchRules",List.of())){
    var rule=n.map(raw);
    var routes=(List<?>)rule.getOrDefault("ingress",List.of());
    if(routes.contains(route)){
     if(routes.size()!=1)throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","试用认证规则混合其他路由");
     continue;
    }
    var ruleConfig=n.map(rule.get("config"));
    var allow=GatewayConsoleOperations.strings(ruleConfig.get("allow"));
    if(allow.contains(dedicated)){
     if(!TrialGatewayReadiness.internalProbeScope(n.autoCredentialProbe,routes,readiness))
      throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","试用消费者被其他路由引用");
     if(shared||market){
      var nextConfig=new LinkedHashMap<>(ruleConfig);
      nextConfig.put("allow",allow.stream().filter(x->!dedicated.equals(x)).toList());
      var next=new LinkedHashMap<>(rule);next.put("config",nextConfig);
      rules.add(next);
      continue;
     }
    }
    rules.add(raw);
   }
   rules.add(Map.of("ingress",List.of(route),"configDisable",false,"config",Map.of("allow",List.of(consumer))));
   if(n.autoCredentialProbe)TrialGatewayReadiness.authorize(rules,readiness,consumer);
   spec.put("matchRules",rules);
   NativeServiceCredentials.pruneUnused(spec,readiness);
   return target;
  },true,lease);
  if(n.autoCredentialProbe){n.phase(job,"VERIFY_TRIAL_AUTH",lease);new TrialGatewayReadiness(n).verify((String)context.get("gatewayKey"));}
 }
 void retire(Map<String,Object> job,Set<String> convertedInterfaces,Runnable lease){
  String capability=job.get("capability_id").toString();
  // The current trial draft need not be the last prepared route. Keep the most
  // recent successful operation per stable native trial route, including retries.
  var trials=new TreeMap<String,Map<String,Object>>();
  for(var prepared:n.catalog.db.queryForList("""
   SELECT r.interface_id,j.encrypted_context,j.id FROM trial_gateway_revision r
   JOIN trial_gateway_preparation p ON p.revision_id=r.id
   JOIN capability_job j ON j.id=p.operation_id
   WHERE r.capability_id=? AND j.state='SUCCEEDED' ORDER BY j.created_at DESC,j.id DESC
   """,capability))trials.putIfAbsent((String)prepared.get("interface_id"),prepared);
  if(trials.isEmpty())return;
  if(n.catalog.db.queryForObject("""
   SELECT COUNT(*) FROM trial_execution_lease l JOIN trial_call_binding c ON c.call_id=l.call_id
   WHERE c.capability_id=? AND l.expires_at>UTC_TIMESTAMP(3)
   """,Integer.class,capability)>0)throw new ApiException(503,"TRIAL_DRAINING","正在等待已有试用请求完成");
  var consumers=new TreeMap<String,String>();
  for(var entry:trials.entrySet()){
   String iface=entry.getKey(),route=routeName(iface);
   consumers.put(route,n.name("platform-trial-",nativeResourceIdentity(iface)));
   var intent=convertedInterfaces.contains(iface)?n.context(entry.getValue()):null;
   String retiredPath=intent==null?null:(String)intent.getOrDefault("trialPath","/_platform_trial/"+intent.get("trialRevisionId"));
   if(intent!=null&&(intent.get("trialRevisionId")==null||!NativePublicationReplicaGate.safePath(retiredPath)))
    throw new ApiException(409,"TRIAL_TARGET_CONFLICT","无法确认原试用入口，请管理员检查关联配置");
   n.step(job,"retire-trial-route:"+iface,n.ingress+route,current->null,false,lease);
   if(retiredPath!=null){
    n.phase(job,"VERIFY_RETIRED",lease);
    n.connection.witnessRestMcpRetired(retiredPath,lease);
   }
   for(String plugin:List.of(recorderPlugin(iface),mcpObserver(iface),modelPlugin(iface),new UpstreamModelNative(n).trialPlugin(route),new McpRestNative(n).trialPlugin(iface))){
    n.step(job,"retire-trial:"+plugin,n.wasm+plugin,current->null,false,lease);
   }
  }
  if(n.sharedNativeAuth)new NativeAuthBoundary(n).update(job,consumers.keySet(),List.of(),lease,"retire-trial-boundary");
  String probe=n.credentialProbeRoute.isBlank()?"platform-probe-credentials":n.credentialProbeRoute;
  n.step(job,"retire-trial-auth",n.wasm+n.connection.authPlugin,current->{
   if(current==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生认证配置不可用");
   var target=n.copy(current);
   var spec=n.map(target.get("spec"));
   n.requireSafeAuthSpec(spec);
   retireAuth(spec,consumers,n.autoCredentialProbe?probe:"");
   return target;
  },true,lease);
 }

 static void retireAuth(Map<String,Object> spec,Map<String,String> routes,String probe){
  var consumers=new HashSet<>(routes.values());
  var config=GatewayInventory.map(spec.get("defaultConfig"));
  if(GatewayConsoleOperations.strings(config.get("allow")).stream().anyMatch(consumers::contains))throw retireConflict();
  var updatedRules=new ArrayList<Object>();
  for(var raw:(List<?>)spec.getOrDefault("matchRules",List.of())){
   var rule=GatewayInventory.map(raw);
   var ingress=GatewayConsoleOperations.strings(rule.get("ingress"));
   boolean otherSelectors=List.of("domain","service").stream().anyMatch(key->!GatewayConsoleOperations.strings(rule.get(key)).isEmpty());
   if(ingress.stream().anyMatch(routes::containsKey)){
    if(ingress.size()!=1||otherSelectors)throw retireConflict();
    continue;
   }
   var ruleConfig=GatewayInventory.map(rule.get("config"));
   var allow=GatewayConsoleOperations.strings(ruleConfig.get("allow"));
   var remaining=allow.stream().filter(name->!consumers.contains(name)).toList();
   if(remaining.size()==allow.size()){updatedRules.add(raw);continue;}
   if(!List.of(probe).equals(ingress)||otherSelectors||remaining.isEmpty())throw retireConflict();
   var next=new LinkedHashMap<>(rule);
   var nextConfig=new LinkedHashMap<>(ruleConfig);
   nextConfig.put("allow",remaining);next.put("config",nextConfig);
   updatedRules.add(next);
  }
  var nextConfig=new LinkedHashMap<>(config);
  nextConfig.put("consumers",((List<?>)config.getOrDefault("consumers",List.of())).stream()
   .filter(row->!consumers.contains(GatewayInventory.map(row).get("name"))).toList());
  spec.put("defaultConfig",nextConfig);spec.put("matchRules",updatedRules);
  NativeServiceCredentials.pruneUnused(spec,probe);
 }

 private static ApiException retireConflict(){return new ApiException(409,"NATIVE_SCOPE_CONFLICT","试用凭据与其他生效配置共享，暂无法安全回收");}
 String routeName(String iface){return n.name("platform-probe-trial-",nativeResourceIdentity(iface));}
 private String recorderPlugin(String iface){
  String identity=nativeResourceIdentity(iface);
  return n.name("platform-trial-",identity.substring(identity.lastIndexOf('-')+1));
 }
 private String modelPlugin(String iface){return "platform-ai-proxy-"+n.hashing.digest(List.of("trial-model",iface)).substring(0,32);}
 private String mcpObserver(String iface){return "platform-trial-"+n.hashing.digest(List.of("mcp-upstream",iface)).substring(0,32);}
 private static String nativeResourceIdentity(String iface){return iface.startsWith("nativeiface_")?iface.substring("nativeiface_".length()):iface;}
 // The Java signing key must never be copied into a WasmPlugin resource. The gateway
 // workload gets the matching key from its Secret and exposes only the named reference.
 static List<Map<String,String>> captureEnvironment(){return List.of(Map.of("name","PLATFORM_CAPTURE_KEY","valueFrom","HOST"));}
 void verify(Map<String,Object> job,Runnable lease){
  for(var step:n.catalog.db.queryForList("SELECT s.resource_path,s.applied_uid,s.desired_digest FROM capability_native_step s WHERE s.job_id=? AND s.state='APPLIED' AND NOT EXISTS(SELECT 1 FROM capability_native_step newer WHERE newer.job_id=s.job_id AND newer.resource_path=s.resource_path AND newer.state='APPLIED' AND newer.sequence_id>s.sequence_id)",job.get("id"))){
   lease.run();var actual=n.request((String)step.get("resource_path"),"GET",null);
   if(!Objects.equals(n.uid(actual),step.get("applied_uid"))||!n.digest(actual).equals(step.get("desired_digest")))throw new ApiException(409,"NATIVE_DRIFT","试用准备回读检测到外部变更");
  }
 }
}
