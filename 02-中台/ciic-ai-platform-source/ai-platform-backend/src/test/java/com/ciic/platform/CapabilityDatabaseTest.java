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
class CapabilityDatabaseTest {
 JdbcTemplate db;CapabilityCatalog catalog;String actor=KeyVault.id("user");KeyVault vault=new KeyVault("a".repeat(64),"b".repeat(64));String cap,up;
 static DriverManagerDataSource disposableEndpoint(){String url=System.getenv("CAPTURE_TEST_DB_URL");if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");return new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));}
 @BeforeEach void setup(){var ds=disposableEndpoint();Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();setupMigrated(ds);}
 void setupMigrated(javax.sql.DataSource ds){db=new JdbcTemplate(ds);db.update("UPDATE capability_job SET state='TEST_DONE'");catalog=new CapabilityCatalog(db,vault,new ResourceAccess(db),new DataSourceTransactionManager(ds));db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'PLATFORM_ADMIN')",actor,actor,"no-login");cap=(String)catalog.create(actor,"sample",Type.HTTP,Visibility.PLATFORM,"create").get("capabilityId");up=(String)catalog.upstream(actor,new UpstreamInput("local","localhost",18871,"HTTP",AuthMode.GATEWAY_ONLY,null),"up").get("upstreamId");}
 List<InterfaceInput> inputs(String path){return List.of(new InterfaceInput("entry",path,CapturePlans.Protocol.HTTP,up,"/echo",new Probe("POST","{}",200,true)));}
 Map<String,Object> frozen(){var r=catalog.createRevision(actor,cap,1,"r",inputs("/sample-"+cap));return catalog.validateRevision(actor,cap,(String)r.get("revisionId"),1);}
 long version(){return ((Number)catalog.owned(actor,cap,false).get("version")).longValue();}
 String revisionId(Map<String,Object> r){return r.get("revisionId").toString();}
 void completePublication(String revision){
  db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",revision);
  db.update("UPDATE capability SET status='PUBLISHED',first_review_approved=TRUE,active_revision_id=?,active_operation_id=NULL,version=version+1 WHERE id=?",revision,cap);
 }
 @Test void competingDraftCannotSaveValidateOrPublishAfterAnEarlierRevisionWins(){
  var base=approved();String baseId=revisionId(base);completePublication(baseId);
  var first=catalog.createRevision(actor,cap,version(),"first-editor",inputs("/winner-"+cap));
  var second=catalog.createRevision(actor,cap,version(),"second-editor",inputs("/loser-"+cap));
  var saved=catalog.createRevision(actor,cap,version(),"saved-editor",inputs("/unfinished-"+cap));
  String winner=revisionId(first),loser=revisionId(second),unfinished=revisionId(saved);
  assertEquals(baseId,second.get("publicationBase"));
  catalog.validateRevision(actor,cap,winner,1);catalog.validateRevision(actor,cap,loser,1);
  catalog.release(actor,cap,winner,version(),"release-winner",true,false);completePublication(winner);
  assertEquals("REVISION_BASE_CONFLICT",assertThrows(ApiException.class,()->catalog.release(actor,cap,loser,version(),"release-loser",true,false)).code);
  assertEquals("REVISION_BASE_CONFLICT",assertThrows(ApiException.class,()->catalog.updateRevision(actor,cap,unfinished,1,inputs("/changed-"+cap))).code);
  assertEquals("REVISION_BASE_CONFLICT",assertThrows(ApiException.class,()->catalog.validateRevision(actor,cap,unfinished,1)).code);
  assertEquals(winner,catalog.get(actor,cap).get("activeRevisionId"));
  // A new draft can use the winner; an explicit rollback may select a frozen historical release.
  assertEquals(winner,catalog.createRevision(actor,cap,version(),"reopened-editor",inputs("/next-"+cap)).get("publicationBase"));
  assertEquals(baseId,catalog.release(actor,cap,baseId,version(),"intentional-rollback",true,false).get("revisionId"));
 }
 @Test void cancellingHistoricalRollbackPreservesReleasedStateAndAllowsRetry(){
  var adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"",""){
   @Override public boolean enabled(){return true;}
   @Override public void execute(Map<String,Object> job,Runnable heartbeat){}
   @Override void rollback(Map<String,Object> job,Runnable heartbeat){}
  };
  var worker=new CapabilityExecution(catalog,adapter);
  try{
   String historical=revisionId(approved());
   catalog.release(actor,cap,historical,version(),"release-original",true,false);assertTrue(worker.runOne());
   String current=revisionId(catalog.createRevision(actor,cap,version(),"new-draft",inputs("/updated-"+cap)));
   catalog.validateRevision(actor,cap,current,1);
   catalog.release(actor,cap,current,version(),"release-update",true,false);assertTrue(worker.runOne());
   assertEquals(current,catalog.get(actor,cap).get("activeRevisionId"));
   var rollback=catalog.release(actor,cap,historical,version(),"rollback",true,false);
   String rollbackId=rollback.get("operationId").toString();catalog.cancel(actor,rollbackId,version(),"cancel-rollback");
   assertTrue(worker.runOne());assertEquals("CANCELLED",catalog.operation(actor,rollbackId).get("state"));
   assertEquals(current,catalog.get(actor,cap).get("activeRevisionId"));
   assertEquals("RELEASED",catalog.revision(actor,cap,historical).get("state"));
   var retry=catalog.release(actor,cap,historical,version(),"retry-rollback",true,false);
   assertTrue(worker.runOne());assertEquals("SUCCEEDED",catalog.operation(actor,retry.get("operationId").toString()).get("state"));
   assertEquals(historical,catalog.get(actor,cap).get("activeRevisionId"));
  }finally{worker.close();}
 }
 @Test void legacyDraftsWithoutAncestryOnlyWorkBeforeAnyPublication(){
  var draft=catalog.createRevision(actor,cap,version(),"legacy-draft",inputs("/legacy-"+cap));
  String legacy=revisionId(draft);assertEquals("",draft.get("publicationBase"));
  db.update("UPDATE capability_revision SET publication_base=NULL WHERE id=?",legacy);
  catalog.validateRevision(actor,cap,legacy,1);
  var current=catalog.createRevision(actor,cap,version(),"active",inputs("/active-"+cap));completePublication(revisionId(current));
  assertEquals("REVISION_BASE_CONFLICT",assertThrows(ApiException.class,()->catalog.release(actor,cap,legacy,version(),"legacy-release",true,false)).code);
 }
 @Test void dottedInterfaceKeyKeepsItsIdentityAndRejectsDuplicates() {
  var probe = new Probe("POST", "{}", 200, true);
  var original = new InterfaceInput("Qwen3.8-27B", "/dotted", CapturePlans.Protocol.HTTP, up, "/echo", probe);
  var moved = new InterfaceInput("Qwen3.8-27B", "/dotted-moved", CapturePlans.Protocol.HTTP, up, "/echo", probe);
  var draft = catalog.createRevision(actor, cap, 1, "dotted", List.of(original));
  var first = ((Snapshot) draft.get("configuration")).interfaces().getFirst();
  assertEquals(original.key(), first.key());

  String revision = (String) draft.get("revisionId");
  long version = ((Number) draft.get("version")).longValue();
  var duplicate = assertThrows(ApiException.class,
      () -> catalog.updateRevision(actor, cap, revision, version, List.of(original, moved)));
  assertEquals(422, duplicate.status);
  assertEquals("接口稳定标识无效或重复", duplicate.getMessage());
  var saved = catalog.updateRevision(actor, cap, revision, version, List.of(moved));
  var updated = ((Snapshot) saved.get("configuration")).interfaces().getFirst();
  assertEquals(first.interfaceId(), updated.interfaceId());
  assertEquals(moved.path(), updated.path());
 }
 @Test void firstApprovalReservesExactlyOneReleaseOfTheReviewedRevision(){
  var pending=frozen();String revision=(String)pending.get("revisionId");
  catalog.reviewRequest(actor,cap,revision,2);
  var products=new ProductResources(catalog);
  assertEquals("IMPACT_ACK_REQUIRED",assertThrows(ApiException.class,
      ()->products.approveAndRelease(actor,cap,revision,3,"approve",false)).code);
  assertEquals("PENDING",catalog.revision(actor,cap,revision).get("reviewState"));
  var operation=products.approveAndRelease(actor,cap,revision,3,"approve",true);
  var replay=products.approveAndRelease(actor,cap,revision,3,"approve",true);
  assertEquals(operation.get("operationId"),replay.get("operationId"));
  assertEquals(revision,operation.get("revisionId"));
  assertEquals("APPROVED",catalog.revision(actor,cap,revision).get("reviewState"));
  assertEquals("PUBLISHING",catalog.get(actor,cap).get("status"));
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='RELEASE'",Integer.class,cap));
 }
 Map<String,Object> approved(){var r=frozen();String id=(String)r.get("revisionId");catalog.reviewRequest(actor,cap,id,2);return catalog.review(actor,cap,id,3,true);}
 @Test void immutableVersionsAndStableInterface(){var r=frozen();String id=(String)r.get("revisionId");assertEquals("REVISION_FROZEN",assertThrows(ApiException.class,()->catalog.updateRevision(actor,cap,id,2,inputs("/new"))).code);var a=((Snapshot)r.get("configuration")).interfaces().getFirst().interfaceId();var r2=catalog.createRevision(actor,cap,2,"r2",inputs("/new-"+cap));assertEquals(a,((Snapshot)r2.get("configuration")).interfaces().getFirst().interfaceId());}
 @Test void firstReviewBindsExactRevisionAndReleaseIsIdempotent(){var r=frozen();String id=(String)r.get("revisionId");assertEquals("FIRST_REVIEW_REQUIRED",assertThrows(ApiException.class,()->catalog.release(actor,cap,id,2,"release",true,false)).code);catalog.reviewRequest(actor,cap,id,2);catalog.review(actor,cap,id,3,true);var op=catalog.release(actor,cap,id,2,"release",true,false);assertEquals("RELEASE",op.get("kind"));assertEquals("RELEASE",catalog.operation(actor,(String)op.get("operationId")).get("kind"));assertEquals(op,catalog.release(actor,cap,id,2,"release",true,false));assertNull(catalog.get(actor,cap).get("activeRevisionId"));assertEquals("OPERATION_IN_PROGRESS",assertThrows(ApiException.class,()->catalog.createRevision(actor,cap,3,"r2",inputs("/new"))).code);}
 @Test void unavailableAdapterNeverAdvancesPointerAndRecoversLease(){var r=approved();var op=catalog.release(actor,cap,(String)r.get("revisionId"),2,"release",true,false);var hash=new NativeCaptureConfiguration(false,"");var adapter=new CapabilityNativeAdapter(catalog,hash,false,"","");var worker=new CapabilityExecution(catalog,adapter);assertTrue(worker.runOne());assertEquals("RETRY_WAIT",catalog.operation(actor,(String)op.get("operationId")).get("state"));assertNull(catalog.get(actor,cap).get("activeRevisionId"));db.update("UPDATE capability_job SET state='EXECUTING',lease_token='old',lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)),next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",op.get("operationId"));assertTrue(worker.runOne());assertEquals("RETRY_WAIT",catalog.operation(actor,(String)op.get("operationId")).get("state"));worker.close();}
 @Test void missingRevisionIs404AndForeignUserCannotEdit(){assertEquals(404,assertThrows(ApiException.class,()->catalog.validateRevision(actor,cap,"missing",1)).status);String other=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");assertEquals(404,assertThrows(ApiException.class,()->catalog.createRevision(other,cap,1,"r",inputs("/foreign"))).status);}
 @Test void credentialsAreEncryptedAndNotInApi(){var input=new UpstreamInput("fixed","localhost",18871,"HTTP",AuthMode.FIXED_UPSTREAM_CREDENTIAL,"Bearer synthetic-secret");var out=catalog.upstream(actor,input,"fixed");assertFalse(encode(out).contains("synthetic-secret"));String id=(String)out.get("upstreamId");assertFalse(db.queryForObject("SELECT encrypted_credential FROM upstream WHERE id=?",String.class,id).contains("synthetic-secret"));}
 @Test void nativeWriteLostAcknowledgementResumesWithoutSecondMutationAndBlocksDrift(){
  var r=approved();var op=catalog.release(actor,cap,(String)r.get("revisionId"),2,"release",true,false);String jobId=(String)op.get("operationId");var job=db.queryForMap("SELECT * FROM capability_job WHERE id=?",jobId);
  class Native extends CapabilityNativeAdapter {
   Map<String,Object> current;int mutations;boolean lose=true;
   Native(){super(CapabilityDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),false,"","");}
   @Override Map<String,Object> request(String path,String method,Object body){if(method.equals("GET"))return current;if(method.equals("DELETE")){current=null;mutations++;return Map.of();}current=copy(map(body));var meta=map(current.get("metadata"));meta.put("uid",current.get("metadata") instanceof Map<?,?> m&&m.containsKey("uid")?m.get("uid"):"native-test-uid-"+mutations);meta.put("resourceVersion","1");mutations++;if(lose){lose=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","lost response");}return current;}
  }
  var nativeApi=new Native();String path=nativeApi.ingress+"test";var target=nativeApi.resource("networking.k8s.io/v1","Ingress","test",cap,Map.of("sample","desired"),Map.of());
  assertThrows(ApiException.class,()->nativeApi.step(job,"sample",path,c->target,false,()->{}));assertEquals("PLANNED",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,jobId));
  nativeApi.step(job,"sample",path,c->target,false,()->{});assertEquals(1,nativeApi.mutations);assertEquals("APPLIED",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,jobId));
  nativeApi.map(nativeApi.current.get("spec")).put("sample","manual");var other=new LinkedHashMap<>(job);other.put("id",KeyVault.id("release"));assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->nativeApi.step(other,"new",path,c->target,false,()->{})).code);assertEquals(1,nativeApi.mutations);
  nativeApi.map(nativeApi.current.get("spec")).put("sample","desired");nativeApi.step(job,"delete",path,c->null,false,()->{});assertNull(nativeApi.current);
  nativeApi.rollback(job,()->{});assertNull(nativeApi.current);assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,jobId));
 }
 @Test void emptyUnconfiguredReleaseCanBeCancelledWithoutNativeIo(){var r=approved();var op=catalog.release(actor,cap,(String)r.get("revisionId"),2,"release",true,false);String id=(String)op.get("operationId");catalog.cancel(actor,id,3,"cancel");var worker=new CapabilityExecution(catalog,new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"",""));assertTrue(worker.runOne());assertEquals("CANCELLED",catalog.operation(actor,id).get("state"));assertNull(catalog.get(actor,cap).get("activeRevisionId"));assertNull(catalog.get(actor,cap).get("operationId"));worker.close();}
 @Test void duplicateNativeKeyIsRejectedBeforeAnyAuthenticationMutation(){
  var r=approved();String app=KeyVault.id("app"),credential=KeyVault.id("credential");db.update("INSERT INTO application(id,owner_id,name,current_credential_id) VALUES(?,?,?,?)",app,actor,"fixture",credential);db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',1)",credential,app,vault.fingerprint("unique-fixture-key"),vault.encrypt("unique-fixture-key",credential));db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?, 'APPLYING')",KeyVault.id("grant"),app,cap,encode(List.of(((Snapshot)r.get("configuration")).interfaces().getFirst().interfaceId())));
  var job=new LinkedHashMap<String,Object>();String id=KeyVault.id("release");job.put("id",id);job.put("capability_id",cap);job.put("kind","GRANT");job.put("encrypted_context",vault.encrypt(encode(Map.of("probeKey","probe")),id));
  class Native extends CapabilityNativeAdapter{int writes;Native(){super(CapabilityDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),false,"","");}@Override Map<String,Object> request(String path,String method,Object body){if(!method.equals("GET")){writes++;return Map.of();}return new LinkedHashMap<>(Map.of("metadata",Map.of("uid","fixture","labels",Map.of()),"spec",Map.of("defaultConfig",Map.of("consumers",List.of(Map.of("name","foreign-consumer","credentials",List.of("Bearer unique-fixture-key")))),"matchRules",List.of())));}}
  var nativeApi=new Native();assertEquals("APPLICATION_KEY_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.auth(job,(Snapshot)r.get("configuration"),false,()->{},"auth")).code);assertEquals(0,nativeApi.writes);assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
 }
 @Test void metadataChangesAreVersionedAndPublishedInterfaceViewDoesNotExposeUpstream(){var out=catalog.updateMetadata(actor,cap,1,"renamed",Visibility.PRIVATE);assertEquals("renamed",out.get("name"));assertEquals(2L,((Number)out.get("version")).longValue());assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->catalog.updateMetadata(actor,cap,1,"stale",Visibility.PLATFORM)).code);assertTrue(catalog.publishedInterfaces(actor,cap).isEmpty());}
 @Test void persistentTargetBindingRejectsChangedTargetWithoutNativeIo(){db.update("DELETE FROM capability_native_target");var adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),true,"http://127.0.0.1:18874","http://127.0.0.1:18322");adapter.bindTarget();adapter.bindTarget();assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capability_native_target",Integer.class));db.update("UPDATE capability_native_target SET target_digest=? WHERE id=1","f".repeat(64));assertEquals("NATIVE_TARGET_CONFLICT",assertThrows(ApiException.class,adapter::bindTarget).code);assertEquals("f".repeat(64),db.queryForObject("SELECT target_digest FROM capability_native_target WHERE id=1",String.class));db.update("DELETE FROM capability_native_target");}

 PagedQueries pages(){return new PagedQueries(db,vault,new ResourceAccess(db));}
 String pageUser(){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",id,id,"no-login");return id;}
 @Test void keysetPaginationHandlesTimestampTiesAndLiteralFilters(){String prefix="paging-"+actor;var expected=new ArrayList<String>();for(int i=0;i<3;i++){String id=(String)catalog.create(actor,prefix+"-"+i,Type.HTTP,Visibility.PRIVATE,"page"+i).get("capabilityId");expected.add(id);db.update("UPDATE capability SET created_at='2026-01-01 00:00:00.123456' WHERE id=?",id);}expected.sort(Comparator.reverseOrder());var q=new HashMap<String,String>(Map.of("q",prefix,"limit","1","type","HTTP"));var actual=new ArrayList<String>();for(int i=0;i<3;i++){var p=pages().capabilities(actor,q);assertEquals(1,p.items().size());actual.add((String)p.items().getFirst().get("capabilityId"));if(i<2){assertTrue(p.hasMore());q.put("cursor",p.nextCursor());}else{assertFalse(p.hasMore());assertNull(p.nextCursor());}}assertEquals(expected,actual);assertTrue(pages().capabilities(actor,Map.of("q","' OR 1=1 --")).items().isEmpty());}
 @Test void signedCursorRejectsTamperingActorFilterSizeAndExpiry(){String prefix="cursor-"+actor;for(int i=0;i<2;i++)catalog.create(actor,prefix+i,Type.HTTP,Visibility.PRIVATE,"cursor"+i);var p=pages().capabilities(actor,Map.of("q",prefix,"limit","1"));String c=p.nextCursor();assertNotNull(c);String tampered=c.substring(0,c.length()-1)+(c.endsWith("a")?"b":"a");assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().capabilities(actor,Map.of("q",prefix,"limit","1","cursor",tampered))).code);assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().capabilities(pageUser(),Map.of("q",prefix,"limit","1","cursor",c))).code);assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().capabilities(actor,Map.of("q",prefix,"limit","2","cursor",c))).code);assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().capabilities(actor,Map.of("q",prefix+"changed","limit","1","cursor",c))).code);String raw=c.split("\\.")[0];var data=tools.jackson.databind.json.JsonMapper.builder().build().readValue(Base64.getUrlDecoder().decode(raw),Map.class);data.put("expires","2020-01-01T00:00:00Z");String expired=Base64.getUrlEncoder().withoutPadding().encodeToString(encode(data).getBytes(java.nio.charset.StandardCharsets.UTF_8));String signed=expired+"."+vault.fingerprint("page-cursor-v1:"+expired);assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().capabilities(actor,Map.of("q",prefix,"limit","1","cursor",signed))).code);}
 @Test void callPagingRechecksMembershipAndNeverReturnsOriginals(){String app=KeyVault.id("app"),collab=pageUser(),foreign=pageUser();db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,?)",app,actor,"paging calls");db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",app,collab);String session="a".repeat(64);for(int i=0;i<3;i++)db.update("INSERT INTO call_record(call_id,producer_id,app_id,capability_id,interface_id,source,session_key,started_at,status,http_status,metadata_json,encrypted_body,capture_state,usage_json) VALUES(?,'test',?,?,?,'FORMAL',?,'2026-01-01 00:00:00.123456','SUCCESS',200,?,?,'COMPLETE',?)",KeyVault.id("call"),app,cap,"interface-test",session,"{\"revisionId\":\"rev-test\",\"private\":\"do-not-return\"}","do-not-return-encrypted","{\"inputTokens\":1}");var q=new HashMap<String,String>(Map.of("applicationId",app,"sessionKey",session,"status","SUCCESS","limit","1","startedFrom","2026-01-01T00:00:00Z","startedBefore","2026-01-02T00:00:00Z"));var first=pages().calls(collab,q);assertEquals(1,first.items().size());assertTrue(first.hasMore());assertEquals("rev-test",first.items().getFirst().get("revisionId"));assertFalse(encode(first).contains("do-not-return"));assertTrue(pages().calls(foreign,q).items().isEmpty());q.put("cursor",first.nextCursor());db.update("DELETE FROM application_member WHERE app_id=? AND user_id=?",app,collab);assertTrue(pages().calls(collab,q).items().isEmpty());assertFalse(pages().calls(actor,Map.of("applicationId",app)).items().isEmpty());db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",collab);assertEquals(403,assertThrows(ApiException.class,()->pages().calls(collab,q)).status);}
 @Test void upstreamPagingMasksCredentialsAndCapabilityVisibilityIsCurrent(){String user=pageUser(),prefix="visible-"+actor;for(int i=0;i<2;i++){String id=(String)catalog.create(actor,prefix+i,Type.HTTP,Visibility.PLATFORM,"visible"+i).get("capabilityId");db.update("UPDATE capability SET active_revision_id='fixture',status='PUBLISHED' WHERE id=?",id);}var first=pages().capabilities(user,Map.of("q",prefix,"limit","1"));assertTrue(first.hasMore());db.update("UPDATE capability SET visibility='PRIVATE' WHERE name LIKE ?",prefix+"%");assertTrue(pages().capabilities(user,Map.of("q",prefix,"limit","1","cursor",first.nextCursor())).items().isEmpty());catalog.upstream(user,new UpstreamInput(prefix,"localhost",18871,"HTTPS",AuthMode.FIXED_UPSTREAM_CREDENTIAL,"Bearer never-return"),"paging-upstream");var result=pages().upstreams(user,Map.of("q",prefix,"scheme","HTTPS","authMode","FIXED_UPSTREAM_CREDENTIAL"));assertEquals(1,result.items().size());assertFalse(encode(result).contains("never-return"));assertTrue(pages().upstreams(pageUser(),Map.of("q",prefix)).items().isEmpty());}
 @Test void invalidPagingAndFilterCombinationsAreRejected(){for(var q:List.of(Map.of("limit","0"),Map.of("limit","101"),Map.of("unknown","x"),Map.of("type","UNKNOWN")))assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().capabilities(actor,q)).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().calls(actor,Map.of("sessionKey","a".repeat(64)))).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().calls(actor,Map.of("startedFrom","2026-01-02T00:00:00Z","startedBefore","2026-01-01T00:00:00Z"))).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().calls(actor,Map.of("startedFrom","not-a-time"))).code);}


 String pageApp(String owner,String name){String id=KeyVault.id("app");db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,?)",id,owner,name);return id;}
 @Test void applicationPagesRecheckCollaboratorsAndMaskKey(){String owner=pageUser(),collab=pageUser(),app=pageApp(owner,"app-page-"+actor),other=pageApp(owner,"app-page-"+actor);for(String id:List.of(app,other))db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",id,collab);var q=new HashMap<String,String>(Map.of("q","app-page-"+actor,"limit","1"));var first=pages().applications(collab,q);assertEquals(1,first.items().size());assertTrue(first.hasMore());assertEquals(false,first.items().getFirst().get("hasActiveCredential"));assertFalse(encode(first).contains("credential_id"));assertEquals(2,pages().applications(owner,Map.of("q","app-page-"+actor)).items().size());assertTrue(pages().applications(pageUser(),q).items().isEmpty());db.update("DELETE FROM application_member WHERE user_id=?",collab);q.put("cursor",first.nextCursor());assertTrue(pages().applications(collab,q).items().isEmpty());}
 @Test void revisionPagingIsOwnerOnlyAndResourceBoundWithoutSnapshot(){String owner=pageUser();db.update("UPDATE capability SET owner_id=? WHERE id=?",owner,cap);for(int i=1;i<=3;i++)db.update("INSERT INTO capability_revision(id,capability_id,number,snapshot_json,created_at) VALUES(?,?,?,?,'2026-01-01 00:00:00.123456')",KeyVault.id("rev"),cap,i,"{\"secret\":\"never-expose\"}");var first=pages().revisions(owner,cap,Map.of("limit","1"));assertTrue(first.hasMore());assertFalse(encode(first).contains("never-expose"));assertEquals(3,pages().revisions(actor,cap,Map.of()).items().size());assertEquals(404,assertThrows(ApiException.class,()->pages().revisions(pageUser(),cap,Map.of())).status);String other=(String)catalog.create(actor,"other-page",Type.HTTP,Visibility.PRIVATE,"other-page").get("capabilityId");assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().revisions(actor,other,Map.of("limit","1","cursor",pages().revisions(actor,cap,Map.of("limit","1")).nextCursor()))).code);db.update("UPDATE capability SET owner_id=? WHERE id=?",pageUser(),cap);assertEquals(404,assertThrows(ApiException.class,()->pages().revisions(owner,cap,Map.of("limit","1","cursor",first.nextCursor()))).status);}
 @Test void grantPagesAllowBothOwnersButNotPlatformBrowsing(){String owner=pageUser(),appOwner=pageUser(),collab=pageUser(),app=pageApp(appOwner,"grant page");db.update("UPDATE capability SET owner_id=?,status='PUBLISHED',active_revision_id='sample' WHERE id=?",owner,cap);db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",app,collab);String id=KeyVault.id("grant");db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,'ACTIVE')",id,app,cap,"[\"interface-a\"]");var q=Map.of("applicationId",app,"capabilityId",cap,"state","ACTIVE");for(String user:List.of(owner,appOwner,collab,actor)){var page=pages().grants(user,q);assertEquals(1,page.items().size());assertEquals(List.of("interface-a"),page.items().getFirst().get("interfaceIds"));}assertTrue(pages().grants(pageUser(),q).items().isEmpty());db.update("DELETE FROM application_member WHERE app_id=?",app);assertTrue(pages().grants(collab,q).items().isEmpty());}
 @Test void operationPagesKeepApplicationAndCapabilityScopesSeparate(){String owner=pageUser(),capOwner=pageUser(),collab=pageUser(),app=pageApp(owner,"op page");db.update("UPDATE capability SET owner_id=? WHERE id=?",capOwner,cap);db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",app,collab);for(int i=0;i<2;i++){String id=KeyVault.id("operation");db.update("INSERT INTO operation(id,app_id,actor_id,kind,idempotency_key,request_digest,state,retire_at) VALUES(?,?,?,'KEY_CHANGE',?,?,'RETRY_WAIT','2026-01-01 00:01:00')",id,app,owner,"fixture-"+i,"f".repeat(64));db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,encrypted_context) VALUES(?,?,?,'RELEASE','BLOCKED','never-return-context')",KeyVault.id("release"),cap,capOwner);}var q=Map.of("applicationId",app,"limit","1","state","RETRY_WAIT");var first=pages().operations(collab,q);assertTrue(first.hasMore());assertEquals("2026-01-01T00:01:00Z",first.items().getFirst().get("retireAt"));assertTrue(pages().operations(capOwner,q).items().isEmpty());var jobs=pages().capabilityOperations(capOwner,Map.of("capabilityId",cap,"state","BLOCKED","limit","1"));assertTrue(jobs.hasMore());assertFalse(encode(jobs).contains("never-return-context"));assertTrue(pages().capabilityOperations(collab,Map.of("capabilityId",cap)).items().isEmpty());db.update("DELETE FROM application_member WHERE app_id=?",app);assertTrue(pages().operations(collab,Map.of("applicationId",app,"limit","1","state","RETRY_WAIT","cursor",first.nextCursor())).items().isEmpty());assertEquals(2,pages().operations(actor,Map.of("applicationId",app)).items().size());}
 @Test void applicationGrantPageProjectsOnlyItsExactActiveInterfaceWithoutExposingTheSnapshot(){
  String owner=pageUser(),app=pageApp(owner,"scope labels"),activePath="/live-"+cap;
  var live=catalog.createRevision(actor,cap,version(),"live",inputs(activePath));
  String iface=((Snapshot)live.get("configuration")).interfaces().getFirst().interfaceId();
  completePublication(revisionId(live));
  catalog.createRevision(actor,cap,version(),"draft",inputs("/not-live-"+cap));
  String stale="interface-old";
  db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,'ACTIVE')",KeyVault.id("grant"),app,cap,encode(List.of(iface,stale)));
  var filter=Map.of("applicationId",app,"capabilityId",cap);
  var row=pages().grants(owner,filter).items().getFirst();
  assertEquals(List.of(iface,stale),row.get("interfaceIds"));
  assertEquals(List.of(Map.of("interfaceId",iface,"key","entry","path",activePath,"protocol","HTTP")),row.get("interfaceScopes"));
  assertFalse(row.containsKey("_scope_snapshot"));
  assertTrue(pages().grants(pageUser(),filter).items().isEmpty());
  db.update("UPDATE capability SET active_revision_id=NULL WHERE id=?",cap);
  assertFalse(pages().grants(owner,filter).items().getFirst().containsKey("interfaceScopes"));
 }
 @Test void newPageFiltersRejectUnknownAndCrossResourceCursor(){String app=pageApp(actor,"page-invalid-"+actor);pageApp(actor,"page-invalid-"+actor);String cursor=pages().applications(actor,Map.of("q","page-invalid-"+actor,"limit","1")).nextCursor();assertEquals("INVALID_CURSOR",assertThrows(ApiException.class,()->pages().operations(actor,Map.of("limit","1","cursor",cursor))).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().grants(actor,Map.of("applicationId","bad/identifier"))).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().capabilityOperations(actor,Map.of("encrypted_context","x"))).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->pages().revisions(actor,cap,Map.of("capabilityId",cap))).code);}

 @Test void nativeWriterLeaseCoordinatesOwnersAndRejectsStaleRelease(){var guard=new NativeMutationLease(db,catalog.tx);var first=guard.acquire("writer-first");assertEquals("NATIVE_WRITER_BUSY",assertThrows(ApiException.class,()->guard.acquire("writer-second")).code);first.renew();db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=1");try(var second=guard.acquire("writer-second")){assertEquals("NATIVE_WRITER_LEASE_LOST",assertThrows(ApiException.class,first::renew).code);first.close();assertEquals("writer-second",db.queryForObject("SELECT owner_id FROM native_mutation_lease",String.class));}assertNull(db.queryForObject("SELECT owner_id FROM native_mutation_lease",String.class));}
 @Test void pendingSharedIntentKeepsPriorityAfterProcessLeaseExpiry(){String job=KeyVault.id("release");db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state) VALUES(?,?,?,'RELEASE','RETRY_WAIT')",job,cap,actor);db.update("INSERT INTO capability_native_step(job_id,step_key,baseline_digest,desired_digest,encrypted_target,shared_resource,state) VALUES(?,'auth',?,?,'encrypted',true,'APPLIED')",job,"a".repeat(64),"b".repeat(64));var guard=new NativeMutationLease(db,catalog.tx);assertEquals("NATIVE_WRITER_BUSY",assertThrows(ApiException.class,()->guard.acquire("key-operation")).code);try(var own=guard.acquire(job)){own.renew();}db.update("UPDATE capability_job SET state='SUCCEEDED' WHERE id=?",job);try(var other=guard.acquire("key-operation")){other.renew();}}
 @Test void autoEnrollmentChecksCommittedApplicationsAndIgnoresForeignIds(){var adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"","");var gateway=new KubernetesCredentialGateway(adapter.connection,adapter,false,"","","",true,"backend.internal",8080);assertFalse(gateway.registered("unknown-app"));String app=pageApp(actor,"automatic");assertTrue(gateway.registered(app));db.update("UPDATE application SET status='ROTATING_KEY' WHERE id=?",app);assertTrue(gateway.registered(app));db.update("UPDATE application SET status='DISABLED' WHERE id=?",app);assertFalse(gateway.registered(app));assertEquals("GATEWAY_VERIFICATION_UNAVAILABLE",assertThrows(ApiException.class,()->gateway.reconcileAndVerify(app,"new",null,false)).code);}
 @Test void capabilityGrantsRemainEffectiveDuringKeyHandover(){String app=pageApp(actor,"handover grant");db.update("UPDATE application SET status='ROTATING_KEY' WHERE id=?",app);db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,'ACTIVE')",KeyVault.id("grant"),app,cap,"[\"interface-one\"]");var adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"","");assertEquals(1,adapter.grants(Map.of("capability_id",cap)).size());db.update("UPDATE application SET status='DISABLED' WHERE id=?",app);assertTrue(adapter.grants(Map.of("capability_id",cap)).isEmpty());}

 @Test void observationReusesLivePermissionsAndSeparatesActiveFromMissingFinals(){
  String app=pageApp(actor,"observation"),other=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");
  String sql="INSERT INTO call_record(call_id,producer_id,app_id,interface_id,source,started_at,status,capture_state,metadata_json) VALUES(?,'observation-test',?,'entry','FORMAL','2020-01-01 00:01:00',?,?, '{}')";
  db.update(sql,KeyVault.id("call"),app,"SUCCEEDED","COMPLETE");db.update(sql,KeyVault.id("call"),app,"UPSTREAM_ERROR","PARTIAL");db.update(sql,KeyVault.id("call"),app,"IN_PROGRESS","MISSING");
  var service=new CallObservation(db,new ResourceAccess(db));var from=java.time.Instant.parse("2020-01-01T00:00:00Z");var before=from.plusSeconds(3600);
  var data=service.summary(actor,app,from,before);assertEquals(3,data.get("startedCount"));assertEquals(2,data.get("terminalCount"));assertEquals(1,data.get("terminalIncompleteCaptureCount"));assertEquals(false,data.get("truncated"));assertFalse(data.containsKey("metadata"));
  assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->service.summary(other,app,from,before)).code);db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",app,other);assertEquals(3,service.summary(other,app,from,before).get("startedCount"));
  db.update("DELETE FROM application_member WHERE app_id=? AND user_id=?",app,other);assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->service.summary(other,app,from,before)).code);assertEquals("APPLICATION_REQUIRED",assertThrows(ApiException.class,()->service.summary(other,null,from,before)).code);
  assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->service.summary(actor,app,from,from.plusSeconds(86401))).code);assertEquals("INVALID_QUERY",assertThrows(ApiException.class,()->service.summary(actor,app,from,null)).code);
 }
 @Test void observationCeilingIsExplicitAndTimeRangeIsHalfOpen(){
  String app=pageApp(actor,"observation bounded");var from=java.time.Instant.parse("2020-02-01T00:00:00Z");var before=from.plusSeconds(3600);String prefix=KeyVault.id("call");
  var batch=new ArrayList<Object[]>();for(int i=0;i<10001;i++)batch.add(new Object[]{prefix+"_"+i,app});
  db.batchUpdate("INSERT INTO call_record(call_id,producer_id,app_id,interface_id,source,started_at,status,capture_state,metadata_json) VALUES(?,'observation-test',?,'entry','FORMAL','2020-02-01 00:01:00','SUCCEEDED','COMPLETE','{}')",batch);
  var service=new CallObservation(db,new ResourceAccess(db));var result=service.summary(actor,app,from,before);assertEquals(10000,result.get("startedCount"));assertEquals(true,result.get("truncated"));assertEquals(false,result.get("completeRange"));assertEquals(0,service.summary(actor,app,before,before.plusSeconds(60)).get("startedCount"));
 }
 String aiUp(String credential,String scheme){return (String)catalog.upstream(actor,new UpstreamInput("AI","localhost",18871,scheme,AuthMode.FIXED_UPSTREAM_CREDENTIAL,credential),KeyVault.id("idem")).get("upstreamId");}
 List<InterfaceInput> aiInputs(String first,String second){return List.of(new InterfaceInput("chat","/ai-"+cap+"/v1/chat/completions",CapturePlans.Protocol.MODEL,null,null,new Probe("POST","{\"model\":\"logical\",\"messages\":[]}",200,true),new AiRouting("logical",List.of(new AiDeployment("a",first,"/v1/chat/completions","deployment-a",40),new AiDeployment("b",second,"/v1/chat/completions","deployment-b",60)))));}
 @Test void aiPoolIsFrozenAndRequiresOwnedCompatibleUpstreams(){
  String a=aiUp("Bearer synthetic-ai-a","HTTP"),b=aiUp("Bearer synthetic-ai-b","HTTP");
  assertEquals("INVALID_CAPABILITY_CONFIG",assertThrows(ApiException.class,()->catalog.createRevision(actor,cap,1,"wrong-type",aiInputs(a,b))).code);
  db.update("UPDATE capability SET type='MODEL' WHERE id=?",cap);
  assertThrows(ApiException.class,()->catalog.createRevision(actor,cap,1,"mixed-protocol",aiInputs(a,aiUp("Bearer synthetic-https","HTTPS"))));
  assertThrows(ApiException.class,()->catalog.createRevision(actor,cap,1,"missing-token",aiInputs(a,up)));
  String foreign=pageUser();db.update("UPDATE upstream SET owner_id=? WHERE id=?",foreign,b);db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor);
  assertEquals(404,assertThrows(ApiException.class,()->catalog.createRevision(actor,cap,1,"foreign",aiInputs(a,b))).status);
  db.update("UPDATE platform_user SET role='PLATFORM_ADMIN' WHERE id=?",actor);
  var r=catalog.createRevision(actor,cap,1,"ai-pool",aiInputs(a,b));String id=(String)r.get("revisionId");
  assertEquals(r,catalog.createRevision(actor,cap,1,"ai-pool",aiInputs(a,b)));
  var frozen=catalog.validateRevision(actor,cap,id,1);assertFalse(encode(frozen).contains("synthetic-ai"));
  assertEquals("REVISION_FROZEN",assertThrows(ApiException.class,()->catalog.updateRevision(actor,cap,id,2,aiInputs(a,b))).code);
 }
 @Test void nativeAiTranslationSeparatesSameAddressDeploymentsAndEveryPreflight(){
  String a=aiUp("Bearer synthetic-ai-a","HTTP"),b=aiUp("Bearer synthetic-ai-b","HTTP");db.update("UPDATE capability SET type='MODEL' WHERE id=?",cap);
  var revision=catalog.createRevision(actor,cap,1,"ai-pool",aiInputs(a,b));var snapshot=(Snapshot)revision.get("configuration");var i=snapshot.interfaces().getFirst();
  var adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"","");var pool=new AiPoolNative(adapter);var job=Map.<String,Object>of("capability_id",cap,"revision_id",revision.get("revisionId"),"id","synthetic-job");
  var registries=new ArrayList<Object>();pool.registries(job,i,registries);assertEquals(2,registries.size());assertNotEquals(adapter.map(registries.get(0)).get("name"),adapter.map(registries.get(1)).get("name"));assertEquals(adapter.map(registries.get(0)).get("domain"),adapter.map(registries.get(1)).get("domain"));
  var route=adapter.route(job,i,false);var annotations=adapter.map(adapter.map(route.get("metadata")).get("annotations"));assertTrue(annotations.get("higress.io/destination").toString().startsWith("40% "));assertFalse(encode(route).contains("synthetic-ai"));
  var probes=adapter.preflightInterfaces(snapshot);assertEquals(2,probes.size());assertNotEquals(adapter.hiddenPath(job,probes.get(0)),adapter.hiddenPath(job,probes.get(1)));assertTrue(probes.stream().allMatch(p->adapter.hiddenPath(job,p).endsWith("/v1/chat/completions")&&p.aiRouting().deployments().getFirst().weight()==100));
  var other=new LinkedHashMap<>(job);other.put("revision_id","next-revision");assertNotEquals(pool.service(job,i,i.aiRouting().deployments().getFirst()),pool.service(other,i,i.aiRouting().deployments().getFirst()));
 }
 @Test void aiProviderIntentIsEncryptedAndCompensatesWithoutDeletingOldRevision(){
  var r=approved();var op=catalog.release(actor,cap,(String)r.get("revisionId"),2,"release",true,false);var job=db.queryForMap("SELECT * FROM capability_job WHERE id=?",op.get("operationId"));
  String a=aiUp("Bearer synthetic-ai-a","HTTP"),b=aiUp("Bearer synthetic-ai-b","HTTP");var input=aiInputs(a,b).getFirst();var i=new Interface("ai-interface",input.key(),input.path(),input.protocol(),null,null,input.probe(),input.aiRouting());
  class Native extends CapabilityNativeAdapter {
   Map<String,Map<String,Object>> resources=new HashMap<>();int writes;
   Native(){super(CapabilityDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),false,"","");aiProxyPluginUrl="http://synthetic-plugin/ai-proxy/2.0.3/plugin.wasm";}
   @Override Map<String,Object> request(String path,String method,Object body){if(method.equals("GET"))return resources.get(path);writes++;if(method.equals("DELETE")){resources.remove(path);return Map.of();}var value=copy(map(body));var meta=map(value.get("metadata"));meta.put("uid","synthetic-uid-"+writes);meta.put("resourceVersion","1");resources.put(method.equals("POST")?path+"/"+meta.get("name"):path,value);return value;}
  }
  var api=new Native();var pool=new AiPoolNative(api);String path=api.wasm+pool.plugin(job,i);api.resources.put(api.wasm+"old-revision",Map.of("retained",true));pool.prepare(job,i,()->{});assertEquals(1,api.writes);
  String intent=db.queryForObject("SELECT encrypted_target FROM capability_native_step WHERE job_id=?",String.class,job.get("id"));assertFalse(intent.contains("synthetic-ai"));
  var rules=(List<?>)api.map(api.resources.get(path).get("spec")).get("matchRules");assertEquals(2,rules.size());assertTrue(encode(rules).contains("deployment-a"));assertTrue(encode(rules).contains("synthetic-ai-b"));
  pool.prepare(job,i,()->{});assertEquals(1,api.writes);api.rollback(job,()->{});assertNull(api.resources.get(path));assertTrue(api.resources.containsKey(api.wasm+"old-revision"));
 }

 @Test void unusedAiProvidersRetireOnlyAfterLastRouteAndCompensate(){
  db.update("UPDATE capability SET type='MODEL' WHERE id=?",cap);
  var r=catalog.createRevision(actor,cap,1,"retirement",aiInputs(aiUp("Bearer synthetic-a","HTTP"),aiUp("Bearer synthetic-b","HTTP")));
  var i=((Snapshot)r.get("configuration")).interfaces().getFirst();
  class Native extends CapabilityNativeAdapter {
   Map<String,Map<String,Object>> resources=new HashMap<>();int writes;
   Native(){super(CapabilityDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),false,"","");aiProxyPluginUrl="http://synthetic-plugin/ai-proxy/2.0.3/plugin.wasm";}
   @Override Map<String,Object> request(String path,String method,Object body){if(method.equals("GET"))return resources.get(path);writes++;if(method.equals("DELETE")){resources.remove(path);return Map.of();}var value=copy(map(body));var meta=map(value.get("metadata"));if(method.equals("POST"))meta.put("uid","synthetic-"+writes);else assertEquals(uid(resources.get(path)),meta.get("uid"));meta.put("resourceVersion",Integer.toString(writes));resources.put(method.equals("POST")?path+"/"+meta.get("name"):path,value);return value;}
  }
  var api=new Native();var pool=new AiPoolNative(api);var job=Map.<String,Object>of("id",KeyVault.id("job"),"capability_id",cap,"revision_id",r.get("revisionId"));
  pool.prepare(job,i,()->{});String path=api.wasm+pool.plugin(job,i);
  var sources=new ArrayList<Object>();pool.registries(job,i,sources);sources.add(Map.of("name","foreign","type","dns","domain","foreign.example","port",80));
  api.resources.put(api.bridge,api.copy(Map.of("metadata",Map.of("name","default","uid","bridge","resourceVersion","1"),"spec",Map.of("registries",sources))));
  var cleanup=new HashMap<>(job);cleanup.put("id",KeyVault.id("job"));
  pool.retireUnused(cleanup,List.of(api.route(job,i,false)),()->{});assertNotNull(api.resources.get(path));
  pool.retireUnused(cleanup,List.of(),()->{});assertNull(api.resources.get(path));
  assertEquals(List.of(Map.of("name","foreign","type","dns","domain","foreign.example","port",80)),api.map(api.resources.get(api.bridge).get("spec")).get("registries"));
  api.rollback(cleanup,()->{});assertNotNull(api.resources.get(path));assertEquals(sources,api.map(api.resources.get(api.bridge).get("spec")).get("registries"));
 }

}
