package com.ciic.platform;
import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class McpRestDatabaseTest {
 @org.junit.jupiter.api.io.TempDir Path artifacts;
 TrialGatewayPreparationDatabaseTest f;TrialGatewayPreparationDatabaseTest.Native api;Interface entry;Map<String,Object> job;
 @BeforeEach void setup()throws Exception{
  f=new TrialGatewayPreparationDatabaseTest();f.setup();f.db.update("UPDATE capability SET type='MCP' WHERE id=?",f.cap);
  var input=new InterfaceInput("rest","/"+f.cap+"/rest",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,f.trial,"/sample",null).withRestMcp(new RestMcp("echo","REST echo",List.of(new RestMcpArgument("file","string","Base64",true))));
  var r=f.catalog.createRevision(f.owner,f.cap,4,"rest",List.of(input));entry=decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,r.get("revisionId"))).interfaces().getFirst();assertEquals(input.restMcp(),entry.restMcp());assertEquals(McpRestNative.probeDefinition(),entry.probe());
  api=f.new Native();api.captureFourViewsEnabled=true;api.mcpRestPluginUrl="http://plugins.internal/"+McpRestNative.SHA+".wasm";
  byte[] bytes=Files.readAllBytes(Path.of("runtime/platform-call-recorder-late-upstream.wasm"));String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));var file=artifacts.resolve(digest+".wasm");Files.write(file,bytes);
  for(String name:List.of(api.connection.capturePlugin,api.connection.capturePlugin+"-upstream"))api.resources.put(api.wasm+name,api.object("WasmPlugin",name,Map.of("url",file.toUri().toString(),"defaultConfig",Map.of("four_views",true))));
  job=new HashMap<>(Map.of("id",KeyVault.id("job"),"capability_id",f.cap,"revision_id",r.get("revisionId"),"kind","RELEASE"));
 }
 @Test void frozenBindingCreatesOnlyFormalOwnedNativeFormatterThenRollsBack(){
  var module=new McpRestNative(api);module.verifyConfiguration();
  module.apply(job,entry,()->{});String path=api.wasm+module.name(entry,"formal",job);var resource=api.resources.get(path);api.connection.validateWrite(path,"PUT",encode(resource));var spec=api.map(resource.get("spec"));assertEquals("FAIL_CLOSE",spec.get("failStrategy"));assertEquals(200,spec.get("priority"));
  var rules=(List<?>)spec.get("matchRules");assertEquals(List.of(api.stable(entry)),api.map(rules.getFirst()).get("ingress"));assertFalse(api.resources.containsKey(api.ingress+api.hidden(job,entry)));var cfg=api.map(api.map(rules.getFirst()).get("config"));assertEquals(module.serverName(job,entry),api.map(cfg.get("server")).get("name"));var tool=api.map(((List<?>)cfg.get("tools")).getFirst());assertEquals("echo",tool.get("name"));var template=api.map(tool.get("requestTemplate"));assertEquals("POST",template.get("method"));assertEquals(true,template.get("argsToJsonBody"));assertTrue(template.get("url").toString().endsWith("/sample"));assertFalse(encode(entry).contains("Bearer "));
  api.capture(job,new Snapshot(List.of(entry)),()->{});var capture=api.map(api.map(api.resources.get(api.wasm+api.connection.capturePlugin).get("spec")).get("defaultConfig"));assertEquals(module.localDetails(job,entry,"formal"),api.map(capture.get("local_mcp_reply_details")).get(entry.interfaceId()));
  api.rollback(job,()->{});assertFalse(api.resources.containsKey(path));assertTrue(api.resources.containsKey(api.wasm+api.connection.authPlugin));
 }
 @Test void newDraftRetainsIndependentPathsAndFormerRevisionRemainsReleasable(){
  var tools=new RestMcp(null,null,null,List.of(new RestMcpTool("lookup","Look up","/lookup",List.of()),new RestMcpTool("estimate","Estimate","/estimate",List.of())));
  var input=new InterfaceInput(entry.key(),entry.path(),entry.protocol(),entry.upstreamId(),null,null).withRestMcp(tools);
  var r=f.catalog.createRevision(f.owner,f.cap,5,"rest-multi",List.of(input));
  var next=decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,r.get("revisionId"))).interfaces().getFirst();
  assertEquals(entry.interfaceId(),next.interfaceId());assertEquals(tools,next.restMcp());assertNull(next.upstreamPath());
  var nextJob=new HashMap<>(job);nextJob.put("revision_id",r.get("revisionId"));
  var module=new McpRestNative(api);
  var rows=(List<?>)module.config(nextJob,next).get("tools");assertEquals(2,rows.size());
  assertTrue(api.map(api.map(rows.get(0)).get("requestTemplate")).get("url").toString().endsWith("/lookup"));
  assertTrue(api.map(api.map(rows.get(1)).get("requestTemplate")).get("url").toString().endsWith("/estimate"));
  for(boolean probe:List.of(false,true)){
   var projected=api.route(nextJob,next,probe);var a=api.map(api.map(projected.get("metadata")).get("annotations"));
   assertEquals("false",a.get("higress.io/enable-rewrite"));assertFalse(a.containsKey("higress.io/rewrite-path"));
   var previous=api.route(job,entry,probe);var old=api.map(api.map(previous.get("metadata")).get("annotations"));
   assertEquals("true",old.get("higress.io/enable-rewrite"));assertEquals("/sample",old.get("higress.io/rewrite-path"));
  }
 }
 @Test void distinctDraftToolSourcesRequirePermissionAndCannotReservePublication(){
  String secondary=(String)f.catalog.upstream(f.reader,new UpstreamInput("independent","localhost",18872,"HTTP",AuthMode.GATEWAY_ONLY,null),"reader-source").get("upstreamId");
  var tools=new RestMcp(null,null,null,List.of(new RestMcpTool("lookup","Look up","/lookup",List.of(),entry.upstreamId()),
    new RestMcpTool("estimate","Estimate","/estimate",List.of(),secondary)));
  var input=new InterfaceInput(entry.key(),entry.path(),entry.protocol(),entry.upstreamId(),null,null).withRestMcp(tools);
  assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->f.catalog.createRevision(f.owner,f.cap,5,"independent",List.of(input))).code);
  var stored=f.catalog.get(f.owner,f.cap);assertEquals(5,((Number)stored.get("version")).intValue());
  f.db.update("INSERT INTO capability_upstream_permission(capability_id,upstream_id) VALUES(?,?)",f.cap,secondary);
  var draft=f.catalog.createRevision(f.owner,f.cap,5,"independent",List.of(input));
  String id=(String)draft.get("revisionId");
  var saved=((Snapshot)draft.get("configuration")).interfaces().getFirst();
  assertEquals(List.of(entry.upstreamId(),secondary),upstreamIds(saved));
  assertEquals(entry.upstreamId(),saved.restMcp().tools().getFirst().upstreamId());
  assertEquals(secondary,saved.restMcp().tools().getLast().upstreamId());
  f.db.update("DELETE FROM capability_upstream_permission WHERE capability_id=? AND upstream_id=?",f.cap,secondary);
  assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->f.catalog.validateRevision(f.owner,f.cap,id,1)).code);
  f.db.update("INSERT INTO capability_upstream_permission(capability_id,upstream_id) VALUES(?,?)",f.cap,secondary);
  f.catalog.validateRevision(f.owner,f.cap,id,1);
  f.db.update("UPDATE capability SET first_review_approved=TRUE WHERE id=?",f.cap);
  var before=f.catalog.get(f.owner,f.cap);long version=((Number)before.get("version")).longValue();
  assertEquals(McpRestNative.MULTI_SOURCE_UNVERIFIED,assertThrows(ApiException.class,
    ()->f.catalog.release(f.owner,f.cap,id,version,"independent-release",true,false)).code);
  var after=f.catalog.get(f.owner,f.cap);
  assertEquals(before.get("activeRevisionId"),after.get("activeRevisionId"));assertNull(after.get("operationId"));
  assertEquals(before.get("version"),after.get("version"));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='RELEASE'",Integer.class,f.cap));
  // Model a future active revision in SQL only: dependency checking must see a tool-only source.
  f.db.update("UPDATE capability SET active_revision_id=? WHERE id=?",id,f.cap);
  assertEquals(McpRestNative.MULTI_SOURCE_UNVERIFIED,assertThrows(ApiException.class,
    ()->f.targets.configure(f.owner,f.cap,saved.interfaceId(),version,"independent-trial",new TrialGatewayConfiguration.Input(f.trial,null))).code);
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM trial_gateway_revision WHERE interface_id=?",Integer.class,saved.interfaceId()));
  var products=new ProductResources(f.catalog);
  var impact=products.impact(f.reader,secondary);
  assertEquals(1,impact.get("activeReferenceCount"));
  assertEquals(List.of(),impact.get("manageableReferences"));
  long upstreamVersion=((Number)f.catalog.upstreamGet(f.reader,secondary).get("version")).longValue();
  assertEquals("UPSTREAM_IN_USE",assertThrows(ApiException.class,
    ()->products.setUpstreamArchive(f.reader,secondary,upstreamVersion,"independent-archive",true)).code);
 }
 @Test void rejectsModeChangesBeforeReservingPublicationInEitherDirection(){
  String legacy=(String)job.get("revision_id");
  f.catalog.validateRevision(f.owner,f.cap,legacy,1);
  f.db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",legacy);
  f.db.update("UPDATE capability SET active_revision_id=?,first_review_approved=TRUE WHERE id=?",legacy,f.cap);
  long version=((Number)f.catalog.get(f.owner,f.cap).get("version")).longValue();
  var tools=new RestMcp(null,null,null,List.of(new RestMcpTool("lookup","Look up","/lookup",List.of()),
    new RestMcpTool("estimate","Estimate","/estimate",List.of())));
  var input=new InterfaceInput(entry.key(),entry.path(),entry.protocol(),entry.upstreamId(),null,null).withRestMcp(tools);
  String next=(String)f.catalog.createRevision(f.owner,f.cap,version,"rest-two-paths",List.of(input)).get("revisionId");
  f.catalog.validateRevision(f.owner,f.cap,next,1);
  for(boolean backwards:List.of(false,true)){
   if(backwards){
    f.db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",next);
    f.db.update("UPDATE capability SET active_revision_id=? WHERE id=?",next,f.cap);
   }
   var baseline=f.catalog.get(f.owner,f.cap);
   String current=backwards?next:legacy,target=backwards?legacy:next;
   long currentVersion=((Number)baseline.get("version")).longValue();
   assertEquals("REST_MCP_TRANSITION_BLOCKED",assertThrows(ApiException.class,
     ()->f.catalog.release(f.owner,f.cap,target,currentVersion,"cross-mode-"+backwards,true,false)).code);
   var actual=f.catalog.get(f.owner,f.cap);
   assertEquals("PUBLISHED",actual.get("status"));
   assertEquals(current,actual.get("activeRevisionId"));
   assertEquals(baseline.get("version"),actual.get("version"));
   assertNull(actual.get("operationId"));
   assertEquals(backwards?"RELEASED":"READY",f.catalog.revision(f.owner,f.cap,target).get("state"));
   assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='RELEASE'",Integer.class,f.cap));
  }
  // A job accepted by an older build must not retry an impossible transition indefinitely.
  String queued=KeyVault.id("release");
  f.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id,previous_revision_id) VALUES(?,?,?,'RELEASE','RETRY_WAIT','PREPARE',?,?)",
    queued,f.cap,f.owner,legacy,next);
  f.db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?",queued,f.cap);
  var worker=new CapabilityExecution(f.catalog,api);
  try{assertTrue(worker.runOne());}
  finally{worker.close();}
  var outcome=f.catalog.operation(f.owner,queued);
  assertEquals("BLOCKED",outcome.get("state"));
  assertEquals("REST_MCP_TRANSITION_BLOCKED",outcome.get("errorCode"));
  assertEquals(0,api.writes);
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,queued));
 }
 private String activateConvertedRevision(){
  String revision=(String)job.get("revision_id");
  f.catalog.validateRevision(f.owner,f.cap,revision,1);
  f.db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",revision);
  f.db.update("UPDATE capability SET active_revision_id=?,first_review_approved=TRUE WHERE id=?",revision,f.cap);
  f.catalog.legacyMcpInventory=new GatewayInventory(api.connection,null);
  return revision;
 }
 @Test void missingReplicaChecksRejectNewRetirementWithoutChangingPublishedCapability(){
  activateConvertedRevision();
  var before=f.catalog.get(f.owner,f.cap);
  long version=((Number)before.get("version")).longValue();
  var fault=assertThrows(ApiException.class,()->f.catalog.release(f.owner,f.cap,null,version,"missing-retirement-checks",true,true));
  assertEquals("REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED",fault.code);
  assertEquals(before,f.catalog.get(f.owner,f.cap));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='UNPUBLISH'",Integer.class,f.cap));
  assertEquals(0,api.writes);
 }
 @Test void previouslyAcceptedRetirementWaitsForReplicaChecksWithoutRemovingNativeResources(){
  String revision=activateConvertedRevision(),queued=KeyVault.id("release");
  f.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id,previous_revision_id) VALUES(?,?,?,'UNPUBLISH','RETRY_WAIT','PREPARE',?,?)",
    queued,f.cap,f.owner,revision,revision);
  f.db.update("UPDATE capability SET status='UNPUBLISHING',active_operation_id=? WHERE id=?",queued,f.cap);
  var worker=new CapabilityExecution(f.catalog,api);
  try{assertTrue(worker.runOne());}
  finally{worker.close();}
  var outcome=f.catalog.operation(f.owner,queued);
  assertEquals("RETRY_WAIT",outcome.get("state"));
  assertEquals("REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED",outcome.get("errorCode"));
  var capability=f.catalog.get(f.owner,f.cap);
  assertEquals(revision,capability.get("activeRevisionId"));
  assertEquals(queued,capability.get("operationId"));
  assertEquals(0,api.writes);
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,queued));
 }
 @Test void historicalRetirementResumesAfterConfigurationAndWaitsForBothReplicas()throws Exception{
  String revision=activateConvertedRevision(),queued=KeyVault.id("release");
  var store=java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
  try(var in=Files.newInputStream(Path.of(System.getProperty("java.home"),"lib","security","cacerts"))){store.load(in,null);}
  var ca=Files.write(artifacts.resolve("fixture-ca.der"),store.getCertificate(store.aliases().nextElement()).getEncoded());
  var token=Files.writeString(artifacts.resolve("fixture-token"),"fixture-identity-no-network");
  var settings=new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
    "retirement-fixture","https://api.invalid","https://gateway.invalid","higress-fixture","higress-fixture",
    "platform-fixture","key-auth.internal","platform-call-recorder","default",token.toString(),ca.toString(),"");
  var unconfigured=f.new Native(new NativeGatewayConnection(settings));
  // Seed the already-enrolled target from before this historical task was accepted.
  f.db.update("INSERT INTO capability_native_target(id,target_digest) VALUES(1,?)",unconfigured.connection.targetDigest());
  String route=unconfigured.ingress+unconfigured.stable(entry);
  String formatterName=new McpRestNative(unconfigured).name(entry,"formal",job);
  String formatter=unconfigured.wasm+formatterName,auth=unconfigured.wasm+unconfigured.connection.authPlugin;
  unconfigured.resources.put(route,unconfigured.object("Ingress",unconfigured.stable(entry),Map.of("fixture",true)));
  unconfigured.resources.put(formatter,unconfigured.object("WasmPlugin",formatterName,Map.of("fixture",true)));
  var authSpec=unconfigured.map(unconfigured.resources.get(auth).get("spec"));
  var foreignRule=Map.of("ingress",List.of("formal-route"),"config",Map.of("allow",List.of("formal-app")));
  authSpec.put("matchRules",List.of(foreignRule,Map.of("ingress",List.of(unconfigured.stable(entry)),"config",Map.of("allow",List.of("formal-app")))));
  String priorRelease=job.get("id").toString();var originalAuthResource=unconfigured.resources.get(auth);
  f.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id) VALUES(?,?,?,'RELEASE','SUCCEEDED','COMPLETE',?)",
    priorRelease,f.cap,f.owner,revision);
  f.db.update("""
    INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,applied_uid,baseline_digest,desired_digest,encrypted_target,state)
    VALUES(?,'final-auth',?,true,?,?,?,?,?,'APPLIED')
    """,priorRelease,auth,unconfigured.uid(originalAuthResource),unconfigured.uid(originalAuthResource),unconfigured.digest(null),
    unconfigured.digest(originalAuthResource),f.catalog.vault.encrypt(encode(originalAuthResource),priorRelease+":final-auth"));
  String capture=unconfigured.connection.capturePlugin;
  unconfigured.resources.put(unconfigured.wasm+capture,unconfigured.object("WasmPlugin",capture,Map.of("defaultConfig",Map.of())));
  for(String path:List.of(route,formatter)){
   var obj=unconfigured.resources.get(path);
   f.db.update("INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?)",
     f.cap,path,unconfigured.uid(obj),unconfigured.digest(obj));
  }
  f.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id,previous_revision_id) VALUES(?,?,?,'UNPUBLISH','RETRY_WAIT','PREPARE',?,?)",
    queued,f.cap,f.owner,revision,revision);
  f.db.update("UPDATE capability SET status='UNPUBLISHING',active_operation_id=? WHERE id=?",queued,f.cap);
  runRetirement(unconfigured);
  assertRetirementWaiting(queued,revision,"REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED");
  assertEquals(0,unconfigured.writes);
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,queued));

  String a="https://replica-a.invalid:443",b="https://replica-b.invalid:443";
  var observed=new ArrayList<String>();
  var lagging=new java.util.concurrent.atomic.AtomicBoolean(true);
  var connection=new NativeGatewayConnection(settings,"","","","","",a+","+b){
   @Override @SuppressWarnings("unchecked")
   java.net.http.HttpResponse<Void> probeUrl(String url,String method,String body,String key,boolean mcp){
    var uri=java.net.URI.create(url);String origin=uri.getScheme()+"://"+uri.getRawAuthority();
    assertTrue(List.of(a,b).contains(origin));assertEquals(entry.path(),uri.getPath());assertEquals("POST",method);
    assertEquals(McpRestNative.probeDefinition().body(),body);assertNull(key);assertTrue(mcp);
    observed.add(origin);
    var response=org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
    boolean pending=lagging.get()&&b.equals(origin);
    org.mockito.Mockito.when(response.statusCode()).thenReturn(pending?401:404);
    org.mockito.Mockito.when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(
      pending?Map.of():Map.of("Server",List.of("istio-envoy"),"Content-Length",List.of("0")),(k,v)->true));
    return response;
   }
  };
  assertEquals(unconfigured.connection.targetDigest(),connection.targetDigest());
  var configured=f.new Native(connection);
  configured.resources.clear();configured.resources.putAll(unconfigured.resources);
  String originalAuth=configured.digest(configured.resources.get(auth));
  retryRetirement(queued,configured);
  assertRetirementWaiting(queued,revision,"REST_MCP_RETIREMENT_PENDING");
  assertEquals("VERIFY_RETIRED",f.catalog.operation(f.owner,queued).get("phase"));
  assertEquals(List.of(a,b),observed);
  assertEquals(1,configured.writes);
  assertFalse(configured.resources.containsKey(route));
  assertTrue(configured.resources.containsKey(formatter));
  assertEquals(originalAuth,configured.digest(configured.resources.get(auth)));

  lagging.set(false);
  // No AI revisions in this fixture; do not make any real cluster calls for the final inventory scan.
  String routeCollection=configured.ingress.substring(0,configured.ingress.length()-1);
  try(var inventories=org.mockito.Mockito.mockConstruction(GatewayInventory.class,(inventory,context)->
      org.mockito.Mockito.when(inventory.list(routeCollection)).thenReturn(List.of()))){
   retryRetirement(queued,configured);
   var result=f.catalog.operation(f.owner,queued);
   assertEquals("SUCCEEDED",result.get("state"),()->String.valueOf(result.get("errorCode")));
   assertTrue(inventories.constructed().stream().flatMap(inventory->org.mockito.Mockito.mockingDetails(inventory).getInvocations().stream())
     .anyMatch(call->"list".equals(call.getMethod().getName())&&routeCollection.equals(call.getArgument(0))));
  }
  var result=f.catalog.operation(f.owner,queued);
  assertEquals("COMPLETE",result.get("phase"));
  assertNull(result.get("errorCode"));
  assertEquals(List.of(a,b,a,b),observed);
  assertFalse(configured.resources.containsKey(route));
  assertFalse(configured.resources.containsKey(formatter));
  assertEquals(List.of(foreignRule),configured.map(configured.resources.get(auth).get("spec")).get("matchRules"));
  var current=f.catalog.get(f.owner,f.cap);
  assertEquals("OFFLINE",current.get("status"));
  assertNull(current.get("activeRevisionId"));assertNull(current.get("operationId"));
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='UNPUBLISH'",Integer.class,f.cap));
 }
 private void assertRetirementWaiting(String queued,String revision,String code){
  var outcome=f.catalog.operation(f.owner,queued);
  assertEquals("RETRY_WAIT",outcome.get("state"),()->String.valueOf(outcome.get("errorCode")));
  assertEquals(code,outcome.get("errorCode"));
  var current=f.catalog.get(f.owner,f.cap);
  assertEquals(revision,current.get("activeRevisionId"));assertEquals(queued,current.get("operationId"));
 }
 private void runRetirement(CapabilityNativeAdapter nativeApi){
  var worker=new CapabilityExecution(f.catalog,nativeApi);
  try{assertTrue(worker.runOne());}finally{worker.close();}
 }
 private void retryRetirement(String queued,CapabilityNativeAdapter nativeApi){
  f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",queued);
  runRetirement(nativeApi);
 }
 @Test void ordinaryHttpRetirementDoesNotRequireReplicaCheckConfiguration(){
  f.db.update("UPDATE capability SET type='HTTP' WHERE id=?",f.cap);
  f.catalog.legacyMcpInventory=new GatewayInventory(api.connection,null);
  long version=((Number)f.catalog.get(f.owner,f.cap).get("version")).longValue();
  var accepted=f.catalog.release(f.owner,f.cap,null,version,"ordinary-http-retirement",true,true);
  assertEquals("UNPUBLISH",accepted.get("kind"));
  assertEquals("ACCEPTED",accepted.get("state"));
  assertEquals("UNPUBLISHING",f.catalog.get(f.owner,f.cap).get("status"));
  assertEquals(f.revision,f.catalog.get(f.owner,f.cap).get("activeRevisionId"));
 }
 @Test void removalAndCompensationKeepOtherResourcesAndFrozenDefinition(){
  var module=new McpRestNative(api);module.apply(job,entry,()->{});String path=api.wasm+module.name(entry,"formal",job);var original=api.copy(api.resources.get(path));var remove=new HashMap<>(job);remove.put("id",KeyVault.id("job"));module.remove(remove,entry,()->{});assertFalse(api.resources.containsKey(path));api.rollback(remove,()->{});assertEquals(api.digest(original),api.digest(api.resources.get(path)));assertNotNull(decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("revision_id"))).interfaces().getFirst().restMcp());
 }
 @Test void trialFormatterIsReadyOnNonBusinessTargetBeforeProbeCredentialIsRemoved()throws Exception{
  String key="trial-probe-fixture";job.put("kind","TRIAL_PREPARE");job.put("encrypted_context",f.catalog.vault.encrypt(encode(Map.of("mcpRestProbeKey",key,"trialRevisionId","target-one")),job.get("id").toString()));var module=new McpRestNative(api);String route=api.name("platform-probe-trial-",entry.interfaceId());String first=module.serverName(job,entry);var originalContext=job.get("encrypted_context");job.put("encrypted_context",f.catalog.vault.encrypt(encode(Map.of("mcpRestProbeKey",key,"trialRevisionId","target-two")),job.get("id").toString()));assertNotEquals(first,module.serverName(job,entry));job.put("encrypted_context",originalContext);
  var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",18322),0);
  var received=new java.util.concurrent.ConcurrentLinkedQueue<String>();
  server.createContext("/",e->{
   var request=tools.jackson.databind.json.JsonMapper.builder().build().readTree(e.getRequestBody().readAllBytes());
   var id=request.path("id").asText();received.add(id);
   byte[] body=encode(Map.of("jsonrpc","2.0","id",id,"result",Map.of("serverInfo",Map.of("name",module.serverName(job,entry))))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
   e.sendResponseHeaders(200,body.length);try(var out=e.getResponseBody()){out.write(body);}
  });server.start();
  try{
   module.prepareTrial(job,entry,route,()->{});
   assertEquals(1,received.size());assertNotEquals("platform-readiness",received.element());assertDoesNotThrow(()->UUID.fromString(received.element()));
   // Retry after a later trial step failed and the readiness route has already been retired.
   module.prepareTrial(job,entry,route,()->{});
   assertEquals(1,received.size());
   assertFalse(api.resources.containsKey(api.ingress+api.hidden(job,entry)));
   assertTrue(api.resources.containsKey(api.wasm+module.name(entry,"trial",job)));
   var auth=api.map(api.resources.get(api.wasm+api.connection.authPlugin).get("spec"));
   assertFalse(encode(auth).contains(key));
   assertTrue(encode(auth).contains("formal-app"));
  }
  finally{server.stop(0);}
 }
}
