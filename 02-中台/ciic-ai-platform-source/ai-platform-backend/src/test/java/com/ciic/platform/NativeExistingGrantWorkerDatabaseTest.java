package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class NativeExistingGrantWorkerDatabaseTest {
 NativeAuthBoundaryDatabaseTest fixture;NativeAuthBoundaryDatabaseTest.Native n;GatewayInventory inventory;String app,consumer,grant,path,routeUid;
 @BeforeEach void setup(){
  fixture=new NativeAuthBoundaryDatabaseTest();fixture.setup();
  fixture.db.update("UPDATE capability_job SET state='TEST_DONE'");
  n=fixture.new Native(){@Override void bindTarget(){} @Override public boolean enabled(){return true;}};
  routeUid="route-"+fixture.cap.substring(fixture.cap.length()-8);
  app=KeyVault.id("app");consumer=NativeCredentialGateway.consumer(app);grant=KeyVault.id("grant");path=n.wasm+n.connection.authPlugin;
  fixture.db.update("INSERT INTO application(id,owner_id,name) SELECT ?,id,'fixture' FROM platform_user WHERE role='PLATFORM_ADMIN' ORDER BY created_at DESC LIMIT 1",app);
  fixture.db.update("INSERT INTO native_capability_business_identity(capability_id,route_kind,route_name,route_uid) VALUES(?,'routes','sample',?)",fixture.cap,routeUid);
  fixture.db.update("UPDATE capability SET status='PUBLISHED' WHERE id=?",fixture.cap);
  fixture.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,'[\"interface\"]','REQUESTED')",grant,app,fixture.cap);
  n.resources.put(path,n.copy(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of("name",n.connection.authPlugin,"namespace",n.connection.namespace,"uid","auth-uid","resourceVersion","1"),
   "spec",Map.of("phase","AUTHN","priority",310,"defaultConfigDisable",false,"failStrategy","FAIL_OPEN","defaultConfig",Map.of("consumers",List.of(Map.of("name",consumer,"credentials",List.of("Bearer app-fixture"),"in_header",true,"keys",List.of("Authorization")))),
    "matchRules",List.of(Map.of("ingress",List.of("sample"),"configDisable",false,"config",Map.of("allow",List.of("legacy-user"))))))));
  inventory=new GatewayInventory(n.connection,null){@Override List<Map<String,Object>> list(String path){return path.contains("ingresses")?List.of(Map.of("metadata",Map.of("name","sample","uid",routeUid))):List.of(Map.of("metadata",Map.of("name","key-auth.internal")));}};
 }
 String reserve(String kind){
  String id=KeyVault.id("release");var auth=n.resources.get(path);
  var context=Map.of("applicationId",app,"grantId",grant,"nativeTargets",List.of(Map.of("name","sample","uid",routeUid)),"authUid","auth-uid","authScopeDigest",new NativeExistingGrant(n,inventory).approvalDigest(auth,Set.of("sample")));
  String actor=fixture.db.queryForObject("SELECT owner_id FROM capability WHERE id=?",String.class,fixture.cap);
  fixture.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,encrypted_context) VALUES(?,?,?,?,?)",id,fixture.cap,actor,kind,fixture.catalog.vault.encrypt(encode(context),id));
  fixture.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",id,fixture.cap);
  fixture.db.update("UPDATE capability_grant SET state=? WHERE id=?",kind.equals("GRANT")?"APPLYING":"REVOKING",grant);return id;
 }
 List<String> allow(){var spec=n.map(n.resources.get(path).get("spec"));var rule=n.map(((List<?>)spec.get("matchRules")).getFirst());return GatewayConsoleOperations.strings(n.map(rule.get("config")).get("allow"));}

 @Test void workerAppliesAndRevokesWithoutCreatingASecondRoute(){
  var worker=new CapabilityExecution(fixture.catalog,n,inventory);try{
   String added=reserve("GRANT");assertTrue(worker.runOne());assertEquals("SUCCEEDED",fixture.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,added));
   assertEquals("ACTIVE",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));assertEquals(List.of("legacy-user",consumer),allow());
   String revoked=reserve("REVOKE");assertTrue(worker.runOne());assertEquals("SUCCEEDED",fixture.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,revoked));
   assertEquals("REVOKED",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));assertEquals(List.of("legacy-user"),allow());
   assertEquals("PUBLISHED",fixture.db.queryForObject("SELECT status FROM capability WHERE id=?",String.class,fixture.cap));
  }finally{worker.close();}
 }
 @Test void independentRuleAddedAfterApprovalSurvivesTheGrant(){
  var worker=new CapabilityExecution(fixture.catalog,n,inventory);try{
   String id=reserve("GRANT");var independent=Map.of("ingress",List.of("independent"),"config",Map.of("allow",List.of("operator")));
   var spec=n.map(n.resources.get(path).get("spec"));var rules=new ArrayList<Object>((List<?>)spec.get("matchRules"));rules.add(independent);spec.put("matchRules",rules);
   assertTrue(worker.runOne());assertEquals("SUCCEEDED",fixture.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
   assertEquals(List.of("legacy-user",consumer),allow());
   assertEquals(independent,((List<?>)n.map(n.resources.get(path).get("spec")).get("matchRules")).get(1));
  }finally{worker.close();}
 }
 @Test void sameScopeChangedAfterApprovalStopsBeforeWriting(){
  var worker=new CapabilityExecution(fixture.catalog,n,inventory);try{
   String id=reserve("GRANT");
   var spec=n.map(n.resources.get(path).get("spec"));spec.put("matchRules",List.of(Map.of("ingress",List.of("sample"),"config",Map.of("allow",List.of("operator")))));
   assertTrue(worker.runOne());assertEquals("NATIVE_DRIFT",fixture.db.queryForObject("SELECT error_code FROM capability_job WHERE id=?",String.class,id));
   assertEquals(List.of("operator"),allow());
   assertEquals(0,fixture.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
  }finally{worker.close();}
 }
 @Test void cancellingAfterLostWriteRestoresOriginalAuthorizationAndKeepsCapabilityPublished(){
  var worker=new CapabilityExecution(fixture.catalog,n,inventory);try{
   n.lose=true;String id=reserve("GRANT");assertTrue(worker.runOne());assertEquals("RETRY_WAIT",fixture.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
   String actor=fixture.db.queryForObject("SELECT owner_id FROM capability WHERE id=?",String.class,fixture.cap);long version=fixture.db.queryForObject("SELECT version FROM capability WHERE id=?",Long.class,fixture.cap);
   fixture.catalog.cancel(actor,id,version,"cancel");assertTrue(worker.runOne());
   assertEquals("CANCELLED",fixture.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));assertEquals("REQUESTED",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));
   assertEquals("PUBLISHED",fixture.db.queryForObject("SELECT status FROM capability WHERE id=?",String.class,fixture.cap));assertEquals(List.of("legacy-user"),allow());
  }finally{worker.close();}
 }
}
