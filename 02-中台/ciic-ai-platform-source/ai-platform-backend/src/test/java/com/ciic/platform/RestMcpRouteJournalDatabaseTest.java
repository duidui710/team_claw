package com.ciic.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ciic.platform.CapabilityModels.encode;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class RestMcpRouteJournalDatabaseTest {
 private static final String NAME="platform-route-fixture", FIRST="a".repeat(32), SECOND="b".repeat(32);
 private static final String HEADERS="X-Super-Admin preserved";
 private static final Runnable LEASE=()->{};
 private static final RestMcpRouteJournal.Change NORMALIZE=new RestMcpRouteJournal.Change("/lookup",null,HEADERS,null,FIRST);
 private static final RestMcpRouteJournal.Change RESTORE=new RestMcpRouteJournal.Change(null,"/lookup",HEADERS,FIRST,SECOND);
 @TempDir Path files;
 private CapabilityDatabaseTest fixture;
 private Native api;
 private RestMcpRouteJournal journal;
 private Map<String,Object> job;

 @BeforeEach void setup(){
  fixture=new CapabilityDatabaseTest();fixture.setup();api=new Native(fixture.catalog);
  job=Map.of("id",KeyVault.id("job"),"capability_id",fixture.cap,"kind","RELEASE","revision_id","rev-next");
  journal=new RestMcpRouteJournal(api);
  api.live=Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress",
   "metadata",Map.of("name",NAME,"namespace",api.connection.namespace,"uid","original","resourceVersion","1",
    "labels",Map.of("platform.ciic.com/managed-by",api.connection.managedBy,"platform.ciic.com/capability",fixture.cap),
    "annotations",Map.of(RestMcpTransitionRoute.ENABLE,"true",RestMcpTransitionRoute.PATH,"/lookup",
      CallGuidePublication.RESPONSE_HEADER,HEADERS,"extra.example.com/admin","keep","higress.io/destination","old.dns:80")),
   "spec",Map.of("ingressClassName",api.connection.ingressClass));
 }

 @Test void receiptSurvivesWorkerRestartBothWaysAndNeverBecomesStableMarketIntent(){
  var before=baseline("forward");
  var forward=put("forward",before,NORMALIZE);
  assertEquals("2",forward.version());
  var restarted=new RestMcpRouteJournal(api);
  assertEquals(before,restarted.baseline(job,"forward",NAME,LEASE));
  assertEquals(forward,restarted.put(job,"forward",NAME,before,NORMALIZE,LEASE));
  assertEquals(1,api.writes);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
  assertEquals(HEADERS+"\n"+RestMcpRouteWitness.HEADER+" "+FIRST,annotations().get(CallGuidePublication.RESPONSE_HEADER));
  var restored=put("reverse",forward,RESTORE); // Orchestrator must witness formatter before this call.
  assertEquals("3",restored.version());
  assertEquals("/lookup",annotations().get(RestMcpTransitionRoute.PATH));
  assertEquals("keep",annotations().get("extra.example.com/admin"));
  assertEquals(HEADERS+"\n"+RestMcpRouteWitness.HEADER+" "+SECOND,annotations().get(CallGuidePublication.RESPONSE_HEADER));
  assertEquals(2,api.writes);
  for(String stage:new String[]{"forward","reverse"}){
   var row=row(stage);
   assertEquals("APPLIED",row.get("state"));
   assertNull(row.get("encrypted_market_intent"));
   assertFalse(row.get("encrypted_baseline").toString().contains(HEADERS));
   assertFalse(row.get("encrypted_target").toString().contains(HEADERS));
  }
  assertEquals(0,fixture.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=?",Integer.class,fixture.cap));
 }

 @Test void lostResponseCannotBeAdoptedOrRestoredByGenericCompensation(){
  var before=baseline("forward");api.loseResponse=true;
  assertEquals(503,assertThrows(ApiException.class,()->put("forward",before,NORMALIZE)).status);
  assertEquals("UPDATING",row("forward").get("state"));
  assertNull(row("forward").get("rest_mcp_route_put_version"));
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
  conflict(()->put("forward",before,NORMALIZE));
  conflict(()->api.rollback(job,LEASE));
  assertEquals(1,api.writes);
 }

 @Test void stopAfterRemoteResponseButBeforeDurableReceiptDoesNotAdoptIdenticalState(){
  var before=baseline("forward");
  assertThrows(IllegalStateException.class,()->journal.put(job,"forward",NAME,before,NORMALIZE,
    ()->{if(api.writes>0)throw new IllegalStateException("fixture lease lost");}));
  assertEquals("UPDATING",row("forward").get("state"));
  assertNull(row("forward").get("rest_mcp_route_put_version"));
  conflict(()->put("forward",before,NORMALIZE));
  assertEquals(1,api.writes);
 }

 @Test void sameContentsAtDifferentResourceVersionAreNotTheRecordedWrite(){
  var before=baseline("forward");put("forward",before,NORMALIZE);
  api.advanceVersion(); // Simulates an administrator writing equivalent content.
  conflict(()->put("forward",before,NORMALIZE));
  assertEquals("2",row("forward").get("rest_mcp_route_put_version"));
  assertEquals(1,api.writes);
 }

 @Test void adminWriteRacingPutWinsAndIsNotOverwrittenOnRetry(){
  var before=baseline("forward");api.racingEdit=true;
  assertEquals("FIXTURE_RESOURCE_VERSION",assertThrows(ApiException.class,()->put("forward",before,NORMALIZE)).code);
  assertEquals("changed-by-admin",annotations().get("extra.example.com/admin"));
  assertEquals("/lookup",annotations().get(RestMcpTransitionRoute.PATH));
  conflict(()->put("forward",before,NORMALIZE));
  assertEquals(1,api.writes);
 }

 @Test void staleBaselineAndChangedRetryIntentDoNotWrite(){
  var before=baseline("forward");api.advanceVersion();
  conflict(()->put("forward",before,NORMALIZE));
  assertEquals(0,api.writes);
  var current=baseline("forward");put("forward",current,NORMALIZE);
  conflict(()->put("forward",current,new RestMcpRouteJournal.Change("/lookup",null,HEADERS,null,SECOND)));
  assertEquals(1,api.writes);
 }

 @Test void marketRouteStageProvesBothSidesOfEachWriteAndResumesWithoutRepeatingIt(){
  var old=committedChange("/lookup");var calls=new ArrayList<String>();
  wireObserver(old,calls);
  var completed=new RestMcpOrderedRouteStage(api).normalize(job,old,LEASE);
  assertEquals(List.of("/lookup:0", "null:1"),calls);
  assertEquals(completed,new RestMcpOrderedRouteStage(api).normalize(job,old,LEASE));
  var restored=new RestMcpOrderedRouteStage(api).restore(job,old,LEASE);
  assertEquals(restored,new RestMcpOrderedRouteStage(api).restore(job,old,LEASE));
  assertEquals(List.of("/lookup:0","null:1","null:1","null:1","/lookup:2","/lookup:2"),calls);
  assertEquals(2,api.writes);
  assertEquals(api.digest(api.original),restored.digest());
  assertEquals(HEADERS+"\n"+RestMcpRouteWitness.HEADER+" "+FIRST,annotations().get(CallGuidePublication.RESPONSE_HEADER));
  assertEquals(0,fixture.db.queryForObject("""
    SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND (step_key LIKE 'stable:%' OR encrypted_market_intent IS NOT NULL)
    """,Integer.class,job.get("id")));
 }

 @Test void missingConvergenceOrNewFormatterBlocksProgressAndReentryDoesNotRepeatThePut(){
  var old=committedChange("/lookup");var calls=new ArrayList<String>();wireObserver(old,calls);
  api.refuseNormalized=true;
  var stage=new RestMcpOrderedRouteStage(api);
  assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,()->stage.normalize(job,old,LEASE)).code);
  assertEquals(1,api.writes);
  assertThrows(ApiException.class,()->stage.normalize(job,old,LEASE));
  assertThrows(ApiException.class,()->stage.restore(job,old,LEASE));
  assertEquals(1,api.writes);
  api.refuseNormalized=false;
  stage.normalize(job,old,LEASE);stage.restore(job,old,LEASE);
  assertEquals(2,api.writes);
 }

 @Test void adminEditBetweenReadAndWitnessCannotBeAdopted(){
  var old=committedChange("/lookup");wireObserver(old,new ArrayList<>());
  api.adjustOnWitness=true;
  conflict(()->new RestMcpOrderedRouteStage(api).normalize(job,old,LEASE));
  assertEquals(0,api.writes);
  assertEquals("changed-by-admin",annotations().get("extra.example.com/admin"));
  conflict(()->new RestMcpOrderedRouteStage(api).normalize(job,old,LEASE));
  verify(api.restMcpFormalObserver,times(1)).verify(anyString(),anyMap(),anyString(),any());
  assertEquals(0,api.writes);
 }

 @Test void stagesRefuseMissingHistoricalMarketMarkerAndNeverRestoreAfterLostWriteResponse(){
  var old=committedChange("/lookup");wireObserver(old,new ArrayList<>());
  fixture.db.update("UPDATE capability_job SET state='TEST_DONE' WHERE id=?",api.intentJob);
  var stage=new RestMcpOrderedRouteStage(api);
  conflict(()->stage.normalize(job,old,LEASE));
  assertEquals(0,api.writes);
  fixture.db.update("UPDATE capability_job SET state='SUCCEEDED' WHERE id=?",api.intentJob);api.loseResponse=true;
  assertEquals("FIXTURE_RESPONSE_LOST",assertThrows(ApiException.class,()->stage.normalize(job,old,LEASE)).code);
  conflict(()->stage.normalize(job,old,LEASE));
  conflict(()->stage.restore(job,old,LEASE));
  assertEquals(1,api.writes);
 }

 @Test void perToolToSingleCannotPutFixedRewriteBeforeSingleFormatterOrRestoreOldFormatterFirst(){
  var change=committedChange(null);var calls=new ArrayList<String>();wireObserver(change,calls);
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,()->stage.applyTarget(job,change,LEASE)).code);
  assertEquals(1,api.writes);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
  api.activeDigest=change.next().digest();
  var target=stage.applyTarget(job,change,LEASE);
  assertEquals(target,new RestMcpOrderedRouteStage(api).applyTarget(job,change,LEASE));
  assertEquals("/lookup",annotations().get(RestMcpTransitionRoute.PATH));
  conflict(()->stage.restore(job,change,LEASE));
  assertEquals(2,api.writes);
  stage.prepareRestore(job,change,LEASE);
  stage.prepareRestore(job,change,LEASE);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
  assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,()->stage.restore(job,change,LEASE)).code);
  assertEquals(3,api.writes);
  api.activeDigest=change.old().digest();
  var restored=stage.restore(job,change,LEASE);
  assertEquals(restored,new RestMcpOrderedRouteStage(api).restore(job,change,LEASE));
  assertEquals(api.digest(api.original),restored.digest());
  assertEquals(List.of("null:0","null:1","null:1","/lookup:2","/lookup:2","/lookup:2",
                       "null:3","null:3","null:3","null:4","null:4"),calls);
 }

 @Test void singleToPerToolUsesNewFormatterBeforeTargetAndOldFormatterBeforeReinstatingFixedPath(){
  var change=committedChange("/lookup");var calls=new ArrayList<String>();wireObserver(change,calls);
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();
  stage.applyTarget(job,change,LEASE);
  stage.prepareRestore(job,change,LEASE);
  assertThrows(ApiException.class,()->stage.restore(job,change,LEASE));
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
  api.activeDigest=change.old().digest();
  var restored=stage.restore(job,change,LEASE);
  assertEquals("/lookup",annotations().get(RestMcpTransitionRoute.PATH));
  assertEquals(api.digest(api.original),restored.digest());
  assertEquals("keep",annotations().get("extra.example.com/admin"));
  assertEquals(4,api.writes);
  assertEquals(1,fixture.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=? AND spec_digest=?",
    Integer.class,fixture.cap,api.digest(api.original)));
 }

 @Test void targetPutWithoutDurableReceiptStopsBothDirectionsEvenWhenContentsMatch(){
  var change=committedChange(null);wireObserver(change,new ArrayList<>());
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();api.loseResponse=true;
  assertEquals("FIXTURE_RESPONSE_LOST",assertThrows(ApiException.class,()->stage.applyTarget(job,change,LEASE)).code);
  conflict(()->stage.applyTarget(job,change,LEASE));
  conflict(()->stage.prepareRestore(job,change,LEASE));
  conflict(()->stage.restore(job,change,LEASE));
  assertEquals(2,api.writes);
 }

 @Test void rollbackBeforeTargetWriteRequiresCurrentNeutralReceiptButNoTargetFormatter(){
  var change=committedChange(null);wireObserver(change,new ArrayList<>());
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  stage.prepareRestore(job,change,LEASE);
  assertEquals(1,api.writes);
  api.advanceVersion();
  conflict(()->stage.prepareRestore(job,change,LEASE));
  conflict(()->stage.restore(job,change,LEASE));
  assertEquals(1,api.writes);
 }

 @Test void targetUsesTheFormalStableKeyAndSealsMarketIntentSeparatelyFromTheMergedPut(){
  var change=committedChange("/lookup");wireObserver(change,new ArrayList<>());
  persistJob();
  change.formal().intent().put("spec",Map.of("ingressClassName",api.connection.ingressClass,"fixtureProjection","new-market-spec"));
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();
  var target=stage.applyTarget(job,change,LEASE);
  assertEquals("keep",annotations().get("extra.example.com/admin"));
  assertEquals("new-market-spec",api.map(api.live.get("spec")).get("fixtureProjection"));
  var row=fixture.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key='stable:fixture'",job.get("id"));
  assertEquals("APPLIED",row.get("state"));
  assertEquals(target.version(),row.get("rest_mcp_route_put_version"));
  assertEquals(target.digest(),row.get("desired_digest"));
  assertEquals("X-Platform-Revision rev-next\n"+RestMcpRouteWitness.HEADER+" "+new RestMcpFormalPublication(api).marker(job,NAME),
    annotations().get(CallGuidePublication.RESPONSE_HEADER));
  assertEquals(change.formal().intent(),api.json.readValue(fixture.vault.decrypt((String)row.get("encrypted_market_intent"),job.get("id")+":stable:fixture"),Map.class));
  assertEquals(api.intent,api.marketRouteIntent(fixture.cap,api.ingress+NAME,target.uid())); // Not a success yet.
  assertEquals(api.digest(api.original),fixture.db.queryForObject("SELECT spec_digest FROM capability_native_binding WHERE capability_id=?",String.class,fixture.cap));
  assertEquals(target,new RestMcpOrderedRouteStage(api).applyTarget(job,change,LEASE));
  assertEquals(2,api.writes);
  stage.prepareRestore(job,change,LEASE);
  assertEquals("new-market-spec",api.map(api.live.get("spec")).get("fixtureProjection"));
  assertTrue(annotations().get(CallGuidePublication.RESPONSE_HEADER).toString().startsWith("X-Platform-Revision rev-next\n"));
  api.activeDigest=change.old().digest();
  assertEquals(api.digest(api.original),stage.restore(job,change,LEASE).digest());
  assertNull(api.map(api.live.get("spec")).get("fixtureProjection"));
 }

 @Test void wrongRevisionAndChangedSealedIntentCannotTakeOverTheStableWrite(){
  var change=committedChange("/lookup");wireObserver(change,new ArrayList<>());
  var stage=new RestMcpOrderedRouteStage(api);
  var desired=headers(change.formal().intent());
  String correct=(String)desired.get(CallGuidePublication.RESPONSE_HEADER);
  desired.put(CallGuidePublication.RESPONSE_HEADER,correct.replace("rev-next","wrong"));
  conflict(()->stage.normalize(job,change,LEASE));
  assertEquals(0,api.writes);
  desired.put(CallGuidePublication.RESPONSE_HEADER,correct);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();
  stage.applyTarget(job,change,LEASE);
  desired.put("extra.example.com/new-market-value","other");
  conflict(()->stage.applyTarget(job,change,LEASE));
  conflict(()->stage.prepareRestore(job,change,LEASE));
  assertEquals(2,api.writes);
 }

 @Test void changingTheProjectedIntentAfterNormalizationCannotWriteTheStableRoute(){
  var change=committedChange("/lookup");wireObserver(change,new ArrayList<>());
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();
  var desired=headers(change.formal().intent());
  desired.put("extra.example.com/new-market-value","other");
  conflict(()->stage.applyTarget(job,change,LEASE));
  assertEquals(1,api.writes);
  desired.remove("extra.example.com/new-market-value");
  stage.applyTarget(job,change,LEASE);
  assertEquals(2,api.writes);
 }

 @Test void stableReceiptDoesNotAdoptTheSameContentAtAnAdministratorsNewVersion(){
  var change=committedChange(null);wireObserver(change,new ArrayList<>());
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();
  stage.applyTarget(job,change,LEASE);
  api.advanceVersion();
  conflict(()->stage.applyTarget(job,change,LEASE));
  conflict(()->stage.prepareRestore(job,change,LEASE));
  assertEquals(2,api.writes);
 }

 @Test void transitionConflictsBeforeAnyWriteWhenMarketAndAdministratorChangeTheSameField(){
  var change=committedChange("/lookup");wireObserver(change,new ArrayList<>());
  headers(change.formal().intent()).put("extra.example.com/admin","market-overlap");
  assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,
    ()->new RestMcpOrderedRouteStage(api).normalize(job,change,LEASE)).code);
  assertEquals(0,api.writes);
  assertEquals("keep",annotations().get("extra.example.com/admin"));
 }

 @Test void workerCommitsOrderedBindingAndRevisionTogetherWithoutAnotherPut(){
  var target=pendingWorkerRelease();
  assertOldRevision();
  assertEquals(api.intent,api.marketRouteIntent(fixture.cap,api.ingress+NAME,target.uid()));
  runWorker();
  assertEquals("SUCCEEDED",workerField("state"));
  assertEquals(job.get("revision_id"),activeRevision());
  assertEquals(target.digest(),boundDigest());
  assertNotEquals(api.intent,api.marketRouteIntent(fixture.cap,api.ingress+NAME,target.uid()));
  assertEquals(2,api.writes);
 }

 @Test void workerRejectsSameContentAtDifferentNativeVersion(){
  pendingWorkerRelease();api.advanceVersion();
  runWorker();
  assertEquals("REST_MCP_ROUTE_TRANSITION_CONFLICT",workerField("error_code"));
  assertOldRevision();
  assertEquals(2,api.writes);
 }

 @Test void workerRejectsMissingTargetReceiptAndDoesNotCommitAsAnOrdinaryRelease(){
  pendingWorkerRelease();
  fixture.db.update("UPDATE capability_native_step SET rest_mcp_route_put_version=NULL WHERE job_id=? AND step_key='stable:fixture'",job.get("id"));
  runWorker();
  assertEquals("REST_MCP_ROUTE_TRANSITION_CONFLICT",workerField("error_code"));
  assertOldRevision();
 }

 @Test void workerRejectsWrongSqlBindingOwner(){
  pendingWorkerRelease();
  fixture.db.update("UPDATE capability_native_binding SET resource_uid='other-uid' WHERE capability_id=?",fixture.cap);
  runWorker();
  assertEquals("REST_MCP_ROUTE_TRANSITION_CONFLICT",workerField("error_code"));
  assertOldRevision();
  assertEquals("other-uid",fixture.db.queryForObject("SELECT resource_uid FROM capability_native_binding WHERE capability_id=?",String.class,fixture.cap));
 }

 @Test void workerCannotCommitAfterLosingLeaseAtNativeReadback(){
  pendingWorkerRelease();
  api.onReadback=()->fixture.db.update("UPDATE capability_job SET lease_token='another-worker' WHERE id=?",job.get("id"));
  runWorker();
  assertEquals("another-worker",workerField("lease_token"));
  assertOldRevision();
 }

 @Test void workerCannotCommitAfterAnotherOperationTakesOwnership(){
  pendingWorkerRelease();
  api.onReadback=()->fixture.db.update("UPDATE capability SET active_operation_id='other-operation' WHERE id=?",fixture.cap);
  runWorker();
  assertEquals("OPERATION_SUPERSEDED",workerField("error_code"));
  assertOldRevision();
 }

 @Test void laterSqlFailureRollsBackBindingAndRevisionAndRetryDoesNotWriteNativeRoute(){
  var target=pendingWorkerRelease();
  // Force finishOperationClaims to fail after both pointer and binding UPDATEs.
  fixture.db.update("UPDATE capability_revision SET snapshot_json='null' WHERE id=?",job.get("revision_id"));
  runWorker();
  assertEquals("RETRY_WAIT",workerField("state"));
  assertOldRevision();
  fixture.db.update("UPDATE capability_revision SET snapshot_json=? WHERE id=?",encode(new CapabilityModels.Snapshot(List.of())),job.get("revision_id"));
  fixture.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",job.get("id"));
  runWorker();
  assertEquals("SUCCEEDED",workerField("state"));
  assertEquals(target.digest(),boundDigest());
  assertEquals(job.get("revision_id"),activeRevision());
  assertEquals(2,api.writes);
 }

 private RestMcpRouteJournal.Receipt pendingWorkerRelease(){
  job=new LinkedHashMap<>(job);job.put("previous_revision_id",KeyVault.id("rev-old"));
  job.put("revision_id",KeyVault.id("rev-next"));
  var change=committedChange("/lookup");wireObserver(change,new ArrayList<>());
  persistJob();
  var stage=new RestMcpOrderedRouteStage(api);
  stage.normalize(job,change,LEASE);
  api.activeDigest=change.next().digest();
  var receipt=stage.applyTarget(job,change,LEASE);
  fixture.db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json) VALUES(?,?,2,'READY',?)",
    job.get("revision_id"),fixture.cap,encode(new CapabilityModels.Snapshot(List.of())));
  fixture.db.update("UPDATE capability_job SET state='ACCEPTED',phase='CLEANUP',revision_id=?,previous_revision_id=? WHERE id=?",
    job.get("revision_id"),job.get("previous_revision_id"),job.get("id"));
  fixture.db.update("UPDATE capability_job SET created_at=TIMESTAMPADD(DAY,-1,CURRENT_TIMESTAMP(6)) WHERE id=?",api.intentJob);
  fixture.db.update("UPDATE capability SET active_revision_id=?,active_operation_id=? WHERE id=?",
    job.get("previous_revision_id"),job.get("id"),fixture.cap);
  return receipt;
 }
 private void runWorker(){
  api.mockFinishedNativeExecution=true;
  var worker=new CapabilityExecution(fixture.catalog,api);
  try{assertTrue(worker.runOne());}finally{worker.close();}
 }
 private String workerField(String field){
  return (String)fixture.db.queryForMap("SELECT * FROM capability_job WHERE id=?",job.get("id")).get(field);
 }
 private String activeRevision(){return fixture.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,fixture.cap);}
 private String boundDigest(){return fixture.db.queryForObject("SELECT spec_digest FROM capability_native_binding WHERE capability_id=?",String.class,fixture.cap);}
 private void assertOldRevision(){
  assertEquals(job.get("previous_revision_id"),activeRevision());
  assertEquals(api.digest(api.original),boundDigest());
 }

 private void persistJob(){
  fixture.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state) VALUES(?,?,?,'RELEASE','RUNNING')",
    job.get("id"),fixture.cap,fixture.actor);
 }

 private record Ordered(RestMcpOrderedRouteStage.Change change,String key,String path,Map<String,Object> want) {
  void run(Native api,Map<String,Object> job){api.switchOrderedRestMcp(job,change,key,path,want,LEASE);}
 }
 private Ordered orderedFixture(String oldRewrite){
  var prepared=committedChange(oldRewrite);
  var oldConfig=Map.<String,Object>of("server",Map.of("name","old"),"tools",List.of());
  var newConfig=Map.<String,Object>of("server",Map.of("name","new"),"tools",List.of());
  var a=prepared.old();var b=prepared.next();
  var old=new RestMcpOrderedRouteStage.Layout(a.name(),a.path(),a.rewrite(),a.formatter(),RestMcpFormalObserver.formatterDigest(oldConfig));
  var next=new RestMcpOrderedRouteStage.Layout(b.name(),b.path(),b.rewrite(),b.formatter(),RestMcpFormalObserver.formatterDigest(newConfig));
  var change=new RestMcpOrderedRouteStage.Change(old,next,prepared.formal());
  String key="mcp-rest:formal:fixture",path=api.wasm+old.formatter();
  api.formatterPath=path;
  api.formatter=api.copy(api.resource("extensions.higress.io/v1alpha1","WasmPlugin",old.formatter(),fixture.cap,
    Map.of("matchRules",List.of(Map.of("ingress",List.of(NAME),"configDisable",false,"config",oldConfig))),Map.of()));
  var meta=api.map(api.formatter.get("metadata"));meta.put("uid","formatter-original");meta.put("resourceVersion","1");
  fixture.db.update("INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?)",
    fixture.cap,path,"formatter-original",api.digest(api.formatter));
  var want=api.resource("extensions.higress.io/v1alpha1","WasmPlugin",next.formatter(),fixture.cap,
    Map.of("matchRules",List.of(Map.of("ingress",List.of(NAME,"preview"),"configDisable",false,"config",newConfig))),Map.of());
  wireObserver(change,new ArrayList<>());
  return new Ordered(change,key,path,want);
 }

 @Test void orderedSwitchFromSingleToPerTool(){checkOrderedSwitch(orderedFixture("/lookup"));}
 @Test void orderedSwitchFromPerToolToSingle(){checkOrderedSwitch(orderedFixture(null));}
 private void checkOrderedSwitch(Ordered op){
  op.run(api,job);
  assertEquals(List.of("route","formatter","route"),api.orderedWrites);
  assertEquals(op.change().next().rewrite(),annotations().get(RestMcpTransitionRoute.PATH));
  assertEquals("APPLIED",formatterState(op));
  op.run(api,job);
  assertEquals(List.of("route","formatter","route"),api.orderedWrites);
 }
 private String formatterState(Ordered op){
  return fixture.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,job.get("id"),op.key());
 }
 @Test void orderedSwitchResumesConfirmedFormatterAfterReadbackFailureWithoutOldWitness(){
  var op=orderedFixture(null);api.formatterFault="readback";
  assertEquals("FIXTURE_FORMATTER_READ",assertThrows(ApiException.class,()->op.run(api,job)).code);
  assertEquals(List.of("route","formatter"),api.orderedWrites);
  assertEquals("UPDATED",formatterState(op));
  op.run(api,job);
  assertEquals(List.of("route","formatter","route"),api.orderedWrites);
 }
 @Test void orderedSwitchDoesNotAdvanceAFormatterPutWithLostResponse(){
  var op=orderedFixture("/lookup");api.formatterFault="lose";
  assertEquals("FIXTURE_FORMATTER_LOST",assertThrows(ApiException.class,()->op.run(api,job)).code);
  assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->op.run(api,job)).code);
  assertEquals(List.of("route","formatter"),api.orderedWrites);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
 }
 @Test void orderedSwitchPreservesAdministratorVersionBetweenNormalizeAndFormatterPut(){
  var op=orderedFixture("/lookup");api.formatterFault="admin";
  assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->op.run(api,job)).code);
  assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->op.run(api,job)).code);
  assertEquals(List.of("route"),api.orderedWrites);
  assertEquals("2",api.map(api.formatter.get("metadata")).get("resourceVersion"));
 }

 private void cancelOrdered(Ordered op){
  var parent=fixture.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job.get("id"),op.key());
  api.restoreOrderedRestMcp(job,op.change(),parent,null,LEASE);
 }
 @Test void orderedCancelToSingleWithdrawsBeforeRestoringFormatterAndOriginalRewrite(){checkOrderedCancel(orderedFixture("/lookup"));}
 @Test void orderedCancelToPerToolWithdrawsBeforeRestoringFormatter(){checkOrderedCancel(orderedFixture(null));}
 private void checkOrderedCancel(Ordered op){
  op.run(api,job);cancelOrdered(op);cancelOrdered(op);
  assertEquals(List.of("route","formatter","route","route","formatter","route"),api.orderedWrites);
  assertEquals(op.change().old().rewrite(),annotations().get(RestMcpTransitionRoute.PATH));
  assertEquals(op.change().old().digest(),api.activeDigest);
  assertEquals("COMPENSATED",formatterState(op));
 }
 @Test void orderedCancelResumesDurableReverseReceiptWithoutRequiringNewFormatter(){
  var op=orderedFixture(null);op.run(api,job);
  api.formatterFault="readback";
  assertEquals("FIXTURE_FORMATTER_READ",assertThrows(ApiException.class,()->cancelOrdered(op)).code);
  assertEquals("RESTORED",formatterState(op));
  assertEquals(op.change().old().digest(),api.activeDigest);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
  cancelOrdered(op);
  assertEquals(List.of("route","formatter","route","route","formatter","route"),api.orderedWrites);
 }
 @Test void orderedCancelKeepsUnknownReverseReceiptFailClosed(){
  var op=orderedFixture("/lookup");op.run(api,job);api.formatterFault="lose";
  assertEquals("FIXTURE_FORMATTER_LOST",assertThrows(ApiException.class,()->cancelOrdered(op)).code);
  assertEquals("RESTORING",formatterState(op));
  assertThrows(ApiException.class,()->cancelOrdered(op));
  assertEquals(List.of("route","formatter","route","route","formatter"),api.orderedWrites);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
 }
 @Test void orderedCancelRestoresOnlyRouteIfFormatterWasNeverWritten(){
  var op=orderedFixture("/lookup");api.refuseNormalized=true;
  assertEquals("REST_MCP_FORMAL_OBSERVER_PENDING",assertThrows(ApiException.class,()->op.run(api,job)).code);
  assertEquals("PLANNED",formatterState(op));
  api.refuseNormalized=false;
  cancelOrdered(op);cancelOrdered(op);
  assertEquals(List.of("route","route"),api.orderedWrites);
  assertEquals("/lookup",annotations().get(RestMcpTransitionRoute.PATH));
 }
 @Test void orderedCancelDoesNotInstallOldRewriteAfterAdministratorTakesFormatter(){
  var op=orderedFixture("/lookup");op.run(api,job);api.formatterFault="readback";
  assertEquals("FIXTURE_FORMATTER_READ",assertThrows(ApiException.class,()->cancelOrdered(op)).code);
  var meta=api.map(api.formatter.get("metadata"));meta.put("resourceVersion","9");
  assertThrows(ApiException.class,()->cancelOrdered(op));
  assertEquals(List.of("route","formatter","route","route","formatter"),api.orderedWrites);
  assertNull(annotations().get(RestMcpTransitionRoute.PATH));
 }

 @Test void formalRollbackDispatchesSingleToPerToolFromFrozenRevisions() throws Exception {
  checkFormalRollback(true,false);
 }
 @Test void formalRollbackResumesAfterFormatterRestoreWithoutDismountingPreview() throws Exception {
  checkFormalRollback(false,true);
 }
 private void checkFormalRollback(boolean oldSingle,boolean interrupted) throws Exception {
  var old=formalInterface(oldSingle,"/tools");var next=formalInterface(!oldSingle,"/tools");
  var formatter=prepareFormalSwitch(old,next);
  api.switchOrderedRestMcp(job,old,next,LEASE);
  assertEquals(List.of("route","formatter","route"),api.orderedWrites);
  var formal=new RestMcpFormalPublication(api);
  assertTrue(formal.verify(job,next,LEASE));
  formal.verifyAfterPreviewRetired(job,next,LEASE);
  assertEquals(List.of("route","formatter","route"),api.orderedWrites);
  String key="mcp-rest:formal:"+next.key();
  if(interrupted){
   api.formatterFault="readback";
   assertEquals("FIXTURE_FORMATTER_READ",assertThrows(ApiException.class,()->api.rollback(job,LEASE)).code);
   assertEquals("RESTORED",stepState(key));
   assertNull(annotations().get(RestMcpTransitionRoute.PATH));
   assertEquals(List.of("route","formatter","route","route","formatter"),api.orderedWrites);
  }
  api.rollback(job,LEASE);
  api.rollback(job,LEASE);
  assertEquals(List.of("route","formatter","route","route","formatter","route"),api.orderedWrites);
  assertEquals(api.digest(api.original),api.digest(api.live));
  assertEquals("keep",annotations().get("extra.example.com/admin"));
  assertEquals(formatterBaselineDigest(formatter,old),api.digest(api.formatter));
  assertEquals("COMPENSATED",stepState(key));
  assertEquals(job.get("previous_revision_id"),activeRevision());
 }
 @Test void formalRollbackRejectsSnapshotThatDoesNotOwnTheOrderedRoute() throws Exception {
  var old=formalInterface(true,"/tools");var next=formalInterface(false,"/tools");
  prepareFormalSwitch(old,next);
  api.switchOrderedRestMcp(job,old,next,LEASE);
  fixture.db.update("UPDATE capability_revision SET snapshot_json=? WHERE id=?",encode(new CapabilityModels.Snapshot(
    List.of(formalInterface(false,"/another-entry")))),job.get("revision_id"));
  conflict(()->api.rollback(job,LEASE));
  assertEquals(List.of("route","formatter","route"),api.orderedWrites);
 }
 private CapabilityModels.Interface formalInterface(boolean single,String path){
  var spec=single?new CapabilityModels.RestMcp("lookup","Look up a value",List.of()):
    new CapabilityModels.RestMcp(null,null,null,List.of(new CapabilityModels.RestMcpTool("lookup","Look up a value","/lookup",List.of()),
      new CapabilityModels.RestMcpTool("estimate","Estimate a value","/estimate",List.of())));
  return new CapabilityModels.Interface("fixture","fixture",path,CapturePlans.Protocol.MCP_STREAMABLE_HTTP,
    fixture.up,single?"/lookup":null,McpRestNative.probeDefinition(),null,null,null,null,null,null,null,null,null,null,null,null,
    null,spec,null,null,null);
 }
 private McpRestNative prepareFormalSwitch(CapabilityModels.Interface old,CapabilityModels.Interface next) throws Exception {
  var trust=KeyStore.getInstance(KeyStore.getDefaultType());
  try(var in=Files.newInputStream(Path.of(System.getProperty("java.home"),"lib","security","cacerts"))){trust.load(in,null);}
  Path ca=Files.write(files.resolve("fixture-ca.der"),trust.getCertificate(trust.aliases().nextElement()).getEncoded());
  Path token=Files.writeString(files.resolve("fixture-token"),"fixture-identity-no-network");
  var connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
    "ordered-route-fixture","https://127.0.0.1:1","https://127.0.0.1:1","higress-fixture","higress-fixture","platform-fixture",
    "key-auth.internal","call-recorder","default",token.toString(),ca.toString(),""));
  api=new Native(fixture.catalog,connection);
  fixture.db.update("INSERT IGNORE INTO capability_native_target(id,target_digest) VALUES(1,?)",connection.targetDigest());
  api.bindTarget();
  String prior=KeyVault.id("revision"),target=KeyVault.id("revision"),previousJob=KeyVault.id("previous");
  var release=new LinkedHashMap<>(job);release.put("revision_id",target);release.put("previous_revision_id",prior);release.put("phase","SWITCH");
  job=release;
  fixture.db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json) VALUES(?,?,1,'RELEASED',?),(?,?,2,'READY',?)",
    prior,fixture.cap,encode(new CapabilityModels.Snapshot(List.of(old))),target,fixture.cap,encode(new CapabilityModels.Snapshot(List.of(next))));
  fixture.db.update("UPDATE capability SET active_revision_id=? WHERE id=?",prior,fixture.cap);
  fixture.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id,previous_revision_id) VALUES(?,?,?,'RELEASE','RUNNING','SWITCH',?,?)",
    job.get("id"),fixture.cap,fixture.actor,target,prior);
  var oldJob=priorJob();oldJob.put("id",previousJob);
  var formatter=new McpRestNative(api);
  String name=formatter.name(old,"formal",oldJob);
  api.formatterPath=api.wasm+name;
  var layout=new RestMcpOrderedRouteStage.Layout(NAME,old.path(),old.upstreamPath(),name,
    RestMcpFormalObserver.formatterDigest(formatter.config(oldJob,old)));
  wireObserver(layout,new ArrayList<>());
  api.live=api.copy(api.route(oldJob,old,false));
  var routeMeta=api.map(api.live.get("metadata"));routeMeta.put("uid","original");routeMeta.put("resourceVersion","1");
  annotations().put("extra.example.com/admin","keep");
  recordCommittedRoute(previousJob);
  api.formatter=api.copy(formatter.formatterResource(oldJob,old,"formal",List.of(NAME)));
  var meta=api.map(api.formatter.get("metadata"));meta.put("uid","formatter-original");meta.put("resourceVersion","1");
  fixture.db.update("INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?)",
    fixture.cap,api.formatterPath,"formatter-original",api.digest(api.formatter));
  return formatter;
 }
 private LinkedHashMap<String,Object> priorJob(){
  var oldJob=new LinkedHashMap<>(job);oldJob.put("revision_id",job.get("previous_revision_id"));return oldJob;
 }
 private String formatterBaselineDigest(McpRestNative formatter,CapabilityModels.Interface old){
  return api.digest(formatter.formatterResource(priorJob(),old,"formal",List.of(NAME)));
 }
 private String stepState(String key){
  return fixture.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,job.get("id"),key);
 }

 private RestMcpOrderedRouteStage.Change committedChange(String oldRewrite){
  api.live=api.copy(api.live);
  if(oldRewrite==null){
   annotations().remove(RestMcpTransitionRoute.PATH);
   annotations().put(RestMcpTransitionRoute.ENABLE,"false");
  }
  annotations().put(CallGuidePublication.RESPONSE_HEADER,HEADERS+"\n"+RestMcpRouteWitness.HEADER+" "+FIRST);
  recordCommittedRoute(KeyVault.id("previous"));
  String formatter="platform-mcprest-"+"1".repeat(32);
  String rewrite=oldRewrite==null?"/lookup":null;
  String marker=new RestMcpFormalPublication(api).marker(job,NAME);
  var desired=RestMcpTransitionRoute.change(api.intent,oldRewrite,rewrite,HEADERS,FIRST,marker);
  headers(desired).put("higress.io/destination","next.dns:81");
  headers(desired).put(CallGuidePublication.RESPONSE_HEADER,"X-Platform-Revision "+job.get("revision_id")+"\n"+RestMcpRouteWitness.HEADER+" "+marker);
  api.map(desired.get("metadata")).remove("uid");api.map(desired.get("metadata")).remove("resourceVersion");
  return new RestMcpOrderedRouteStage.Change(
    new RestMcpOrderedRouteStage.Layout(NAME,"/tools",oldRewrite,formatter,"2".repeat(64)),
    new RestMcpOrderedRouteStage.Layout(NAME,"/tools",rewrite,formatter,"3".repeat(64)),
    new RestMcpOrderedRouteStage.FormalTarget("fixture",desired));
 }

 private void recordCommittedRoute(String previousJob){
  api.original=api.copy(api.live);
  api.intent=api.copy(api.live);headers(api.intent).remove("extra.example.com/admin");
  api.intentJob=previousJob;
  String step="stable:fixture",intentKey=api.intentJob+":"+step;
  fixture.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state) VALUES(?,?,?,'RELEASE','SUCCEEDED')",
    api.intentJob,fixture.cap,fixture.actor);
  fixture.db.update("""
    INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,applied_uid,baseline_digest,
      desired_digest,encrypted_baseline,encrypted_target,encrypted_market_intent,state)
    VALUES(?,?,?,FALSE,'original','original',?,?,?,?,?,'APPLIED')
    """,api.intentJob,step,api.ingress+NAME,api.digest(null),api.digest(api.live),fixture.vault.encrypt("null",intentKey),
    fixture.vault.encrypt(encode(api.live),intentKey),fixture.vault.encrypt(encode(api.intent),intentKey));
  fixture.db.update("INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?)",
    fixture.cap,api.ingress+NAME,"original",api.digest(api.live));
 }

 private void wireObserver(RestMcpOrderedRouteStage.Change change,List<String> calls){wireObserver(change.old(),calls);}

 private void wireObserver(RestMcpOrderedRouteStage.Layout old,List<String> calls){
  api.activeDigest=old.digest();
  api.restMcpFormalObserver=mock(RestMcpFormalObserver.class);
  when(api.restMcpFormalObserver.enabled()).thenReturn(true);
  when(api.restMcpFormalObserver.verify(eq(old.formatter()),anyMap(),anyString(),any())).thenAnswer(invocation->{
   if(!api.activeDigest.equals(invocation.getArgument(2)))throw RestMcpFormalObserver.pending();
   Map<String,RestMcpFormalObserver.Mount> mounts=invocation.getArgument(1);
   assertEquals(java.util.Set.of(NAME),mounts.keySet());
   if(api.connection.mode==NativeGatewayConnection.Mode.KUBERNETES){
    var rules=(List<?>)api.map(api.formatter.get("spec")).get("matchRules");
    assertEquals(1,rules.size());
    assertEquals(List.of(NAME),api.map(rules.getFirst()).get("ingress"),"Observer requires the exact mount set, not a subset");
   }
   var mount=mounts.get(NAME);
   assertEquals(old.path(),mount.path());
   assertEquals(annotations().get("higress.io/destination"),mount.destination());
   assertEquals(annotations().get(RestMcpTransitionRoute.PATH),mount.fixedRewrite());
   assertTrue(annotations().get(CallGuidePublication.RESPONSE_HEADER).toString().endsWith(" "+mount.marker()));
   calls.add(mount.fixedRewrite()+":"+api.writes);
   if(mount.fixedRewrite()==null&&"admin".equals(api.formatterFault))
    api.map(api.formatter.get("metadata")).put("resourceVersion","2");
   if(api.adjustOnWitness){annotations().put("extra.example.com/admin","changed-by-admin");api.advanceVersion();}
   if(mount.fixedRewrite()==null&&api.refuseNormalized)throw RestMcpFormalObserver.pending();
   return List.of("1".repeat(64),"2".repeat(64));
  });
 }

 private RestMcpRouteJournal.Receipt baseline(String stage){return journal.baseline(job,stage,NAME,LEASE);}
 private RestMcpRouteJournal.Receipt put(String stage,RestMcpRouteJournal.Receipt before,RestMcpRouteJournal.Change change){
  return journal.put(job,stage,NAME,before,change,LEASE);
 }
 private Map<String,Object> row(String stage){
  return fixture.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job.get("id"),RestMcpRouteJournal.PREFIX+stage);
 }
 private Map<String,Object> headers(Map<String,Object> route){return api.map(api.map(route.get("metadata")).get("annotations"));}
 private Map<String,Object> annotations(){return headers(api.live);}
 private void conflict(org.junit.jupiter.api.function.Executable run){
  assertEquals("REST_MCP_ROUTE_TRANSITION_CONFLICT",assertThrows(ApiException.class,run).code);
 }

 private static class Native extends CapabilityNativeAdapter {
  int writes;
  Map<String,Object> live,intent,original;
  String intentJob,activeDigest;
  boolean loseResponse,racingEdit,refuseNormalized,adjustOnWitness,mockFinishedNativeExecution;
  final List<String> orderedWrites=new ArrayList<>();
  Map<String,Object> formatter;
  String formatterPath,formatterFault;
  Runnable onReadback=()->{};
  Native(CapabilityCatalog catalog){super(catalog,new NativeCaptureConfiguration(false,""),false,"","");}
  Native(CapabilityCatalog catalog,NativeGatewayConnection connection){super(catalog,new NativeCaptureConfiguration(false,""),connection);}
  @Override public boolean enabled(){return mockFinishedNativeExecution;}
  @Override public void execute(Map<String,Object> job,Runnable lease){
   assertTrue(mockFinishedNativeExecution);lease.run();
  }
  @Override Map<String,Object> request(String path,String method,Object body){
   if(bridge.equals(path)){assertEquals("GET",method);return null;}
   if(path.equals(formatterPath)){
    if("GET".equals(method)){
     if("read-fails".equals(formatterFault)){formatterFault=null;throw new ApiException(503,"FIXTURE_FORMATTER_READ","fixture read unavailable");}
     return copy(formatter);
    }
    assertEquals("PUT",method);
    orderedWrites.add("formatter");
    var oldMeta=map(formatter.get("metadata"));var wanted=copy(map(body));var newMeta=map(wanted.get("metadata"));
    assertEquals(oldMeta.get("uid"),newMeta.get("uid"));
    assertEquals(oldMeta.get("resourceVersion"),newMeta.get("resourceVersion"));
    newMeta.put("resourceVersion",Integer.toString(Integer.parseInt(oldMeta.get("resourceVersion").toString())+1));
    formatter=wanted;
    var rule=map(((List<?>)map(formatter.get("spec")).get("matchRules")).getFirst());
    activeDigest=RestMcpFormalObserver.formatterDigest(map(rule.get("config")));
    if("lose".equals(formatterFault))throw new ApiException(503,"FIXTURE_FORMATTER_LOST","fixture lost response");
    if("readback".equals(formatterFault))formatterFault="read-fails";
    return copy(formatter);
   }
   assertEquals(ingress+NAME,path);
   if("GET".equals(method)){
    if(mockFinishedNativeExecution){
     assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
     onReadback.run();
    }
    return copy(live);
   }
   assertEquals("PUT",method);writes++;
   orderedWrites.add("route");
   connection.validateWrite(path,method,encode(body));
   var desired=map(body);
   if(racingEdit){
    live=copy(live);map(map(live.get("metadata")).get("annotations")).put("extra.example.com/admin","changed-by-admin");
    advanceVersion();
   }
   var current=map(live.get("metadata"));var incoming=map(desired.get("metadata"));
   assertEquals(current.get("uid"),incoming.get("uid"));
   if(!current.get("resourceVersion").equals(incoming.get("resourceVersion")))
    throw new ApiException(409,"FIXTURE_RESOURCE_VERSION","fixture conflict");
   live=copy(desired);advanceVersion();
   if(loseResponse)throw new ApiException(503,"FIXTURE_RESPONSE_LOST","fixture response lost");
   return copy(live);
  }
  void advanceVersion(){
   live=new LinkedHashMap<>(live);var meta=new LinkedHashMap<>(map(live.get("metadata")));
   meta.put("resourceVersion",Integer.toString(Integer.parseInt((String)meta.get("resourceVersion"))+1));
   live.put("metadata",meta);
  }
 }
}
