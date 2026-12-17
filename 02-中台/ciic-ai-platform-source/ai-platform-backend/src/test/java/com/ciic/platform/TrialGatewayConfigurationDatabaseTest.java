package com.ciic.platform;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.flywaydb.core.Flyway;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class TrialGatewayConfigurationDatabaseTest {
 JdbcTemplate db;CapabilityCatalog catalog;TrialPermissions policy;TrialGatewayConfiguration targets;
 String owner,reader,admin,cap,iface,revision,formal,trial;
 @BeforeEach void setup(){
  String url=System.getenv("CAPTURE_TEST_DB_URL");if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");
  var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();db=new JdbcTemplate(ds);catalog=new CapabilityCatalog(db,new KeyVault("a".repeat(64),"b".repeat(64)),new ResourceAccess(db),new DataSourceTransactionManager(ds));policy=new TrialPermissions(catalog,db);targets=new TrialGatewayConfiguration(catalog,db);
  owner=user("USER");reader=user("USER");admin=user("PLATFORM_ADMIN");formal=up(owner,AuthMode.PASS_THROUGH);trial=up(owner,AuthMode.FIXED_UPSTREAM_CREDENTIAL);
  cap=(String)catalog.create(owner,"trial",Type.HTTP,Visibility.PLATFORM,"cap").get("capabilityId");var r=catalog.createRevision(owner,cap,1,"rev",List.of(new InterfaceInput("entry","/"+cap,CapturePlans.Protocol.HTTP,formal,"/echo",new Probe("POST","{}",200,true))));revision=(String)r.get("revisionId");iface=((Snapshot)r.get("configuration")).interfaces().getFirst().interfaceId();catalog.validateRevision(owner,cap,revision,1);db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",revision,cap);policy.configure(owner,cap,iface,2,new TrialPermissions.PolicyInput(false,false,60,1048576));
 }
 String user(String role){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,?)",id,id,"no-login",role);return id;}
 String up(String actor,AuthMode mode){return (String)catalog.upstream(actor,new UpstreamInput("sample","localhost",18871,"HTTP",mode,mode==AuthMode.FIXED_UPSTREAM_CREDENTIAL?"Bearer synthetic-secret-never-return":null),KeyVault.id("idem")).get("upstreamId");}
 String error(Runnable r){return assertThrows(ApiException.class,r::run).code;}
 Map<String,Object> save(String actor,long version,String idem){return targets.configure(actor,cap,iface,version,idem,new TrialGatewayConfiguration.Input(trial,"/sample"));}
 @Test void independentImmutableConfigurationDoesNotPublishOrExposeSecrets(){int credentials=db.queryForObject("SELECT COUNT(*) FROM credential",Integer.class);var r=save(owner,3,"one");assertEquals("CONFIGURED",r.get("state"));assertEquals("NOT_PUBLISHED",r.get("nativeState"));assertEquals(false,r.get("invocationAvailable"));assertFalse(encode(r).contains("synthetic-secret"));assertEquals(4L,catalog.get(owner,cap).get("version"));assertEquals("PASS_THROUGH",catalog.upstreamGet(owner,formal).get("authMode"));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,cap));assertEquals(credentials,db.queryForObject("SELECT COUNT(*) FROM credential",Integer.class));}
 @Test void receiptReplayIsStableAndInputConflictOrOldVersionNeverWrites(){var r=save(owner,3,"one");assertEquals(r,save(owner,3,"one"));assertEquals("IDEMPOTENCY_CONFLICT",error(()->targets.configure(owner,cap,iface,3,"one",new TrialGatewayConfiguration.Input(trial,"/other"))));assertEquals("VERSION_CONFLICT",error(()->save(owner,3,"new")));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM trial_gateway_revision WHERE capability_id=?",Integer.class,cap));}
 @Test void visibleReaderCannotConfigureReadOrReplayOwnerTarget(){assertEquals("NOT_FOUND",error(()->save(reader,3,"one")));var r=save(owner,3,"one");assertEquals("NOT_FOUND",error(()->targets.current(reader,cap,iface)));assertEquals("NOT_FOUND",error(()->targets.revision(reader,cap,iface,(String)r.get("revisionId"))));assertEquals(r,targets.current(admin,cap,iface));}
 @Test void publishedPassThroughUpstreamCanBeReusedWithItsStoredKey(){
  var input=new TrialGatewayConfiguration.Input(formal,"/echo");
  assertEquals("INVALID_TRIAL_TARGET",error(()->targets.configure(owner,cap,iface,3,"shared",input)));
  db.update("UPDATE upstream SET encrypted_credential=? WHERE id=?",catalog.vault.encrypt("Bearer synthetic-shared-key",formal),formal);
  var published=catalog.revision(owner,cap,revision);
  var target=targets.configure(owner,cap,iface,3,"shared",input);
  assertEquals(formal,((Map<?,?>)target.get("configuration")).get("upstreamId"));
  assertEquals("NOT_PUBLISHED",target.get("nativeState"));
  assertFalse(encode(target).contains("synthetic-shared-key"));
  assertEquals(revision,catalog.get(owner,cap).get("activeRevisionId"));
  assertEquals(published,catalog.revision(owner,cap,revision));
 }
 @Test void passThroughWithoutKeyAndForeignTargetsAreRejectedAtomically(){String pass=up(owner,AuthMode.PASS_THROUGH);assertEquals("INVALID_TRIAL_TARGET",error(()->targets.configure(owner,cap,iface,3,"pass",new TrialGatewayConfiguration.Input(pass,"/sample"))));String foreign=up(reader,AuthMode.FIXED_UPSTREAM_CREDENTIAL);assertEquals("NOT_FOUND",error(()->targets.configure(owner,cap,iface,3,"foreign",new TrialGatewayConfiguration.Input(foreign,"/sample"))));assertEquals(3L,catalog.get(owner,cap).get("version"));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM trial_gateway_revision WHERE capability_id=?",Integer.class,cap));}
 @Test void policyChangeSupersededTargetAndUnpublishNeverLookReady(){var first=save(owner,3,"one");var second=save(owner,4,"two");assertEquals("SUPERSEDED",targets.revision(owner,cap,iface,(String)first.get("revisionId")).get("state"));policy.configure(owner,cap,iface,5,new TrialPermissions.PolicyInput(true,false,60,1048576));assertEquals("STALE",targets.current(owner,cap,iface).get("state"));db.update("UPDATE capability SET active_revision_id=NULL,status='OFFLINE' WHERE id=?",cap);assertEquals("UNAVAILABLE",targets.current(owner,cap,iface).get("state"));assertEquals(second.get("configuration"),targets.current(owner,cap,iface).get("configuration"));}
 @Test void missingPolicyAndUnsupportedProtocolNeverCreatePartialTargets(){db.update("DELETE FROM interface_trial_policy WHERE interface_id=?",iface);assertEquals("TRIAL_POLICY_REQUIRED",error(()->save(owner,3,"no-policy")));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM interface_trial_gateway WHERE capability_id=?",Integer.class,cap));db.update("UPDATE capability_revision SET snapshot_json=JSON_SET(snapshot_json,'$.interfaces[0].protocol','MCP_STREAMABLE_HTTP') WHERE id=?",revision);assertEquals("TRIAL_POLICY_REQUIRED",error(()->save(owner,3,"mcp")));}
 @Test void ownerTransferKeepsCapScopedTargetUseWithoutGlobalUpstreamRead(){save(owner,3,"one");db.update("UPDATE capability SET owner_id=? WHERE id=?",reader,cap);assertEquals("NOT_FOUND",error(()->targets.current(owner,cap,iface)));assertEquals("NOT_FOUND",error(()->catalog.upstreamGet(reader,trial)));assertEquals("CONFIGURED",save(reader,4,"new-owner").get("state"));assertEquals("NOT_FOUND",error(()->catalog.upstreamGet(reader,trial)));}
 @Test void concurrentCommandsHaveOneWinnerAndServiceRestartPreservesPointer()throws Exception{try(var pool=Executors.newFixedThreadPool(2)){var gate=new CountDownLatch(1);var futures=new ArrayList<Future<Boolean>>();for(int n=0;n<2;n++){String key="command-"+n;futures.add(pool.submit(()->{gate.await();try{save(owner,3,key);return true;}catch(ApiException e){assertEquals("VERSION_CONFLICT",e.code);return false;}}));}gate.countDown();int won=0;for(var f:futures)if(f.get(10,TimeUnit.SECONDS))won++;assertEquals(1,won);}var saved=targets.current(owner,cap,iface);targets=new TrialGatewayConfiguration(catalog,db);assertEquals(saved,targets.current(owner,cap,iface));}
 @Test void mcpIndependentTargetPreservesProtocolAndStillRejectsPassThrough(){db.update("UPDATE capability_revision SET snapshot_json=JSON_SET(snapshot_json,'$.interfaces[0].protocol','MCP_STREAMABLE_HTTP') WHERE id=?",revision);var result=save(owner,3,"mcp-target");assertEquals("MCP_STREAMABLE_HTTP",((Map<?,?>)result.get("configuration")).get("protocol").toString());assertFalse(encode(result).contains("synthetic-secret"));}

 @Test void nativeTrialUsesIndependentTargetAndRefusesReplacedSource(){
  String nativeCap="nativecap_"+"a".repeat(32),nativeIface="nativeiface_"+"b".repeat(32);
  var ref=new MarketCapabilities.NativeReference(nativeCap,"routes","sample","sample","original-uid","HTTP","sample","PLATFORM");
  var source=new MarketCapabilities.NativeTrialSource(ref,new Interface(nativeIface,"native","/formal",CapturePlans.Protocol.HTTP,null,null,null),null);
  var market=org.mockito.Mockito.mock(MarketCapabilities.class);
  org.mockito.Mockito.when(market.nativeTrialSource(admin,nativeCap,nativeIface)).thenReturn(source);
  org.mockito.Mockito.when(market.nativeTrialSource(reader,nativeCap,nativeIface)).thenReturn(source);
  var registration=new NativeTrialRegistration(market,catalog);
  policy.nativeTrials=registration;targets.nativeTrials=registration;
  assertFalse((Boolean)policy.policy(reader,nativeCap,nativeIface).get("enabled"));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability WHERE id=?",Integer.class,nativeCap));
  var input=new TrialPermissions.PolicyInput(true,false,60,1048576);
  assertEquals("FORBIDDEN",error(()->policy.configure(reader,nativeCap,nativeIface,1,input)));
  assertTrue((Boolean)policy.configure(admin,nativeCap,nativeIface,1,input).get("enabled"));
  assertEquals("NATIVE_RESOURCE_MANAGED_EXTERNALLY",error(()->catalog.requireRevisionManaged(nativeCap)));
  var target=targets.configure(admin,nativeCap,nativeIface,2,"native-target",new TrialGatewayConfiguration.Input(trial,"/sample"));
  assertEquals("CONFIGURED",target.get("state"));
  assertEquals(registration.revision(source),target.get("capabilityRevisionId"));
  org.mockito.Mockito.when(market.nativeTrialSource(reader,nativeCap,nativeIface)).thenThrow(new ApiException(404,"NOT_FOUND","接口不存在"));
  assertEquals("NOT_FOUND",error(()->policy.issue(reader,nativeCap,nativeIface,"retired")));
 }
}
