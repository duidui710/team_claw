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
class NativeAuthBoundaryDatabaseTest {
 CapabilityCatalog catalog;JdbcTemplate db;String cap,revision;Snapshot snapshot;

 @BeforeEach void setup(){
  String url=System.getenv("CAPTURE_TEST_DB_URL");
  if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable DB required");
  var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));
  Flyway.configure().dataSource(ds).load().migrate();db=new JdbcTemplate(ds);
  catalog=new CapabilityCatalog(db,new KeyVault("a".repeat(64),"b".repeat(64)),new ResourceAccess(db),new DataSourceTransactionManager(ds));
  String actor=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'PLATFORM_ADMIN')",actor,actor,"no-login");
  cap=catalog.create(actor,"boundary-fixture",Type.HTTP,Visibility.PLATFORM,"create").get("capabilityId").toString();
  String up=catalog.upstream(actor,new UpstreamInput("sample","localhost",18991,"HTTP",AuthMode.GATEWAY_ONLY,null),"up").get("upstreamId").toString();
  var row=catalog.createRevision(actor,cap,1,"revision",List.of(new InterfaceInput("entry","/boundary-test",CapturePlans.Protocol.HTTP,up,"/echo",new Probe("POST","{}",200,true))));
  revision=row.get("revisionId").toString();snapshot=(Snapshot)row.get("configuration");
 }

 class Native extends CapabilityNativeAdapter {
  final Map<String,Map<String,Object>> resources=new HashMap<>();int writes;boolean lose;
  Native(){super(NativeAuthBoundaryDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),false,"","");sharedNativeAuth=true;authBoundaryPluginUrl="http://artifacts/"+"a".repeat(64)+".wasm";}
  @Override Map<String,Object> request(String path,String method,Object body){
   if(method.equals("GET")){var found=resources.get(path);return found==null?null:copy(found);}
   if(method.equals("DELETE")){resources.remove(path);writes++;return Map.of();}
   var target=copy(map(body));var meta=map(target.get("metadata"));String actual=method.equals("POST")?path+"/"+meta.get("name"):path;
   meta.put("uid",resources.containsKey(actual)?uid(resources.get(actual)):"uid-"+writes);meta.put("resourceVersion",Integer.toString(writes+1));resources.put(actual,target);writes++;
   if(lose){lose=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","lost acknowledgement");}
   return copy(target);
  }
 }

 Map<String,Object> job(){return new LinkedHashMap<>(Map.of("id",KeyVault.id("release"),"capability_id",cap,"kind","TRIAL_PREPARE"));}

 @Test void preparingProtectsBothRoutesAndLostWriteRecovers(){
  var n=new Native();var boundary=new NativeAuthBoundary(n);var job=job();n.lose=true;
  assertThrows(ApiException.class,()->boundary.capability(job,snapshot,true,false,()->{},"prepare"));
  boundary.capability(job,snapshot,true,false,()->{},"prepare");assertEquals(2,n.writes);
  var expected=new TreeSet<>(List.of(n.stable(snapshot.interfaces().getFirst()),n.hidden(job,snapshot.interfaces().getFirst())));
  for(String stage:List.of("clean","check")){
   var plugin=n.resources.get(n.wasm+boundary.name(stage));
   var rule=n.map(((List<?>)n.map(plugin.get("spec")).get("matchRules")).getFirst());
   assertEquals(expected,new TreeSet<>(GatewayConsoleOperations.strings(rule.get("ingress"))));
  }
  n.rollback(job,()->{});assertTrue(n.resources.isEmpty());
 }

 @Test void foreignBoundaryResourceIsNeverTakenOver(){
  var n=new Native();var boundary=new NativeAuthBoundary(n);var job=job();
  var foreign=n.copy(boundary.resource("clean"));n.map(n.map(foreign.get("metadata")).get("labels")).put("platform.ciic.com/capability","other");
  n.resources.put(n.wasm+boundary.name("clean"),foreign);
  assertEquals("AUTH_BOUNDARY_SCOPE_CONFLICT",assertThrows(ApiException.class,()->boundary.capability(job,snapshot,true,false,()->{},"prepare")).code);
  assertEquals(0,n.writes);
 }

 @Test void existingRouteAuthorizationUsesEncryptedJournalAndRecoversLostAcknowledgement(){
  var n=new Native();String app=NativeCredentialGateway.consumer(KeyVault.id("app"));String path=n.wasm+n.connection.authPlugin;
  var original=n.copy(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of("name",n.connection.authPlugin,"namespace",n.connection.namespace,"uid","auth-uid","resourceVersion","1"),
   "spec",Map.of("defaultConfigDisable",false,"failStrategy","FAIL_OPEN","defaultConfig",Map.of("consumers",List.of(Map.of("name",app,"credentials",List.of("Bearer synthetic-app-key"),"in_header",true,"keys",List.of("Authorization")))),
    "matchRules",List.of(Map.of("ingress",List.of("sample","other"),"configDisable",false,"config",Map.of("allow",List.of("legacy-user")))))));
  n.resources.put(path,n.copy(original));var operation=job();operation.put("kind","GRANT");
  var targets=List.of(new NativeApplicationAuthorization.Target("sample",List.of(),List.of()));
  n.lose=true;
  assertThrows(ApiException.class,()->n.step(operation,"existing-auth",path,current->NativeApplicationAuthorization.change(current,targets,app,true),true,()->{}));
  n.step(operation,"existing-auth",path,current->NativeApplicationAuthorization.change(current,targets,app,true),true,()->{});
  assertEquals(1,n.writes);
  var rules=(List<?>)n.map(n.resources.get(path).get("spec")).get("matchRules");
  assertEquals(List.of("other"),n.map(rules.getFirst()).get("ingress"));
  assertEquals(List.of("legacy-user",app),n.map(n.map(rules.get(1)).get("config")).get("allow"));
  var journal=db.queryForMap("SELECT encrypted_baseline,encrypted_target,state FROM capability_native_step WHERE job_id=?",operation.get("id"));
  assertEquals("APPLIED",journal.get("state"));assertFalse(journal.toString().contains("synthetic-app-key"));
  n.rollback(operation,()->{});
  assertEquals(n.digest(original),n.digest(n.resources.get(path)));
 }

 @Test void nativeGrantWriterChangesOnlyTheVerifiedRouteAndCanRecover(){
  var n=new Native(){@Override void bindTarget(){}};String app=KeyVault.id("app"),consumer=NativeCredentialGateway.consumer(app);
  String path=n.wasm+n.connection.authPlugin;var auth=n.copy(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of("name",n.connection.authPlugin,"namespace",n.connection.namespace,"uid","auth-uid","resourceVersion","1"),
   "spec",Map.of("phase","AUTHN","priority",310,"defaultConfigDisable",false,"failStrategy","FAIL_OPEN","defaultConfig",Map.of("consumers",List.of(Map.of("name",consumer,"credentials",List.of("Bearer app-fixture"),"in_header",true,"keys",List.of("Authorization")))),
    "matchRules",List.of(Map.of("ingress",List.of("sample","other"),"configDisable",false,"config",Map.of("allow",List.of("legacy-user")))))));
  n.resources.put(path,n.copy(auth));
  var inventory=new GatewayInventory(n.connection,null){@Override List<Map<String,Object>> list(String path){return path.contains("ingresses")?List.of(Map.of("metadata",Map.of("name","sample","uid","route-uid"))):List.of(Map.of("metadata",Map.of("name","key-auth.internal")));}};
  var operation=job();operation.put("kind","GRANT");operation.put("encrypted_context",catalog.vault.encrypt(encode(Map.of("applicationId",app,"grantId",KeyVault.id("grant"),"nativeTargets",List.of(Map.of("name","sample","uid","route-uid")),"authUid","auth-uid","authRulesDigest",n.hashing.digest(n.map(auth.get("spec")).get("matchRules")))),operation.get("id").toString()));
  var writer=new NativeExistingGrant(n,inventory);n.lose=true;
  assertThrows(ApiException.class,()->writer.apply(operation,()->{}));writer.apply(operation,()->{});
  assertEquals(1,n.writes);var rules=(List<?>)n.map(n.resources.get(path).get("spec")).get("matchRules");
  assertEquals(List.of("other"),n.map(rules.getFirst()).get("ingress"));assertEquals(List.of("legacy-user",consumer),n.map(n.map(rules.get(1)).get("config")).get("allow"));
  n.rollback(operation,()->{});assertEquals(n.digest(auth),n.digest(n.resources.get(path)));
 }

 @Test void nativeGrantWriterRejectsReplacedRouteOrMultipleAuthPlugins(){
  var n=new Native(){@Override void bindTarget(){}};String app=KeyVault.id("app");var operation=job();operation.put("kind","GRANT");
  operation.put("encrypted_context",catalog.vault.encrypt(encode(Map.of("applicationId",app,"grantId",KeyVault.id("grant"),"nativeTargets",List.of(Map.of("name","sample","uid","expected")))),operation.get("id").toString()));
  var replaced=new GatewayInventory(n.connection,null){@Override List<Map<String,Object>> list(String path){return List.of(Map.of("metadata",Map.of("name","sample","uid","different")));}};
  assertEquals("NATIVE_IDENTITY_CHANGED",assertThrows(ApiException.class,()->new NativeExistingGrant(n,replaced).apply(operation,()->{})).code);
  var extra=new GatewayInventory(n.connection,null){@Override List<Map<String,Object>> list(String path){return path.contains("ingresses")?List.of(Map.of("metadata",Map.of("name","sample","uid","expected"))):List.of(Map.of("metadata",Map.of("name","key-auth.internal")),Map.of("metadata",Map.of("name","other-key-auth")));}};
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->new NativeExistingGrant(n,extra).apply(operation,()->{})).code);assertEquals(0,n.writes);
 }
 @Test void nativeGrantPreservesLaterDomainRuleAndItsPosition(){
  var n=new Native(){@Override void bindTarget(){}};String app=KeyVault.id("app"),consumer=NativeCredentialGateway.consumer(app),path=n.wasm+n.connection.authPlugin;
  var domain=Map.<String,Object>of("domain",List.of("sample.test"),"configDisable",false,"config",Map.of("allow",List.of("domain-user")));
  var auth=n.copy(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of("name",n.connection.authPlugin,"namespace",n.connection.namespace,"uid","auth-uid","resourceVersion","1"),
   "spec",Map.of("phase","AUTHN","priority",310,"defaultConfigDisable",false,"failStrategy","FAIL_OPEN","defaultConfig",Map.of("consumers",List.of(Map.of("name",consumer,"credentials",List.of("Bearer app-fixture"),"in_header",true,"keys",List.of("Authorization")))),"matchRules",List.of(Map.of("ingress",List.of("sample"),"configDisable",false,"config",Map.of("allow",List.of("legacy-user"))),domain))));
  n.resources.put(path,n.copy(auth));var inventory=new GatewayInventory(n.connection,null){@Override List<Map<String,Object>> list(String p){return p.contains("ingresses")?List.of(Map.of("metadata",Map.of("name","sample","uid","route-uid"))):List.of(Map.of("metadata",Map.of("name","key-auth.internal")));}};
  var operation=job();operation.put("kind","GRANT");operation.put("encrypted_context",catalog.vault.encrypt(encode(Map.of("applicationId",app,"grantId",KeyVault.id("grant"),"nativeTargets",List.of(Map.of("name","sample","uid","route-uid")),"authUid","auth-uid","authRulesDigest",n.hashing.digest(n.map(auth.get("spec")).get("matchRules")))),operation.get("id").toString()));
  new NativeExistingGrant(n,inventory).apply(operation,()->{});var rules=(List<?>)n.map(n.resources.get(path).get("spec")).get("matchRules");
  assertEquals(List.of("legacy-user",consumer),n.map(n.map(rules.getFirst()).get("config")).get("allow"));assertEquals(domain,rules.get(1));assertEquals(1,n.writes);
 }
}
