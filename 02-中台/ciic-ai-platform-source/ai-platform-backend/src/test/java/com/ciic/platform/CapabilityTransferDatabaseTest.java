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
class CapabilityTransferDatabaseTest {
 JdbcTemplate db;CapabilityCatalog catalog;CapabilityTransfer transfers;ResourceAccess access;
 KeyVault vault=new KeyVault("a".repeat(64),"b".repeat(64));String owner,target,other,admin,cap,up,revision;
 @BeforeEach void setup(){
  String url=System.getenv("CAPTURE_TEST_DB_URL");if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");
  var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();db=new JdbcTemplate(ds);access=new ResourceAccess(db);
  var manager=new DataSourceTransactionManager(ds);catalog=new CapabilityCatalog(db,vault,access,manager);transfers=new CapabilityTransfer(db,catalog,manager);
  owner=user("USER");target=user("USER");other=user("USER");admin=user("PLATFORM_ADMIN");
  cap=(String)catalog.create(owner,"transfer fixture",Type.HTTP,Visibility.PRIVATE,"create").get("capabilityId");
  up=(String)catalog.upstream(owner,new UpstreamInput("local","localhost",18871,"HTTP",AuthMode.FIXED_UPSTREAM_CREDENTIAL,"Bearer synthetic-secret"),"up").get("upstreamId");
  revision=(String)catalog.createRevision(owner,cap,1,"revision",inputs()).get("revisionId");catalog.validateRevision(owner,cap,revision,1);
 }
 String user(String role){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,?)",id,id,"no-login",role);return id;}
 List<InterfaceInput> inputs(){return List.of(new InterfaceInput("entry","/sample-"+cap,CapturePlans.Protocol.HTTP,up,"/echo",new Probe("POST","{}",200,true)));}
 Map<String,Object> move(String actor,String to,long v,String idem){return transfers.transfer(actor,cap,to,v,idem,true);}
 String error(Runnable call){return assertThrows(ApiException.class,call::run).code;}
 @Test void identitySnapshotsGrantsCredentialsAndBindingsRemainUnchanged(){
  String app=KeyVault.id("app");db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'consumer')",app,other);
  db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state,expires_at) VALUES(?,?,?,?,'ACTIVE','2027-01-01 00:00:00.123')",KeyVault.id("grant"),app,cap,"[\"existing\"]");
  var before=db.queryForList("SELECT * FROM capability_revision WHERE capability_id=?",cap);var grants=db.queryForList("SELECT * FROM capability_grant WHERE capability_id=?",cap);var upstream=db.queryForMap("SELECT * FROM upstream WHERE id=?",up);
  var r=move(owner,target,2,"move");assertEquals(3L,((Number)r.get("version")).longValue());assertEquals(target,catalog.get(target,cap).get("ownerId"));
  assertEquals(before,db.queryForList("SELECT * FROM capability_revision WHERE capability_id=?",cap));assertEquals(grants,db.queryForList("SELECT * FROM capability_grant WHERE capability_id=?",cap));assertEquals(upstream,db.queryForMap("SELECT * FROM upstream WHERE id=?",up));
  assertEquals("NOT_FOUND",error(()->catalog.get(owner,cap)));assertEquals("NOT_FOUND",error(()->catalog.revision(owner,cap,revision)));assertEquals("NOT_FOUND",error(()->access.requireView(target,app)));
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE action='capability.transfer' AND resource_id=?",Integer.class,cap));
 }
 @Test void preservedUpstreamUseIsCapabilityScopedAndCanFreezeNewRevision(){
  move(owner,target,2,"move");assertEquals("NOT_FOUND",error(()->catalog.upstreamGet(target,up)));assertTrue(catalog.upstreamList(target).isEmpty());
  var r=catalog.createRevision(target,cap,3,"next",inputs());var frozen=catalog.validateRevision(target,cap,(String)r.get("revisionId"),1);assertEquals("READY",frozen.get("state"));assertFalse(encode(frozen).contains("synthetic-secret"));
  String otherCap=(String)catalog.create(target,"other",Type.HTTP,Visibility.PRIVATE,"other").get("capabilityId");assertEquals("NOT_FOUND",error(()->catalog.createRevision(target,otherCap,1,"foreign",inputs())));
 }
 @Test void aiPoolUpstreamReferencesRemainUsable(){
  db.update("UPDATE capability SET type='MODEL' WHERE id=?",cap);String second=(String)catalog.upstream(owner,new UpstreamInput("second","localhost",18871,"HTTP",AuthMode.FIXED_UPSTREAM_CREDENTIAL,"Bearer another-synthetic"),"second").get("upstreamId");
  var pool=new AiRouting("logical",List.of(new AiDeployment("one",up,"/v1/chat/completions","model-a",50),new AiDeployment("two",second,"/v1/chat/completions","model-b",50)));
  var inputs=List.of(new InterfaceInput("ai","/ai-"+cap+"/v1/chat/completions",CapturePlans.Protocol.MODEL,null,null,new Probe("POST","{\"model\":\"logical\",\"messages\":[]}",200,true),pool));
  catalog.createRevision(owner,cap,2,"pool",inputs);move(owner,target,3,"move");var r=catalog.createRevision(target,cap,4,"new-pool",inputs);assertEquals("READY",catalog.validateRevision(target,cap,(String)r.get("revisionId"),1).get("state"));
  assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_upstream_permission WHERE capability_id=?",Integer.class,cap));
 }
 @Test void exactReplayDoesNotRestoreOldOwnershipAndDisabledActorCannotReplay(){var r=move(owner,target,2,"move");assertEquals(r,move(owner,target,2,"move"));assertEquals("IDEMPOTENCY_CONFLICT",error(()->move(owner,other,2,"move")));assertEquals("NOT_FOUND",error(()->catalog.owned(owner,cap,false)));db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",owner);assertEquals("FORBIDDEN",error(()->move(owner,target,2,"move")));}
 @Test void administratorCanTransferButViewerCannotAndPublicBrowsingStaysPublic(){db.update("UPDATE capability SET visibility='PLATFORM',status='PUBLISHED',active_revision_id=? WHERE id=?",revision,cap);assertEquals(cap,catalog.get(other,cap).get("capabilityId"));assertEquals("NOT_FOUND",error(()->move(other,target,2,"bad")));move(admin,target,2,"admin");assertEquals(cap,catalog.get(owner,cap).get("capabilityId"));assertEquals("NOT_FOUND",error(()->catalog.updateMetadata(owner,cap,3,"bad",Visibility.PRIVATE)));}
 @Test void activeOperationAndArchiveBlockTransfer(){db.update("UPDATE capability SET active_operation_id='busy' WHERE id=?",cap);assertEquals("OPERATION_IN_PROGRESS",error(()->move(owner,target,2,"busy")));db.update("UPDATE capability SET active_operation_id=NULL,status='ARCHIVED' WHERE id=?",cap);assertEquals("CAPABILITY_ARCHIVED",error(()->move(owner,target,2,"archive")));}
 @Test void invalidRequestLeavesOwnershipAndPermissionsUnchanged(){assertEquals("UNKNOWN_USER",error(()->move(owner,"user_missing",2,"missing")));db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",target);assertEquals("UNKNOWN_USER",error(()->move(owner,target,2,"disabled")));assertEquals("INVALID_TRANSFER",error(()->transfers.transfer(owner,cap,other,2,"ack",false)));assertEquals("SAME_OWNER",error(()->move(owner,owner,2,"same")));assertEquals("VERSION_CONFLICT",error(()->move(owner,other,1,"stale")));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_upstream_permission WHERE capability_id=?",Integer.class,cap));}
 @Test void auditFailureRollsBackOwnershipReceiptAndUpstreamUse(){String constraint="fail_cap_transfer_"+cap.substring(4);db.execute("ALTER TABLE audit_event ADD CONSTRAINT "+constraint+" CHECK(action<>'capability.transfer' OR resource_id<>'"+cap+"')");try{assertThrows(Exception.class,()->move(owner,target,2,"rollback"));assertEquals(owner,catalog.get(owner,cap).get("ownerId"));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_transfer WHERE capability_id=?",Integer.class,cap));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_upstream_permission WHERE capability_id=?",Integer.class,cap));}finally{db.execute("ALTER TABLE audit_event DROP CHECK "+constraint);}}
 @Test void racingTransfersHaveOneWinner()throws Exception{try(var pool=Executors.newFixedThreadPool(2)){var gate=new CountDownLatch(1);var tasks=new ArrayList<Future<Boolean>>();for(String to:List.of(target,other))tasks.add(pool.submit(()->{gate.await();try{move(owner,to,2,to);return true;}catch(ApiException e){return false;}}));gate.countDown();int won=0;for(var f:tasks)if(f.get(10,TimeUnit.SECONDS))won++;assertEquals(1,won);assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capability_transfer WHERE capability_id=?",Integer.class,cap));}}
 @Test void multipleTransfersKeepPriorReceiptsAndCurrentAccessSeparate(){var first=move(owner,target,2,"first");move(target,other,3,"second");assertEquals(first,move(owner,target,2,"first"));assertEquals(other,catalog.get(other,cap).get("ownerId"));assertEquals("NOT_FOUND",error(()->catalog.revision(target,cap,revision)));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capability_upstream_permission WHERE capability_id=?",Integer.class,cap));}
}
