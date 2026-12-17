package com.ciic.platform;

import java.util.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.flywaydb.core.Flyway;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class TrialCallDatabaseTest {
    JdbcTemplate db;CapabilityCatalog catalog;TrialPermissions trials;CallRecordService records;CallContents contents;PagedQueries pages;UsagePricing pricing;
    String provider,user,other,admin,cap,iface,app;
    TrialPermissions.Admission admission;
    @BeforeEach void setup(){
        String url=System.getenv("CAPTURE_TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");
        var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();db=new JdbcTemplate(ds);
        var vault=new KeyVault("a".repeat(64),"b".repeat(64));var access=new ResourceAccess(db);
        catalog=new CapabilityCatalog(db,vault,access,new DataSourceTransactionManager(ds));trials=new TrialPermissions(catalog,db);
        contents=new CallContents(db,new SqlCallContentStore(db,vault));records=new CallRecordService(db,vault,contents);pages=new PagedQueries(db,vault,access);pricing=new UsagePricing(catalog);
        provider=user("USER");user=user("USER");other=user("USER");admin=user("PLATFORM_ADMIN");
        app=KeyVault.id("app");db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'formal sample')",app,provider);db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",app,user);
        String up=(String)catalog.upstream(provider,new UpstreamInput("local","localhost",18871,"HTTP",AuthMode.PASS_THROUGH,null),"up").get("upstreamId");
        cap=(String)catalog.create(provider,"trial",Type.HTTP,Visibility.PLATFORM,"cap").get("capabilityId");
        var r=catalog.createRevision(provider,cap,1,"rev",List.of(new InterfaceInput("entry","/"+cap,CapturePlans.Protocol.HTTP,up,"/echo",new Probe("POST","{}",200,true))));
        String rev=(String)r.get("revisionId");iface=((Snapshot)r.get("configuration")).interfaces().getFirst().interfaceId();catalog.validateRevision(provider,cap,rev,1);
        db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",rev,cap);
        trials.configure(provider,cap,iface,2,new TrialPermissions.PolicyInput(true,false,60,1048576));admission=admit(user);
    }
    String user(String role){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,?)",id,id,"no-login",role);return id;}
    TrialPermissions.Admission admit(String actor){String p=(String)trials.issue(actor,cap,iface,KeyVault.id("idem")).get("permissionId");return trials.consume(actor,p,1,false);}
    CallController.Event event(String type,String identity,String source,String application,Integer schema,String status,Map<String,Object> usage,Map<String,Object> metadata,CallContents.Part part,List<CallContents.Manifest> manifest){
        return new CallController.Event(KeyVault.id("event"),admission.callId(),type,application,cap,iface,source,identity,"trial-session",null,admission.startedAt(),status,"FINAL".equals(type)?200:null,usage,metadata,null,"FINAL".equals(type)?(manifest==null?"MISSING":"COMPLETE"):null,schema,part,manifest,"FULL_ORIGINAL");
    }
    CallController.Event event(String type,String status){return event(type,user,"TRIAL",null,4,status,null,Map.of("revisionId",admission.revisionId()),null,null);}
    Map<String,Object> ingest(CallController.Event e){return catalog.tx.execute(s->records.ingest(e));}
    String error(Runnable call){return assertThrows(ApiException.class,call::run).code;}
    Map<String,Object> measured(){return Map.of("state","MEASURED","protocol","OPENAI_CHAT_V1","extractorVersion",1,"inputTokens",7,"outputTokens",3,"totalTokens",10);}
    CallController.Event usage(Map<String,Object> fact){return event("USAGE",user,"TRIAL",null,5,null,fact,Map.of("revisionId",admission.revisionId()),null,null);}

    @Test void transportSummaryIsVisibleBeforeCaptureAndRejoinsTheSameCall() {
        TrialCallBindings.recordAdmission(catalog,admission,"trial-session");
        assertEquals("IN_PROGRESS",records.detail(user,admission.callId()).get("status"));
        TrialCallBindings.recordOutcome(db,admission.callId(),new TrialGatewayTransport.Outcome("SUCCEEDED",200,17));
        var summary=records.detail(user,admission.callId());
        assertEquals("SUCCEEDED",summary.get("status"));
        assertEquals("MISSING",summary.get("captureState"));
        assertEquals(200,summary.get("httpStatus"));
        assertEquals("NOT_FOUND",error(()->records.detail(other,admission.callId())));
        var start=event("START",null);
        assertTrue(Boolean.TRUE.equals(ingest(start).get("persisted")));
        assertTrue(Boolean.TRUE.equals(ingest(start).get("duplicate")));
        ingest(event("FINAL","SUCCEEDED"));
        ingest(usage(measured()));
        assertEquals("local-review",db.queryForObject("SELECT producer_id FROM call_record WHERE call_id=?",String.class,admission.callId()));
        assertTrue(records.detail(user,admission.callId()).get("usage").toString().contains("MEASURED"));
    }

    @Test void existingTransportOutcomeRecoversSummaryWithoutInventingBodyOrUsage() {
        db.update("UPDATE trial_call_binding SET transport_state='SUCCEEDED',transport_http_status=200 WHERE call_id=?",admission.callId());
        TrialCallBindings.recoverMissingSummaries(db);
        TrialCallBindings.recoverMissingSummaries(db);
        var summary=records.detail(user,admission.callId());
        assertEquals("SUCCEEDED",summary.get("status"));
        assertEquals("MISSING",summary.get("captureState"));
        assertNull(summary.get("finishedAt"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM call_record WHERE call_id=?",Integer.class,admission.callId()));
    }

    @Test void bindingComesFromConsumedPermissionAndIsNotReusable(){
        var b=db.queryForMap("SELECT * FROM trial_call_binding WHERE call_id=?",admission.callId());assertEquals(user,b.get("user_id"));assertEquals(admission.permissionId(),b.get("permission_id"));
        assertEquals("TRIAL_PERMISSION_USED",error(()->trials.consume(user,admission.permissionId(),1,false)));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM trial_call_binding WHERE permission_id=?",Integer.class,admission.permissionId()));
    }
    @Test void fabricatedOrReclassifiedIdentityAndRevisionRejectedBeforeEventReservation(){
        for(var e:List.of(event("START",other,"TRIAL",null,4,null,null,Map.of("revisionId",admission.revisionId()),null,null),event("START",user,"TRIAL",app,4,null,null,Map.of("revisionId",admission.revisionId()),null,null),event("START",null,"FORMAL",app,4,null,null,Map.of("revisionId",admission.revisionId()),null,null),event("START",user,"TRIAL",null,4,null,null,Map.of("revisionId","forged"),null,null))){
            assertEquals("INVALID_TRIAL_CONTEXT",error(()->ingest(e)));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM call_event WHERE event_id=?",Integer.class,e.eventId()));
        }
        var existing=admission;admission=new TrialPermissions.Admission(KeyVault.id("call"),existing.startedAt(),existing.permissionId(),user,cap,iface,existing.revisionId(),existing.path(),existing.protocol(),existing.maxRequestBytes());
        assertEquals("INVALID_TRIAL_CONTEXT",error(()->ingest(event("START",null))));
    }
    @Test void trialHasNoFormalApplicationAndSuccessfulStatusIsValid(){
        ingest(event("START",null));ingest(event("FINAL","SUCCEEDED"));var d=records.detail(user,admission.callId());assertNull(d.get("applicationId"));assertEquals(user,d.get("userId"));assertEquals("TRIAL",d.get("source"));assertEquals("SUCCEEDED",d.get("status"));
    }
    @Test void trialMetadataAndCostAreVisibleToCallerAndCapabilityProvider(){
        ingest(event("START",null));ingest(event("FINAL","SUCCEEDED"));while(pricing.runOne()){}
        assertEquals("EXCLUDED_TRIAL",((Map<?,?>)((List<?>)pricing.costs(user,admission.callId()).get("items")).getFirst()).get("state"));
        assertEquals(user,records.detail(provider,admission.callId()).get("userId"));
        assertEquals("EXCLUDED_TRIAL",((Map<?,?>)((List<?>)pricing.costs(provider,admission.callId()).get("items")).getFirst()).get("state"));
        assertEquals("NOT_FOUND",error(()->records.detail(other,admission.callId())));assertEquals("NOT_FOUND",error(()->pricing.costs(other,admission.callId())));
        assertTrue(records.list(other).stream().noneMatch(r->admission.callId().equals(r.get("callId"))));assertTrue(pages.calls(other,Map.of("callId",admission.callId(),"source","TRIAL")).items().isEmpty());
        assertEquals(user,records.detail(admin,admission.callId()).get("userId"));assertEquals(1,pages.calls(user,Map.of("callId",admission.callId(),"source","TRIAL")).items().size());
    }
    @Test void fullOriginalBase64AndContentBytesAreIsolatedAndAudited(){
        ingest(event("START",null));byte[] raw=("{\"file\":\""+"A".repeat(70000)+"\",\"business\":\"中文\"}").getBytes(StandardCharsets.UTF_8);var manifests=new ArrayList<CallContents.Manifest>();
        for(int n=0,offset=0;offset<raw.length;n++,offset+=65536){byte[] chunk=Arrays.copyOfRange(raw,offset,Math.min(raw.length,offset+65536));var part=new CallContents.Part("request","BODY","REQUEST_CLIENT","application/json",n,Base64.getEncoder().encodeToString(chunk),CallContents.sha(chunk),false);ingest(event("BODY_PART",user,"TRIAL",null,4,null,null,Map.of("revisionId",admission.revisionId()),part,null));}
        manifests.add(new CallContents.Manifest("request","BODY","REQUEST_CLIENT","application/json",2,(long)raw.length,CallContents.sha(raw)));ingest(event("FINAL",user,"TRIAL",null,4,"SUCCEEDED",null,Map.of("revisionId",admission.revisionId()),null,manifests));
        assertEquals("COMPLETE",records.detail(user,admission.callId()).get("captureState"));assertNotNull(catalog.tx.execute(s->records.body(user,admission.callId())));
        var bytes=new java.io.ByteArrayOutputStream();for(int n=0;n<2;n++){final int sequence=n;var chunk=catalog.tx.execute(s->contents.chunk(user,admission.callId(),"request",sequence));bytes.writeBytes(Base64.getDecoder().decode(chunk.get("dataBase64").toString()));}assertArrayEquals(raw,bytes.toByteArray());
        var providerChunk=catalog.tx.execute(s->contents.chunk(provider,admission.callId(),"request",0));
        assertArrayEquals(Arrays.copyOf(raw,65536),Base64.getDecoder().decode(providerChunk.get("dataBase64").toString()));
        assertEquals("NOT_FOUND",error(()->records.body(other,admission.callId())));assertEquals("NOT_FOUND",error(()->contents.describe(other,admission.callId(),"request")));assertEquals("NOT_FOUND",error(()->contents.chunk(other,admission.callId(),"request",0)));
        var batch=catalog.tx.execute(s->contents.chunks(user,admission.callId(),"request",0,64));
        assertEquals(List.of(0,1),batch.stream().map(chunk->chunk.get("sequence")).toList());
        assertArrayEquals(Arrays.copyOf(raw,65536),Base64.getDecoder().decode(batch.getFirst().get("dataBase64").toString()));
        assertEquals("NOT_FOUND",error(()->contents.chunks(other,admission.callId(),"request",0,64)));
        assertEquals("CHUNK_MISSING",error(()->contents.chunks(user,admission.callId(),"request",2,64)));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE actor_id=? AND resource_id=? AND action IN ('call.body.read','call.content.read')",Integer.class,user,admission.callId()));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE actor_id=? AND resource_id=? AND action='call.content.read'",Integer.class,provider,admission.callId()));
    }
    @Test void lateUsageIsRecordedButNeverChargedAsFormalAndCannotBeReassigned(){
        ingest(event("START",null));ingest(event("FINAL","CANCELLED"));var u=usage(measured());ingest(u);assertEquals(true,ingest(u).get("duplicate"));while(pricing.runOne()){}
        var cost=(Map<?,?>)((List<?>)pricing.costs(user,admission.callId()).get("items")).getFirst();assertEquals("EXCLUDED_TRIAL",cost.get("state"));assertNull(cost.get("amount"));
        assertTrue(records.detail(user,admission.callId()).get("usage").toString().contains("MEASURED"));assertEquals("INVALID_TRIAL_CONTEXT",error(()->ingest(event("USAGE",other,"TRIAL",null,5,null,measured(),Map.of("revisionId",admission.revisionId()),null,null))));
    }
    @Test void queuedCompletionSurvivesExpiryVisibilityLossAndDisabledAccountButReadsDoNot(){
        ingest(event("START",null));db.update("UPDATE trial_permission SET expires_at=UTC_TIMESTAMP(3) WHERE id=?",admission.permissionId());catalog.updateMetadata(provider,cap,3,"hidden",Visibility.PRIVATE);db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",user);
        ingest(event("FINAL","UPSTREAM_ERROR"));ingest(usage(measured()));assertEquals("NOT_FOUND",error(()->records.detail(user,admission.callId())));assertEquals("UPSTREAM_ERROR",records.detail(admin,admission.callId()).get("status"));
    }
    @Test void paginationAndTrialSessionFilteringAreReauthorizedOnEveryPage(){
        ingest(event("START",null));var first=admission;admission=admit(user);ingest(event("START",null));var page=pages.calls(user,Map.of("source","TRIAL","limit","1","capabilityId",cap));assertTrue(page.hasMore());
        String session=db.queryForObject("SELECT session_key FROM call_record WHERE call_id=?",String.class,first.callId());assertEquals(2,pages.calls(user,Map.of("source","TRIAL","sessionKey",session,"capabilityId",cap)).items().size());
        assertEquals("INVALID_QUERY",error(()->pages.calls(user,Map.of("sessionKey",session))));db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",user);
        assertEquals("FORBIDDEN",error(()->pages.calls(user,Map.of("source","TRIAL","limit","1","capabilityId",cap,"cursor",page.nextCursor()))));
    }
    @Test void trialConversationListingGroupsBeforePaginationAndPreservesCallerAccess(){
        ingest(event("START",null));
        admission=admit(user);ingest(event("START",null));
        admission=admit(other);
        ingest(event("START",other,"TRIAL",null,4,null,null,Map.of("revisionId",admission.revisionId()),null,null));
        db.update("UPDATE capability SET type='MODEL' WHERE id=?",cap);
        var scope=Map.of("source","TRIAL","group","trialSessions","capabilityId",cap,"limit","1");
        var first=pages.calls(provider,scope);
        assertTrue(first.hasMore());
        var following=new HashMap<>(scope);following.put("cursor",first.nextCursor());
        var second=pages.calls(provider,following);
        assertFalse(second.hasMore());
        assertEquals(Set.of(1,2),Set.of(((Number)first.items().getFirst().get("sessionCallCount")).intValue(),
                ((Number)second.items().getFirst().get("sessionCallCount")).intValue()));
        assertEquals(user,pages.calls(user,scope).items().getFirst().get("userId"));
        assertEquals(other,pages.calls(other,scope).items().getFirst().get("userId"));
    }
    @Test void formalCallsKeepOwnerCollaboratorAdminAccessAndStrangerDenial(){
        String call=KeyVault.id("call");var e=new CallController.Event(KeyVault.id("event"),call,"START",app,cap,iface,"FORMAL",null,null,null,admission.startedAt(),null,null,null,Map.of(),null,null,4,null,null,"FULL_ORIGINAL");ingest(e);
        for(String actor:List.of(provider,user,admin))assertNotNull(records.detail(actor,call));assertEquals("NOT_FOUND",error(()->records.detail(other,call)));db.update("DELETE FROM application_member WHERE app_id=? AND user_id=?",app,user);assertEquals("NOT_FOUND",error(()->records.detail(user,call)));
    }
    @Test void serviceRecreationCannotChangeBoundStartOrReopenConsumedPermission(){
        ingest(event("START",null));var original=admission;admission=new TrialPermissions.Admission(original.callId(),"2020-01-01T00:00:00Z",original.permissionId(),original.userId(),original.capabilityId(),original.interfaceId(),original.revisionId(),original.path(),original.protocol(),original.maxRequestBytes());assertEquals("INVALID_TRIAL_CONTEXT",error(()->ingest(event("FINAL","SUCCEEDED"))));
        admission=original;trials=new TrialPermissions(catalog,db);assertEquals("TRIAL_PERMISSION_USED",error(()->trials.consume(user,admission.permissionId(),1,false)));ingest(event("FINAL","SUCCEEDED"));
    }
}
