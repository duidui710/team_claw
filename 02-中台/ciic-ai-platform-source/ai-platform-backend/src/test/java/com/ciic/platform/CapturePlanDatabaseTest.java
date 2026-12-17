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
class CapturePlanDatabaseTest {
    JdbcTemplate db; DriverManagerDataSource source; CapturePlanStore store;
    String actor="user_"+UUID.randomUUID();
    List<CapturePlans.Binding> routes=List.of(new CapturePlans.Binding("model_1","/model",CapturePlans.Protocol.MODEL));
    @BeforeEach void setup() {
        String url=System.getenv("CAPTURE_TEST_DB_URL");
        if(url==null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:13307/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"))
            throw new IllegalArgumentException("Disposable database required");
        source=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        db=new JdbcTemplate(source);store=reconnect();
        db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'PLATFORM_ADMIN')",actor,actor,"not-a-login-password");
    }
    CapturePlanStore reconnect() { return new CapturePlanStore(new JdbcTemplate(source),new CapturePlans(),new DataSourceTransactionManager(source)); }
    String id(Map<String,Object> result) { return (String)result.get("revisionId"); }
    @Test void immutableSnapshotAndOperationSurviveNewStoreInstance() {
        var input=new ArrayList<>(routes);var frozen=store.freeze(actor,"first",input);input.clear();
        var loaded=reconnect().get(id(frozen));
        assertEquals(frozen,loaded);assertEquals("WAITING_FOR_ADAPTER",loaded.get("state"));
        assertEquals("NOT_PUBLISHED",loaded.get("publicationState"));
        assertEquals(routes,((CapturePlans.Plan)loaded.get("plan")).routes());
    }
    @Test void idempotentReplayHasOneRevisionOperationAndAudit() {
        var input=List.of(routes.getFirst(),new CapturePlans.Binding("http_1","/http",CapturePlans.Protocol.HTTP));
        var a=store.freeze(actor,"same",input);var b=store.freeze(actor,"same",input.reversed());assertEquals(a,b);
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capture_plan_revision WHERE actor_id=?",Integer.class,actor));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE actor_id=? AND action='capture.plan.freeze'",Integer.class,actor));
    }
    @Test void conflictingReplayDoesNotMutateFrozenSnapshot() {
        var a=store.freeze(actor,"same",routes);
        var e=assertThrows(ApiException.class,()->store.freeze(actor,"same",List.of(new CapturePlans.Binding("ocr_1","/ocr",CapturePlans.Protocol.OCR))));
        assertEquals("IDEMPOTENCY_CONFLICT",e.code);assertEquals(a,store.get(id(a)));
    }
    @Test void concurrentReplayCreatesExactlyOneSnapshot() throws Exception {
        try(var executor=Executors.newFixedThreadPool(4)) {
            var work=new ArrayList<Callable<String>>();for(int i=0;i<4;i++)work.add(()->id(reconnect().freeze(actor,"concurrent",routes)));
            var ids=new HashSet<String>();for(var future:executor.invokeAll(work))ids.add(future.get(10,TimeUnit.SECONDS));
            assertEquals(1,ids.size());
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capture_plan_operation WHERE revision_id=?",Integer.class,ids.iterator().next()));
        }
    }
    @Test void unavailableObservationKeepsBaselineAndRecoveryDetectsDrift() {
        String revision=id(store.freeze(actor,"baseline",routes));String baseline="a".repeat(64);
        store.observe(revision,1,baseline);assertEquals("BASELINE_VERIFIED",store.get(revision).get("state"));
        reconnect().observe(revision,2,null);var waiting=reconnect().get(revision);
        assertEquals(baseline,waiting.get("baselineDigest"));assertEquals("WAITING_FOR_ADAPTER",waiting.get("state"));
        reconnect().observe(revision,3,"b".repeat(64));var drift=store.get(revision);
        assertEquals("DRIFT",drift.get("state"));assertEquals(baseline,drift.get("baselineDigest"));
        assertEquals("NOT_PUBLISHED",drift.get("publicationState"));
        assertEquals("DRIFT_REQUIRES_REVIEW",assertThrows(ApiException.class,()->store.observe(revision,4,baseline)).code);
        assertEquals(drift,store.get(revision));
    }
    @Test void staleExecutorCannotOverwriteObservation() {
        String revision=id(store.freeze(actor,"version",routes));store.observe(revision,1,"c".repeat(64));
        assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->reconnect().observe(revision,1,"d".repeat(64))).code);
        assertEquals("c".repeat(64),store.get(revision).get("observedDigest"));
    }
    @Test void sameBaselineAfterRestartRemainsUnpublished() {
        String revision=id(store.freeze(actor,"recover",routes));store.observe(revision,1,"a".repeat(64));
        reconnect().observe(revision,2,"a".repeat(64));var result=store.get(revision);
        assertEquals("BASELINE_VERIFIED",result.get("state"));assertEquals("NOT_PUBLISHED",result.get("publicationState"));
        assertFalse(((CapturePlans.Plan)result.get("plan")).productionEligible());
    }
    @Test void revokedAdminAndInvalidInputCannotCreateRevision() {
        assertThrows(ApiException.class,()->store.freeze(actor,"bad",List.of()));
        db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor);
        assertEquals(403,assertThrows(ApiException.class,()->store.freeze(actor,"unauthorized",routes)).status);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capture_plan_revision WHERE actor_id=?",Integer.class,actor));
    }
}
