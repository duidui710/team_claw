package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.flywaydb.core.Flyway;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class TrialGatewayPreparationDatabaseTest {
 JdbcTemplate db;CapabilityCatalog catalog;TrialGatewayConfiguration targets;String owner,reader,cap,iface,revision,trial,target;
 @BeforeEach void setup(){
  String url=System.getenv("CAPTURE_TEST_DB_URL");if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:(?:13307|13317)/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");
  var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();db=new JdbcTemplate(ds);db.update("UPDATE capability_job SET state='TEST_DONE'");db.update("DELETE FROM capability_native_target");
  catalog=new CapabilityCatalog(db,new KeyVault("a".repeat(64),"b".repeat(64)),new ResourceAccess(db),new DataSourceTransactionManager(ds));targets=new TrialGatewayConfiguration(catalog,db);owner=user();reader=user();
  String formal=up(AuthMode.PASS_THROUGH);trial=up(AuthMode.FIXED_UPSTREAM_CREDENTIAL);cap=(String)catalog.create(owner,"trial",Type.HTTP,Visibility.PLATFORM,"cap").get("capabilityId");
  var r=catalog.createRevision(owner,cap,1,"rev",List.of(new InterfaceInput("entry","/"+cap,CapturePlans.Protocol.HTTP,formal,"/echo",new Probe("POST","{}",200,true))));revision=(String)r.get("revisionId");iface=((Snapshot)r.get("configuration")).interfaces().getFirst().interfaceId();catalog.validateRevision(owner,cap,revision,1);db.update("UPDATE capability SET status='PUBLISHED',health_state='DEGRADED',active_revision_id=? WHERE id=?",revision,cap);
  new TrialPermissions(catalog,db).configure(owner,cap,iface,2,new TrialPermissions.PolicyInput(false,false,60,1048576));target=(String)targets.configure(owner,cap,iface,3,"target",new TrialGatewayConfiguration.Input(trial,"/sample")).get("revisionId");
 }
 String user(){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",id,id,"no-login");return id;}
 String up(AuthMode mode){return (String)catalog.upstream(owner,new UpstreamInput("sample","localhost",18871,"HTTP",mode,mode==AuthMode.FIXED_UPSTREAM_CREDENTIAL?"Bearer private-trial-key":null),KeyVault.id("idem")).get("upstreamId");}
 String reserve(){return (String)targets.prepare(owner,cap,iface,target,4,"prepare").get("operationId");}
 String state(String id){return (String)catalog.operation(owner,id).get("state");}
 @Test void marketShowsPreparingUntilTheCurrentTrialIsActivated(){
  targets.trialEnabled=true;
  db.update("UPDATE interface_trial_policy SET enabled=TRUE WHERE interface_id=?",iface);
  String job=reserve();
  for(String value:List.of("ACCEPTED","EXECUTING","RETRY_WAIT")){
   db.update("UPDATE capability_job SET state=? WHERE id=?",value,job);
   var availability=TrialPermissions.marketAvailability(catalog,List.of(cap));
   assertEquals(Set.of(iface),availability.preparingFor(cap));
   assertTrue(availability.readyFor(cap).isEmpty());
  }
  db.update("UPDATE capability_job SET state='BLOCKED' WHERE id=?",job);
  var blocked=TrialPermissions.marketAvailability(catalog,List.of(cap));
  assertTrue(blocked.preparingFor(cap).isEmpty());
  assertTrue(blocked.readyFor(cap).isEmpty());
  db.update("UPDATE capability_job SET state='SUCCEEDED' WHERE id=?",job);
  db.update("UPDATE capability SET active_operation_id=NULL WHERE id=?",cap);
  var ready=TrialPermissions.marketAvailability(catalog,List.of(cap));
  assertTrue(ready.preparingFor(cap).isEmpty());
  assertEquals(Set.of(iface),ready.readyFor(cap));
 }
 class Native extends CapabilityNativeAdapter {
  final Map<String,Map<String,Object>> resources=new LinkedHashMap<>();int writes;boolean loseRoute,failRoute;
  Native(){this(new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322")));}
  Native(NativeGatewayConnection connection){super(TrialGatewayPreparationDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),connection);
   resources.put(bridge,object("McpBridge","default",Map.of("registries",List.of(Map.of("name","foreign","type","dns","domain","localhost","port",9)))));
   resources.put(wasm+connection.authPlugin,object("WasmPlugin",connection.authPlugin,Map.of("failStrategy","FAIL_CLOSE","defaultConfig",Map.of("consumers",List.of(Map.of("name","formal-app","credentials",List.of("Bearer formal-key")))),"matchRules",List.of(Map.of("ingress",List.of("formal-route"),"config",Map.of("allow",List.of("formal-app")))))));
  }
  Map<String,Object> object(String kind,String name,Map<String,Object> spec){var r=copy(resource("fixture",kind,name,cap,spec,Map.of()));map(r.get("metadata")).put("uid","fixture-"+name);map(r.get("metadata")).put("resourceVersion","1");return r;}
  @Override Map<String,Object> request(String path,String method,Object body){
   if(method.equals("GET"))return resources.get(path)==null?null:copy(resources.get(path));
   String dest=method.equals("POST")?path+"/"+map(map(body).get("metadata")).get("name"):path;
   if(failRoute&&dest.startsWith(ingress))throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture outage");
   if(method.equals("DELETE")){resources.remove(dest);writes++;return Map.of();}
   var r=copy(map(body));var m=map(r.get("metadata"));m.putIfAbsent("uid","fixture-"+writes);m.put("resourceVersion","1");resources.put(dest,r);writes++;
   if(loseRoute&&dest.startsWith(ingress)){loseRoute=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","lost acknowledgement");}return copy(r);
  }
 }
 @Test void reservationIsDurableAuthorizedAndIdempotent(){assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->targets.prepare(reader,cap,iface,target,4,"foreign")).code);String id=reserve();assertEquals(id,targets.prepare(owner,cap,iface,target,4,"prepare").get("operationId"));assertEquals("ACCEPTED",state(id));assertFalse(encode(targets.current(owner,cap,iface)).contains("private-trial-key"));assertEquals("UNAVAILABLE",targets.current(owner,cap,iface).get("state"));assertEquals(revision,catalog.get(owner,cap).get("activeRevisionId"));assertEquals("OPERATION_IN_PROGRESS",assertThrows(ApiException.class,()->targets.configure(owner,cap,iface,5,"during",new TrialGatewayConfiguration.Input(trial,"/new"))).code);assertEquals("ACCEPTED",new TrialGatewayConfiguration(catalog,db).current(owner,cap,iface).get("nativeState"));}
 @Test void preparesDeniedRoutePreservesFormalResourcesAndDoesNotClaimInvocation(){String id=reserve();var api=new Native();var before=api.copy(api.resources.get(api.wasm+api.connection.authPlugin));var worker=new CapabilityExecution(catalog,api);assertTrue(worker.runOne());worker.close();assertEquals("SUCCEEDED",state(id));assertEquals("PREPARED",targets.current(owner,cap,iface).get("nativeState"));assertEquals(false,targets.current(owner,cap,iface).get("invocationAvailable"));assertEquals(revision,catalog.get(owner,cap).get("activeRevisionId"));assertEquals("DEGRADED",db.queryForObject("SELECT health_state FROM capability WHERE id=?",String.class,cap));var auth=api.map(api.resources.get(api.wasm+api.connection.authPlugin).get("spec"));assertEquals(api.map(before.get("spec")).get("defaultConfig"),auth.get("defaultConfig"));var rules=(List<?>)auth.get("matchRules");assertEquals(((List<?>)api.map(before.get("spec")).get("matchRules")).getFirst(),rules.getFirst());String denied=(String)((List<?>)api.map(api.map(rules.getLast()).get("config")).get("allow")).getFirst();assertTrue(denied.startsWith("trial-deny-"));assertFalse(encode(auth.get("defaultConfig")).contains(denied));assertEquals(3,api.writes);assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='APPLIED'",Integer.class,id));assertTrue(api.resources.containsKey(api.ingress+api.name("platform-probe-trial-",iface)));}
 @Test void lostWriteAcknowledgementAndExpiredWorkerLeaseResumeWithoutDuplicateWrites(){String id=reserve();var api=new Native();api.loseRoute=true;var worker=new CapabilityExecution(catalog,api);worker.runOne();worker.close();assertEquals("RETRY_WAIT",state(id));assertEquals(3,api.writes);db.update("UPDATE capability_job SET state='EXECUTING',lease_token='old-process',lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)),next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);worker=new CapabilityExecution(catalog,api);worker.runOne();worker.close();assertEquals("SUCCEEDED",state(id));assertEquals(3,api.writes);}
 @Test void manualDriftBlocksFinalReadbackAndIsNotOverwritten(){String id=reserve();var api=new Native();api.loseRoute=true;var worker=new CapabilityExecution(catalog,api);worker.runOne();api.map(api.resources.get(api.bridge).get("spec")).put("external","changed");db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);worker.runOne();worker.close();assertEquals("BLOCKED",state(id));assertEquals("NATIVE_DRIFT",catalog.operation(owner,id).get("errorCode"));assertEquals(3,api.writes);assertEquals(false,targets.current(owner,cap,iface).get("invocationAvailable"));}
 @Test void partialFailureCancellationRestoresSharedBaselineAndFormalPointer(){String id=reserve();var api=new Native();String before=encode(api.resources);api.failRoute=true;var worker=new CapabilityExecution(catalog,api);worker.runOne();assertEquals("RETRY_WAIT",state(id));catalog.cancel(owner,id,5,"cancel");api.failRoute=false;worker.runOne();worker.close();assertEquals("CANCELLED",state(id));assertEquals(api.json.readValue(before,Map.class),api.resources);assertNull(catalog.get(owner,cap).get("operationId"));assertEquals(revision,catalog.get(owner,cap).get("activeRevisionId"));assertEquals("DEGRADED",db.queryForObject("SELECT health_state FROM capability WHERE id=?",String.class,cap));assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,id));}
 @Test void disabledAdapterCanCancelEmptyPreparationWithoutTouchingFormalState(){String id=reserve();var api=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"","");var worker=new CapabilityExecution(catalog,api);worker.runOne();assertEquals("RETRY_WAIT",state(id));catalog.cancel(owner,id,5,"cancel");worker.runOne();worker.close();assertEquals("CANCELLED",state(id));assertEquals(revision,catalog.get(owner,cap).get("activeRevisionId"));assertEquals("DEGRADED",db.queryForObject("SELECT health_state FROM capability WHERE id=?",String.class,cap));}
 @Test void staleOrSupersededTargetCannotReserve(){new TrialPermissions(catalog,db).configure(owner,cap,iface,4,new TrialPermissions.PolicyInput(true,false,60,1048576));assertEquals("TRIAL_TARGET_NOT_CURRENT",assertThrows(ApiException.class,()->targets.prepare(owner,cap,iface,target,5,"stale")).code);assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM trial_gateway_preparation WHERE revision_id=?",Integer.class,target));}
 @Test void mixedAuthenticationScopeFailsBeforeCreatingRoute(){String id=reserve();var api=new Native();var auth=api.map(api.resources.get(api.wasm+api.connection.authPlugin).get("spec"));auth.put("matchRules",List.of(Map.of("ingress",List.of(api.name("platform-probe-trial-",iface),"foreign-route"),"config",Map.of("allow",List.of("formal-app")))));var worker=new CapabilityExecution(catalog,api);worker.runOne();worker.close();assertEquals("BLOCKED",state(id));assertFalse(api.resources.containsKey(api.ingress+api.name("platform-probe-trial-",iface)));assertEquals(1,api.writes);}
 @Test void domainAuthenticationScopeBlocksTrialBeforeAnyNativeWrite(){String id=reserve();var api=new Native();var auth=api.map(api.resources.get(api.wasm+api.connection.authPlugin).get("spec"));auth.put("matchRules",List.of(Map.of("domain",List.of("sample.example"),"config",Map.of("allow",List.of("formal-app")))));String before=encode(api.resources);var worker=new CapabilityExecution(catalog,api);worker.runOne();worker.close();assertEquals("BLOCKED",state(id));assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",catalog.operation(owner,id).get("errorCode"));assertEquals(0,api.writes);assertEquals(api.json.readValue(before,Map.class),api.resources);}
 @Test void failOpenAuthenticationCannotPrepareTrialRoute(){String id=reserve();var api=new Native();api.map(api.resources.get(api.wasm+api.connection.authPlugin).get("spec")).put("failStrategy","FAIL_OPEN");var worker=new CapabilityExecution(catalog,api);worker.runOne();worker.close();assertEquals("RETRY_WAIT",state(id));assertEquals("TRIAL_AUTH_UNSAFE",catalog.operation(owner,id).get("errorCode"));assertFalse(api.resources.containsKey(api.ingress+api.name("platform-probe-trial-",iface)));}

 @Test void disabledIndependentAuthenticationCannotPrepareTrialRoute(){String id=reserve();var api=new Native();api.map(api.resources.get(api.wasm+api.connection.authPlugin).get("spec")).put("defaultConfigDisable",true);var worker=new CapabilityExecution(catalog,api);worker.runOne();worker.close();assertEquals("RETRY_WAIT",state(id));assertEquals("TRIAL_AUTH_UNSAFE",catalog.operation(owner,id).get("errorCode"));assertFalse(api.resources.containsKey(api.ingress+api.name("platform-probe-trial-",iface)));}

}
