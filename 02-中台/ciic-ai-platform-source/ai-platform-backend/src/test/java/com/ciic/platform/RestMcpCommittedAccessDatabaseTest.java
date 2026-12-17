package com.ciic.platform;

import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.net.InetSocketAddress;
import java.net.URI;
import java.io.IOException;
import java.nio.file.Path;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import javax.net.ssl.SSLContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RUN_CAPTURE_PLAN_DB_TEST", matches = "true")
class RestMcpCommittedAccessDatabaseTest {
    private static HikariDataSource pool;
    @TempDir static Path tlsFixture;
    private final KeyVault vault = LegacyMcpRevisionDatabaseTest.fixtureVault();
    private final String app = KeyVault.id("app"), owner = KeyVault.id("user"), credential = KeyVault.id("credential");
    private final String applicant = KeyVault.id("user");
    private final String cap = KeyVault.id("cap"), revision = KeyVault.id("revision"), ifaceId = KeyVault.id("interface");
    private final String grant = KeyVault.id("grant"), path = "/mcp/" + ifaceId, entry = "platform-route-" + ifaceId;
    private final String key = vault.generate();
    private final Interface iface = new Interface(ifaceId, "tools", path, CapturePlans.Protocol.MCP_STREAMABLE_HTTP,
        "appointments", null, McpRestNative.probeDefinition()).withRestMcp(new RestMcp(null, null, null, List.of(
            new RestMcpTool("find", "Find appointment", "/find", List.of(
                new RestMcpArgument("room", "number", "Room number", true),
                new RestMcpArgument("filters", "object", "Filters", false))),
            new RestMcpTool("estimate", "Estimate price", "/estimate", List.of(), "pricing"))));
    private final RestMcpCommittedAccess.Mount mount = new RestMcpCommittedAccess.Mount(cap, revision, ifaceId, path, entry);
    private final RestMcpAggregateProjection.Plan plan = RestMcpAggregateProjection.compile(iface, revision, entry);
    private JdbcTemplate db;
    private RestMcpCommittedAccess access;

    @BeforeAll static void start() {
        var endpoint = LegacyMcpRevisionDatabaseTest.isolatedDataSource();
        var settings = new HikariConfig();
        settings.setJdbcUrl(endpoint.getUrl());
        settings.setUsername(endpoint.getUsername());
        settings.setPassword(endpoint.getPassword());
        settings.setMaximumPoolSize(3);
        settings.setMinimumIdle(0);
        pool = new HikariDataSource(settings);
        Flyway.configure().dataSource(pool).locations("classpath:db/migration").load().migrate();
    }

    @AfterAll static void stop() { if (pool != null) pool.close(); }

