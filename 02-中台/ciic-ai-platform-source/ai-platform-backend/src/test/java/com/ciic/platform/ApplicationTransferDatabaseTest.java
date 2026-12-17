package com.ciic.platform;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.flywaydb.core.Flyway;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class ApplicationTransferDatabaseTest {
 JdbcTemplate db;ResourceAccess access;ApplicationTransfer transfers;KeyVault vault=new KeyVault("a".repeat(64),"b".repeat(64));String owner,target,other,admin,app;
 @BeforeEach void setup(){
  String url=System.getenv("CAPTURE_TEST_DB_URL");if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");
  var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();db=new JdbcTemplate(ds);access=new ResourceAccess(db);transfers=new ApplicationTransfer(db,access,vault,new DataSourceTransactionManager(ds));
  owner=user("USER");target=user("USER");other=user("USER");admin=user("PLATFORM_ADMIN");app=KeyVault.id("app");db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'transfer fixture')",app,owner);
  db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?),(?,?)",app,target,app,other);
 }
 String user(String role){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,?)",id,id,"no-login",role);return id;}
 String owner(){return db.queryForObject("SELECT owner_id FROM application WHERE id=?",String.class,app);}
 String error(Runnable call){return assertThrows(ApiException.class,call::run).code;}
 Map<String,Object> move(String actor,String to,long v,String idem){return transfers.transfer(actor,app,to,v,idem,true);}
 @Test void transferChangesOnlyRelationsAndVersion(){
  String key=KeyVault.id("credential");db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',1)",key,app,vault.fingerprint("synthetic"),vault.encrypt("synthetic",key));db.update("UPDATE application SET current_credential_id=? WHERE id=?",key,app);
  String before=db.queryForObject("SELECT encrypted_value FROM credential WHERE id=?",String.class,key);var result=move(owner,target,1,"move");assertEquals(target,owner());assertEquals(2L,((Number)result.get("version")).longValue());
  assertEquals(key,db.queryForObject("SELECT current_credential_id FROM application WHERE id=?",String.class,app));assertEquals(before,db.queryForObject("SELECT encrypted_value FROM credential WHERE id=?",String.class,key));
  assertEquals("NOT_FOUND",error(()->access.requireView(owner,app)));access.requireView(target,app);access.requireView(other,app);access.requireView(admin,app);
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM application_member WHERE app_id=?",Integer.class,app));
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE resource_id=? AND action='application.transfer'",Integer.class,app));
 }
 @Test void originalActorCanReplayAcknowledgementButCannotRegainAccess(){var r=move(owner,target,1,"move");assertEquals(r,move(owner,target,1,"move"));assertEquals("IDEMPOTENCY_CONFLICT",error(()->move(owner,other,1,"move")));assertEquals("NOT_FOUND",error(()->access.requireView(owner,app)));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM application_transfer WHERE app_id=?",Integer.class,app));db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",owner);assertEquals("FORBIDDEN",error(()->move(owner,target,1,"move")));}
 @Test void collaboratorCannotTransferButAdministratorCan(){assertEquals("FORBIDDEN",error(()->move(other,target,1,"bad")));move(admin,target,1,"admin");assertEquals(target,owner());}
 @Test void invalidTargetAcknowledgementAndVersionLeaveOwnerUnchanged(){assertEquals("UNKNOWN_USER",error(()->move(owner,"user_missing",1,"missing")));db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",target);assertEquals("UNKNOWN_USER",error(()->move(owner,target,1,"disabled")));assertEquals("INVALID_TRANSFER",error(()->transfers.transfer(owner,app,other,1,"ack",false)));assertEquals("SAME_OWNER",error(()->move(owner,owner,1,"same")));assertEquals("VERSION_CONFLICT",error(()->move(owner,other,2,"version")));assertEquals(owner,owner());}
 @Test void keyHandoverBlocksTransfer(){db.update("UPDATE application SET status='ROTATING_KEY' WHERE id=?",app);assertEquals("OPERATION_IN_PROGRESS",error(()->move(owner,target,1,"busy")));assertEquals(owner,owner());}
 @Test void keyReceiptIssuedBeforeTransferIsReauthorized(){String key=KeyVault.id("credential");db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',1)",key,app,vault.fingerprint("receipt-secret"),vault.encrypt("receipt-secret",key));db.update("UPDATE application SET current_credential_id=? WHERE id=?",key,app);var reads=new CredentialReads(db,access,vault);String receipt=(String)reads.issue(owner,app).get("receiptId");move(owner,target,1,"move");assertEquals("NOT_FOUND",error(()->reads.consume(owner,receipt)));String next=(String)reads.issue(target,app).get("receiptId");assertEquals("receipt-secret",reads.consume(target,next).get("key"));}
 @Test void racingTransfersHaveOneWinner() throws Exception {try(var pool=Executors.newFixedThreadPool(2)){var gate=new CountDownLatch(1);var tasks=new ArrayList<Future<Boolean>>();for(String to:List.of(target,other))tasks.add(pool.submit(()->{gate.await();try{move(owner,to,1,to);return true;}catch(ApiException e){return false;}}));gate.countDown();int won=0;for(var f:tasks)if(f.get(10,TimeUnit.SECONDS))won++;assertEquals(1,won);assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM application_transfer WHERE app_id=?",Integer.class,app));assertEquals(2L,db.queryForObject("SELECT version FROM application WHERE id=?",Long.class,app));}}
 @Test void auditFailureRollsBackWholeTransfer(){String constraint="fail_transfer_"+app.substring(4);db.execute("ALTER TABLE audit_event ADD CONSTRAINT "+constraint+" CHECK (action<>'application.transfer' OR resource_id<>'"+app+"')");try{assertThrows(Exception.class,()->move(owner,target,1,"rollback"));assertEquals(owner,owner());assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM application_transfer WHERE app_id=?",Integer.class,app));assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM application_member WHERE app_id=?",Integer.class,app));}finally{db.execute("ALTER TABLE audit_event DROP CHECK "+constraint);}}
}
