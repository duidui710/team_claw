package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class NativeCapabilityRequestsDatabaseTest {
 CapabilityDatabaseTest f;NativeCapabilityRequests requests;String app,cap,iface;MarketCapabilities.NativeReference ref;
 @BeforeEach void setup(){
  f=new CapabilityDatabaseTest();f.setup();requests=new NativeCapabilityRequests(f.catalog,null,null);
  app=KeyVault.id("app");f.db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'sample application')",app,f.actor);
  cap="nativecap_"+UUID.randomUUID().toString().replace("-","");
  iface="nativeiface_"+f.vault.fingerprint(cap+":0").substring(0,32);
  String name="ocr-"+cap.substring(cap.length()-8);ref=new MarketCapabilities.NativeReference(cap,"routes",name,name,"uid-"+cap.substring(cap.length()-8),"HTTP","OCR sample","PLATFORM");
 }
 @Test void requestUsesBusinessMetadataOnlyAndAppearsOnceInReview(){
  var grant=requests.reserve(f.actor,app,List.of(iface),"request",null,null,ref);
  assertEquals("REQUESTED",grant.get("state"));assertEquals(grant.get("grantId"),requests.reserve(f.actor,app,List.of(iface),"request",null,null,ref).get("grantId"));
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=? AND route_uid=?",Integer.class,cap,ref.uid()));
  assertTrue(f.catalog.list(f.actor).stream().noneMatch(row->cap.equals(row.get("capabilityId"))));
  var pages=new PagedQueries(f.db,f.vault,new ResourceAccess(f.db));
  assertTrue(pages.capabilities(f.actor,Map.of()).items().stream().noneMatch(row->cap.equals(row.get("capabilityId"))));
  assertEquals(1,pages.reviews(f.actor,Map.of("kind","usage")).items().stream().filter(row->grant.get("grantId").equals(row.get("grantId"))).count());
  assertEquals(1,pages.grants(f.actor,Map.of("applicationId",app)).items().stream().filter(row->cap.equals(row.get("capabilityId"))).count());
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",assertThrows(ApiException.class,()->f.catalog.createRevision(f.actor,cap,1,"no-copy",f.inputs("/do-not-create"))).code);
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",assertThrows(ApiException.class,()->f.catalog.release(f.actor,cap,"revision",1,"no-release",true,false)).code);
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",assertThrows(ApiException.class,()->f.catalog.archive(f.actor,cap,1)).code);
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",assertThrows(ApiException.class,()->f.catalog.updateMetadata(f.actor,cap,1,"Changed",CapabilityModels.Visibility.PLATFORM)).code);
  var visibility=new CapabilityVisibility(f.catalog,f.db);
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",assertThrows(ApiException.class,()->visibility.set(f.actor,cap,1,CapabilityModels.Visibility.PLATFORM,List.of())).code);
  var transfer=new CapabilityTransfer(f.db,f.catalog,new org.springframework.jdbc.datasource.DataSourceTransactionManager(Objects.requireNonNull(f.db.getDataSource())));
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",assertThrows(ApiException.class,()->transfer.transfer(f.actor,cap,f.actor,1,"no-transfer",true)).code);
 }
 @Test void userCannotRequestAnotherApplicationsAccess(){
  String other=KeyVault.id("user");f.db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");
  assertThrows(ApiException.class,()->requests.reserve(other,app,List.of(iface),"request",null,null,ref));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=?",Integer.class,cap));
 }
 @Test void unavailableValidityAndIncorrectScopeNeverCreateAnIdentity(){
  assertEquals("NATIVE_GRANT_VALIDITY_UNAVAILABLE",assertThrows(ApiException.class,()->requests.reserve(f.actor,app,List.of(iface),"time",null,Instant.parse("2030-01-01T00:00:00Z"),ref)).code);
  assertThrows(ApiException.class,()->requests.reserve(f.actor,app,List.of("wrong"),"scope",null,null,ref));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=?",Integer.class,cap));
 }
 @Test void timedRequestPersistsBothBoundsAndFreezesThemOnReplay(){
  f.catalog.existingGrantValidityPluginUrl="http://local.test/"+"c".repeat(64)+".wasm";
  Instant from=Instant.parse("2030-01-01T00:00:00Z"),until=from.plusSeconds(60);
  var grant=requests.reserve(f.actor,app,List.of(iface),"timed",from,until,ref);
  var row=f.db.queryForMap("SELECT valid_from,expires_at FROM capability_grant WHERE id=?",grant.get("grantId"));
  assertEquals(from,GrantValidity.instant(row.get("valid_from")));
  assertEquals(until,GrantValidity.instant(row.get("expires_at")));
  assertEquals(grant.get("grantId"),requests.reserve(f.actor,app,List.of(iface),"timed",from,until,ref).get("grantId"));
  assertEquals("IDEMPOTENCY_CONFLICT",assertThrows(ApiException.class,()->requests.reserve(f.actor,app,List.of(iface),"timed",from,until.plusSeconds(1),ref)).code);
 }
 @Test void simultaneousFirstRegistrationUsesOneStableIdentity() throws Exception {
  var start=new java.util.concurrent.CountDownLatch(1);
  try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
   java.util.concurrent.Callable<Void> register=()->{start.await();f.catalog.tx.executeWithoutResult(tx->NativeCaptureIdentity.register(f.catalog,ref,null));return null;};
   var first=pool.submit(register);var second=pool.submit(register);start.countDown();
   first.get(10,java.util.concurrent.TimeUnit.SECONDS);second.get(10,java.util.concurrent.TimeUnit.SECONDS);
  }
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM capability WHERE id=?",Integer.class,cap));
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=? AND route_uid=?",Integer.class,cap,ref.uid()));
 }
 @Test void recreatedResourceIsNotAcceptedAsTheOriginalCapability(){
  requests.reserve(f.actor,app,List.of(iface),"one",null,null,ref);
  var replacement=new MarketCapabilities.NativeReference(cap,"routes",ref.name(),ref.physicalName(),"replacement-uid","HTTP","OCR sample","PLATFORM");
  assertEquals("NATIVE_IDENTITY_CHANGED",assertThrows(ApiException.class,()->requests.reserve(f.actor,app,List.of(iface),"two",null,null,replacement)).code);
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=?",Integer.class,cap));
 }
 @Test void duplicateLiveRequestIsRejectedButARejectedRequestCanBeResubmitted(){
  var first=requests.reserve(f.actor,app,List.of(iface),"first",null,null,ref);
  assertEquals(first.get("grantId"),requests.reserve(f.actor,app,List.of(iface),"first",null,null,ref).get("grantId"));
  assertEquals("APPLICATION_REQUEST_EXISTS",assertThrows(ApiException.class,()->requests.reserve(f.actor,app,List.of(iface),"different",null,null,ref)).code);
  f.db.update("UPDATE capability_grant SET state='REJECTED' WHERE id=?",first.get("grantId"));
  var next=requests.reserve(f.actor,app,List.of(iface),"after-rejection",null,null,ref);
  assertNotEquals(first.get("grantId"),next.get("grantId"));
  assertEquals("REQUESTED",next.get("state"));
 }
 @Test void httpRequestUsesLiveScopeBeforeCreatingAnyBusinessRecord(){
  var market=org.mockito.Mockito.mock(MarketCapabilities.class);
  org.mockito.Mockito.when(market.nativeReference(f.actor,cap)).thenReturn(ref);
  var nativeApi=org.mockito.Mockito.mock(NativeConsoleClient.class);
  var raw=Map.<String,Object>of("name",ref.name(),"domains",List.of("sample.test"),"services",List.of(Map.of("name","sample.dns")));
  org.mockito.Mockito.when(nativeApi.call("GET","/v1/routes/"+ref.name(),null)).thenReturn(new NativeConsoleClient.Reply(200,Map.of("success",true,"data",raw)));
  var writer=new CapabilityNativeAdapter(f.catalog,new NativeCaptureConfiguration(false,""),false,"","");writer.sharedNativeAuth=true;
  var route=Map.<String,Object>of("ingress",List.of(ref.name()),"configDisable",false,"config",Map.of("allow",List.of("legacy")));
  var domain=Map.<String,Object>of("domain",List.of("sample.test"),"configDisable",false,"config",Map.of("allow",List.of(NativeCredentialGateway.consumer(app))));
  var service=Map.<String,Object>of("service",List.of("sample.dns"),"configDisable",false,"config",Map.of("allow",List.of("legacy")));
  class Inventory extends GatewayInventory {
   List<Object> rules=List.of(route,domain,service);
   Inventory(){super(writer.connection,null);}
   @Override List<Map<String,Object>> list(String path){
    if(path.contains("ingresses"))return List.of(Map.of("metadata",Map.of("name",ref.name(),"uid",ref.uid())));
    return List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false),"matchRules",rules)));
   }
  }
  var inventory=new Inventory();var gateway=new GatewayConsoleOperations(nativeApi,inventory,f.catalog,new NativeCaptureConfiguration(false,""),writer);
  var liveRequests=new NativeCapabilityRequests(f.catalog,market,gateway);
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->liveRequests.request(f.actor,cap,app,List.of(iface),"ambiguous",null,null)).code);
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=?",Integer.class,cap));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=?",Integer.class,cap));
  inventory.rules=List.of(Map.of("ingress",List.of(ref.name()),"configDisable",false,"config",Map.of("allow",List.of("legacy",NativeCredentialGateway.consumer(app)))),domain);
  assertEquals("APPLICATION_ALREADY_AUTHORIZED",assertThrows(ApiException.class,()->liveRequests.request(f.actor,cap,app,List.of(iface),"already",null,null)).code);
  inventory.rules=List.of(route,domain);
  assertEquals("REQUESTED",liveRequests.request(f.actor,cap,app,List.of(iface),"supported",null,null).get("state"));
 }
}
