package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** A frozen REST binding becomes an MCP tool list. Native WASM performs protocol conversion. */
final class McpRestNative {
 static final String SHA="7fd30274ecd5d52b5f3ec831368425b299a752f0565f4e8563f27cb82f07c687";
 static final String TRANSITION_BLOCKED="REST_MCP_TRANSITION_BLOCKED";
 static final String MULTI_SOURCE_UNVERIFIED="REST_MCP_MULTI_SOURCE_UNVERIFIED";
 static void requireSharedUpstream(Interface i){
  if(multipleSources(i))
   throw new ApiException(409,MULTI_SOURCE_UNVERIFIED,
       "这些工具使用不同的上游服务，暂不能发布或网页试用。草稿可保留，已上线版本不受影响。");
 }
 static boolean multipleSources(Interface i){return i.restMcp()!=null&&restUpstreamIds(i.upstreamId(),i.restMcp()).size()>1;}
 static final String PROBE_REGISTRY="platform-mcprest-probe";
 static final String TRIAL_PROBE_REMOVAL="mcp-rest-trial-hidden-remove";
 final CapabilityNativeAdapter n;
 McpRestNative(CapabilityNativeAdapter n){this.n=n;}
 static ApiException invalid(){return new ApiException(422,"INVALID_REST_MCP","REST工具字段或接口协议无效");}
 static Probe probeDefinition(){return RestMcpInitialization.template();}
 static final int MAX_TOOLS=32;
 static boolean perToolPaths(RestMcp p){return p!=null&&p.tools()!=null;}
 /** Until route and formatter transitions are coordinated, never mix their two delivery modes.
  * Kubernetes readback does not order when either object takes effect in the data plane.
  */
 static void requireSafeSequentialPublication(Snapshot previous,Snapshot next){
  next.interfaces().forEach(McpRestNative::requireSharedUpstream);
  requireStablePathMode(previous,next);
 }
 static void requireStablePathMode(Snapshot previous,Snapshot next){
  for(var target:next.interfaces())for(var live:previous.interfaces()){
   if(!Objects.equals(live.interfaceId(),target.interfaceId())&&!Objects.equals(live.path(),target.path()))continue;
   if(perToolPaths(live.restMcp())!=perToolPaths(target.restMcp()))throw new ApiException(409,
     TRANSITION_BLOCKED,"不能直接改变已上线 MCP 入口的工具路径配置方式。当前上线版本不变。请沿用原设置，或新增接口并使用不同的公开路径。");
  }
 }
 static List<RestMcpTool> tools(RestMcp p,String legacyPath){
  return perToolPaths(p)?p.tools():List.of(new RestMcpTool(p.toolName(),p.description(),legacyPath,p.arguments()));
 }
 static void validate(RestMcp p,CapturePlans.Protocol protocol,Probe probe){
  if(p==null)return;
  if(protocol!=CapturePlans.Protocol.MCP_STREAMABLE_HTTP||probe!=null&&!probe.equals(probeDefinition()))throw invalid();
  if(perToolPaths(p)&&(p.toolName()!=null||p.description()!=null||p.arguments()!=null||p.tools().isEmpty()||p.tools().size()>MAX_TOOLS))
   throw new ApiException(422,"INVALID_REST_MCP","请配置 1 至 32 个工具，且不要混用旧版单工具字段");
  var toolNames=new HashSet<String>();
  for(var tool:tools(p,null)){
   if(tool==null||tool.name()==null||!tool.name().matches("[A-Za-z][A-Za-z0-9_.-]{0,63}")||!toolNames.add(tool.name())||tool.description()==null||tool.description().isBlank()||tool.description().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2048||tool.arguments()==null||tool.arguments().size()>64)throw invalid();
   if(perToolPaths(p))CapturePlans.validateRoute(tool.path(),protocol);
   if(tool.upstreamId()!=null&&!tool.upstreamId().matches("[A-Za-z0-9_-]{1,64}"))throw invalid();
   var names=new HashSet<String>();for(var a:tool.arguments())if(a==null||a.name()==null||!a.name().matches("[A-Za-z][A-Za-z0-9_]{0,63}")||!names.add(a.name())||a.type()==null||!Set.of("string","integer","number","boolean","object","array").contains(a.type())||a.description()==null||a.description().length()>1024)throw invalid();
  }
  if(encode(p).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65536)throw invalid();
 }
 void verifyConfiguration(){
  try{var u=java.net.URI.create(n.mcpRestPluginUrl);if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||Arrays.asList(u.getPath().split("/")).contains("..")||!u.getPath().endsWith("/"+SHA+".wasm"))throw new IllegalArgumentException();}
  catch(Exception e){throw new ApiException(503,"REST_MCP_ARTIFACT_UNCONFIGURED","REST转MCP固定原生产物尚未配置");}
  if(!n.captureFourViewsEnabled)throw new ApiException(503,"REST_MCP_CAPTURE_UNCONFIGURED","REST转MCP需要完整原文采集");
  n.verifyFourViewsArtifact();var capture=n.request(n.wasm+n.connection.capturePlugin,"GET",null);
  new TrialPluginArtifact().verify(String.valueOf(n.map(capture.get("spec")).get("url")),"local-mcp-replies-v1");
 }
 String name(Interface i,String role,Map<String,Object> job){
  if("trial".equals(role))return trialPlugin(i.interfaceId());
  var key="preview".equals(role)?List.of(job.get("id"),i.key()):List.of(role,i.interfaceId());
  return "platform-mcprest-"+n.hashing.digest(key).substring(0,32);
 }
 String trialPlugin(String iface){return "platform-mcprest-"+n.hashing.digest(List.of("trial",iface)).substring(0,32);}
 String serverName(Map<String,Object> job,Interface i){Object version=job.get("revision_id");if("TRIAL_PREPARE".equals(job.get("kind"))){version=n.context(job).get("trialRevisionId");if(!(version instanceof String value)||value.isBlank())throw new ApiException(503,"TRIAL_TARGET_INVALID","MCP试用修订缺失");}return "platform-rest-"+n.hashing.digest(List.of(version,i.interfaceId())).substring(0,24);}
 List<String> localDetails(Map<String,Object> job,Interface i,String role){return List.of("initialize","tools/list").stream().map(method->"via_wasm::"+n.connection.namespace+"."+name(i,role,job)+"::mcp:"+serverName(job,i)+":"+method).toList();}
 Map<String,Object> config(Map<String,Object> job,Interface i){
  requireSharedUpstream(i);
  var u=GatewaySourceRuntime.upstream(n,i.upstreamId());
  String base=u.get("scheme").toString().toLowerCase(Locale.ROOT)+"://"+u.get("host")+":"+u.get("port");
  var headers=new ArrayList<Map<String,Object>>();headers.add(Map.of("key","Content-Type","value","application/json"));
  if("FIXED_UPSTREAM_CREDENTIAL".equals(u.get("auth_mode")))headers.add(Map.of("key","Authorization","value",n.catalog.vault.decrypt((String)u.get("encrypted_credential"),i.upstreamId())));
  else if("GATEWAY_ONLY".equals(u.get("auth_mode")))headers.add(Map.of("key","Authorization","value",""));
  return Map.of("server",Map.of("name",serverName(job,i)),"tools",nativeTools(i.restMcp(),i.upstreamPath(),base,headers));
 }
 static List<Map<String,Object>> nativeTools(RestMcp spec,String legacyPath,String base,List<Map<String,Object>> headers){
  return tools(spec,legacyPath).stream().map(tool->nativeTool(tool,base,headers)).toList();
 }
 static Map<String,Object> nativeTool(RestMcpTool tool,String base,List<Map<String,Object>> headers){
  var args=tool.arguments().stream().map(a->Map.of("name",a.name(),"type",a.type(),"description",a.description(),"required",Boolean.TRUE.equals(a.required()))).toList();
  return Map.of("name",tool.name(),"description",tool.description(),"args",args,"requestTemplate",Map.of("url",base+tool.path(),"method","POST","argsToJsonBody",true,"headers",headers),"responseTemplate",Map.of());
 }
 Map<String,Object> formatterResource(Map<String,Object> job,Interface i,String role,List<String> routes){
  var spec=Map.of("url",n.mcpRestPluginUrl,"sha256",SHA,"phase","AUTHN","priority",200,"failStrategy","FAIL_CLOSE",
    "defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",routes,"configDisable",false,"config",config(job,i))));
  return n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(i,role,job),(String)job.get("capability_id"),spec,Map.of());
 }
 void write(Map<String,Object> job,Interface i,String role,List<String> routes,Runnable lease){
  n.step(job,"mcp-rest:"+role+":"+i.key(),n.wasm+name(i,role,job),c->formatterResource(job,i,role,routes),false,lease);
 }
 void probeRegistry(Map<String,Object> job,Runnable lease){
  n.step(job,"mcp-rest-probe-registry",n.bridge,current->{var copy=n.copy(current);var cfg=n.map(copy.get("spec"));var entries=new ArrayList<Object>((List<?>)cfg.getOrDefault("registries",List.of()));var expected=Map.of("name",PROBE_REGISTRY,"type","dns","domain","127.0.0.1","port",9);var old=entries.stream().map(n::map).filter(e->PROBE_REGISTRY.equals(e.get("name"))).findFirst();if(old.isPresent()&&!old.get().equals(expected))throw new ApiException(409,"NATIVE_REGISTRY_CONFLICT","MCP预检来源冲突");if(old.isEmpty())entries.add(expected);cfg.put("registries",entries);return copy;},true,lease);
 }
 void cleanPreview(Map<String,Object> job,Interface i,Runnable lease){if(i.restMcp()!=null)n.step(job,"mcp-rest-preview-remove:"+i.key(),n.wasm+name(i,"preview",job),c->null,false,lease);}
 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.restMcp()==null){remove(job,i,lease);return;}write(job,i,"formal",formalRoutes(job,i),lease);}
 List<String> formalRoutes(Map<String,Object> job,Interface i){var routes=new ArrayList<>(n.formalNames(i));if(hasLegacyFormalPreview(job,i))routes.add(n.hidden(job,i));return routes;}
 boolean hasLegacyFormalPreview(Map<String,Object> job,Interface i){
  return n.hasLegacyPublicationPreview(job)&&(n.hasPublicationStep(job,n.legacyPreviewStep(i))
    ||n.hasPublicationStep(job,"mcp-rest:formal:"+i.key()));
 }
 static final String FORMAL_CLEANUP="mcp-rest:formal-cleanup:";
 void dismountFormalPreview(Map<String,Object> job,Interface i,Runnable lease){
  String path=n.wasm+name(i,"formal",job);
  n.step(job,FORMAL_CLEANUP+i.key(),path,current->{
   var spec=n.map(current.get("spec"));
   if(!(spec.get("matchRules") instanceof List<?> rules)||rules.size()!=1)throw RestMcpFormalObserver.invalid();
   var rule=n.map(rules.getFirst());
   if(!formalRoutes(job,i).equals(rule.get("ingress")))throw RestMcpFormalObserver.invalid();
   rule.put("ingress",n.formalNames(i));
   return current;
  },false,lease);
 }
 void trial(Map<String,Object> job,Interface i,String route,Runnable lease){if(i.restMcp()!=null)write(job,i,"trial",List.of(route),lease);else{String name=name(i,"trial",job);if(n.request(n.wasm+name,"GET",null)!=null)n.step(job,"mcp-rest-trial-remove:"+i.key(),n.wasm+name,c->null,false,lease);}}
 void prepareTrial(Map<String,Object> job,Interface i,String route,Runnable lease){
  if(i.restMcp()==null){trial(job,i,route,lease);return;}
  verifyConfiguration();var context=n.context(job);if(Boolean.TRUE.equals(context.get("trialActive")))new TrialPluginArtifact().verify(n.trialPluginUrl,"local-mcp-replies-v1");
  String key=(String)context.get("mcpRestProbeKey"),consumer=n.name("platform-probe-",(String)job.get("id")),hidden=n.hidden(job,i);
  if(key==null||key.isBlank())throw new ApiException(503,"TRIAL_TARGET_INVALID","MCP试用预检身份缺失");
  probeRegistry(job,lease);
  n.step(job,"mcp-rest-trial-probe-auth",n.wasm+n.connection.authPlugin,current->{var copy=n.copy(current);var spec=n.map(copy.get("spec"));var cfg=n.map(spec.get("defaultConfig"));var consumers=new ArrayList<Object>((List<?>)cfg.getOrDefault("consumers",List.of()));var expected=Map.of("name",consumer,"credentials",List.of("Bearer "+key),"in_header",true,"in_query",false,"keys",List.of("Authorization"));var old=consumers.stream().map(n::map).filter(c->consumer.equals(c.get("name"))).findFirst();if(old.isPresent()&&!old.get().equals(expected))throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","MCP试用探针身份冲突");if(old.isEmpty())consumers.add(expected);cfg.put("consumers",consumers);var rules=new ArrayList<Object>();for(var row:(List<?>)spec.getOrDefault("matchRules",List.of())){var rule=n.map(row);var ingress=(List<?>)rule.getOrDefault("ingress",List.of());if(ingress.contains(hidden)){if(ingress.size()!=1)throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","MCP探针范围混合");}else rules.add(row);}rules.add(Map.of("ingress",List.of(hidden),"configDisable",false,"config",Map.of("allow",List.of(consumer))));spec.put("matchRules",rules);return copy;},true,lease);
  write(job,i,"trial",List.of(route,hidden),lease);
  n.step(job,"mcp-rest-trial-hidden",n.ingress+hidden,c->n.route(job,i,true),false,lease);
  // Removal is journaled only after the probe succeeds. A later retry can resume without the retired route or key.
  boolean probeVerified=n.catalog.db.queryForObject("""
    SELECT COUNT(*) FROM capability_native_step
    WHERE job_id=? AND step_key=? AND state IN ('PLANNED','APPLIED')
    """,Integer.class,job.get("id"),TRIAL_PROBE_REMOVAL)>0;
  if(!probeVerified){
   try{if(probe(job,i,true,key)!=200)throw new ApiException(503,"PROBE_UNAVAILABLE","MCP试用初始化尚未确认");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"PROBE_INTERRUPTED","MCP试用预检中断");}catch(java.io.IOException e){throw new ApiException(503,"PROBE_UNAVAILABLE","MCP试用初始化尚未确认");}
  }
  n.step(job,TRIAL_PROBE_REMOVAL,n.ingress+hidden,c->null,false,lease);
  n.step(job,"mcp-rest-trial-probe-auth-remove",n.wasm+n.connection.authPlugin,current->{var copy=n.copy(current);var spec=n.map(copy.get("spec"));var cfg=n.map(spec.get("defaultConfig"));cfg.put("consumers",((List<?>)cfg.getOrDefault("consumers",List.of())).stream().filter(c->!consumer.equals(n.map(c).get("name"))).toList());spec.put("matchRules",((List<?>)spec.getOrDefault("matchRules",List.of())).stream().filter(r->!((List<?>)n.map(r).getOrDefault("ingress",List.of())).contains(hidden)).toList());return copy;},true,lease);
 }
 void remove(Map<String,Object> job,Interface i,Runnable lease){boolean seen=i.restMcp()!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&old.restMcp()!=null));if(seen)n.step(job,"mcp-rest-remove:"+i.interfaceId(),n.wasm+name(i,"formal",job),c->null,false,lease);}
 int probe(Map<String,Object> job,Interface i,boolean hidden,String key)throws java.io.IOException,InterruptedException{
  return probePath(job,i,hidden?n.hiddenPath(job,i):i.path(),key);
 }
 int probePath(Map<String,Object> job,Interface i,String path,String key)throws java.io.IOException,InterruptedException{
  var attempt=RestMcpInitialization.attempt();var response=n.connection.probeContent(path,"POST",attempt.body(),key);
  if(response.status()!=200)return response.status();
  if(!attempt.ready(response.body(),serverName(job,i)))throw new ApiException(503,"PROBE_UNAVAILABLE","MCP初始化尚未确认新修订");
  return 200;
 }
}