    @BeforeEach void committedRows() {
        db = new JdbcTemplate(pool);
        access = new RestMcpCommittedAccess(db, vault);
        db.update("INSERT INTO application(id,owner_id,name,current_credential_id) VALUES(?,?,?,?)", app, owner, "REST fixture", credential);
        addCredential(credential, key, 1);
        db.update("INSERT INTO capability(id,owner_id,name,type,visibility,status,active_revision_id) VALUES(?,?,?,'MCP','PRIVATE','PUBLISHED',?)",
            cap, owner, "REST fixture", revision);
        var snapshot = new Snapshot(List.of(iface));
        db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json,config_digest) VALUES(?,?,1,'RELEASED',?,?)",
            revision, cap, encode(snapshot), LegacyMcpRevision.Intent.empty().digest(vault, snapshot));
        db.update("INSERT INTO capability_path_claim(path,capability_id) VALUES(?,?)", path, cap);
        db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,'ACTIVE')", grant, app, cap, encode(List.of(ifaceId)));
    }

    private CapabilityCatalog marketWithoutInitialGrant() {
        db.update("DELETE FROM capability_grant WHERE id=?", grant);
        for (String user : List.of(owner,applicant))
            db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",user,user,"fixture-only");
        db.update("UPDATE application SET owner_id=? WHERE id=?",applicant,app);
        db.update("UPDATE capability SET visibility='PLATFORM' WHERE id=?",cap);
        return new CapabilityCatalog(db,vault,new ResourceAccess(db),new DataSourceTransactionManager(pool));
    }

    private String admitPublishedAggregate() {
        String release=KeyVault.id("release");
        db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,state,phase,execution_profile)
            VALUES(?,?,?,'RELEASE',?,'SUCCEEDED','COMPLETE',?)
            """,release,cap,owner,revision,RestMcpReleaseHandoff.PROFILE);
        db.update("""
            INSERT INTO capability_rest_mcp_deployment_admission
            (capability_id,interface_id,job_id,manifest_digest,generation,owner_config_digest) VALUES(?,?,?,?,?,?)
            """,cap,ifaceId,release,"a".repeat(64),"b".repeat(64),"c".repeat(64));
        db.update("""
            INSERT INTO capability_rest_mcp_deployment_verified(job_id,interface_id,manifest_digest,generation,receipt_json)
            VALUES(?,?,?,?,?)
            """,release,ifaceId,"a".repeat(64),"b".repeat(64),encode(verifiedGrantReceipt(release,ifaceId)));
        return release;
    }

    private RestMcpOwnerAttestation.Verified verifiedGrantReceipt(String release,String interfaceId) {
        String config=db.queryForObject("SELECT config_digest FROM capability_revision WHERE id=?",String.class,revision);
        return new RestMcpOwnerAttestation.Verified(release,interfaceId,config,"a".repeat(64),"b".repeat(64),
            "c".repeat(64),"d".repeat(64),"e".repeat(64),java.util.Set.of("f".repeat(64)),"/private/issue",null);
    }

    @Test void publicMarketGrantAndRevokeUseTheCommittedAggregateWithoutNativeWrites() {
        var market=marketWithoutInitialGrant();
        admitPublishedAggregate();
        var requested=market.requestUsage(applicant,cap,app,List.of(ifaceId),"rest-mcp-usage");
        String id=(String)requested.get("grantId");
        assertEquals("REQUESTED",requested.get("state"));
        assertFalse(allowed());
        long initialVersion=((Number)market.get(owner,cap).get("version")).longValue();
        assertFalse(market.access.isAdmin(applicant));
        assertThrows(ApiException.class,()->market.grantDecision(applicant,id,initialVersion,"not-the-owner",true,false));
        var rolledBack=new TransactionTemplate(new DataSourceTransactionManager(pool)).execute(status->{
            var result=market.grantDecision(owner,id,initialVersion,"rest-mcp-approve",true,false);
            status.setRollbackOnly();
            return result;
        });
        assertEquals("SUCCEEDED",rolledBack.get("state"));
        assertEquals("REQUESTED",market.grant(applicant,id).get("state"));
        assertFalse(allowed());
        assertEquals(initialVersion,((Number)market.get(owner,cap).get("version")).longValue());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE id=?",Integer.class,rolledBack.get("operationId")));
        for(boolean revoke:List.of(false,true)) {
            long version=((Number)market.get(owner,cap).get("version")).longValue();
            var result=market.grantDecision(owner,id,version,revoke?"rest-mcp-revoke":"rest-mcp-approve",!revoke,revoke);
            assertEquals("SUCCEEDED",result.get("state"));
            assertEquals("COMPLETE",result.get("phase"));
            assertEquals(revoke?"REVOKE":"GRANT",result.get("kind"));
            assertEquals(revoke?"REVOKED":"ACTIVE",market.grant(applicant,id).get("state"));
            assertNotEquals(rolledBack.get("operationId"),result.get("operationId"));
            assertEquals(result,market.grantDecision(owner,id,version,revoke?"rest-mcp-revoke":"rest-mcp-approve",!revoke,revoke));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,result.get("operationId")));
            assertNull(db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
            for(var member:plan.members())assertEquals(!revoke,access.authorize(mount,key,member.wireToolName()).isPresent());
        }
    }

    @Test void refusesAStaleAggregateAdmissionWithoutCreatingAGrant() {
        var market=marketWithoutInitialGrant();
        String release=admitPublishedAggregate();
        db.update("UPDATE capability_job SET state='RETRY_WAIT',phase=? WHERE id=?",RestMcpReleaseHandoff.PREPARED,release);
        assertEquals("REST_MCP_GRANT_ADMISSION_UNVERIFIED",assertThrows(ApiException.class,
            ()->market.requestUsage(applicant,cap,app,List.of(ifaceId),"rest-mcp-stale-admission")).code);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=?",Integer.class,cap));
    }

    @Test void refusesMissingMismatchedOrReassignedAggregateAdmissionAtApproval() {
        var market=marketWithoutInitialGrant();
        String release=admitPublishedAggregate();
        String id=(String)market.requestUsage(applicant,cap,app,List.of(ifaceId),"rest-mcp-request").get("grantId");
        long version=((Number)market.get(owner,cap).get("version")).longValue();
        Runnable refused=()->{
            assertEquals("REST_MCP_GRANT_ADMISSION_UNVERIFIED",assertThrows(ApiException.class,
                ()->market.grantDecision(owner,id,version,"rest-mcp-approve",true,false)).code);
            assertEquals("REQUESTED",market.grant(applicant,id).get("state"));
            assertEquals(version,((Number)market.get(owner,cap).get("version")).longValue());
            assertNull(db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='GRANT'",Integer.class,cap));
            assertFalse(allowed());
        };
        db.update("DELETE FROM capability_rest_mcp_deployment_verified WHERE job_id=? AND interface_id=?",release,ifaceId);
        refused.run();
        db.update("""
            INSERT INTO capability_rest_mcp_deployment_verified(job_id,interface_id,manifest_digest,generation,receipt_json)
            VALUES(?,?,?,?,?)
            """,release,ifaceId,"a".repeat(64),"b".repeat(64),encode(verifiedGrantReceipt(release,KeyVault.id("interface"))));
        refused.run();
        db.update("UPDATE capability_rest_mcp_deployment_verified SET receipt_json=? WHERE job_id=? AND interface_id=?",
            encode(verifiedGrantReceipt(release,ifaceId)),release,ifaceId);
        db.update("UPDATE capability_rest_mcp_deployment_admission SET generation=? WHERE capability_id=?", "9".repeat(64),cap);
        refused.run();
        db.update("UPDATE capability_rest_mcp_deployment_admission SET generation=?,owner_config_digest=NULL WHERE capability_id=?", "b".repeat(64),cap);
        refused.run();
        String oldRevision=KeyVault.id("revision");
        db.update("""
            INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json,config_digest)
            SELECT ?,capability_id,2,state,snapshot_json,config_digest FROM capability_revision WHERE id=?
            """,oldRevision,revision);
        db.update("UPDATE capability_job SET revision_id=? WHERE id=?",oldRevision,release);
        db.update("UPDATE capability_rest_mcp_deployment_admission SET owner_config_digest=? WHERE capability_id=?", "c".repeat(64),cap);
        refused.run();
        db.update("UPDATE capability_job SET revision_id=? WHERE id=?",revision,release);
        assertEquals("SUCCEEDED",market.grantDecision(owner,id,version,"rest-mcp-approve",true,false).get("state"));
        assertTrue(allowed());
    }

    @Test void singleUpstreamStillQueuesTheOrdinaryNativeGrant() {
        var market=marketWithoutInitialGrant();
        var single=iface.withRestMcp(new RestMcp(null,null,null,List.of(iface.restMcp().tools().getFirst())));
        db.update("UPDATE capability_revision SET snapshot_json=? WHERE id=?",encode(new Snapshot(List.of(single))),revision);
        String id=(String)market.requestUsage(applicant,cap,app,List.of(ifaceId),"single-upstream-request").get("grantId");
        long version=((Number)market.get(owner,cap).get("version")).longValue();
        var result=market.grantDecision(owner,id,version,"single-upstream-approve",true,false);
        assertEquals("ACCEPTED",result.get("state"));
        assertEquals("APPLYING",market.grant(applicant,id).get("state"));
        assertEquals(result.get("operationId"),market.get(owner,cap).get("operationId"));
        assertEquals("ORDINARY",db.queryForObject("SELECT execution_profile FROM capability_job WHERE id=?",String.class,result.get("operationId")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "BOUNDARY_REST_STOCK_CHAIN_WORK", matches = "/private/tmp/rest-stock-chain-[a-zA-Z0-9_]+")
    void servesStockGatewayFixture() throws Exception {
        RestMcpStockChainFixture.run(Path.of(System.getenv("BOUNDARY_REST_STOCK_CHAIN_WORK")),
            access, mount, plan, key, () -> db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=?", grant));
    }

    @Test void selectsOnlyTheExactFrozenToolAndDoesNotAuthorizeAManuallySuppliedPathOrToolName() {
        for (var member : plan.members()) {
            var decision = access.authorize(mount, key, member.wireToolName()).orElseThrow();
            assertEquals(app, decision.applicationId());
            assertEquals(mount, decision.mount());
            assertEquals(member, decision.member());
        }
        assertNotEquals(plan.members().getFirst().sourceId(), plan.members().getLast().sourceId());
        assertTrue(access.authorize(mount, key, "find").isEmpty());
        assertTrue(access.authorize(mount, key, tool() + "_extra").isEmpty());
        assertTrue(access.authorize(mount, vault.generate(), tool()).isEmpty());
        var wrongPath = path + "/different";
        db.update("INSERT INTO capability_path_claim(path,capability_id) VALUES(?,?)", wrongPath, cap);
        assertTrue(access.authorize(new RestMcpCommittedAccess.Mount(cap, revision, ifaceId, wrongPath, entry), key, tool()).isEmpty());
    }

    @Test void requiresTheActiveRevisionAndAValidFrozenSnapshot() {
        assertTrue(allowed());
        db.update("UPDATE capability SET active_revision_id=? WHERE id=?", KeyVault.id("revision"), cap);
        assertFalse(allowed());
        db.update("UPDATE capability SET active_revision_id=? WHERE id=?", revision, cap);
        db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?", revision);
        assertFalse(allowed());
        db.update("UPDATE capability_revision SET state='RELEASED',snapshot_json=? WHERE id=?", encode(new Snapshot(List.of())), revision);
        assertThrows(RestMcpCommittedAccess.Unavailable.class, this::allowed);
    }

    @Test void protectedReplacementKeepsOnlyTheCommittedToolAvailableUntilTheActiveRevisionChanges() {
        var candidate = KeyVault.id("revision");
        var replacement = KeyVault.id("release");
        var snapshot = new Snapshot(List.of(iface));
        db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json,config_digest) VALUES(?,?,2,'RELEASING',?,?)",
            candidate, cap, encode(snapshot), LegacyMcpRevision.Intent.empty().digest(vault, snapshot));
        db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,
                                       execution_profile,state,phase)
            VALUES(?,?,?,'RELEASE',?,?,?,'RETRY_WAIT',?)
            """, replacement, cap, owner, candidate, revision, RestMcpReleaseHandoff.PROFILE, RestMcpReleaseHandoff.PREPARED);
        db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?", replacement, cap);
        var candidateMount = new RestMcpCommittedAccess.Mount(cap, candidate, ifaceId, path, entry + "-next");
        var candidateTool = RestMcpAggregateProjection.compile(iface, candidate, candidateMount.entryIngress()).members().getFirst().wireToolName();

        assertTrue(allowed());
        assertTrue(access.authorize(candidateMount, key, candidateTool).isEmpty());
        db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=?", grant);
        assertFalse(allowed());
        db.update("UPDATE capability_grant SET state='ACTIVE' WHERE id=?", grant);
        db.update("UPDATE capability_job SET state='ROLLBACK_REQUESTED' WHERE id=?", replacement);
        assertTrue(allowed());
        db.update("UPDATE capability_job SET previous_revision_id=? WHERE id=?", candidate, replacement);
        assertFalse(allowed());
        db.update("UPDATE capability_job SET previous_revision_id=?,execution_profile='ORDINARY' WHERE id=?", revision, replacement);
        assertFalse(allowed());
        db.update("UPDATE capability_job SET execution_profile=?,state='CANCELLED' WHERE id=?", RestMcpReleaseHandoff.PROFILE, replacement);
        assertFalse(allowed());
        db.update("UPDATE capability SET status='PUBLISHED',active_operation_id=NULL WHERE id=?", cap);
        assertTrue(allowed());
        assertTrue(access.authorize(candidateMount, key, candidateTool).isEmpty());
        db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?", candidate);
        db.update("UPDATE capability SET active_revision_id=? WHERE id=?", candidate, cap);
        assertFalse(allowed());
        assertTrue(access.authorize(candidateMount, key, candidateTool).isPresent());
        db.update("UPDATE capability SET status='UNPUBLISHING' WHERE id=?", cap);
        assertTrue(access.authorize(candidateMount, key, candidateTool).isEmpty());
    }

    @Test void aLegacyOrForeignOrSelectorClaimCannotReplaceTheWholePathClaim() {
        db.update("UPDATE capability_path_claim SET capability_id=? WHERE path=?", KeyVault.id("cap"), path);
        var selector = new OperationScope("POST", null, null);
        assertThrows(ApiException.class, () -> selector.validate(iface.protocol(), iface.probe()));
        db.update("INSERT INTO capability_operation_claim(path,selector_digest,capability_id,selector_json) VALUES(?,?,?,?)",
            path, vault.fingerprint(encode(selector)), cap, encode(selector));
        db.update("INSERT INTO capability_mcp_mount_claim(path,capability_id) VALUES(?,?)", path, cap);
        assertFalse(allowed());
        db.update("UPDATE capability_path_claim SET capability_id=? WHERE path=?", cap, path);
        assertTrue(allowed());
        var unsupported = new Snapshot(List.of(iface.withOperation(selector)));
        db.update("UPDATE capability_revision SET snapshot_json=?,config_digest=? WHERE id=?", encode(unsupported),
            LegacyMcpRevision.Intent.empty().digest(vault, unsupported), revision);
        assertFalse(allowed());
    }

    @Test void rechecksCommittedScopeGrantWindowRevocationAndApplicationStatus() {
        assertTrue(allowed());
        db.update("UPDATE capability_grant SET scope_json=? WHERE id=?", encode(List.of(ifaceId, 7)), grant);
        assertFalse(allowed());
        db.update("UPDATE capability_grant SET scope_json=?,valid_from=CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR WHERE id=?", encode(List.of(ifaceId)), grant);
        assertFalse(allowed());
        db.update("UPDATE capability_grant SET valid_from=NULL,expires_at=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", grant);
        assertFalse(allowed());
        db.update("UPDATE capability_grant SET expires_at=NULL,state='REVOKING' WHERE id=?", grant);
        assertFalse(allowed());
        db.update("UPDATE capability_grant SET state='ACTIVE' WHERE id=?", grant);
        db.update("UPDATE application SET status='DISABLED' WHERE id=?", app);
        assertFalse(allowed());
    }

    @Test void doesNotUseACallerTransactionAndImmediatelyObservesCommittedRevocation() {
        assertTrue(allowed());
        var tx = new TransactionTemplate(new DataSourceTransactionManager(pool));
        tx.executeWithoutResult(status -> {
            db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=?", grant);
            assertThrows(RestMcpCommittedAccess.Unavailable.class, this::allowed);
        });
        assertFalse(allowed());
    }

    @Test void acceptsOnlyTheCurrentKeyOrTheExpectedRetiringKeyDuringHandover() {
        var nextCredential = KeyVault.id("credential");
        var nextKey = vault.generate();
        addCredential(nextCredential, nextKey, 2);
        assertTrue(access.authorize(mount, nextKey, tool()).isEmpty());
        db.update("UPDATE application SET status='ROTATING_KEY',current_credential_id=? WHERE id=?", nextCredential, app);
        db.update("UPDATE credential SET state='RETIRING' WHERE id=?", credential);
        assertFalse(allowed());
        var operation = KeyVault.id("op");
        db.update("""
            INSERT INTO operation(id,app_id,actor_id,kind,credential_id,previous_credential_id,idempotency_key,request_digest,execution_phase,retire_at)
                VALUES (?,?,?,'KEY_CHANGE',?,?,?,?,'HANDOVER',CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR)
            """, operation, app, owner, nextCredential, credential, operation, vault.fingerprint(operation));
        assertTrue(allowed());
        db.update("UPDATE operation SET retire_at=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", operation);
        assertFalse(allowed());
        assertTrue(access.authorize(mount, nextKey, tool()).isPresent());
    }

    private static final String RECEIVER = "1".repeat(64), REPLACEMENT = "2".repeat(64), VERSION = "3".repeat(64);
    private static final String AUTHORITY = "guard.fixture.invalid:443";
    private static final byte[] ARGS = utf8("{\"room\":42,\"filters\":{\"city\":\"成都\",\"open\":true}}");

    @Test void guardDispatchesOnlyTheBoundOriginAndApprovedPayloadAndNeverIncludesTheAppKey() throws Exception {
        try (var a = new BusinessFixture(); var b = new BusinessFixture(); var client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build()) {
            var guard = new RestMcpGuardedCall(access, mount, decision -> Optional.of(binding(decision.member(), RECEIVER,
                VERSION, decision.member().sourceId().equals("appointments") ? a.origin() : b.origin())), RECEIVER);
            RestMcpGuardedCall.Business<Integer> send = (target, uri, body) -> client.send(HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            var lookup = guard.issue(key, tool(), ARGS).orElseThrow();
            assertEquals(200, guard.execute(AUTHORITY, protectedPath(0), "POST", lookup,
                utf8("{\"filters\":{\"open\":true,\"city\":\"成都\"},\"room\":42.0}"), send).orElseThrow());
            assertEquals(1, a.arrivals.get());
            assertEquals(0, b.arrivals.get());
            assertEquals("/find", a.last.get().path());
            assertEquals(new String(ARGS, StandardCharsets.UTF_8), a.last.get().body());
            assertFalse(a.last.get().receivedAuthorityMaterial());
            assertTrue(guard.execute(AUTHORITY, protectedPath(0), "POST", lookup, ARGS, send).isEmpty());
            assertTrue(guard.execute(AUTHORITY, protectedPath(0), "POST", null, ARGS, send).isEmpty());
            var pricing = guard.issue(key, plan.members().getLast().wireToolName(), utf8("{}")).orElseThrow();
            assertEquals(200, guard.execute(AUTHORITY, protectedPath(1), "POST", pricing, utf8("{}"), send).orElseThrow());
            assertEquals(1, a.arrivals.get());
            assertEquals(1, b.arrivals.get());
            assertEquals("/estimate", b.last.get().path());
            assertFalse(b.last.get().receivedAuthorityMaterial());
        }
    }

    @Test void proofCannotBeRedeemedAfterCommittedRevocationOrTargetBindingChange() throws Exception {
        var target = new AtomicReference<>(firstBinding());
        var guard = new RestMcpGuardedCall(access, mount, decision -> Optional.ofNullable(target.get()), RECEIVER);
        var unavailableAtIssue = guard.issue(vault.generate(), tool(), ARGS);
        assertTrue(unavailableAtIssue.isEmpty());
        var revoked = guard.issue(key, tool(), ARGS).orElseThrow();
        db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=?", grant);
        assertDenied(guard, revoked, ARGS);
        assertTrue(guard.issue(key, tool(), ARGS).isEmpty());
        db.update("UPDATE capability_grant SET state='ACTIVE' WHERE id=?", grant);
        assertDenied(guard, revoked, ARGS);
        var stale = guard.issue(key, tool(), ARGS).orElseThrow();
        target.set(binding(plan.members().getFirst(), RECEIVER, "4".repeat(64), URI.create("https://different.fixture.invalid")));
        assertDenied(guard, stale, ARGS);
        var displaced = guard.issue(key, tool(), ARGS).orElseThrow();
        target.set(binding(plan.members().getFirst(), REPLACEMENT, VERSION, URI.create("https://replacement.fixture.invalid")));
        assertDenied(guard, displaced, ARGS);
        assertTrue(guard.issue(key, tool(), ARGS).isEmpty());
        var replacement = new RestMcpGuardedCall(access, mount, decision -> Optional.of(target.get()), REPLACEMENT);
        assertDenied(replacement, displaced, ARGS);
        var freshProof = replacement.issue(key, tool(), ARGS).orElseThrow();
        assertDenied(guard, freshProof, ARGS);
        assertEquals("replacement.fixture.invalid", replacement.execute(AUTHORITY, protectedPath(0), "POST", freshProof, ARGS,
            (binding, uri, data) -> uri.getHost()).orElseThrow());
    }

    @Test void untrustedTargetMetadataOrModifiedArgumentsNeverReachTheBusiness() throws Exception {
        var guard = pinned();
        for (var invalid : List.of("{}", "{\"room\":null}", "{\"room\":\"42\"}", "{\"room\":1,\"room\":2}",
                "{\"room\":1,\"extra\":0}", "{\"room\":1} true", "[42]")) {
            assertTrue(guard.issue(key, tool(), utf8(invalid)).isEmpty());
        }
        assertTrue(guard.issue(key, tool(), new byte[65537]).isEmpty());
        for (var substituted : List.of("{\"room\":43}", "{\"room\":42}", "{\"room\":\"42\"}",
                "{\"room\":42,\"room\":42}", "{\"room\":42,\"filters\":{\"city\":\"重庆\",\"open\":true}}")) {
            assertDenied(guard, guard.issue(key, tool(), ARGS).orElseThrow(), utf8(substituted));
        }
        var precise = guard.issue(key, tool(), utf8("{\"room\":9007199254740993}")).orElseThrow();
        assertDenied(guard, precise, utf8("{\"room\":9007199254740992}"));
        var wrongAuthority = guard.issue(key, tool(), ARGS).orElseThrow();
        assertTrue(guard.execute("not-the-guard.fixture.invalid", protectedPath(0), "POST", wrongAuthority, ARGS,
            RestMcpCommittedAccessDatabaseTest::noBusiness).isEmpty());
        var sibling = guard.issue(key, tool(), ARGS).orElseThrow();
        assertTrue(guard.execute(AUTHORITY, protectedPath(1), "POST", sibling, ARGS,
            RestMcpCommittedAccessDatabaseTest::noBusiness).isEmpty());
    }

    @Test void proofIsBoundedAndOnlyOneParallelRedemptionCanDispatch() throws Exception {
        var clock = new AtomicLong();
        var guard = new RestMcpGuardedCall(access, mount, decision -> Optional.of(firstBinding()), RECEIVER,
            clock::get, Duration.ofSeconds(1), 1);
        var stale = guard.issue(key, tool(), ARGS).orElseThrow();
        assertTrue(guard.issue(key, tool(), ARGS).isEmpty());
        clock.set(TimeUnit.SECONDS.toNanos(1));
        assertDenied(guard, stale, ARGS);
        var fresh = guard.issue(key, tool(), ARGS).orElseThrow();
        var forwarded = new AtomicInteger();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = IntStream.range(0, 12).mapToObj(i -> workers.submit(() -> guard.execute(AUTHORITY, protectedPath(0), "POST", fresh,
                ARGS, (target, uri, payload) -> forwarded.incrementAndGet()))).toList();
            for (var future : futures) future.get(5, TimeUnit.SECONDS);
        }
        assertEquals(1, forwarded.get());
    }

    @Test void unavailableCommittedStateNeverDispatchesAndTheProofCannotBeRetried() throws Exception {
        var guard = pinned();
        var proof = guard.issue(key, tool(), ARGS).orElseThrow();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(pool));
        tx.executeWithoutResult(status -> {
            assertThrows(RestMcpCommittedAccess.Unavailable.class, () -> guard.issue(key, tool(), ARGS));
            assertThrows(RestMcpCommittedAccess.Unavailable.class, () -> assertDenied(guard, proof, ARGS));
        });
        assertDenied(guard, proof, ARGS);
    }

    @Test void authorizationDoesNotUseADirtyReadOrNonAutocommitConnection() throws Exception {
        try (var sql = pool.getConnection()) {
            var onSession = new RestMcpCommittedAccess(new JdbcTemplate(new SingleConnectionDataSource(sql, true)), vault);
            sql.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_UNCOMMITTED);
            assertThrows(RestMcpCommittedAccess.Unavailable.class, () -> onSession.authorize(mount, key, tool()));
            sql.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED);
            sql.setAutoCommit(false);
            assertThrows(RestMcpCommittedAccess.Unavailable.class, () -> onSession.authorize(mount, key, tool()));
            sql.setAutoCommit(true);
            assertTrue(onSession.authorize(mount, key, tool()).isPresent());
        }
    }

    @Test void privateMtlsEndpointsKeepProofOnItsPinnedReceiverAndRecheckRevocation() throws Exception {
        for (var name : List.of("localhost", "receiver-a", "receiver-b", "unknown-receiver"))
            LegacyMcpPrivateHttpTest.keyStore(tlsFixture, name);
        var server = LegacyMcpPrivateHttpTest.readKeyStore(tlsFixture.resolve("localhost.p12"));
        var first = LegacyMcpPrivateHttpTest.readKeyStore(tlsFixture.resolve("receiver-a.p12"));
        var second = LegacyMcpPrivateHttpTest.readKeyStore(tlsFixture.resolve("receiver-b.p12"));
        var unknown = LegacyMcpPrivateHttpTest.readKeyStore(tlsFixture.resolve("unknown-receiver.p12"));
        var tls = LegacyMcpPrivateHttpTest.tls(server, first, second, unknown);
        var a = LegacyMcpPrivateHttpTest.tls(first, server);
        var b = LegacyMcpPrivateHttpTest.tls(second, server);
        var stranger = LegacyMcpPrivateHttpTest.tls(unknown, server);
        var noPeer = LegacyMcpPrivateHttpTest.tls(null, server);
        var pinA = LegacyMcpPrivateHttpTest.digest(first);
        var pinB = LegacyMcpPrivateHttpTest.digest(second);
        String approved = "{\"room\":3}";
        String rpc = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""+tool()+"\",\"arguments\":"+approved+"}}";
        var on = new AtomicReference<>(VERSION);
        try (var origin = new BusinessFixture(); var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            var guardA = new RestMcpGuardedCall(access, mount, decision -> Optional.ofNullable(on.get())
                .map(version -> binding(decision.member(), pinA, version, origin.origin())), pinA);
            var guardB = new RestMcpGuardedCall(access, mount, decision -> Optional.of(binding(decision.member(), pinB, VERSION,
                origin.origin())), pinB);
            var listener = new RestMcpPrivateHttp.Listener(new InetSocketAddress("127.0.0.1", 0), tls);
            try (var sockets = new RestMcpPrivateHttp(listener, listener, "issuer.fixture", "/issue",
                    Map.of(pinA, new RestMcpPrivateHttp.Registration("public.fixture", path, tool(), guardA),
                           pinB, new RestMcpPrivateHttp.Registration("public.fixture", path, tool(), guardB)),
                    (target, uri, body) -> {
                        int status = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(2))
                            .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
                        return new RestMcpPrivateHttp.Response(status, utf8("{\"ok\":true}"));
                    })) {
                assertThrows(IOException.class, () -> { try (var ignored = issue(noPeer,sockets,key,path,rpc)) { } });
                try (var rejected = issue(stranger,sockets,key,path,rpc)) { assertEquals(403,rejected.status()); }
                try (var rejected = issue(a,sockets,key,path+"/other",rpc)) { assertEquals(403,rejected.status()); }
                try (var rejected = issue(a,sockets,"",path,rpc)) { assertEquals(403,rejected.status()); }
                try (var rejected = issue(a,sockets,key,path,"["+rpc+"]")) { assertEquals(400,rejected.status()); }
                try (var discovery = issue(a,sockets,key,path,"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")) {
                    assertEquals(200,discovery.status());
                    assertEquals("none",discovery.headers().get(proofHeader()));
                }
                assertEquals(403,redeem(a,sockets,null,approved));
                String proof = issueProof(a,sockets,rpc);
                assertEquals(403,redeem(stranger,sockets,proof,approved));
                assertEquals(403,redeem(b,sockets,proof,approved));
                assertEquals(0,origin.arrivals.get());
                assertEquals(200,redeem(a,sockets,proof,"{\"room\":3.00}"));
                assertEquals(403,redeem(a,sockets,proof,approved));
                assertEquals(200,redeem(b,sockets,issueProof(b,sockets,rpc),approved));
                assertEquals(2,origin.arrivals.get());
                assertEquals(new Arrival("/find",approved,false),origin.last.get());

                String drifted = issueProof(a,sockets,rpc);
                on.set("e".repeat(64));
                assertEquals(403,redeem(a,sockets,drifted,approved));
                String revoked = issueProof(b,sockets,rpc);
                db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=?",grant);
                assertEquals(403,redeem(b,sockets,revoked,approved));
                try (var rejected = issue(b,sockets,key,path,rpc)) { assertEquals(403,rejected.status()); }
                assertEquals(2,origin.arrivals.get());
            }
        }
    }

    private static String proofHeader() { return RestMcpGuardedCall.PROOF_HEADER.toLowerCase(Locale.ROOT); }
    private LegacyMcpPrivateHttpTest.Reply issue(SSLContext tls, RestMcpPrivateHttp sockets, String bearer, String target, String body)
            throws IOException {
        return LegacyMcpPrivateHttpTest.send(tls,sockets.issuerAddress(),"POST","/issue", Map.of(
            "Host","issuer.fixture","X-Forwarded-Host","public.fixture","X-Forwarded-Uri",target,
            "X-Forwarded-Proto","https","X-Forwarded-Method","POST","Authorization","Bearer " + bearer),body);
    }
    private String issueProof(SSLContext tls, RestMcpPrivateHttp sockets, String request) throws IOException {
        try (var r = issue(tls,sockets,key,path,request)) {
            assertEquals(200,r.status());
            var proof=r.headers().get(proofHeader());
            assertNotNull(proof);
            assertTrue(proof.matches("[0-9a-f]{64}"));
            return proof;
        }
    }
    private int redeem(SSLContext tls, RestMcpPrivateHttp sockets, String proof, String args) throws IOException {
        var headers = new HashMap<>(Map.of("Host",AUTHORITY));
        if (proof!=null) headers.put(RestMcpGuardedCall.PROOF_HEADER,proof);
        try (var r = LegacyMcpPrivateHttpTest.send(tls,sockets.targetAddress(),"POST",protectedPath(0),headers,args)) {
            return r.status();
        }
    }

    private RestMcpGuardedCall pinned() {
        return new RestMcpGuardedCall(access, mount, decision -> Optional.of(firstBinding()), RECEIVER);
    }
    private RestMcpGuardedCall.Binding firstBinding() {
        return binding(plan.members().getFirst(), RECEIVER, VERSION, URI.create("https://business.fixture.invalid"));
    }
    private String protectedPath(int member) { return "/protected" + plan.members().get(member).path(); }
    private RestMcpGuardedCall.Binding binding(RestMcpAggregateProjection.Member member, String receiver, String version, URI origin) {
        return new RestMcpGuardedCall.Binding(receiver, version, member.sourceId(), member.ingress(), AUTHORITY,
            "/protected" + member.path(), origin);
    }
    private void assertDenied(RestMcpGuardedCall guard, String proof, byte[] body) throws Exception {
        assertTrue(guard.execute(AUTHORITY, protectedPath(0), "POST", proof, body, RestMcpCommittedAccessDatabaseTest::noBusiness).isEmpty());
    }
    private static Integer noBusiness(RestMcpGuardedCall.Binding target, URI uri, byte[] payload) { return fail("Unexpected business dispatch"); }
    private static byte[] utf8(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    private record Arrival(String path, String body, boolean receivedAuthorityMaterial) {}
    private static final class BusinessFixture implements AutoCloseable {
        private final HttpServer server;
        private final AtomicInteger arrivals = new AtomicInteger();
        private final AtomicReference<Arrival> last = new AtomicReference<>();

        BusinessFixture() throws java.io.IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
            server.createContext("/", request -> {
                try (request) {
                    last.set(new Arrival(request.getRequestURI().toASCIIString(), new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                        request.getRequestHeaders().containsKey("Authorization") || request.getRequestHeaders().containsKey(RestMcpGuardedCall.PROOF_HEADER)));
                    arrivals.incrementAndGet();
                    request.sendResponseHeaders(200, -1);
                }
            });
            server.start();
        }
        URI origin() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort()); }
        @Override public void close() { server.stop(0); }
    }

    private void addCredential(String id, String value, int generation) {
        db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',?)",
            id, app, vault.fingerprint(value), vault.encrypt(value, id), generation);
    }
    private String tool() { return plan.members().getFirst().wireToolName(); }
    private boolean allowed() { return access.authorize(mount, key, tool()).isPresent(); }
}
