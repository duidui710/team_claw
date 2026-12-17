package com.ciic.platform;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class TrialInvocationDatabaseTest {
 TrialGatewayPreparationDatabaseTest f;TrialInvocation runtime;TrialPermissions permits;
 @org.junit.jupiter.api.io.TempDir java.nio.file.Path artifacts;
 @BeforeEach void setup()throws Exception{
  f=new TrialGatewayPreparationDatabaseTest();f.setup();
  f.db.update("DELETE FROM trial_execution_lease");f.targets.trialEnabled=true;
  f.db.update("UPDATE interface_trial_policy SET enabled=TRUE WHERE interface_id=?",f.iface);
  var connection=new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322")){
   @Override ProbeContent probeContent(String path,String method,String body,String appKey){
    assertTrue(path.startsWith("/_platform_trial/"));assertEquals("GET",method);assertEquals("",body);assertNull(appKey);
    return new ProbeContent(403,"{\"code\":\"INVALID_TRIAL_CONTEXT\"}");
   }
  };
  var api=f.new Native(connection);
  api.trialPluginUrl=recorderArtifact();api.trialCollectorHost="localhost";
  String job=f.reserve();
  var worker=new CapabilityExecution(f.catalog,api);
  try{assertTrue(worker.runOne());}finally{worker.close();}
  assertEquals("SUCCEEDED",f.state(job),()->Objects.toString(f.catalog.operation(f.owner,job).get("errorCode")));
  permits=new TrialPermissions(f.catalog,f.db);permits.trialEnabled=true;
  runtime=new TrialInvocation(f.catalog,permits,api.connection);runtime.enabled=true;runtime.initialize();
 }
 private String recorderArtifact()throws Exception{
  var bytes=new ByteArrayOutputStream();
  bytes.writeBytes(Files.readAllBytes(Path.of("runtime/platform-call-recorder-trial.wasm")));
  // The native stub verifies the artifact contract. A live gateway test exercises the built recorder.
  byte[] name="platform-capabilities".getBytes(StandardCharsets.UTF_8);
  byte[] feature="four-views-buffer-v1".getBytes(StandardCharsets.UTF_8);
  bytes.write(0);bytes.write(1+name.length+feature.length);bytes.write(name.length);
  bytes.writeBytes(name);bytes.writeBytes(feature);
  byte[] wasm=bytes.toByteArray();
  String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(wasm));
  var file=artifacts.resolve(hash+".wasm");Files.write(file,wasm);return file.toUri().toString();
 }
 @AfterEach void cleanup(){if(runtime!=null)runtime.close();if(f!=null)f.db.update("DELETE FROM trial_execution_lease");}
 String issue(String actor){return (String)permits.issue(actor,f.cap,f.iface,KeyVault.id("idem")).get("permissionId");}
 String error(Runnable r){return assertThrows(ApiException.class,r::run).code;}
 @Test void fullAdmissionBindsRealUserTargetAndReleasesDurableLease(){assertEquals(Map.of(f.cap,Set.of(f.iface)),TrialPermissions.readyInterfaces(f.catalog,List.of(f.cap)));String p=issue(f.reader);assertEquals(f.target,permits.get(f.reader,p).get("trialGatewayRevisionId"));assertEquals(true,permits.get(f.reader,p).get("invocationAvailable"));var d=runtime.admit(f.reader,p,100,false);assertEquals(f.reader,d.admission().userId());assertEquals(f.target,d.targetId());assertEquals("CONSUMED",permits.get(f.reader,p).get("state"));assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM trial_execution_lease WHERE call_id=?",Integer.class,d.admission().callId()));runtime.complete(d,new TrialGatewayTransport.Outcome("SUCCEEDED",200,10));assertEquals("SUCCEEDED",permits.get(f.reader,p).get("transportState"));assertEquals("NOT_RECEIVED",permits.get(f.reader,p).get("recordState"));assertEquals("MISSING",permits.get(f.reader,p).get("captureState"));assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM trial_execution_lease",Integer.class));assertFalse(CapabilityModels.encode(f.targets.current(f.owner,f.cap,f.iface)).contains(d.context().get("signingKey").toString()));}
 @Test void consumedPermissionCannotReplay(){String p=issue(f.reader);var d=runtime.admit(f.reader,p,0,false);runtime.complete(d,new TrialGatewayTransport.Outcome("SUCCEEDED",200,0));assertEquals("TRIAL_PERMISSION_USED",error(()->runtime.admit(f.reader,p,0,false)));}
 @Test void otherUserCannotBorrowAndOversizeDoesNotConsume(){String p=issue(f.reader);assertEquals("NOT_FOUND",error(()->runtime.admit(f.owner,p,0,false)));assertEquals("TRIAL_REQUEST_TOO_LARGE",error(()->runtime.admit(f.reader,p,16777216,false)));assertEquals("ISSUED",permits.get(f.reader,p).get("state"));assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM trial_execution_lease",Integer.class));}
 @Test void targetChangeRejectsFrozenPermissionWithoutRedirecting(){String p=issue(f.reader);f.targets.configure(f.owner,f.cap,f.iface,6,"new-target",new TrialGatewayConfiguration.Input(f.trial,"/changed"));assertTrue(TrialPermissions.readyInterfaces(f.catalog,List.of(f.cap)).isEmpty());assertEquals("TRIAL_TARGET_STALE",error(()->runtime.admit(f.reader,p,0,false)));assertEquals(false,permits.get(f.reader,p).get("invocationAvailable"));assertEquals("ISSUED",permits.get(f.reader,p).get("state"));}
 @Test void twoBackendInstancesShareSameUserConcurrency()throws Exception{String p1=issue(f.reader),p2=issue(f.reader);var second=new TrialInvocation(f.catalog,permits,runtime.nativeConnection);second.enabled=true;second.initialize();try(var threads=Executors.newFixedThreadPool(2)){var gate=new CountDownLatch(1);var results=new ArrayList<Future<String>>();for(var pair:List.of(Map.entry(runtime,p1),Map.entry(second,p2)))results.add(threads.submit(()->{gate.await();try{pair.getKey().admit(f.reader,pair.getValue(),0,false);return "admitted";}catch(ApiException e){return e.code;}}));gate.countDown();var states=new ArrayList<String>();for(var result:results)states.add(result.get(10,TimeUnit.SECONDS));assertEquals(1,Collections.frequency(states,"admitted"));assertEquals(1,Collections.frequency(states,"TRIAL_CONCURRENCY_LIMIT"));}finally{second.close();}}
 @Test void crashedExpiredLeaseDoesNotBlockNewAdmission(){f.db.update("INSERT INTO trial_execution_lease(call_id,user_id,expires_at) VALUES('crashed',?,TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)))",f.reader);runtime.admit(f.reader,issue(f.reader),0,false);assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM trial_execution_lease WHERE call_id='crashed'",Integer.class));}
 @Test void disabledRuntimeOrHistoricalUnboundPermitNeverDispatches(){String p=issue(f.reader);runtime.enabled=false;assertEquals("TRIAL_INVOCATION_UNAVAILABLE",error(()->runtime.admit(f.reader,p,0,false)));runtime.enabled=true;f.db.update("UPDATE trial_permission SET trial_gateway_revision_id=NULL WHERE id=?",p);assertEquals("TRIAL_TARGET_STALE",error(()->runtime.admit(f.reader,p,0,false)));assertEquals("ISSUED",permits.get(f.reader,p).get("state"));}
 @Test void requestIntakeIsBoundedBeforeReadingBodiesAndReleaseIsIdempotent(){var slots=new ArrayList<TrialInvocation.Intake>();for(int n=0;n<4;n++)slots.add(runtime.acquireIntake());assertEquals("TRIAL_CONCURRENCY_LIMIT",error(()->runtime.acquireIntake()));slots.getFirst().close();slots.getFirst().close();var replacement=runtime.acquireIntake();assertEquals("TRIAL_CONCURRENCY_LIMIT",error(()->runtime.acquireIntake()));replacement.close();slots.forEach(TrialInvocation.Intake::close);}
 @Test void missingNativeConnectionDisablesOnlyTrialTransport(){var disconnected=new CapabilityNativeAdapter(f.catalog,new NativeCaptureConfiguration(false,""),false,"","").connection;var isolated=new TrialInvocation(f.catalog,permits,disconnected);isolated.enabled=true;assertDoesNotThrow(isolated::initialize);assertEquals("TRIAL_INVOCATION_UNAVAILABLE",error(isolated::requireEnabled));isolated.close();}

}
