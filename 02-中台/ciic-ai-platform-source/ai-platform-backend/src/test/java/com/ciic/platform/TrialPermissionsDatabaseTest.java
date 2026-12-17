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
class TrialPermissionsDatabaseTest {
    JdbcTemplate db;CapabilityCatalog catalog;TrialPermissions trials;
    String owner,user,other,admin,cap,iface,revision;
    @BeforeEach void setup(){
        String url=System.getenv("CAPTURE_TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))throw new IllegalArgumentException("Disposable SQL required");
        var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();db=new JdbcTemplate(ds);
        catalog=new CapabilityCatalog(db,new KeyVault("a".repeat(64),"b".repeat(64)),new ResourceAccess(db),new DataSourceTransactionManager(ds));trials=new TrialPermissions(catalog,db);
        owner=user("USER");user=user("USER");other=user("USER");admin=user("PLATFORM_ADMIN");
        var up=catalog.upstream(owner,new UpstreamInput("sample","localhost",18871,"HTTP",AuthMode.PASS_THROUGH,null),"up");
        cap=(String)catalog.create(owner,"trial",Type.HTTP,Visibility.PLATFORM,"cap").get("capabilityId");
        var r=catalog.createRevision(owner,cap,1,"rev",List.of(new InterfaceInput("entry","/"+cap,CapturePlans.Protocol.HTTP,(String)up.get("upstreamId"),"/echo",new Probe("POST","{}",200,true))));
        revision=(String)r.get("revisionId");iface=((Snapshot)r.get("configuration")).interfaces().getFirst().interfaceId();
        catalog.validateRevision(owner,cap,revision,1);
        // SQL publication fixture; no native route is created or accepted by this test.
        db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",revision,cap);
    }
    String user(String role){String id=KeyVault.id("user");db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,?)",id,id,"no-login",role);return id;}
    String error(Runnable r){return assertThrows(ApiException.class,r::run).code;}
    void enable(boolean effect,int max){trials.configure(owner,cap,iface,((Number)catalog.get(owner,cap).get("version")).longValue(),new TrialPermissions.PolicyInput(true,effect,60,max));}
    String issue(String idem){return (String)trials.issue(user,cap,iface,idem).get("permissionId");}

    @Test void defaultClosedOwnerVersionAndBoundsEnforcedWithoutFormalMutation(){
        assertEquals(false,trials.policy(user,cap,iface).get("enabled"));assertEquals("TRIAL_DISABLED",error(()->issue("none")));
        assertEquals("NOT_FOUND",error(()->trials.configure(user,cap,iface,2,new TrialPermissions.PolicyInput(true,false,60,100))));
        assertEquals("VERSION_CONFLICT",error(()->trials.configure(owner,cap,iface,1,new TrialPermissions.PolicyInput(true,false,60,100))));
        assertEquals("INVALID_TRIAL_POLICY",error(()->trials.configure(owner,cap,iface,2,new TrialPermissions.PolicyInput(true,false,301,100))));
        enable(false,100);assertEquals(3L,catalog.get(owner,cap).get("version"));
        assertEquals("PASS_THROUGH",db.queryForObject("SELECT auth_mode FROM upstream WHERE id=(SELECT upstream_id FROM (SELECT JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.interfaces[0].upstreamId')) upstream_id FROM capability_revision WHERE id=?) x)",String.class,revision));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=?",Integer.class,cap));
    }
    @Test void idempotencyDoesNotRenewAndScopeConflictsAreRejected(){
        enable(false,100);var p=trials.issue(user,cap,iface,"same");assertEquals(p,trials.issue(user,cap,iface,"same"));
        assertEquals("IDEMPOTENCY_CONFLICT",error(()->trials.issue(user,cap,"other-interface","same")));
        String id=(String)p.get("permissionId");trials.consume(user,id,100,false);assertEquals("CONSUMED",trials.issue(user,cap,iface,"same").get("state"));
        assertEquals("TRIAL_PERMISSION_USED",error(()->trials.consume(user,id,1,false)));
    }
    @Test void trustedIdentityAndAdminReadNeverAllowBorrowedInvocation(){
        enable(false,100);String id=issue("permit");assertEquals("NOT_FOUND",error(()->trials.get(owner,id)));assertEquals("NOT_FOUND",error(()->trials.get(other,id)));
        assertEquals(user,trials.get(admin,id).get("userId"));assertEquals("NOT_FOUND",error(()->trials.consume(admin,id,1,false)));
        var admitted=trials.consume(user,id,1,false);assertEquals(user,admitted.userId());assertEquals(revision,admitted.revisionId());assertEquals(iface,admitted.interfaceId());
    }
    @Test void sizeAndPerCallSideEffectAcknowledgementMustPassBeforeConsumption(){
        enable(true,100);String id=issue("permit");assertEquals("TRIAL_REQUEST_TOO_LARGE",error(()->trials.consume(user,id,101,true)));
        assertEquals("TRIAL_EFFECT_ACK_REQUIRED",error(()->trials.consume(user,id,100,false)));assertEquals("ISSUED",trials.get(user,id).get("state"));
        assertEquals(id,trials.consume(user,id,100,true).permissionId());
    }
    @Test void databaseDeadlineAndRevocationSurviveServiceRecreation(){
        enable(false,100);String expired=issue("expires"),revoked=issue("revoke");
        db.update("UPDATE trial_permission SET expires_at=UTC_TIMESTAMP(3) WHERE id=?",expired);
        trials=new TrialPermissions(catalog,db);assertEquals("EXPIRED",trials.get(user,expired).get("state"));assertEquals("TRIAL_PERMISSION_EXPIRED",error(()->trials.consume(user,expired,1,false)));
        trials.revoke(user,revoked);assertEquals("REVOKED",trials.revoke(user,revoked).get("state"));assertEquals("TRIAL_PERMISSION_USED",error(()->trials.consume(user,revoked,1,false)));
    }
    @Test void releasePolicyChangesAndUnpublishReauthorizeEveryAdmission(){
        enable(false,100);String stale=issue("stale");enable(false,100);assertEquals("TRIAL_PERMISSION_STALE",error(()->trials.consume(user,stale,1,false)));
        String disabled=issue("disabled");trials.configure(owner,cap,iface,4,new TrialPermissions.PolicyInput(false,false,60,100));assertEquals("TRIAL_DISABLED",error(()->trials.consume(user,disabled,1,false)));
        enable(false,100);String moved=issue("moved");db.update("UPDATE capability SET active_revision_id=NULL,status='DRAFT' WHERE id=?",cap);assertEquals("NOT_FOUND",error(()->trials.consume(user,moved,1,false)));
        db.update("UPDATE capability SET active_revision_id=?,status='PUBLISHED' WHERE id=?",revision,cap);
        db.update("UPDATE interface_trial_policy SET revision_id='changed' WHERE interface_id=?",iface);assertEquals("TRIAL_DISABLED",error(()->trials.consume(user,moved,1,false)));
    }
    @Test void visibilityLossOrDisabledUserBlocksAdmissionButOwnerMayRevokeOwnPermit(){
        enable(false,100);String id=issue("permit");catalog.updateMetadata(owner,cap,3,"trial",Visibility.PRIVATE);
        assertEquals("NOT_FOUND",error(()->trials.consume(user,id,1,false)));assertEquals("REVOKED",trials.revoke(user,id).get("state"));
        catalog.updateMetadata(owner,cap,4,"trial",Visibility.PLATFORM);String next=issue("disabled");db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",user);
        assertEquals("FORBIDDEN",error(()->trials.consume(user,next,1,false)));
    }
    @Test void outstandingLimitIsPerUserAndDoesNotResetOnReplay(){
        enable(false,100);String first=issue("one");issue("two");issue("three");assertEquals("TRIAL_PERMISSION_LIMIT",error(()->issue("four")));
        assertEquals(first,issue("one"));trials.revoke(user,first);assertNotNull(issue("four"));assertNotNull(trials.issue(other,cap,iface,"other"));
    }
    @Test void concurrentConsumptionHasExactlyOneWinner()throws Exception{
        enable(false,100);String id=issue("permit");
        try(var pool=Executors.newFixedThreadPool(2)){
            var gate=new CountDownLatch(1);var futures=new ArrayList<Future<Boolean>>();
            for(int n=0;n<2;n++)futures.add(pool.submit(()->{gate.await();try{trials.consume(user,id,1,false);return true;}catch(ApiException e){assertEquals("TRIAL_PERMISSION_USED",e.code);return false;}}));
            gate.countDown();int won=0;for(var f:futures)if(f.get(10,TimeUnit.SECONDS))won++;assertEquals(1,won);
        }
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE resource_id=? AND action='trial.permission.consume'",Integer.class,id));
    }
}
