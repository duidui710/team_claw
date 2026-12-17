package com.ciic.platform;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.CapturePlans.Protocol.*;
import static com.ciic.platform.LegacyMcpProtectedNativeObjects.Resource.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class LegacyMcpRevisionDatabaseTest {
    private static final String REPLICA_A="https://gateway-1.invalid:443",REPLICA_B="https://gateway-2.invalid:443";
    private static final String LEASE="legacy-fixture-lease";
    @TempDir Path files;
    final KeyVault vault=fixtureVault();
    final String actor=KeyVault.id("user");
    final String mount="/mcp-servers/"+UUID.randomUUID();
    final Map<String,Object> service=new HashMap<>(Map.of("name","mcp-fixture","type","dns","domain","mcp.invalid","port",8080));
    CapabilityCatalog catalog;
    JdbcTemplate db;
    String cap,upstream,configUid="config-uid",suffix="/sse",parentUid="parent-uid";
    NativeGatewayConnection connection;

    private static HikariDataSource fixturePool;

    @BeforeAll static void openFixture() {
        // The runner provides one disposable schema per JVM. Use independent pooled
        // SQL sessions/transactions without doing a TLS handshake for every statement.
        var endpoint=isolatedDataSource();
        var settings=new HikariConfig();
        settings.setJdbcUrl(endpoint.getUrl());
        settings.setUsername(endpoint.getUsername());
        settings.setPassword(endpoint.getPassword());
        settings.setPoolName("legacy-mcp-disposable-test");
        settings.setMaximumPoolSize(4);
        settings.setMinimumIdle(0);
        settings.setConnectionTimeout(10_000);
        fixturePool=new HikariDataSource(settings);
        Flyway.configure().dataSource(fixturePool).locations("classpath:db/migration").load().migrate();
    }

    @AfterAll static void closeFixture() {
        if(fixturePool!=null)fixturePool.close();
    }

    @BeforeEach void setup() throws Exception {
        var ds=fixturePool;
        db=new JdbcTemplate(ds);
        catalog=new CapabilityCatalog(db,vault,new ResourceAccess(db),new DataSourceTransactionManager(ds));
        db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'PLATFORM_ADMIN')",actor,actor,"fixture-only");
        cap=(String)catalog.create(actor,"Fixture MCP",Type.MCP,Visibility.PRIVATE,"create").get("capabilityId");
        upstream=(String)catalog.upstream(actor,new UpstreamInput("fixture","mcp.invalid",8080,"HTTP",AuthMode.GATEWAY_ONLY,null),"upstream").get("upstreamId");
        String ns="fixture-market";
        var store=KeyStore.getInstance(KeyStore.getDefaultType());
        try(var in=Files.newInputStream(Path.of(System.getProperty("java.home"),"lib","security","cacerts"))){store.load(in,null);}
        var ca=Files.write(files.resolve("ca.der"),store.getCertificate(store.aliases().nextElement()).getEncoded());
        var token=Files.writeString(files.resolve("identity"),"fixture-no-network");
        connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
            "fixture","https://127.0.0.1:1","https://127.0.0.1:1",ns,ns,"market-fixture","key-auth.internal","capture","default",
            token.toString(),ca.toString(),ca.toString()),"","","",REPLICA_A+","+REPLICA_B,
            mount+"|mcp-fixture.dns:8080|mcp.invalid|HTTP|/upstream/sse|/sse");
        catalog.legacyMcpInventory=new GatewayInventory(connection,null){
            @Override Map<String,Object> get(String path,boolean allowMissing){
                if(connection.systemConfig().equals(path))return Map.of("apiVersion","v1","kind","ConfigMap",
                    "metadata",Map.of("name","higress-config","namespace",ns,"uid",configUid,"resourceVersion","13"),
                    "data",Map.of("higress","mcpServer:\n  enable: true\n  sse_path_suffix: "+suffix+"\n"));
                assertEquals(connection.bridge(),path);
                return Map.of("apiVersion","networking.higress.io/v1","kind","McpBridge",
                    "metadata",Map.of("name","default","namespace",ns,"uid",parentUid,"resourceVersion","19"),
                    "spec",Map.of("registries",List.of(service)));
            }
        };
        link().insert(catalog,upstream,"mcp-fixture","mcp-fixture.dns",actor);
    }

    static DriverManagerDataSource isolatedDataSource() {
        String url=System.getenv("CAPTURE_TEST_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC(?:&connectTimeout=3000&socketTimeout=10000)?"))
            throw new IllegalArgumentException("Disposable SQL required");
        return new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));
    }

    static KeyVault fixtureVault() { return new KeyVault("19".repeat(32),"17".repeat(32)); }

    @AfterEach void removeProtectionReceiptsForThePerTestNativeApiFixture(){
        // Each method uses its own in-memory API. Do not present a preceding method's
        // valid create receipt to a different fixture pretending to be the same gateway.
        if(db!=null)db.update("""
            DELETE s FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
            WHERE j.actor_id=? AND (s.step_key LIKE ? OR j.execution_profile=?)
            """,actor,LegacyMcpProtectionJournal.PREFIX+"%",LegacyMcpProtectedReleaseAdmission.PROFILE);
        if(db!=null)db.update("""
            UPDATE capability_job SET state='BLOCKED',lease_token=NULL,lease_until=NULL
            WHERE actor_id=? AND execution_profile=? AND state IN ('ROLLBACK_REQUESTED','ROLLING_BACK')
            """,actor,LegacyMcpProtectedReleaseAdmission.PROFILE);
    }

    NativeRegistryLink link() {
        var target=connection.targetDigest();
        return new NativeRegistryLink(target,parentUid,NativeRegistryLink.SCOPE,NativeServiceSources.version(vault,target,parentUid,service));
    }
    long capVersion(){return ((Number)catalog.get(actor,cap).get("version")).longValue();}
    InterfaceInput legacy(){return new InterfaceInput("entry",mount,MCP_LEGACY_HTTP_SSE,upstream,"/upstream/sse",null);}
    String draft(List<InterfaceInput> inputs){return (String)catalog.createRevision(actor,cap,capVersion(),KeyVault.id("idem"),inputs).get("revisionId");}
    Map<String,Object> freeze(String revision){return catalog.validateRevision(actor,cap,revision,1);}
    Map<String,Object> confirmation(String revision){return db.queryForMap("SELECT snapshot_json,legacy_mcp_intent,config_digest,state,review_state FROM capability_revision WHERE id=?",revision);}
    static void code(String expected,org.junit.jupiter.api.function.Executable check){assertEquals(expected,assertThrows(ApiException.class,check).code);}

    private record Caller(String application, String credential, String key) {}

    private Caller accessCaller() { return accessCaller(actor); }

    private Caller accessCaller(String owner) {
        var caller=new Caller(KeyVault.id("app"),KeyVault.id("credential"),vault.generate());
        db.update("INSERT INTO application(id,owner_id,name,current_credential_id) VALUES(?,?,?,?)",
            caller.application(),owner,"Legacy access fixture",caller.credential());
        db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',1)",
            caller.credential(),caller.application(),vault.fingerprint(caller.key()),vault.encrypt(caller.key(),caller.credential()));
        return caller;
    }

    private LegacyMcpCommittedAccess.Mount activeAccessMount() {
        String rev=draft(List.of(legacy()));
        var iface=((Snapshot)freeze(rev).get("configuration")).interfaces().getFirst();
        // Represent only the final durable market state; this suite does not publish to the gateway.
        catalog.tx.executeWithoutResult(tx->{
            db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",rev);
            db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",rev,cap);
            db.update("INSERT INTO capability_mcp_mount_claim(path,capability_id) VALUES(?,?)",mount,cap);
        });
        return new LegacyMcpCommittedAccess.Mount(cap,rev,iface.interfaceId(),mount);
    }

    private String accessGrant(Caller caller,String scope) {
        String id=KeyVault.id("grant");
        db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,'ACTIVE')",
            id,caller.application(),cap,scope);
        return id;
    }

    @Test void legacyCommittedAccessSelectsTheCurrentApplicationAndExactGrant() {
        var formal=activeAccessMount();
        var access=new LegacyMcpCommittedAccess(db,vault);
        var a=accessCaller();var b=accessCaller();
        String grantA=accessGrant(a,encode(List.of(formal.interfaceId())));
        String grantB=accessGrant(b,encode(List.of(KeyVault.id("interface"))));
        var allowed=access.authorize(formal,a.key()).orElseThrow();
        assertEquals(a.application(),allowed.applicationId());
        assertEquals(mount+"/sse",allowed.route().publicSsePath());
        assertTrue(access.authorize(formal,b.key()).isEmpty());
        assertTrue(access.authorize(formal,vault.generate()).isEmpty());
        assertTrue(access.authorize(formal,null).isEmpty());
        db.update("UPDATE capability_grant SET scope_json=? WHERE id=?",encode(List.of(List.of(formal.interfaceId()))),grantB);
        assertTrue(access.authorize(formal,b.key()).isEmpty());
        db.update("UPDATE capability_grant SET scope_json=? WHERE id=?",encode(List.of(formal.interfaceId(),8)),grantB);
        assertTrue(access.authorize(formal,b.key()).isEmpty());
        db.update("UPDATE capability_grant SET scope_json=? WHERE id=?",encode(List.of(formal.interfaceId())),grantB);
        assertEquals(b.application(),access.authorize(formal,b.key()).orElseThrow().applicationId());
        db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?",grantA);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        assertEquals(b.application(),access.authorize(formal,b.key()).orElseThrow().applicationId());
        db.update("UPDATE application SET status='DISABLED' WHERE id=?",b.application());
        assertTrue(access.authorize(formal,b.key()).isEmpty());
    }

    @Test void legacyCommittedAccessNeverUsesUncommittedRevisionOrAnAdjacentMount() {
        var formal=activeAccessMount();var a=accessCaller();var access=new LegacyMcpCommittedAccess(db,vault);
        accessGrant(a,encode(List.of(formal.interfaceId())));
        var wrongInterface=new LegacyMcpCommittedAccess.Mount(cap,formal.revisionId(),KeyVault.id("interface"),mount);
        var adjacent=new LegacyMcpCommittedAccess.Mount(cap,formal.revisionId(),formal.interfaceId(),mount+"-adjacent");
        db.update("INSERT INTO capability_mcp_mount_claim(path,capability_id) VALUES(?,?)",adjacent.path(),cap);
        assertTrue(access.authorize(wrongInterface,a.key()).isEmpty());
        assertTrue(access.authorize(adjacent,a.key()).isEmpty());
        assertTrue(access.authorize(formal,a.key()).isPresent());
        db.update("UPDATE capability SET status='PUBLISHING' WHERE id=?",cap);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",KeyVault.id("revision"),cap);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        db.update("UPDATE capability SET active_revision_id=? WHERE id=?",formal.revisionId(),cap);
        db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",formal.revisionId());
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",formal.revisionId());
        db.update("DELETE FROM capability_mcp_mount_claim WHERE path=?",mount);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
    }

    @Test void legacyCommittedAccessChecksGrantTimeAndKeyHandoverOnEachRead() {
        var formal=activeAccessMount();var a=accessCaller();var access=new LegacyMcpCommittedAccess(db,vault);
        String grant=accessGrant(a,encode(List.of(formal.interfaceId())));
        db.update("UPDATE capability_grant SET valid_from=CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR WHERE id=?",grant);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        db.update("UPDATE capability_grant SET valid_from=NULL,expires_at=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",grant);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        db.update("UPDATE capability_grant SET expires_at=CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR WHERE id=?",grant);
        assertTrue(access.authorize(formal,a.key()).isPresent());
        String current=KeyVault.id("credential"), currentKey=vault.generate(), operation=KeyVault.id("op");
        catalog.tx.executeWithoutResult(tx->{
            db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',2)",
                current,a.application(),vault.fingerprint(currentKey),vault.encrypt(currentKey,current));
            db.update("UPDATE application SET status='ROTATING_KEY',current_credential_id=? WHERE id=?",current,a.application());
            db.update("UPDATE credential SET state='RETIRING' WHERE id=?",a.credential());
        });
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        assertEquals(a.application(),access.authorize(formal,currentKey).orElseThrow().applicationId());
        db.update("""
            INSERT INTO operation(id,app_id,actor_id,kind,credential_id,previous_credential_id,idempotency_key,request_digest,execution_phase,retire_at)
                VALUES (?,?,?,'KEY_CHANGE',?,?,?,?,'HANDOVER',CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR)
            """,operation,a.application(),actor,current,a.credential(),operation,vault.fingerprint(operation));
        assertEquals(a.application(),access.authorize(formal,a.key()).orElseThrow().applicationId());
        db.update("UPDATE operation SET retire_at=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",operation);
        assertTrue(access.authorize(formal,a.key()).isEmpty());
        assertTrue(access.authorize(formal,currentKey).isPresent());
    }

    @Test void legacyCommittedAccessRechecksEachMessageAgainstTheOpenStreamsApplication() {
        var formal=activeAccessMount();var a=accessCaller();var b=accessCaller();
        var access=new LegacyMcpCommittedAccess(db,vault);
        String grantA=accessGrant(a,encode(List.of(formal.interfaceId())));
        accessGrant(b,encode(List.of(formal.interfaceId())));
        var sessions=new LegacyMcpSessions(System::nanoTime,java.time.Duration.ofMinutes(1),4);
        var origin=URI.create("https://legacy-test.invalid");
        var decisionA=access.authorize(formal,a.key()).orElseThrow();
        var decisionB=access.authorize(formal,b.key()).orElseThrow();
        try(var streamA=sessions.register(formal,decisionA,origin,"/upstream/messages?session_id=A");
            var streamB=sessions.register(formal,decisionB,origin,"/upstream/messages?session_id=B")) {
            String msgA=streamA.publicMessagePath(),msgB=streamB.publicMessagePath();
            assertEquals(origin.resolve("/upstream/messages?session_id=A"),access.authorizeMessage(formal,a.key(),sessions,msgA).orElseThrow());
            assertTrue(access.authorizeMessage(formal,a.key(),sessions,msgB).isEmpty());
            assertTrue(access.authorizeMessage(formal,b.key(),sessions,msgA).isEmpty());
            db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?",grantA);
            assertTrue(access.authorizeMessage(formal,a.key(),sessions,msgA).isEmpty());
            assertEquals(origin.resolve("/upstream/messages?session_id=B"),access.authorizeMessage(formal,b.key(),sessions,msgB).orElseThrow());
            var unavailable=new LegacyMcpCommittedAccess(new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:1/fixture?connectTimeout=300","fixture","fixture")),vault);
            assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->unavailable.authorizeMessage(formal,b.key(),sessions,msgB));
        }
    }

    @Test void legacyGuardedExchangeSpendsProofAgainstFreshCommittedAccess() {
        var mount=activeAccessMount();var a=accessCaller();var b=accessCaller();
        var access=new LegacyMcpCommittedAccess(db,vault);
        String grantA=accessGrant(a,encode(List.of(mount.interfaceId())));
        accessGrant(b,encode(List.of(mount.interfaceId())));
        var ownerA=access.authorize(mount,a.key()).orElseThrow();
        var ownerB=access.authorize(mount,b.key()).orElseThrow();
        var origin=URI.create("https://legacy-business.invalid");
        var sessions=new LegacyMcpSessions(()->0L,java.time.Duration.ofMinutes(1),4);
        var deployment=new LegacyMcpGuardedExchange.Deployment(mount,ownerA.route(),
            "public-legacy.invalid","protected-legacy.invalid","/relay",origin);
        var exchange=new LegacyMcpGuardedExchange(access::authorize,sessions,deployment,()->0L,
            java.time.Duration.ofSeconds(8),16);
        try(var streamA=sessions.register(mount,ownerA,origin,"/upstream/messages?session_id=A");
            var streamB=sessions.register(mount,ownerB,origin,"/upstream/messages?session_id=B")) {
            String messageA=streamA.publicMessagePath(),messageB=streamB.publicMessagePath();
            String bearerA="Bearer "+a.key(),bearerB="Bearer "+b.key();
            assertTrue(exchange.issue(deployment.publicAuthority(),"https","POST",messageB,bearerA).isEmpty());
            var aProof=exchange.issue(deployment.publicAuthority(),"https","POST",messageA,bearerA).orElseThrow();
            var bProof=exchange.issue(deployment.publicAuthority(),"https","POST",messageB,bearerB).orElseThrow();
            db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?",grantA);
            assertTrue(exchange.consume(deployment.targetAuthority(),"POST",deployment.targetPrefix()+
                messageA.substring(mount.path().length()),bearerA,aProof).isEmpty());
            assertEquals(origin.resolve("/upstream/messages?session_id=B"),exchange.consume(deployment.targetAuthority(),
                "POST",deployment.targetPrefix()+messageB.substring(mount.path().length()),bearerB,bProof).orElseThrow().businessTarget());
            assertTrue(exchange.consume(deployment.targetAuthority(),"POST",deployment.targetPrefix()+
                messageB.substring(mount.path().length()),bearerB,bProof).isEmpty());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="BOUNDARY_PACKAGED_OWNER_WORK", matches="/private/tmp/nb-packaged-owner-[A-Za-z0-9_]+")
    void packagedOwnerReadsOnlyCommittedAccessThroughVerifiedTls() throws Exception {
        var formal = activeAccessMount();
        var caller = accessCaller();
        var grant = accessGrant(caller, encode(List.of(formal.interfaceId())));
        var access = new LegacyMcpCommittedAccess(db, vault);
        var route = access.authorize(formal, caller.key()).orElseThrow().route();
        var work = Path.of(System.getenv("BOUNDARY_PACKAGED_OWNER_WORK"));
        try (var origin = new LegacyMcpSqlHttpFixture(files, formal, route, access)) {
            LegacyMcpPackagedOwnerFixture.verify(work, files, origin, formal, route, caller.key(),
                () -> assertEquals(1, db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?", grant)));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="BOUNDARY_PACKAGED_OWNER_WORK", matches="/private/tmp/nb-packaged-owner-[A-Za-z0-9_]+")
    void packagedOwnerReadsOnlyCommittedReleaseProbesThroughVerifiedTls() throws Exception {
        var work=Path.of(System.getenv("BOUNDARY_PACKAGED_OWNER_WORK"));
        try (var origin=new LegacyMcpPackagedOwnerFixture.ProbeOrigin(files)) {
            int port=origin.origin().getPort();
            service.put("domain","localhost");service.put("port",port);
            db.update("UPDATE upstream SET host='localhost',port=? WHERE id=?",port,upstream);
            String rev=protectedFixture();
            var iface=CapabilityModels.decode((String)confirmation(rev).get("snapshot_json")).interfaces().getFirst();
            var settings=new LegacyMcpOwnerProcess.Mount(cap,rev,iface.interfaceId(),mount,"public.fixture.invalid","/upstream","/upstream/sse");
            LegacyMcpPackagedOwnerFixture.verifyReleaseProbe(work,origin,settings,enrolled->{
                String id=acceptProtectedStage(rev,enrolled);
                var observer=mock(LegacyMcpReleaseOwnerObserver.class);
                when(observer.observe(any(),any(),any())).thenReturn(new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),enrolled));
                var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
                stage.verifyAndAdvance(id,LEASE);
                var fixture=new ProbeFixture(id,"/mcp-servers/"+LegacyMcpRevision.previewName(id),stage.verifyBeforeMount(id,LEASE),
                    new LegacyMcpReleaseProbePermit(db,vault));
                beginProbe(fixture);
                var permit=fixture.permits().issue(fixture.binding(),LEASE);
                assertStageDidNotApply(id);
                return new LegacyMcpPackagedOwnerFixture.ProbeGrant(id,permit.authorization(),()->assertTrue(fixture.permits().revoke(id,LEASE)));
            });
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="BOUNDARY_PACKAGED_PROJECTION_WORK", matches="/private/tmp/legacy-mcp-wire-[A-Za-z0-9_]+")
    void packagedReleaseProbeUsesExactProjectionOnBothStockReplicas() throws Exception {
        var work=Path.of(System.getenv("BOUNDARY_PACKAGED_PROJECTION_WORK"));
        var ns=Files.readString(work.resolve("isolated-namespace")).strip();
        assertTrue(ns.matches("legacy-mtls-[a-f0-9]{12}"));
        var gw=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
            "kind-ai-platform-native-boundary","https://127.0.0.1:1","https://127.0.0.1:1","higress-boundary","higress",ns,
            "key-auth.internal","capture","default",files.resolve("identity").toString(),files.resolve("ca.der").toString(),""));
        try(var origin=new LegacyMcpPackagedOwnerFixture.ProbeOrigin(Files.createDirectory(work.resolve("business")))) {
            int port=origin.origin().getPort();
            service.put("domain","localhost");service.put("port",port);
            db.update("UPDATE upstream SET host='localhost',port=? WHERE id=?",port,upstream);
            String rev=protectedFixture();
            var iface=CapabilityModels.decode((String)confirmation(rev).get("snapshot_json")).interfaces().getFirst();
            var settings=new LegacyMcpOwnerProcess.Mount(cap,rev,iface.interfaceId(),mount,"higress-gateway","/upstream","/upstream/sse");
            LegacyMcpPackagedOwnerFixture.verifyProjectedGateway(work,origin,settings,enrolled->{
                String id=acceptProtectedStage(rev,enrolled);
                var observer=mock(LegacyMcpReleaseOwnerObserver.class);
                var epoch="1".repeat(64); // This fixture isolates delivery from production owner enrollment.
                when(observer.observe(any(),any(),any())).thenReturn(new LegacyMcpReleaseOwnerObserver.Observation(epoch,enrolled));
                var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
                stage.verifyAndAdvance(id,LEASE);
                var binding=stage.verifyBeforeMount(id,LEASE);
                var fixture=new ProbeFixture(id,"/mcp-servers/"+LegacyMcpRevision.previewName(id),binding,
                    new LegacyMcpReleaseProbePermit(db,vault));
                var renewal=new CapabilityExecution(catalog,mock(CapabilityNativeAdapter.class),catalog.legacyMcpInventory);
                renewal.close(); // No dispatcher is started; only the fenced SQL renewal is used.
                return new LegacyMcpPackagedOwnerFixture.ProjectedProbe(fixture.path(),
                    LegacyMcpProtectedNativeProjectionTest.exportBundle(gw,binding,"Kubernetes"),()->renewal.renew(id,LEASE),generation->{
                        stage.verifyBeforeMount(id,LEASE).requireCurrent(vault,binding.seal(vault));
                        var target=new LegacyMcpProtectedPreviewStage.Target(epoch,generation);
                        var attempt=KeyVault.id("probe");
                        // Fixture-only phase transition; the Python driver owns native objects and readback.
                        assertEquals(1,db.update("""
                            UPDATE capability_job SET phase=?, legacy_mcp_probe_attempt=?,
                              legacy_mcp_probe_owner_epoch=?, legacy_mcp_probe_target_generation=?
                            WHERE id=? AND phase=? AND state='EXECUTING' AND BINARY lease_token=BINARY ?
                              AND lease_until>CURRENT_TIMESTAMP(6) AND legacy_mcp_probe_attempt IS NULL
                              AND legacy_mcp_probe_owner_epoch IS NULL AND legacy_mcp_probe_target_generation IS NULL
                            """,LegacyMcpReleaseProbePermit.PHASE,attempt,target.ownerEpoch(),target.generation(),
                            id,LegacyMcpProtectedReleaseAdmission.PREPARE,LEASE));
                        var permit=fixture.permits().issue(binding,LEASE,attempt,target);
                        assertStageDidNotApply(id);
                        return new LegacyMcpPackagedOwnerFixture.ProjectedGrant(
                            new LegacyMcpPackagedOwnerFixture.ProbeGrant(id,permit.authorization(),
                                ()->assertTrue(fixture.permits().revoke(id,LEASE,attempt))),attempt,()->{
                                assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
                                var claimed=new LegacyMcpProtectedQueue(catalog).claimRecovery();
                                assertNotNull(claimed);assertEquals(id,claimed.id());
                                assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM legacy_mcp_release_probe_permit WHERE job_id=?",Integer.class,id));
                                assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
                                assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
                            });
                    });
            });
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named="BOUNDARY_PACKAGED_GATEWAY_WORK", matches="/private/tmp/legacy-upstream-mtls-[A-Za-z0-9_]+")
    void packagedOwnerServesBothStockGatewayReplicas() throws Exception {
        var mount = activeAccessMount();
        var a = accessCaller(); var b = accessCaller();
        var scope = encode(List.of(mount.interfaceId()));
        var grantA = accessGrant(a, scope);
        accessGrant(b, scope);
        var access = new LegacyMcpCommittedAccess(db, vault);
        var route = access.authorize(mount, a.key()).orElseThrow().route();
        try (var origin = new LegacyMcpSqlHttpFixture(files, mount, route, access)) {
            LegacyMcpPackagedOwnerFixture.verifyGateway(Path.of(System.getenv("BOUNDARY_PACKAGED_GATEWAY_WORK")),
                files, origin, mount, route, a.key(), b.key(),
                () -> assertEquals(1, db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?", grantA)));
        }
    }

    @Test void privateTlsListenersReadCommittedSqlOnTheOriginalApplicationStreams() throws Exception {
        var isolatedGatewayWork = System.getenv("BOUNDARY_LEGACY_STOCK_GATEWAY_WORK");
        if (isolatedGatewayWork != null) {
            privateTlsListenersReadCommittedSqlThroughStockGateway(Path.of(isolatedGatewayWork));
            return;
        }
        var formal=activeAccessMount();var a=accessCaller();var b=accessCaller();
        var access=new LegacyMcpCommittedAccess(db,vault);
        String scope=encode(List.of(formal.interfaceId()));
        String grantA=accessGrant(a,scope);
        accessGrant(b,scope);
        var route=access.authorize(formal,a.key()).orElseThrow().route();
        try(var fixture=new LegacyMcpSqlHttpFixture(files,formal,route,access);
            var streamA=fixture.open(a.key());var streamB=fixture.open(b.key())) {
            String pathA=fixture.publicMessage(streamA),pathB=fixture.publicMessage(streamB);
            assertNotEquals(pathA,pathB);
            assertEquals(2,fixture.gets.get());
            String initialA=fixture.proof(a.key(),"POST",pathA),initialB=fixture.proof(b.key(),"POST",pathB);
            assertEquals(202,fixture.post(a.key(),pathA,initialA,11));
            assertEquals(202,fixture.post(b.key(),pathB,initialB,22));
            LegacyMcpSqlHttpFixture.rpc(streamA,11);
            LegacyMcpSqlHttpFixture.rpc(streamB,22);
            assertEquals(403,fixture.authStatus(a.key(),pathB));
            assertEquals(403,fixture.authStatus(b.key(),pathA));
            assertEquals(403,fixture.post(a.key(),pathA,initialA,31));
            assertEquals(2,fixture.posts.get());
            String beforeRevoke=fixture.proof(a.key(),"POST",pathA);
            assertEquals(1,db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?",grantA));
            assertEquals(403,fixture.post(a.key(),pathA,beforeRevoke,32));
            assertEquals(403,fixture.authStatus(a.key(),pathA));
            assertEquals(2,fixture.posts.get());
            assertEquals(202,fixture.post(b.key(),pathB,fixture.proof(b.key(),"POST",pathB),44));
            LegacyMcpSqlHttpFixture.rpc(streamB,44);
            assertEquals(3,fixture.posts.get());
            assertEquals(2,fixture.gets.get());
            assertEquals(0,fixture.rejectedBusiness.get());
        }
    }

    private void privateTlsListenersReadCommittedSqlThroughStockGateway(Path work) throws Exception {
        var harness = new LegacyMcpStockGatewayFixture(work);
        var formal=activeAccessMount();var a=accessCaller();var b=accessCaller();
        var access=new LegacyMcpCommittedAccess(db,vault);
        String scope=encode(List.of(formal.interfaceId()));
        String grantA=accessGrant(a,scope);
        accessGrant(b,scope);
        var route=access.authorize(formal,a.key()).orElseThrow().route();
        Runnable revokeA=()->assertEquals(1,db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?",grantA));
        if (Files.isRegularFile(work.resolve("test-owner-restart"))) {
            harness.ownerRestart(formal,route,a.key(),b.key(),revokeA);
        } else {
            try(var fixture=new LegacyMcpSqlHttpFixture(files,formal,route,access,harness.wiring)) {
                harness.run(fixture,route,a.key(),b.key(),revokeA);
            }
        }
    }

    @Test void legacyCommittedAccessRefusesUnreadableStateAndInvalidSeal() {
        var formal=activeAccessMount();var a=accessCaller();var access=new LegacyMcpCommittedAccess(db,vault);
        accessGrant(a,encode(List.of(formal.interfaceId())));
        assertTrue(access.authorize(formal,a.key()).isPresent());
        db.update("UPDATE capability_revision SET config_digest=? WHERE id=?",vault.fingerprint("invalid"),formal.revisionId());
        var invalid=assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->access.authorize(formal,a.key()));
        assertNull(invalid.getCause());
        var disconnected=new LegacyMcpCommittedAccess(new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:mysql://127.0.0.1:1/fixture?connectTimeout=300","fixture","fixture")),vault);
        var unavailable=assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->disconnected.authorize(formal,a.key()));
        assertNull(unavailable.getCause());
        catalog.tx.executeWithoutResult(tx->assertThrows(LegacyMcpCommittedAccess.Unavailable.class,
            ()->access.authorize(formal,a.key())));
        assertEquals(invalid.getMessage(),unavailable.getMessage());
    }

    @Test void persistedConfirmationSurvivesReloadButCannotLaunchAnExactPathJob(){
        String rev=draft(List.of(legacy()));
        var response=freeze(rev);
        var row=confirmation(rev);
        var snapshot=(Snapshot)response.get("configuration");
        var restored=new LegacyMcpRevision(catalog).load(rev,snapshot);
        assertEquals(List.of(mount),restored.mounts().stream().map(LegacyMcpRoute::publicPrefix).toList());
        assertEquals(mount+"/sse",restored.mounts().getFirst().publicSsePath());
        assertTrue(LegacyMcpRevision.exact(snapshot).interfaces().isEmpty());
        assertNotEquals(vault.fingerprint(encode(snapshot)),row.get("config_digest"));
        assertFalse(encode(response).contains("config-uid"));
        assertFalse(encode(response).contains("legacy_mcp_intent"));
        assertFalse(row.get("legacy_mcp_intent").toString().contains("mcp-fixture"));
        catalog.reviewRequest(actor,cap,rev,2);
        catalog.review(actor,cap,rev,3,true);
        code(LegacyMcpRevision.PUBLICATION_UNAVAILABLE,()->catalog.release(actor,cap,rev,capVersion(),"release",true,false));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    @Test void marketProtectedReleaseReservesThroughTheReviewedEntryAndActualScheduler() throws Exception {
        String rev=protectedFixture();
        String id=KeyVault.id("release");
        var owner=admissionOwner(rev);
        var delivery=mock(LegacyMcpProtectedDeliveryObserver.class);
        var observed=observedOwner(rev,"c");
        when(delivery.resolveEnrollment(eq(observed),any())).thenReturn(id);
        // Simulate a definitive pre-write delivery conflict; this method is downstream of the
        // scheduler, SQL fences and the sequence's owner phase, but before any native write.
        doAnswer(call->{
            assertEquals(id,((LegacyMcpProtectedReleaseBinding)call.getArgument(0)).job().jobId());
            assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
            ((Runnable)call.getArgument(1)).run();
            throw LegacyMcpProtectedReleaseBinding.conflict();
        }).when(delivery).requireEnrolled(any(),any());
        try(var worker=marketReleaseWorker(owner,delivery)) {
            releaseWorkerAvailable(worker);
            code("FIRST_REVIEW_REQUIRED",()->catalog.release(actor,cap,rev,capVersion(),"release",true,false));
            verifyNoInteractions(owner,delivery);
            catalog.reviewRequest(actor,cap,rev,2);
            var products=new ProductResources(catalog);
            code("VERSION_CONFLICT",()->products.approveAndRelease(actor,cap,rev,2,"combined",true));
            code("LEGACY_MCP_SEPARATE_APPROVAL_REQUIRED",()->products.approveAndRelease(actor,cap,rev,3,"combined",true));
            assertEquals("PENDING",confirmation(rev).get("review_state"));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM product_decision_note WHERE resource_id=?",Integer.class,rev));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,cap));
            verifyNoInteractions(owner,delivery);
            products.review(actor,cap,rev,3,true,null);
            assertEquals("APPROVED",confirmation(rev).get("review_state"));
            long version=capVersion();
            var operation=catalog.release(actor,cap,rev,version,"release",true,false);
            assertEquals(id,operation.get("operationId"));
            assertEquals("ACCEPTED",operation.get("state"));
            assertEquals(operation,catalog.release(actor,cap,rev,version,"release",true,false));
            verify(delivery,times(1)).resolveEnrollment(any(),any());
            assertEquals(Set.of(mount,"/mcp-servers/"+LegacyMcpRevision.previewName(id)),Set.copyOf(db.queryForList(
                "SELECT path FROM capability_mcp_mount_claim WHERE capability_id=?",String.class,cap)));
            assertFalse(new CapabilityExecution(catalog,new CapabilityNativeAdapter(catalog,
                new NativeCaptureConfiguration(false,""),connection)).runOne());
            try(var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
                context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "fixture",Map.of("platform.capability-native.legacy-mcp-protected-release-enabled","true")));
                context.registerBean(org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor.class);
                context.registerBean(LegacyMcpProtectedReleaseWorker.class,()->worker);
                context.refresh();
                long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
                while(!"BLOCKED".equals(catalog.operation(actor,id).get("state")) && System.nanoTime()<until)
                    Thread.sleep(40);
                var stopped=catalog.operation(actor,id);
                assertEquals("BLOCKED",stopped.get("state"));
                assertEquals("LEGACY_MCP_PROTECTED_BINDING_CHANGED",stopped.get("errorCode"));
                assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,stopped.get("phase"));
                verify(delivery,times(1)).requireEnrolled(any(),any());
            }
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
            assertNull(db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",cap).get("active_revision_id"));
        }
    }

    @Test void marketProtectedReleaseRevalidatesSourceAfterIndependentObservationAndDoesNotReserve() {
        String rev=protectedFixture();
        approveLegacy(rev);
        var owner=admissionOwner(rev);
        var delivery=mock(LegacyMcpProtectedDeliveryObserver.class);
        when(delivery.resolveEnrollment(any(),any())).thenReturn(KeyVault.id("release"));
        var read=new java.util.concurrent.atomic.AtomicInteger();
        var first=new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),observedOwner(rev,"c"));
        doAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            ((Runnable)call.getArgument(2)).run();
            if(read.incrementAndGet()==2)db.update("UPDATE upstream SET scheme='HTTP' WHERE id=?",upstream);
            return first;
        }).when(owner).observe(any(),any(),any());
        try(var worker=marketReleaseWorker(owner,delivery)) {
            releaseWorkerAvailable(worker);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->catalog.release(actor,cap,rev,capVersion(),"release",true,false));
        }
        assertEquals(2,read.get());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals("READY",confirmation(rev).get("state"));
    }

    private void approveLegacy(String rev) {
        catalog.reviewRequest(actor,cap,rev,2);
        catalog.review(actor,cap,rev,3,true);
    }

    private LegacyMcpReleaseOwnerObserver admissionOwner(String rev) {
        var owner=mock(LegacyMcpReleaseOwnerObserver.class);
        var first=new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),observedOwner(rev,"c"));
        when(owner.observe(any(),any(),any())).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            ((Runnable)call.getArgument(2)).run();
            return first;
        });
        return owner;
    }

    private LegacyMcpProtectedReleaseWorker marketReleaseWorker(LegacyMcpReleaseOwnerObserver owner,
        LegacyMcpProtectedDeliveryObserver delivery) {
        var adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),connection);
        var projection=new LegacyMcpProtectedNativeProjection(connection,URI.create("https://plugins.invalid/ext-auth.wasm"));
        return new LegacyMcpProtectedReleaseWorker(adapter,catalog.legacyMcpInventory,owner,
            new LegacyMcpProtectedOwnerStage(catalog,owner),projection,delivery,mock(LegacyMcpProtectedPreviewStage.class));
    }

    private void releaseWorkerAvailable(LegacyMcpProtectedReleaseWorker worker) {
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<LegacyMcpProtectedReleaseWorker> provider=
            mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(worker);
        catalog.protectedReleaseWorkers=provider;
    }

    @Test void dedicatedAdmissionReservesBothWholeMountsInTheCatalogTransaction(){
        String rev=draft(List.of(legacy()));freeze(rev);
        String id=KeyVault.id("release");var admission=new LegacyMcpReleaseAdmission(catalog);
        assertThrows(IllegalStateException.class,()->admission.reserve(id,cap,actor,rev,null));
        catalog.tx.executeWithoutResult(tx->admission.reserve(id,cap,actor,rev,null));
        assertEquals(Set.of(mount, "/mcp-servers/"+LegacyMcpRevision.previewName(id)),Set.copyOf(db.queryForList(
            "SELECT path FROM capability_mcp_mount_claim WHERE capability_id=?",String.class,cap)));
        var job=db.queryForMap("SELECT phase,encrypted_context,state,execution_profile FROM capability_job WHERE id=?",id);
        assertEquals(LegacyMcpReleaseAdmission.PHASE,job.get("phase"));
        assertEquals(LegacyMcpReleaseAdmission.PROFILE,job.get("execution_profile"));
        assertEquals("ACCEPTED",job.get("state"));assertNull(job.get("encrypted_context"));
    }

    @Test void protectedAdmissionKeepsTheFirstOwnerAcrossRetriesWithoutGivingTheOrdinaryWorkerAnyLease(){
        String rev=protectedFixture();String id=KeyVault.id("release");
        var admission=new LegacyMcpProtectedReleaseAdmission(catalog);
        assertThrows(IllegalStateException.class,()->admission.reserve(id,cap,actor,rev,null,observedOwner(rev,"c")));
        catalog.tx.executeWithoutResult(tx->{admission.reserve(id,cap,actor,rev,null,observedOwner(rev,"c"));tx.setRollbackOnly();});
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE id=?",Integer.class,id));
        catalog.tx.executeWithoutResult(tx->{
            admission.reserve(id,cap,actor,rev,null,observedOwner(rev,"c"));
            db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?",id,cap);
            db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",rev);
        });
        var job=db.queryForMap("SELECT * FROM capability_job WHERE id=?",id);
        String seal=(String)job.get("legacy_mcp_protected_binding");
        assertNotNull(seal);assertFalse(seal.contains("mcp.invalid"));assertNull(job.get("encrypted_context"));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PROFILE,job.get("execution_profile"));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,job.get("phase"));
        assertEquals(Set.of(mount,"/mcp-servers/"+LegacyMcpRevision.previewName(id)),Set.copyOf(db.queryForList(
            "SELECT path FROM capability_mcp_mount_claim WHERE capability_id=?",String.class,cap)));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->admission.requireCurrent(job,LEASE,observedOwner(rev,"c")));
        var adapter=spy(new AuthNative());
        var worker=new CapabilityExecution(catalog,adapter);
        try{worker.runOne();}finally{worker.close();}
        assertEquals("ACCEPTED",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        db.update("UPDATE capability_job SET state='EXECUTING',lease_token=?,lease_until=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)) WHERE id=?",LEASE,id);
        assertEquals(URI.create("https://mcp.invalid:8080"),new LegacyMcpProtectedReleaseAdmission(catalog)
            .requireCurrent(job,LEASE,observedOwner(rev,"c")).businessOrigin());
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->admission.requireCurrent(job,LEASE,observedOwner(rev,"d")));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->admission.requireCurrent(job,"different-lease",observedOwner(rev,"c")));
        db.update("DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?","/mcp-servers/"+LegacyMcpRevision.previewName(id),cap);
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->admission.requireCurrent(job,LEASE,observedOwner(rev,"c")));
        assertEquals(seal,db.queryForObject("SELECT legacy_mcp_protected_binding FROM capability_job WHERE id=?",String.class,id));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
    }

    @Test void protectedQueueClaimsOnceAndFencesTheOldWorkerAfterExpiry() throws Exception {
        String id=untouchedQueueFixture();
        var one=new LegacyMcpProtectedQueue(catalog);
        var two=new LegacyMcpProtectedQueue(catalog);
        var ready=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{ready.await(5,java.util.concurrent.TimeUnit.SECONDS);return one.claim();});
            var b=pool.submit(()->{ready.await(5,java.util.concurrent.TimeUnit.SECONDS);return two.claim();});
            var left=a.get(10,java.util.concurrent.TimeUnit.SECONDS);
            var right=b.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue((left==null)!=(right==null));
            var old=left!=null?left:right;
            assertEquals(id,old.id());assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,old.phase());
            one.renew(old);assertNull(two.claim());
            expireProtectedLease(id);
            code("LEASE_LOST",()->one.renew(old));
            var replacement=two.claim();assertNotNull(replacement);assertEquals(id,replacement.id());
            assertNotEquals(old.token(),replacement.token());
            code("LEASE_LOST",()->one.fail(old,"STALE_WORKER",true));
            assertEquals(replacement.token(),db.queryForObject("SELECT lease_token FROM capability_job WHERE id=?",String.class,id));
            assertEquals(2,db.queryForObject("SELECT attempts FROM capability_job WHERE id=?",Integer.class,id));
            two.fail(replacement,"DEPLOYMENT_NOT_AVAILABLE",false);
        }
        assertEquals("BLOCKED",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
    }

    @Test void protectedQueueReattestsTheSameBindingOnRealClaimAndOnlyRetriesBeforeWrites() {
        String rev=protectedFixture(),id=untouchedQueueFixture(rev);
        var observer=mock(LegacyMcpReleaseOwnerObserver.class);
        when(observer.observe(any(),any(),any())).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            ((Runnable)call.getArgument(2)).run();
            return new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),observedOwner(rev,"c"));
        });
        var queue=new LegacyMcpProtectedQueue(catalog);
        var lease=queue.claim();assertNotNull(lease);assertEquals(id,lease.id());
        var owner=new LegacyMcpProtectedOwnerStage(catalog,observer);
        owner.verifyAndAdvance(id,lease.token());
        assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
        queue.fail(lease,"DEPLOYMENT_NOT_AVAILABLE",true);
        assertNull(queue.claim(),"retry backoff must use database time");
        db.update("UPDATE capability_job SET next_run_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?",id);
        var retry=queue.claim();assertNotNull(retry);assertEquals(id,retry.id());
        assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,retry.phase());
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->owner.verifyBeforeMount(id,lease.token()));
        assertEquals(URI.create("https://mcp.invalid:8080"),owner.verifyBeforeMount(id,retry.token()).businessOrigin());
        verify(observer,times(4)).observe(any(),any(),any());
        assertStageDidNotApply(id);
        db.update("UPDATE capability_job SET legacy_mcp_probe_attempt='reserved-fixture' WHERE id=?",id);
        queue.fail(retry,"PREVIEW_NOT_PROVEN",true);
        assertEquals("BLOCKED",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        assertNull(queue.claim());
    }

    @Test void protectedQueueNeverReclaimsNativeIntentPreviewOrAnotherProfile() {
        String id=untouchedQueueFixture();
        var queue=new LegacyMcpProtectedQueue(catalog);
        var lease=queue.claim();assertNotNull(lease);assertEquals(id,lease.id());
        db.update("UPDATE capability_job SET execution_profile='ORDINARY' WHERE id=?",id);
        expireProtectedLease(id);
        assertNull(queue.claim());
        assertEquals(lease.token(),db.queryForObject("SELECT lease_token FROM capability_job WHERE id=?",String.class,id));
        db.update("UPDATE capability_job SET execution_profile=?,legacy_mcp_probe_attempt='interrupted-preview' WHERE id=?",
            LegacyMcpProtectedReleaseAdmission.PROFILE,id);
        assertNull(queue.claim());
        assertProtectedRecoveryRequired(id);
        // Cancellation can record intent but cannot discard the preview attempt or its mount claims.
        assertEquals("ROLLBACK_REQUESTED",catalog.cancel(actor,id,capVersion(),"cancel-interrupted-preview").get("state"));
        assertNull(queue.claim());
        assertProtectedCancellationPending(id,2);
        assertEquals("interrupted-preview",db.queryForObject("SELECT legacy_mcp_probe_attempt FROM capability_job WHERE id=?",String.class,id));
        assertEquals(1,db.queryForObject("SELECT attempts FROM capability_job WHERE id=?",Integer.class,id));
    }

    @Test void protectedQueueParksARealUncertainIntentOnlyAfterTheWorkerLeaseExpires() {
        var f=new NativeJournalFixture();String id=f.probe.id();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.loseResponse="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertEquals("CREATING",f.state(step));
        assertEquals(1,f.creates);
        var queue=new LegacyMcpProtectedQueue(catalog);
        assertNull(queue.claim());
        assertEquals("EXECUTING",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        code("EXECUTOR_BUSY",()->catalog.cancel(actor,id,capVersion(),"cancel-active-worker"));
        expireProtectedLease(id);
        assertNull(queue.claim());
        assertProtectedRecoveryRequired(id);
        var oldLease=new LegacyMcpProtectedQueue.Lease(id,LegacyMcpProtectedReleaseAdmission.PREPARE,LEASE);
        code("LEASE_LOST",()->queue.renew(oldLease));
        code("LEASE_LOST",()->queue.fail(oldLease,"STALE",true));
        assertNull(queue.claim());
        assertEquals("ROLLBACK_REQUESTED",catalog.cancel(actor,id,capVersion(),"cancel-interrupted-write").get("state"));
        assertNull(queue.claim());
        assertProtectedCancellationPending(id,2);
        assertEquals("CREATING",f.state(step));
        assertEquals(1,f.creates);assertEquals(0,f.updates);assertEquals(0,f.deletes);
    }

    @Test void protectedCheckpointRenewsBothAndRollsBackEitherFailedLease() {
        var queue=new LegacyMcpProtectedQueue(catalog);
        String id=untouchedQueueFixture();
        var lease=queue.claim();assertNotNull(lease);assertEquals(id,lease.id());
        try(var writer=new NativeMutationLease(db,catalog.tx).acquire(id)){
            db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,15,CURRENT_TIMESTAMP(6)) WHERE id=?",id);
            db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,15,CURRENT_TIMESTAMP(6)) WHERE id=1");
            queue.renew(lease,writer);
            assertTrue(db.queryForObject("SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_until)>=70 FROM capability_job WHERE id=?",Boolean.class,id));
            assertTrue(db.queryForObject("SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_until)>=55 FROM native_mutation_lease WHERE id=1",Boolean.class));
            var writerTime=db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1");
            var wrongToken=new LegacyMcpProtectedQueue.Lease(id,lease.phase(),"not-the-current-token");
            code("LEASE_LOST",()->queue.renew(wrongToken,writer));
            assertEquals(writerTime,db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1"));
            expireProtectedLease(id);
            var jobTime=db.queryForMap("SELECT lease_until FROM capability_job WHERE id=?",id);
            code("LEASE_LOST",()->queue.renew(lease,writer));
            assertEquals(writerTime,db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1"));
            assertEquals(jobTime,db.queryForMap("SELECT lease_until FROM capability_job WHERE id=?",id));
            db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,15,CURRENT_TIMESTAMP(6)) WHERE id=?",id);
            jobTime=db.queryForMap("SELECT lease_until FROM capability_job WHERE id=?",id);
            db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=1");
            code("NATIVE_WRITER_LEASE_LOST",()->queue.renew(lease,writer));
            assertEquals(jobTime,db.queryForMap("SELECT lease_until FROM capability_job WHERE id=?",id));
            assertTrue(db.queryForObject("SELECT lease_until<CURRENT_TIMESTAMP(6) FROM native_mutation_lease WHERE id=1",Boolean.class));
        }
    }

    @Test void protectedCheckpointStopsAfterProofLosesTheJobAndBeforeTheMutation() {
        var f=new NativeJournalFixture();
        var queue=new LegacyMcpProtectedQueue(catalog);
        String id=f.probe.id();
        var lease=new LegacyMcpProtectedQueue.Lease(id,LegacyMcpProtectedReleaseAdmission.PREPARE,LEASE);
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        try(var writer=f.writer()){
            Runnable checkpoint=()->queue.renew(lease,writer);
            code("LEASE_LOST",()->f.journal.advance(step,LEASE,writer,checkpoint,()->{
                assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                expireProtectedLease(id);
            }));
            assertEquals("PLANNED",f.state(step));
            assertTrue(f.live.isEmpty());
            assertEquals(0,f.creates+f.updates+f.deletes);
        }
        assertNull(queue.claim());
        assertProtectedRecoveryRequired(id);
    }

    @Test void protectedQueueFencesActiveCancellationAndRestoresUntouchedExpiredClaim() {
        String id=untouchedQueueFixture();
        var queue=new LegacyMcpProtectedQueue(catalog);
        var lease=queue.claim();assertNotNull(lease);assertEquals(id,lease.id());
        code("EXECUTOR_BUSY",()->catalog.cancel(actor,id,capVersion(),"cancel-live-untouched"));
        expireProtectedLease(id);
        assertEquals("CANCELLED",catalog.cancel(actor,id,capVersion(),"cancel-expired-untouched").get("state"));
        assertNull(queue.claim());
        code("LEASE_LOST",()->queue.renew(lease));
        assertEquals("DRAFT",catalog.get(actor,cap).get("status"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    private void assertProtectedRecoveryRequired(String id){
        var actual=db.queryForMap("SELECT state,error_code,lease_token,lease_until FROM capability_job WHERE id=?",id);
        assertEquals("BLOCKED",actual.get("state"));
        assertEquals(LegacyMcpProtectedQueue.RECOVERY_REQUIRED,actual.get("error_code"));
        assertNull(actual.get("lease_token"));assertNull(actual.get("lease_until"));
        assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    private String untouchedQueueFixture(){return untouchedQueueFixture(protectedFixture());}
    private String untouchedQueueFixture(String rev){
        String id=acceptProtectedStage(rev);
        db.update("UPDATE capability_job SET state='ACCEPTED',lease_token=NULL,lease_until=NULL WHERE id=?",id);
        return id;
    }
    private void expireProtectedLease(String id){
        db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?",id);
    }

    @Test void protectedOwnerCheckReattestsBeforePersistingOnlyTheNextPhase(){
        String rev=protectedFixture();String id=acceptProtectedStage(rev);
        var observer=mock(LegacyMcpReleaseOwnerObserver.class);
        var owner=observedOwner(rev,"c");
        var inputs=new LegacyMcpRevision(catalog).releaseInputs(db.queryForMap("SELECT * FROM capability_job WHERE id=?",id));
        var route=inputs.plan().route().publicRoute();
        when(observer.observe(eq(inputs.scope()),eq(route),any())).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            Runnable lease=call.getArgument(2);lease.run();
            assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,protectedPhase(id));
            lease.run();
            return new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),owner);
        });
        var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
        assertThrows(IllegalStateException.class,()->catalog.tx.executeWithoutResult(tx->stage.verifyAndAdvance(id,LEASE)));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(id,"stale-lease"));
        verifyNoInteractions(observer);
        stage.verifyAndAdvance(id,LEASE);
        assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(id,LEASE));
        verify(observer,times(2)).observe(eq(inputs.scope()),eq(route),any());
        assertStageDidNotApply(id);
    }

    @Test void protectedOwnerCheckDoesNotAdvanceAcrossRuntimeOwnerLeaseOrClaimChanges(){
        String rev=protectedFixture();String id=acceptProtectedStage(rev);
        var observer=mock(LegacyMcpReleaseOwnerObserver.class);
        var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
        var owner=observedOwner(rev,"c");
        var first=new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),owner);
        when(observer.observe(any(),any(),any())).thenReturn(first,
            new LegacyMcpReleaseOwnerObserver.Observation("2".repeat(64),owner));
        code("LEGACY_MCP_RELEASE_OWNER_UNAVAILABLE",()->stage.verifyAndAdvance(id,LEASE));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,protectedPhase(id));
        reset(observer);
        when(observer.observe(any(),any(),any())).thenReturn(new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),observedOwner(rev,"d")));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(id,LEASE));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,protectedPhase(id));
        String preview="/mcp-servers/"+LegacyMcpRevision.previewName(id);
        reset(observer);
        when(observer.observe(any(),any(),any())).thenAnswer(call->{
            db.update("UPDATE capability_job SET lease_token='replacement-lease' WHERE id=?",id);
            ((Runnable)call.getArgument(2)).run();return first;
        });
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(id,LEASE));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,protectedPhase(id));
        db.update("UPDATE capability_job SET lease_token=? WHERE id=?",LEASE,id);
        reset(observer);
        when(observer.observe(any(),any(),any())).thenReturn(first).thenAnswer(call->{
            db.update("DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?",preview,cap);
            return first; // Simulate a change after the transport's final lease callback.
        });
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(id,LEASE));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PHASE,protectedPhase(id));
        assertStageDidNotApply(id);
    }

    @Test void protectedMountRequiresFreshAttestationOnEveryAttempt(){
        String rev=protectedFixture();String id=acceptProtectedStage(rev);
        var observer=mock(LegacyMcpReleaseOwnerObserver.class);
        var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
        var owner=observedOwner(rev,"c");
        var first=new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),owner);
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyBeforeMount(id,LEASE));
        verifyNoInteractions(observer);
        when(observer.observe(any(),any(),any())).thenReturn(first);
        stage.verifyAndAdvance(id,LEASE);
        assertThrows(IllegalStateException.class,()->catalog.tx.executeWithoutResult(tx->stage.verifyBeforeMount(id,LEASE)));
        var next=new LegacyMcpReleaseOwnerObserver.Observation("2".repeat(64),owner);
        when(observer.observe(any(),any(),any())).thenReturn(next);
        assertEquals(owner,stage.verifyBeforeMount(id,LEASE).owner());
        when(observer.observe(any(),any(),any())).thenReturn(next,
            new LegacyMcpReleaseOwnerObserver.Observation("3".repeat(64),owner));
        code("LEGACY_MCP_RELEASE_OWNER_UNAVAILABLE",()->stage.verifyBeforeMount(id,LEASE));
        verify(observer,times(6)).observe(any(),any(),any());
        assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
        assertStageDidNotApply(id);
    }

    @Test void protectedMountRechecksLeaseClaimsAndFrozenScopeAfterPrivateReads(){
        String rev=protectedFixture();String id=acceptProtectedStage(rev);
        var observer=mock(LegacyMcpReleaseOwnerObserver.class);
        var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
        var first=new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),observedOwner(rev,"c"));
        when(observer.observe(any(),any(),any())).thenReturn(first);
        stage.verifyAndAdvance(id,LEASE);
        when(observer.observe(any(),any(),any())).thenReturn(first).thenAnswer(call->{
            db.update("UPDATE capability_job SET lease_token='replacement-lease' WHERE id=?",id);
            return first;
        });
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyBeforeMount(id,LEASE));
        db.update("UPDATE capability_job SET lease_token=? WHERE id=?",LEASE,id);
        int originalPort=db.queryForObject("SELECT port FROM upstream WHERE id=?",Integer.class,upstream);
        when(observer.observe(any(),any(),any())).thenReturn(first).thenAnswer(call->{
            db.update("UPDATE upstream SET port=? WHERE id=?",originalPort+1,upstream);
            return first;
        });
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyBeforeMount(id,LEASE));
        db.update("UPDATE upstream SET port=? WHERE id=?",originalPort,upstream);
        when(observer.observe(any(),any(),any())).thenReturn(first).thenAnswer(call->{
            db.update("DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?",
                "/mcp-servers/"+LegacyMcpRevision.previewName(id),cap);
            return first;
        });
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyBeforeMount(id,LEASE));
        assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
        assertStageDidNotApply(id);
    }

    @Test void releaseProbePermitIsOnlyForTheInternalPrefixAndEnrolledOwner(){
        var f=probeFixture();
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.permits().issue(f.binding(),LEASE));
        beginProbe(f);
        var permit=f.permits().issue(f.binding(),LEASE);
        assertFalse(permit.toString().contains(permit.authorization()));
        var decision=f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization()).orElseThrow();
        assertEquals(f.id(),decision.jobId());
        assertEquals(f.path()+"/sse",decision.route().publicSsePath());
        assertTrue(f.permits().authorize(f.owner(),f.owner().publicAuthority(),mount,permit.authorization()).isEmpty());
        assertTrue(f.permits().authorize(f.owner(),"other.example.invalid",f.path(),permit.authorization()).isEmpty());
        assertTrue(f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),"Bearer "+vault.generate()).isEmpty());
        assertTrue(f.permits().authorize(observedOwner(f.owner().mount().revisionId(),"d"),
            f.owner().publicAuthority(),f.path(),permit.authorization()).isEmpty());
        var committed=new LegacyMcpCommittedAccess(db,vault);
        assertTrue(committed.authorize(new LegacyMcpCommittedAccess.Mount(cap,f.owner().mount().revisionId(),
            f.owner().mount().interfaceId(),mount),permit.authorization().substring(7)).isEmpty());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM credential WHERE fingerprint=?",Integer.class,decision.fingerprint()));
        assertStageDidNotApply(f.id());
    }

    @Test void releaseProbePermitRechecksBothClaimsFrozenBindingAndRevisionOnEachRead(){
        var f=probeFixture();beginProbe(f);
        var permit=f.permits().issue(f.binding(),LEASE);
        for(String path:List.of(mount,f.path())){
            db.update("DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?",path,cap);
            assertFalse(probeAllowed(f,permit));
            db.update("INSERT INTO capability_mcp_mount_claim(path,capability_id) VALUES(?,?)",path,cap);
        }
        var seal=db.queryForObject("SELECT legacy_mcp_protected_binding FROM capability_job WHERE id=?",String.class,f.id());
        db.update("UPDATE capability_job SET legacy_mcp_protected_binding=? WHERE id=?",f.binding().seal(vault),f.id());
        assertFalse(probeAllowed(f,permit));
        db.update("UPDATE capability_job SET legacy_mcp_protected_binding=? WHERE id=?",seal,f.id());
        assertTrue(probeAllowed(f,permit));
        db.update("UPDATE capability_revision SET config_digest=? WHERE id=?","0".repeat(64),f.binding().job().revisionId());
        assertFalse(probeAllowed(f,permit));
    }

    @Test void releaseProbePermitIsRevocableAndCannotTransferToAnotherLeaseOrPhase(){
        var f=probeFixture();beginProbe(f);
        var first=f.permits().issue(f.binding(),LEASE);
        assertTrue(probeAllowed(f,first));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.permits().issue(f.binding(),LEASE));
        String nextLease="new-fixture-lease";
        db.update("UPDATE capability_job SET lease_token=? WHERE id=?",nextLease,f.id());
        assertFalse(probeAllowed(f,first));
        assertFalse(f.permits().revoke(f.id(),LEASE));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.permits().issue(f.binding(),nextLease));
        assertTrue(f.permits().revoke(f.id(),nextLease));
        var second=f.permits().issue(f.binding(),nextLease);
        assertFalse(probeAllowed(f,first));
        assertTrue(probeAllowed(f,second));
        db.update("UPDATE capability_job SET phase='LEGACY_FINAL_VERIFY' WHERE id=?",f.id());
        assertFalse(probeAllowed(f,second));
        assertTrue(f.permits().revoke(f.id(),nextLease));
        assertFalse(f.permits().revoke(f.id(),nextLease));
    }

    @Test void releaseProbePermitUsesDatabaseTimeAndRejectsSnapshotReads(){
        var f=probeFixture();beginProbe(f);
        var permit=f.permits().issue(f.binding(),LEASE);
        assertEquals(1,db.queryForObject("""
            SELECT COUNT(*) FROM legacy_mcp_release_probe_permit p JOIN capability_job j ON j.id=p.job_id
             WHERE p.job_id=? AND p.expires_at<=j.lease_until AND p.expires_at<=TIMESTAMPADD(SECOND,90,CURRENT_TIMESTAMP(6))
            """,Integer.class,f.id()));
        assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->catalog.tx.execute(tx->probeAllowed(f,permit)));
        db.update("UPDATE legacy_mcp_release_probe_permit SET expires_at=CURRENT_TIMESTAMP(6) WHERE job_id=?",f.id());
        assertFalse(probeAllowed(f,permit));
        assertTrue(f.permits().revoke(f.id(),LEASE));
        var second=f.permits().issue(f.binding(),LEASE);
        db.update("UPDATE capability_job SET lease_until=CURRENT_TIMESTAMP(6) WHERE id=?",f.id());
        assertFalse(probeAllowed(f,second));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.permits().issue(f.binding(),LEASE));
    }

    @Test void openProbeProvesOnlyCommittedWithdrawalUnderTheSameLiveFence(){
        var f=probeFixture();beginProbe(f);
        var permit=f.permits().issue(f.binding(),LEASE);
        var opened=f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization()).orElseThrow();
        assertFalse(f.permits().wasWithdrawn(f.owner(),opened));
        assertTrue(f.permits().revoke(f.id(),LEASE));
        assertTrue(f.permits().wasWithdrawn(f.owner(),opened));
        assertFalse(f.permits().wasWithdrawn(observedOwner(f.owner().mount().revisionId(),"d"),opened));
        assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->catalog.tx.execute(tx->f.permits().wasWithdrawn(f.owner(),opened)));
        db.update("UPDATE capability_job SET phase='LEGACY_FINAL_VERIFY' WHERE id=?",f.id());
        assertFalse(f.permits().wasWithdrawn(f.owner(),opened));
        db.update("UPDATE capability_job SET phase=? WHERE id=?",LegacyMcpReleaseProbePermit.PHASE,f.id());
        db.update("UPDATE capability_job SET lease_token=? WHERE id=?","another-lease",f.id());
        assertFalse(f.permits().wasWithdrawn(f.owner(),opened));
        db.update("UPDATE capability_job SET lease_token=? WHERE id=?",LEASE,f.id());
        f.permits().issue(f.binding(),LEASE);
        assertFalse(f.permits().wasWithdrawn(f.owner(),opened));
    }

    @Test void expiredProbeDoesNotProduceAWithdrawalWitness(){
        var f=probeFixture();beginProbe(f);
        var permit=f.permits().issue(f.binding(),LEASE);
        db.update("UPDATE legacy_mcp_release_probe_permit SET expires_at=TIMESTAMPADD(MICROSECOND,800000,CURRENT_TIMESTAMP(6)) WHERE job_id=?",f.id());
        var opened=f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization()).orElseThrow();
        db.queryForObject("SELECT SLEEP(1)",Integer.class);
        assertFalse(f.permits().wasWithdrawn(f.owner(),opened));
        assertTrue(f.permits().revoke(f.id(),LEASE));
        assertFalse(f.permits().wasWithdrawn(f.owner(),opened));
    }

    private record ProbeFixture(String id,String path,LegacyMcpProtectedReleaseBinding binding,LegacyMcpReleaseProbePermit permits){
        LegacyMcpProtectedReleaseBinding.Owner owner(){return binding.owner();}
    }

    @Test void protectedNativeJournalRetiresOnlyTheConfirmedInternalMountAfterPermitRevocation(){
        var f=new NativeJournalFixture();
        var steps=LegacyMcpProtectedNativeJournal.Step.values();
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(steps[1]));
        f.mount();
        var formal=new HashMap<>(f.live.get(steps[1].resource));
        beginProbe(f.probe);f.probe.permits().issue(f.probe.binding(),LEASE);
        f.beginRetirement();
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(steps[3]));
        assertTrue(f.probe.permits().revoke(f.probe.id(),LEASE));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(steps[4]));
        f.advance(steps[3]);f.advance(steps[3]);
        f.advance(steps[4]);f.advance(steps[4]);
        f.journal.verifyRetired(LEASE);
        assertEquals(List.of(3,1,1),List.of(f.creates,f.updates,f.deletes));
        assertEquals(formal,f.live.get(steps[1].resource));
        assertEquals("APPLIED",f.state(steps[4]));
        assertNull(db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",cap).get("active_revision_id"));
    }

    @Test void protectedNativeJournalOnlyOpensPreviewUnderCurrentWriterAfterLiveDelivery(){
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var writers=new NativeMutationLease(db,catalog.tx);
        try(var wrong=writers.acquire("unrelated-fixture")) {
            code("NATIVE_WRITER_LEASE_LOST",()->f.journal.enterPreview(LEASE,wrong,()->fail("Wrong writer reached data-plane check")));
        }
        try(var writer=writers.acquire(id)) {
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.enterPreview(LEASE,writer,()->fail("Incomplete journal reached data-plane check")));
            f.mount(writer);
            var deliveryMissing=assertThrows(IllegalStateException.class,()->f.journal.enterPreview(LEASE,writer,()->{
                assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
                throw new IllegalStateException("Fixture delivery unobserved");
            }));
            assertEquals("Fixture delivery unobserved",deliveryMissing.getMessage());
            assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.probe.permits().issue(f.probe.binding(),LEASE));
            f.journal.enterPreview(LEASE,writer,()->{
                assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
            });
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
            assertNotNull(f.probe.permits().issue(f.probe.binding(),LEASE));
            assertTrue(f.probe.permits().revoke(id,LEASE));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.enterPreview(LEASE,writer,()->fail("Repeat transition called witness")));
            assertNull(db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",cap).get("active_revision_id"));
        }
    }

    @Test void protectedMountStageReattestsEveryWriteAndKeepsFailedDeliveryClosed(){
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var owner=mock(LegacyMcpProtectedOwnerStage.class);
        String epoch="a".repeat(64);
        when(owner.mountWitness(eq(id),eq(LEASE),any())).thenReturn(new LegacyMcpProtectedOwnerStage.MountWitness(f.probe.binding(),epoch));
        var stage=new LegacyMcpProtectedMountStage(owner);
        var checks=new ArrayList<Integer>();
        var delivery=new LegacyMcpProtectedMountStage.Protection(){
            int observations;
            @Override public void requireIndependent(LegacyMcpProtectedReleaseBinding binding,String observedEpoch,Runnable fence){
                assertEquals(f.probe.binding(),binding);assertEquals(epoch,observedEpoch);fence.run();checks.add(f.creates);assertEquals(0,probePermits(id));
            }
            @Override public LegacyMcpProtectedDeliveryObserver.Observation requireMountedDelivery(
                LegacyMcpProtectedReleaseBinding binding,String observedEpoch,Runnable fence){
                fence.run();assertEquals(3,f.creates);assertEquals(0,probePermits(id));
                if(++observations==1)throw new IllegalStateException("Synthetic delivery unavailable");
                assertEquals(epoch,observedEpoch);
                return new LegacyMcpProtectedDeliveryObserver.Observation(epoch,List.of("b".repeat(64),"c".repeat(64)));
            }
        };
        try(var writer=f.writer()){
            assertThrows(IllegalStateException.class,()->stage.mountAndAdvance(f.journal,LEASE,writer,delivery));
            assertEquals(List.of(0,1,2),checks);
            verify(owner,times(7)).mountWitness(eq(id),eq(LEASE),any());
            assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
            assertEquals(0,probePermits(id));
            assertEquals(epoch,stage.mountAndAdvance(f.journal,LEASE,writer,delivery).ownerEpoch());
            verify(owner,times(9)).mountWitness(eq(id),eq(LEASE),any());
            assertEquals(List.of(0,1,2),checks);assertEquals(3,f.creates);
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
        }
    }

    @Test void protectedMountStageStopsBeforeFirstWriteWhenOwnerChangesDuringObservation(){
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var owner=mock(LegacyMcpProtectedOwnerStage.class);
        String epoch="a".repeat(64);
        when(owner.mountWitness(eq(id),eq(LEASE),any())).thenReturn(new LegacyMcpProtectedOwnerStage.MountWitness(f.probe.binding(),epoch),
            new LegacyMcpProtectedOwnerStage.MountWitness(f.probe.binding(),"b".repeat(64)));
        var stage=new LegacyMcpProtectedMountStage(owner);
        var gate=mock(LegacyMcpProtectedMountStage.Protection.class);
        try(var writer=f.writer()){
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.mountAndAdvance(f.journal,LEASE,writer,gate));
            verify(gate).requireIndependent(eq(f.probe.binding()),eq(epoch),any());verifyNoMoreInteractions(gate);
            assertEquals(0,f.creates);assertEquals(0,probePermits(id));
            assertEquals(LegacyMcpProtectedReleaseAdmission.PREPARE,protectedPhase(id));
        }
    }

    @Test void protectedPreviewStageRequiresDialogueWithdrawalAndIndependentPostcheck() throws Exception {
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var transport=new PreviewStageWire(f,false,false);
        try(var writer=new NativeMutationLease(db,catalog.tx).acquire(id)) {
            f.mount(writer);f.journal.enterPreview(LEASE,writer,()->{});
            var stage=previewStage(f,transport);
            stage.verifyAndAdvance(f.journal,LEASE,writer,(binding,fence)->{
                fence.run();assertEquals(f.probe.binding(),binding);assertEquals(0,probePermits(id));
                return new LegacyMcpProtectedPreviewStage.Mounted(transport.replicas,PREVIEW_TARGET,(attempt,current)->{
                    current.run();
                    assertEquals(attempt,db.queryForObject("SELECT legacy_mcp_probe_attempt FROM capability_job WHERE id=?",String.class,id));
                    assertEquals(0,probePermits(id));assertEquals(0,transport.gets);
                    return ()->{
                        current.run();assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
                        assertEquals(0,probePermits(id));assertEquals(6,transport.denied);
                    };
                });
            });
            assertEquals(LegacyMcpProtectedNativeJournal.RETIRE_PHASE,protectedPhase(id));
            assertEquals(0,probePermits(id));assertTrue(transport.closed);
            assertEquals(2,transport.gets);assertEquals(6,transport.posts);
            assertEquals(0,f.updates);assertEquals(0,f.deletes);
            assertNull(db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",cap).get("active_revision_id"));
        }
    }

    @Test void protectedPreviewStageDoesNotReplayAfterUnprovenWithdrawal() {
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var transport=new PreviewStageWire(f,true,false);
        try(var writer=new NativeMutationLease(db,catalog.tx).acquire(id)) {
            f.mount(writer);f.journal.enterPreview(LEASE,writer,()->{});
            var stage=previewStage(f,transport);
            assertThrows(IOException.class,()->stage.verifyAndAdvance(f.journal,LEASE,writer,(binding,fence)->
                new LegacyMcpProtectedPreviewStage.Mounted(transport.replicas,PREVIEW_TARGET,(attempt,current)->()->fail("Unproven streams reached postcheck"))));
            assertEquals(0,probePermits(id));assertTrue(transport.closed);
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
            assertEquals(2,transport.gets);assertEquals(6,transport.posts);assertEquals(0,transport.denied);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(f.journal,LEASE,writer,
                (binding,fence)->fail("An earlier attempt cannot be replaced")));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.probe.permits().issue(f.probe.binding(),LEASE));
        }
    }

    @Test void protectedPreviewStageNeverIssuesWhenTheReservedBaselineFails(){
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var transport=new PreviewStageWire(f,false,false);
        try(var writer=new NativeMutationLease(db,catalog.tx).acquire(id)) {
            f.mount(writer);f.journal.enterPreview(LEASE,writer,()->{});
            var stage=previewStage(f,transport);
            assertThrows(IllegalStateException.class,()->stage.verifyAndAdvance(f.journal,LEASE,writer,(binding,fence)->
                new LegacyMcpProtectedPreviewStage.Mounted(transport.replicas,PREVIEW_TARGET,(attempt,current)->{
                    current.run();
                    assertEquals(attempt,db.queryForObject("SELECT legacy_mcp_probe_attempt FROM capability_job WHERE id=?",String.class,id));
                    assertEquals(0,probePermits(id));
                    throw new IllegalStateException("Private observer did not establish the window");
                })));
            assertEquals(0,probePermits(id));assertTrue(transport.closed);
            assertEquals(0,transport.gets);assertEquals(0,transport.posts);
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.verifyAndAdvance(f.journal,LEASE,writer,
                (binding,fence)->fail("A lost baseline cannot be replayed")));
        }
    }

    @Test void protectedPreviewStageCleansUpPermitWhenDialogueFailsBeforeWithdrawal() {
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var transport=new PreviewStageWire(f,false,true);
        try(var writer=new NativeMutationLease(db,catalog.tx).acquire(id)) {
            f.mount(writer);f.journal.enterPreview(LEASE,writer,()->{});
            var stage=previewStage(f,transport);
            assertThrows(IOException.class,()->stage.verifyAndAdvance(f.journal,LEASE,writer,(binding,fence)->
                new LegacyMcpProtectedPreviewStage.Mounted(transport.replicas,PREVIEW_TARGET,(attempt,current)->()->fail("Failed dialogue reached postcheck"))));
            assertEquals(0,probePermits(id));assertTrue(transport.closed);
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
            assertEquals(2,transport.gets);assertEquals(1,transport.posts);assertEquals(0,transport.denied);
        }
    }

    @Test void protectedPreviewStageCannotAdvanceAfterIndependentPostcheckLosesWriter() {
        var f=new NativeJournalFixture();
        String id=f.probe.id();
        var transport=new PreviewStageWire(f,false,false);
        try(var writer=new NativeMutationLease(db,catalog.tx).acquire(id)) {
            f.mount(writer);f.journal.enterPreview(LEASE,writer,()->{});
            var stage=previewStage(f,transport);
            code("NATIVE_WRITER_LEASE_LOST",()->stage.verifyAndAdvance(f.journal,LEASE,writer,(binding,fence)->
                new LegacyMcpProtectedPreviewStage.Mounted(transport.replicas,PREVIEW_TARGET,(attempt,current)->()->{
                    assertEquals(6,transport.denied);assertEquals(0,probePermits(id));writer.close();
                })));
            assertEquals(0,probePermits(id));assertTrue(transport.closed);
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,protectedPhase(id));
        }
    }

    private int probePermits(String id){return db.queryForObject("SELECT count(*) FROM legacy_mcp_release_probe_permit WHERE job_id=?",Integer.class,id);}

    private LegacyMcpProtectedPreviewStage previewStage(NativeJournalFixture f,PreviewStageWire supplied){
        return new LegacyMcpProtectedPreviewStage(f.probe.permits(),(authority,replicas)->{
            assertEquals(f.probe.owner().publicAuthority(),authority);assertEquals(supplied.replicas,replicas);return supplied;
        },java.time.Duration.ofSeconds(10));
    }

    private final class PreviewStageWire implements LegacyMcpProtectedPreviewStage.Transport {
        final NativeJournalFixture f;
        final boolean omitMarker,failPost;
        final List<URI> replicas=List.of(URI.create(REPLICA_A),URI.create(REPLICA_B));
        final List<Deque<byte[]>> frames=List.of(new ArrayDeque<>(),new ArrayDeque<>());
        final List<String> paths;
        int gets,posts,denied;
        boolean closed;

        PreviewStageWire(NativeJournalFixture f,boolean omitMarker,boolean failPost){
            this.f=f;this.omitMarker=omitMarker;this.failPost=failPost;
            paths=List.of(f.probe.path()+"/messages?session_id="+"a".repeat(64),f.probe.path()+"/messages?session_id="+"b".repeat(64));
        }
        @Override public LegacyMcpProtectedPreviewProbe.Reply send(URI replica,String path,String auth,Map<String,Object> document){
            int own=replicas.indexOf(replica);
            // The owner authorizes the mounted prefix after classifying an exact SSE or message endpoint.
            // Feeding it the wire request path would reject all requests before the SQL lookup.
            var route=f.probe.binding().approved().route().preview(LegacyMcpRevision.previewName(f.probe.id()));
            assertTrue(document==null ? route.publicSsePath().equals(path) : paths.contains(path));
            var access=f.probe.permits().authorize(f.probe.owner(),f.probe.owner().publicAuthority(),route.publicPrefix(),auth,PREVIEW_TARGET.generation());
            if(access.isEmpty()){
                denied++;return reply(403);
            }
            if(document==null){
                gets++;var decision=access.orElseThrow();
                frame(own,"endpoint",paths.get(own));
                var body=new java.io.InputStream(){
                    boolean ended;
                    @Override public int read(){throw new UnsupportedOperationException("Fixture uses frame reads");}
                    @Override public int read(byte[] destination,int offset,int length){
                        var pending=frames.get(own);
                        if(pending.isEmpty()&&!ended){
                            assertTrue(f.probe.permits().wasWithdrawn(f.probe.owner(),decision));
                            ended=true;
                            if(!omitMarker)frame(own,LegacyMcpProbeStreamEnd.EVENT,LegacyMcpProbeStreamEnd.data(auth,paths.get(own)));
                        }
                        if(pending.isEmpty())return -1;
                        byte[] bytes=pending.removeFirst();assertTrue(bytes.length<=length);
                        System.arraycopy(bytes,0,destination,offset,bytes.length);return bytes.length;
                    }
                };
                return new LegacyMcpProtectedPreviewProbe.Reply(200,List.of("text/event-stream"),body);
            }
            posts++;
            if(failPost)return reply(503);
            assertEquals(paths.get(1-own),path);
            var result=switch((String)document.get("method")){
                case "initialize" -> Map.of("protocolVersion",LegacyMcpProbeMessages.VERSION,"serverInfo",Map.of("name","fixture"),"capabilities",Map.of("tools",Map.of()));
                case "tools/list" -> Map.of("tools",List.of());
                case "notifications/initialized" -> null;
                default -> throw new AssertionError("Unexpected protected preview fixture method");
            };
            if(result!=null)frame(1-own,"message",encode(Map.of("jsonrpc","2.0","id",document.get("id"),"result",result)));
            return reply(202);
        }
        void frame(int replica,String type,String data){frames.get(replica).add(("event: "+type+"\ndata: "+data+"\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        LegacyMcpProtectedPreviewProbe.Reply reply(int status){return new LegacyMcpProtectedPreviewProbe.Reply(status,List.of(),java.io.InputStream.nullInputStream());}
        @Override public void close(){closed=true;}
    }

    @Test void protectedRetirementStageRequiresNarrowedDeliveryBeforeDeletingTheInternalMount(){
        var f=new NativeJournalFixture();
        try(var writer=f.writer()){
            f.mount(writer);f.beginRetirement();
            var gate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
            var stage=new LegacyMcpProtectedRetirementStage(gate);
            doThrow(new IllegalStateException("Narrowed rule was not delivered")).doNothing().when(gate).requireNarrowed(eq(f.probe.binding()),any());
            assertThrows(IllegalStateException.class,()->stage.retireAndVerify(f.journal,LEASE,writer));
            assertEquals(1,f.updates);assertEquals(0,f.deletes);
            assertNotNull(f.live.get(LegacyMcpProtectedNativeObjects.Resource.INTERNAL));
            verify(gate,never()).requireRetired(any(),any());
            doAnswer(call->{
                call.getArgument(1,Runnable.class).run();
                assertNull(f.live.get(LegacyMcpProtectedNativeObjects.Resource.INTERNAL));
                throw new IllegalStateException("Retirement has not propagated");
            }).doNothing().when(gate).requireRetired(eq(f.probe.binding()),any());
            assertThrows(IllegalStateException.class,()->stage.retireAndVerify(f.journal,LEASE,writer));
            assertEquals(1,f.deletes);assertEquals(1,f.updates);
            stage.retireAndVerify(f.journal,LEASE,writer);
            assertEquals(1,f.deletes);assertEquals(1,f.updates);
            verify(gate,times(1)).requireClosedAfterWithdrawal(eq(f.probe.binding()),any());
            verify(gate,times(2)).requireNarrowed(eq(f.probe.binding()),any());
            verify(gate,times(2)).requireRetired(eq(f.probe.binding()),any());
            assertEquals(LegacyMcpProtectedNativeJournal.RETIRE_PHASE,protectedPhase(f.probe.id()));
            assertNull(db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",cap).get("active_revision_id"));
        }
    }

    @Test void protectedRetirementPublicationCommitsOnlySurvivingIdentitiesAndReleasesPreviewClaim() throws Exception {
        var f=new NativeJournalFixture();
        try(var writer=f.writer()) {
            f.completePreview(writer);
            var gate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
            doAnswer(call->{
                call.getArgument(1,Runnable.class).run();
                assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(0,committedProtectedBindings());
                assertNotPublished(f);
                return null;
            }).when(gate).requireRetired(eq(f.probe.binding()),any());
            var stage=new LegacyMcpProtectedRetirementStage(gate);
            stage.retireAndPublish(f.journal,LEASE,writer);
            var scope=f.probe.binding().job();
            var active=db.queryForMap("SELECT status,active_operation_id,active_revision_id FROM capability WHERE id=?",cap);
            assertEquals("PUBLISHED",active.get("status"));
            assertEquals(scope.revisionId(),active.get("active_revision_id"));
            assertNull(active.get("active_operation_id"));
            assertEquals("RELEASED",confirmation(scope.revisionId()).get("state"));
            var op=db.queryForMap("SELECT state,phase,lease_token FROM capability_job WHERE id=?",scope.jobId());
            assertEquals("SUCCEEDED",op.get("state"));assertEquals("COMPLETE",op.get("phase"));assertNull(op.get("lease_token"));
            assertEquals(List.of(mount),db.queryForList("SELECT path FROM capability_mcp_mount_claim WHERE capability_id=?",String.class,cap));
            assertEquals(2,committedProtectedBindings());
            var actual=db.queryForList("SELECT resource_uid FROM capability_native_binding WHERE capability_id=? ORDER BY resource_uid",String.class,cap);
            assertEquals(List.of("confirmed-1","confirmed-2"),actual);
            for(var live:f.live.values()) {
                var uid=(String)f.metadata(live).get("uid");
                assertEquals(f.adapter.digest(live),db.queryForObject("SELECT spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_uid=?",String.class,cap,uid));
            }
            assertEquals(1,publicationAudits());
            assertEquals(0,probePermits(scope.jobId()));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->stage.retireAndPublish(f.journal,LEASE,writer));
            verify(gate,times(1)).requireRetired(any(),any());
        }
    }

    private LegacyMcpCommittedAccess.Mount commitAccessMount(NativeJournalFixture f) throws Exception {
        try(var writer=f.writer()) {
            f.completePreview(writer);
            new LegacyMcpProtectedRetirementStage(mock(LegacyMcpProtectedRetirementStage.Delivery.class))
                .retireAndPublish(f.journal,LEASE,writer);
        }
        var scope=f.probe.binding().job();
        return new LegacyMcpCommittedAccess.Mount(cap,scope.revisionId(),scope.interfaceId(),mount);
    }

    @Test void formalLegacyMarketApprovalAndRevocationUseCommittedAccessWithoutNativeWrites() throws Exception {
        var f=new NativeJournalFixture();
        var formal=commitAccessMount(f);
        var writes=List.of(f.creates,f.updates,f.deletes);
        String user=KeyVault.id("user"),stranger=KeyVault.id("user");
        for(String id:List.of(user,stranger))
            db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",id,id,"fixture-only");
        new CapabilityVisibility(catalog,db).set(actor,cap,capVersion(),Visibility.PLATFORM,List.of());
        var caller=accessCaller(user);
        var resolver=new LegacyMcpCommittedAccess(db,vault);
        var scope=List.of(formal.interfaceId());
        String grant=(String)catalog.requestUsage(user,cap,caller.application(),scope,"request").get("grantId");
        var version=capVersion();
        code("NOT_FOUND",()->catalog.grantDecision(stranger,grant,version,"foreign-approve",true,false));
        assertTrue(resolver.authorize(formal,caller.key()).isEmpty());

        // Neither an approval nor its operation receipt survives a rollback.
        catalog.tx.executeWithoutResult(tx->{
            assertEquals("SUCCEEDED",catalog.grantDecision(actor,grant,version,"approve",true,false).get("state"));
            tx.setRollbackOnly();
        });
        assertEquals("REQUESTED",catalog.grant(user,grant).get("state"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind='GRANT'",Integer.class,cap));
        assertTrue(resolver.authorize(formal,caller.key()).isEmpty());
        var approved=catalog.grantDecision(actor,grant,version,"approve",true,false);
        assertEquals("SUCCEEDED",approved.get("state"));
        assertEquals("COMPLETE",approved.get("phase"));
        assertEquals(approved,catalog.grantDecision(actor,grant,version,"approve",true,false));
        assertEquals(caller.application(),resolver.authorize(formal,caller.key()).orElseThrow().applicationId());
        assertTrue(resolver.authorize(formal,accessCaller(stranger).key()).isEmpty());

        long revokeVersion=capVersion();
        var revoked=catalog.grantDecision(actor,grant,revokeVersion,"revoke",false,true);
        assertEquals("SUCCEEDED",revoked.get("state"));
        assertEquals(revoked,catalog.grantDecision(actor,grant,revokeVersion,"revoke",false,true));
        assertEquals("REVOKED",catalog.grant(user,grant).get("state"));
        assertTrue(resolver.authorize(formal,caller.key()).isEmpty());
        assertEquals(writes,List.of(f.creates,f.updates,f.deletes));
        assertEquals(0,db.queryForObject("""
            SELECT COUNT(*) FROM capability_native_step s JOIN capability_job j ON s.job_id=j.id
            WHERE j.capability_id=? AND j.kind IN ('GRANT','REVOKE')
            """,Integer.class,cap));
        var capability=db.queryForMap("SELECT status,active_revision_id,active_operation_id FROM capability WHERE id=?",cap);
        assertEquals("PUBLISHED",capability.get("status"));assertEquals(formal.revisionId(),capability.get("active_revision_id"));
        assertNull(capability.get("active_operation_id"));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=? AND kind IN ('GRANT','REVOKE') AND state='SUCCEEDED'",Integer.class,cap));
    }

    @Test void formalLegacyMarketGrantValidityNeedsNoExactRoutePlugin() throws Exception {
        var formal=commitAccessMount(new NativeJournalFixture());
        var resolver=new LegacyMcpCommittedAccess(db,vault);
        var now=java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        String[] orders={"expired","live","future"};
        for(int i=0;i<orders.length;i++) {
            String name=orders[i];var caller=accessCaller();
            var from=now.plusSeconds((i-1)*7200L-1800);var until=from.plusSeconds(3600);
            assertTrue(catalog.grantValidityPluginUrl.isBlank());
            String grant=(String)catalog.requestUsage(actor,cap,caller.application(),List.of(formal.interfaceId()),name,from,until).get("grantId");
            assertEquals("SUCCEEDED",catalog.grantDecision(actor,grant,capVersion(),name,true,false).get("state"));
            assertEquals(i==1,resolver.authorize(formal,caller.key()).isPresent());
        }
    }

    @Test void unconfirmedLegacyPublicationDoesNotQueueAnOrdinaryGrant() {
        var formal=activeAccessMount();var caller=accessCaller();
        code("LEGACY_MCP_INTENT_CONFLICT",()->catalog.requestUsage(actor,cap,caller.application(),List.of(formal.interfaceId()),"old"));
        // A pre-existing request from before the guard cannot bypass it at approval time.
        String grant=accessGrant(caller,encode(List.of(formal.interfaceId())));
        db.update("UPDATE capability_grant SET state='REQUESTED' WHERE id=?",grant);
        long version=capVersion();
        code("LEGACY_MCP_INTENT_CONFLICT",()->catalog.grantDecision(actor,grant,version,"old",true,false));
        assertEquals("REQUESTED",catalog.grant(actor,grant).get("state"));
        assertEquals(version,capVersion());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,cap));
    }

    @Test void protectedRetirementPublicationRejectsPhaseWithoutAnAttempt() {
        var f=new NativeJournalFixture();
        try(var writer=f.writer()) {
            f.mount(writer);f.beginRetirement();
            var gate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->new LegacyMcpProtectedRetirementStage(gate).retireAndPublish(f.journal,LEASE,writer));
            verifyNoInteractions(gate);
            assertNotPublished(f);
            assertEquals(0,f.updates);assertEquals(0,f.deletes);
        }
    }

    @Test void protectedRetirementPublicationRejectsSameNameReplacementDuringRetiredObservation() throws Exception {
        var f=new NativeJournalFixture();
        try(var writer=f.writer()) {
            f.completePreview(writer);
            var gate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
            doAnswer(call->{
                f.metadata(f.live.get(LegacyMcpProtectedNativeObjects.Resource.FORMAL)).put("uid","replacement-uid");
                return null;
            }).when(gate).requireRetired(any(),any());
            assertThrows(ApiException.class,()->new LegacyMcpProtectedRetirementStage(gate).retireAndPublish(f.journal,LEASE,writer));
            assertNotPublished(f);
            assertEquals("replacement-uid",f.metadata(f.live.get(LegacyMcpProtectedNativeObjects.Resource.FORMAL)).get("uid"));
        }
    }

    @Test void protectedRetirementPublicationRejectsUnexpectedMarketOccupancy() throws Exception {
        var f=new NativeJournalFixture();
        try(var writer=f.writer()) {
            f.completePreview(writer);
            db.update("INSERT INTO capability_path_claim(path,capability_id) VALUES(?,?)",mount+"/existing",KeyVault.id("capability"));
            var gate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
            assertThrows(ApiException.class,()->new LegacyMcpProtectedRetirementStage(gate).retireAndPublish(f.journal,LEASE,writer));
            assertNotPublished(f);
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM capability_path_claim WHERE path=?",Integer.class,mount+"/existing"));
        }
    }

    @Test void protectedRetirementPublicationRollsBackBindingsClaimsAndAuditOnLateWriterLoss() throws Exception {
        catalog=spy(catalog);
        var f=new NativeJournalFixture();
        try(var writer=f.writer()) {
            f.completePreview(writer);
            doAnswer(call->{
                call.callRealMethod();
                assertEquals(2,committedProtectedBindings());
                assertEquals(f.probe.binding().job().revisionId(),db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,cap));
                db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=1");
                return null;
            }).when(catalog).audit(actor,"capability.release.complete",cap);
            var gate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
            code("NATIVE_WRITER_LEASE_LOST",()->new LegacyMcpProtectedRetirementStage(gate).retireAndPublish(f.journal,LEASE,writer));
            assertNotPublished(f);
            assertEquals(List.of(3,1,1),List.of(f.creates,f.updates,f.deletes));
        }
    }

    private int publicationAudits(){
        return db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE resource_id=? AND action='capability.release.complete'",Integer.class,cap);
    }

    private int committedProtectedBindings(){
        return db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=?",Integer.class,cap);
    }

    private void assertNotPublished(NativeJournalFixture f){
        var scope=f.probe.binding().job();
        var row=db.queryForMap("SELECT status,active_revision_id,active_operation_id FROM capability WHERE id=?",cap);
        assertEquals("PUBLISHING",row.get("status"));assertNull(row.get("active_revision_id"));
        assertEquals(scope.jobId(),row.get("active_operation_id"));
        assertEquals("RELEASING",confirmation(scope.revisionId()).get("state"));
        assertEquals(LegacyMcpProtectedNativeJournal.RETIRE_PHASE,protectedPhase(scope.jobId()));
        assertEquals(0,committedProtectedBindings());assertEquals(0,publicationAudits());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    @Test void protectedCancelBeforeNativeWriteRestoresDraftAndKeepsReview() {
        String rev=protectedFixture();String id=acceptProtectedStage(rev);
        db.update("UPDATE capability_job SET phase=? WHERE id=?",LegacyMcpProtectedReleaseAdmission.PREPARE,id);
        var before=confirmation(rev);
        String other=(String)catalog.create(actor,"Another capability",Type.MCP,Visibility.PRIVATE,"other").get("capabilityId");
        db.update("INSERT INTO capability_mcp_mount_claim(path,capability_id) VALUES(?,?)","/mcp-servers/other-cancel",other);
        long version=capVersion();
        // Restoring untouched SQL reservations does not require the gateway or owner to return.
        catalog.legacyMcpInventory=null;
        assertEquals("CANCELLED",requestProtectedCancellation(id).get("state"));
        var restored=db.queryForMap("SELECT status,health_state,active_revision_id,active_operation_id FROM capability WHERE id=?",cap);
        assertEquals("DRAFT",restored.get("status"));
        assertEquals("UNKNOWN",restored.get("health_state"));
        assertNull(restored.get("active_revision_id"));assertNull(restored.get("active_operation_id"));
        assertEquals(version+1,capVersion());
        assertEquals("READY",confirmation(rev).get("state"));
        assertEquals(before.get("review_state"),confirmation(rev).get("review_state"));
        assertEquals(before.get("config_digest"),confirmation(rev).get("config_digest"));
        assertEquals(Map.of("state","CANCELLED","phase","RESTORED"),
            db.queryForMap("SELECT state,phase FROM capability_job WHERE id=?",id));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals(other,db.queryForObject("SELECT capability_id FROM capability_mcp_mount_claim WHERE path=?",String.class,"/mcp-servers/other-cancel"));
        assertEquals("CANCELLED",catalog.cancel(actor,id,version,"cancel-protected").get("state"));
        assertEquals(version+1,capVersion());
    }

    @Test void protectedRecoveryClaimWithdrawsOnlyTheRequestedPreviewAndKeepsTheRecoveryInputs() throws Exception {
        var f=new NativeJournalFixture();
        f.mount();
        beginProbe(f.probe);
        var id=f.probe.id();
        var attempt=KeyVault.id("probe");
        db.update("UPDATE capability_job SET legacy_mcp_probe_attempt=? WHERE id=?",attempt,id);
        var permit=f.probe.permits().issue(f.probe.binding(),LEASE,attempt);
        var decision=f.probe.permits().authorize(f.probe.owner(),f.probe.owner().publicAuthority(),f.probe.path(),permit.authorization()).orElseThrow();
        var queue=new LegacyMcpProtectedQueue(catalog);
        assertNull(queue.claimRecovery());
        var receipt=db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? ORDER BY step_key",id);
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        assertFalse(probeAllowed(f.probe,permit));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM legacy_mcp_release_probe_permit WHERE job_id=?",Integer.class,id));
        try(var workers=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var ready=new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<LegacyMcpProtectedQueue.RecoveryLease> claim=()->{ready.await();return queue.claimRecovery();};
            var left=workers.submit(claim);var right=workers.submit(claim);ready.countDown();
            var a=left.get(10,java.util.concurrent.TimeUnit.SECONDS);var b=right.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue((a==null) != (b==null));
            var lease=a!=null?a:b;
            assertEquals(id,lease.id());
            assertEquals(LegacyMcpReleaseProbePermit.PHASE,lease.phase());
            assertNotEquals(LEASE,lease.token());
            assertEquals("ROLLING_BACK",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
            assertNull(queue.claim());
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM legacy_mcp_release_probe_permit WHERE job_id=?",Integer.class,id));
            assertFalse(probeAllowed(f.probe,permit));
            assertFalse(f.probe.permits().wasWithdrawn(f.probe.owner(),decision));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.probe.permits().issue(f.probe.binding(),lease.token(),attempt));
            assertEquals(receipt,db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? ORDER BY step_key",id));
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
            assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
            assertEquals(List.of(3,0,0),List.of(f.creates,f.updates,f.deletes));
        }
    }

    @Test void protectedRecoveryDrainReadsOnlyTheExactCommittedCancelledAttempt() {
        var fixture=new NativeJournalFixture();
        var f=fixture.probe;
        var id=f.id();
        var target=new LegacyMcpProtectedPreviewStage.Target("d".repeat(64),KeyVault.id("target"));
        var other=new LegacyMcpProtectedPreviewStage.Target(target.ownerEpoch(),KeyVault.id("target"));
        var queue=new LegacyMcpProtectedQueue(catalog);
        try (var writer=fixture.writer()) {
            fixture.mount(writer);
            fixture.journal.enterPreview(LEASE,writer,()->{});
            var attempt=fixture.journal.beginPreviewDialogue(LEASE,writer,target);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.permits().issue(f.binding(),LEASE,attempt,other));
            var permit=f.permits().issue(f.binding(),LEASE,attempt,target);
            var decision=f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization(),target.generation()).orElseThrow();
            assertTrue(f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization(),other.generation()).isEmpty());
            assertTrue(f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization()).isEmpty());
            assertFalse(f.permits().recoveryClosed(f.owner(),id,attempt,target.generation()));
            assertTrue(f.permits().revoke(id,LEASE,attempt));
            assertTrue(f.permits().wasWithdrawn(f.owner(),decision));
            assertFalse(f.permits().recoveryClosed(f.owner(),id,attempt,target.generation()),"Normal withdrawal is not cancellation");
            assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
            assertFalse(f.permits().recoveryClosed(f.owner(),id,attempt,target.generation()));
            var first=queue.claimRecovery();assertNotNull(first);
            assertEquals(new LegacyMcpProtectedNativeJournal.RecoveryPreview(attempt,target),fixture.journal.recoveryPreview(first,writer).orElseThrow());
            assertTrue(f.permits().recoveryClosed(f.owner(),id,attempt,target.generation()));
            assertFalse(f.permits().wasWithdrawn(f.owner(),decision));
            assertFalse(f.permits().recoveryClosed(f.owner(),id,attempt));
            assertFalse(f.permits().recoveryClosed(f.owner(),id,attempt,other.generation()));
            assertFalse(f.permits().recoveryClosed(f.owner(),id,KeyVault.id("probe"),target.generation()));
            assertFalse(f.permits().recoveryClosed(observedOwner(f.binding().job().revisionId(),"d"),id,attempt,target.generation()));
            catalog.tx.executeWithoutResult(tx->assertThrows(LegacyMcpCommittedAccess.Unavailable.class,
                ()->f.permits().recoveryClosed(f.owner(),id,attempt,target.generation())));
            expireProtectedLease(id);
            assertFalse(f.permits().recoveryClosed(f.owner(),id,attempt,target.generation()));
            var next=queue.claimRecovery();assertNotNull(next);assertNotEquals(first.token(),next.token());
            assertEquals(target,fixture.journal.recoveryPreview(next,writer).orElseThrow().target());
            assertTrue(f.permits().recoveryClosed(f.owner(),id,attempt,target.generation()));
        }
    }

    @Test void protectedRecoveryReclaimsOnlyExpiredRecoveryAndFencesBothLeases() {
        var queue=new LegacyMcpProtectedQueue(catalog);
        var f=new NativeJournalFixture();var id=f.probe.id();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.loseResponse="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        var first=queue.claimRecovery();assertNotNull(first);assertEquals(id,first.id());
        assertNull(queue.claimRecovery());
        try(var writer=f.writer()) {
            expireProtectedLease(id);
            db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,15,CURRENT_TIMESTAMP(6)) WHERE id=1");
            var writerTime=db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1");
            var next=queue.claimRecovery();assertNotNull(next);assertEquals(id,next.id());assertNotEquals(first.token(),next.token());
            code("LEASE_LOST",()->queue.renewRecovery(first,writer));
            assertEquals(writerTime,db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1"));
            var wrongPhase=new LegacyMcpProtectedQueue.RecoveryLease(id,LegacyMcpReleaseProbePermit.PHASE,next.token());
            code("LEASE_LOST",()->queue.renewRecovery(wrongPhase,writer));
            assertEquals(writerTime,db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1"));
            queue.renewRecovery(next,writer);
            assertTrue(db.queryForObject("SELECT TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(6),lease_until)>=55 FROM native_mutation_lease WHERE id=1",Boolean.class));
            expireProtectedLease(id);
            writerTime=db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1");
            code("LEASE_LOST",()->queue.renewRecovery(next,writer));
            assertEquals(writerTime,db.queryForMap("SELECT lease_until FROM native_mutation_lease WHERE id=1"));
        }
        assertEquals("CREATING",f.state(step));
        assertNull(f.receipt(step));
        assertEquals(List.of(1,0,0),List.of(f.creates,f.updates,f.deletes));
    }

    @Test void protectedRecoveryDoesNotTakeOverOtherProfilesReplacementsOrInactiveOperations() {
        var queue=new LegacyMcpProtectedQueue(catalog);
        var f=probeFixture();var id=f.id();
        beginProbe(f);
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        db.update("UPDATE capability_job SET execution_profile='ORDINARY' WHERE id=?",id);
        assertNull(queue.claimRecovery());
        db.update("UPDATE capability_job SET execution_profile=?,previous_revision_id=revision_id WHERE id=?",LegacyMcpProtectedReleaseAdmission.PROFILE,id);
        assertNull(queue.claimRecovery());
        db.update("UPDATE capability_job SET previous_revision_id=NULL WHERE id=?",id);
        db.update("UPDATE capability SET active_operation_id=NULL WHERE id=?",cap);
        assertNull(queue.claimRecovery());
        db.update("UPDATE capability SET active_operation_id=? WHERE id=?",id,cap);
        db.update("UPDATE capability_revision SET state='READY' WHERE id=?",f.binding().job().revisionId());
        assertNull(queue.claimRecovery());
        assertProtectedCancellationPending(id,2);
    }

    @Test void protectedRecoveryPreflightRequiresConfirmedUnchangedObjectsAndKeepsTheDraftReserved() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        f.mount();
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        var lease=new LegacyMcpProtectedQueue(catalog).claimRecovery();assertNotNull(lease);
        try(var writer=f.writer()) {
            var observed=f.journal.recoveryPreflight(lease,writer);
            assertEquals(3,observed.size());
            for(var resource:LegacyMcpProtectedNativeObjects.Resource.values()) {
                assertEquals(LegacyMcpProtectedNativeObjects.Form.MOUNTED,observed.get(resource).form());
                assertEquals(f.metadata(f.live.get(resource)).get("uid"),observed.get(resource).identity().uid());
                assertEquals("1",observed.get(resource).identity().version());
            }
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
            assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
            expireProtectedLease(id);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoveryPreflight(lease,writer));
        }
        assertEquals(List.of(3,0,0),List.of(f.creates,f.updates,f.deletes));
    }

    @Test void protectedRecoveryPreflightWillNotAdoptAReplacementOrTouchAnAdministratorChange() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        var resource=LegacyMcpProtectedNativeObjects.Resource.FORMAL;
        f.mount();
        var original=f.cloneDocument(f.live.get(resource));
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        var lease=new LegacyMcpProtectedQueue(catalog).claimRecovery();assertNotNull(lease);
        try(var writer=f.writer()) {
            var replacement=f.cloneDocument(original); f.metadata(replacement).put("uid","administrator-replacement");
            f.live.put(resource,replacement);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoveryPreflight(lease,writer));
            var edited=f.cloneDocument(original); f.metadata(edited).put("resourceVersion","2");
            f.live.put(resource,edited);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoveryPreflight(lease,writer));
            f.live.remove(resource);
            code("EXISTING_GATEWAY_ROUTE_CONFLICT",()->f.journal.recoveryPreflight(lease,writer));
            assertFalse(f.live.containsKey(resource));
        }
        assertEquals(List.of(3,0,0),List.of(f.creates,f.updates,f.deletes));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    @Test void protectedRecoveryPreflightRejectsAnUnconfirmedCreateEvenWhenItsObjectLooksRightOrDisappears() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.loseResponse="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        var lease=new LegacyMcpProtectedQueue(catalog).claimRecovery();assertNotNull(lease);
        try(var writer=f.writer()) {
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoveryPreflight(lease,writer));
            f.live.clear();
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoveryPreflight(lease,writer));
        }
        assertNull(f.receipt(step));
        assertEquals(List.of(1,0,0),List.of(f.creates,f.updates,f.deletes));
    }

    @Test void protectedRecoveryPreflightUsesTheLatestConfirmedRetirementAndNeverRecreatesThePreview() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        var steps=LegacyMcpProtectedNativeJournal.Step.values();
        f.mount();
        var previous=f.cloneDocument(f.live.get(steps[0].resource));
        f.beginRetirement();
        f.advance(steps[3]);f.advance(steps[4]);
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        var lease=new LegacyMcpProtectedQueue(catalog).claimRecovery();assertNotNull(lease);
        try(var writer=f.writer()) {
            var observed=f.journal.recoveryPreflight(lease,writer);
            assertEquals(java.util.Set.of(steps[0].resource,steps[1].resource),observed.keySet());
            assertEquals(LegacyMcpProtectedNativeObjects.Form.RETIRED,observed.get(steps[0].resource).form());
            assertEquals("2",observed.get(steps[0].resource).identity().version());
            f.live.put(steps[0].resource,previous);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoveryPreflight(lease,writer));
        }
        assertEquals(List.of(3,1,1),List.of(f.creates,f.updates,f.deletes));
        assertFalse(f.live.containsKey(steps[2].resource));
    }

    @Test void protectedRecoveryWorkerRequiresExplicitCancelAndFinishesWithBothFences() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        var witness=mock(LegacyMcpProtectedDeliveryObserver.class);
        f.mount();
        try(var worker=recoveryWorker(f,witness)) {
            assertFalse(worker.runOne());
            verify(witness,never()).requireRoutesAbsent(any(),any());
            verify(witness,never()).requireCanceled(any(),any());
            assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
            doAnswer(call->{
                assertEquals(f.probe.binding(),call.getArgument(0));
                assertEquals(Set.of(EXTENSION),f.live.keySet());
                ((Runnable)call.getArgument(1)).run();return null;
            }).when(witness).requireRoutesAbsent(any(),any());
            doAnswer(call->{
                assertEquals(f.probe.binding(),call.getArgument(0));
                assertTrue(f.live.isEmpty());
                assertProtectedRecoveryRunning(id);
                ((Runnable)call.getArgument(1)).run();return null;
            }).when(witness).requireCanceled(any(),any());
            assertTrue(worker.runOne());
            assertFalse(worker.runOne());
        }
        verify(witness,times(1)).requireCanceled(any(),any());
        assertEquals(List.of(INTERNAL,FORMAL,EXTENSION),f.recoveryDeletes);
        assertEquals("CANCELLED",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        assertEquals("DRAFT",db.queryForObject("SELECT status FROM capability WHERE id=?",String.class,cap));
        assertEquals("READY",confirmation(f.probe.binding().job().revisionId()).get("state"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertNull(db.queryForMap("SELECT owner_id FROM native_mutation_lease WHERE id=1").get("owner_id"));
    }

    @Test void protectedRecoveryWorkerCannotDeleteConcurrentAdministratorEdit() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        var witness=mock(LegacyMcpProtectedDeliveryObserver.class);
        f.mount();
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        f.beforeRecoveryDelete=()->f.metadata(f.live.get(INTERNAL)).put("resourceVersion","2");
        try(var worker=recoveryWorker(f,witness)) {
            code("NATIVE_VERSION_CONFLICT",worker::runOne);
            assertProtectedRecoveryRunning(id);
            assertEquals(Set.of(INTERNAL,FORMAL,EXTENSION),f.live.keySet());
            assertEquals("2",f.metadata(f.live.get(INTERNAL)).get("resourceVersion"));
            assertTrue(f.recoveryDeletes.isEmpty());
            expireProtectedLease(id);
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",worker::runOne);
            assertProtectedRecoveryRunning(id);
        }
        verify(witness,never()).requireRoutesAbsent(any(),any());
        verify(witness,never()).requireCanceled(any(),any());
    }

    private void assertProtectedRecoveryRunning(String id) {
        assertEquals("ROLLING_BACK",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    private LegacyMcpProtectedRecoveryWorker recoveryWorker(NativeJournalFixture f,LegacyMcpProtectedDeliveryObserver witness) {
        return new LegacyMcpProtectedRecoveryWorker(f.adapter,f.inventory,
            new LegacyMcpProtectedNativeProjection(connection,URI.create("https://plugins.invalid/ext-auth.wasm")),witness);
    }

    @Test void protectedRecoveryDeletesBothRoutesBeforeProtectionAndResumesConfirmedDeletes() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        try(var writer=f.writer()) {
            f.mount(writer);
            f.journal.enterPreview(LEASE,writer,()->{});
            var attempt=f.journal.beginPreviewDialogue(LEASE,writer,PREVIEW_TARGET);
            var recovery=f.claimCancel();
            var witness=mock(LegacyMcpProtectedNativeJournal.RecoveryObservation.class);
            doThrow(new ApiException(503,"FIXTURE_DRAIN","Original POST still active"))
                .when(witness).requireDrain(any(),any(),any());
            code("FIXTURE_DRAIN",()->f.journal.recoverNative(recovery,writer,witness));
            assertTrue(f.recoveryDeletes.isEmpty());
            doAnswer(call->{
                assertEquals(new LegacyMcpProtectedNativeJournal.RecoveryPreview(attempt,PREVIEW_TARGET),call.getArgument(1));
                ((Runnable)call.getArgument(2)).run();return null;
            }).when(witness).requireDrain(any(),any(),any());
            doThrow(new ApiException(503,"FIXTURE_ROUTES","Receiver not ready"))
                .when(witness).requireRoutesAbsent(any(),any());
            code("FIXTURE_ROUTES",()->f.journal.recoverNative(recovery,writer,witness));
            assertEquals(List.of(INTERNAL,FORMAL),f.recoveryDeletes);
            assertEquals(Set.of(EXTENSION),f.live.keySet());
            assertEquals("DELETED",f.recoveryState(INTERNAL));
            assertEquals("DELETED",f.recoveryState(FORMAL));
            assertNull(f.recoveryState(EXTENSION));
            doAnswer(call->{
                assertEquals(Set.of(EXTENSION),f.live.keySet());
                ((Runnable)call.getArgument(1)).run();return null;
            }).when(witness).requireRoutesAbsent(any(),any());
            f.journal.recoverNative(recovery,writer,witness);
            assertEquals(List.of(INTERNAL,FORMAL,EXTENSION),f.recoveryDeletes);
            assertEquals("DELETED",f.recoveryState(EXTENSION));
            assertTrue(f.journal.recoveryPreflight(recovery,writer).isEmpty());
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
            assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
            verify(witness,times(3)).requireDrain(eq(f.probe.binding()),any(),any());
            doThrow(new ApiException(503,"FIXTURE_CANCELED","Second receiver still has the filter"))
                .when(witness).requireCanceled(any(),any());
            code("FIXTURE_CANCELED",()->f.journal.completeRecovery(recovery,writer,witness,()->{}));
            assertEquals("ROLLING_BACK",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
            doAnswer(call->{
                assertTrue(f.live.isEmpty());((Runnable)call.getArgument(1)).run();return null;
            }).when(witness).requireCanceled(any(),any());
            f.journal.completeRecovery(recovery,writer,witness,()->{});
            assertEquals("CANCELLED",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
            assertEquals("DRAFT",db.queryForObject("SELECT status FROM capability WHERE id=?",String.class,cap));
            assertEquals("READY",confirmation(f.probe.binding().job().revisionId()).get("state"));
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
            assertEquals("DELETED",f.recoveryState(EXTENSION));
        }
    }

    @Test void protectedRecoveryDeleteWillNotRemoveAnAdministratorEditBetweenReadAndWrite() {
        var f=new NativeJournalFixture();f.mount();
        var recovery=f.claimCancel();
        f.beforeRecoveryDelete=()->f.metadata(f.live.get(INTERNAL)).put("resourceVersion","2");
        var witness=mock(LegacyMcpProtectedNativeJournal.RecoveryObservation.class);
        try(var writer=f.writer()) {
            code("NATIVE_VERSION_CONFLICT",()->f.journal.recoverNative(recovery,writer,witness));
            assertEquals("2",f.metadata(f.live.get(INTERNAL)).get("resourceVersion"));
            assertEquals(Set.of(INTERNAL,FORMAL,EXTENSION),f.live.keySet());
            assertEquals("DELETING",f.recoveryState(INTERNAL));
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoverNative(recovery,writer,witness));
            verifyNoInteractions(witness);
        }
    }

    @Test void protectedRecoveryDeleteCannotInferAReceiptFromAbsenceAfterLosingTheResponse() {
        var f=new NativeJournalFixture();f.mount();
        var recovery=f.claimCancel();
        f.loseResponse="DELETE";
        var witness=mock(LegacyMcpProtectedNativeJournal.RecoveryObservation.class);
        try(var writer=f.writer()) {
            code("NATIVE_UNAVAILABLE",()->f.journal.recoverNative(recovery,writer,witness));
            assertEquals("DELETING",f.recoveryState(INTERNAL));
            assertFalse(f.live.containsKey(INTERNAL));
            f.loseResponse="";
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoverNative(recovery,writer,witness));
            assertEquals(List.of(INTERNAL),f.recoveryDeletes);
            assertEquals(Set.of(FORMAL,EXTENSION),f.live.keySet());
            verifyNoInteractions(witness);
        }
    }

    @Test void protectedRecoveryDeleteFencesAcknowledgementAndKeepsProtectionOnLeaseLoss() {
        var f=new NativeJournalFixture();f.mount();
        var recovery=f.claimCancel();
        var witness=mock(LegacyMcpProtectedNativeJournal.RecoveryObservation.class);
        try(var writer=f.writer()) {
            f.afterRecoveryDelete=writer::close;
            code("NATIVE_WRITER_LEASE_LOST",()->f.journal.recoverNative(recovery,writer,witness));
            assertEquals("DELETING",f.recoveryState(INTERNAL));
        }
        try(var writer=f.writer()) {
            code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.recoverNative(recovery,writer,witness));
            assertEquals(List.of(INTERNAL),f.recoveryDeletes);
            assertEquals(Set.of(FORMAL,EXTENSION),f.live.keySet());
            verifyNoInteractions(witness);
        }
    }

    @Test void protectedCancelRejectsUnresolvedWriteAndKeepsBothMounts() {
        var f=new NativeJournalFixture();var id=f.probe.id();
        f.loseResponse="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(LegacyMcpProtectedNativeJournal.Step.EXTENSION));
        // Even if the native object disappears afterwards, it does not make the attempt unwritten.
        f.live.clear();
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        assertEquals("CREATING",f.state(LegacyMcpProtectedNativeJournal.Step.EXTENSION));
        assertProtectedCancellationPending(id,2);
    }

    @Test void protectedCancelRejectsActiveLeaseAndReservedProbeAttempt() {
        String id=acceptProtectedStage(protectedFixture());
        code("EXECUTOR_BUSY",()->catalog.cancel(actor,id,capVersion(),"cancel-while-running"));
        db.update("UPDATE capability_job SET legacy_mcp_probe_attempt=? WHERE id=?","a".repeat(64),id);
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        assertProtectedCancellationPending(id,2);
    }

    @Test void protectedCancelRejectsMountOwnershipDrift() {
        String id=acceptProtectedStage(protectedFixture());
        var preview="/mcp-servers/"+LegacyMcpRevision.previewName(id);
        String other=(String)catalog.create(actor,"Owner of changed mount",Type.MCP,Visibility.PRIVATE,"other").get("capabilityId");
        db.update("UPDATE capability_mcp_mount_claim SET capability_id=? WHERE path=?",other,preview);
        assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(id).get("state"));
        assertProtectedCancellationPending(id,1);
        assertEquals(other,db.queryForObject("SELECT capability_id FROM capability_mcp_mount_claim WHERE path=?",String.class,preview));
    }

    private Map<String,Object> requestProtectedCancellation(String id) {
        db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?",id);
        return catalog.cancel(actor,id,capVersion(),"cancel-protected");
    }

    private void assertProtectedCancellationPending(String id,int claims) {
        assertEquals("ROLLBACK_REQUESTED",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
        assertEquals(id,db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
        assertEquals(claims,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    @Test void protectedNativeJournalDoesNotAdoptAWriteWithALostCreateResponse(){
        var f=new NativeJournalFixture();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.loseResponse="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertEquals("CREATING",f.state(step));
        assertNotNull(f.live.get(step.resource));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step));
        f.live.remove(step.resource);
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step));
        assertEquals(1,f.creates);
    }

    @Test void protectedNativeJournalStopsOnAnAdministratorChangeOrReplacement(){
        var f=new NativeJournalFixture();f.mount();f.beginRetirement();
        var narrow=LegacyMcpProtectedNativeJournal.Step.NARROW;
        var remove=LegacyMcpProtectedNativeJournal.Step.REMOVE_INTERNAL;
        var before=f.live.get(narrow.resource);
        var drift=f.cloneDocument(before);
        f.metadata(drift).put("finalizers",List.of("operator.example/keep"));
        f.live.put(narrow.resource,drift);
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(narrow));
        assertEquals(0,f.updates);
        f.live.put(narrow.resource,before);f.advance(narrow);
        f.metadata(f.live.get(remove.resource)).put("uid","same-name-different-uid");
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(remove));
        assertEquals(0,f.deletes);
    }

    @Test void protectedNativeJournalDoesNotInferRemovalFromALostDeleteResponse(){
        var f=new NativeJournalFixture();f.mount();f.beginRetirement();
        f.advance(LegacyMcpProtectedNativeJournal.Step.NARROW);
        var step=LegacyMcpProtectedNativeJournal.Step.REMOVE_INTERNAL;
        f.loseResponse="DELETE";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertNull(f.live.get(step.resource));assertEquals("DELETING",f.state(step));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.journal.verifyRetired(LEASE));
        assertEquals(1,f.deletes);
    }

    @Test void protectedNativeJournalStopsBeforeNativeIoWhenTheWriteFenceChanges(){
        var f=new NativeJournalFixture();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step,()->
            db.update("UPDATE capability_job SET lease_token='replaced' WHERE id=?",f.probe.id())));
        assertEquals("PLANNED",f.state(step));assertEquals(0,f.creates);
        assertTrue(f.live.isEmpty());
    }

    @Test void protectedNativeJournalRequiresTheSharedWriterAtTheActualMutation(){
        var f=new NativeJournalFixture();
        var extension=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        var internal=LegacyMcpProtectedNativeJournal.Step.INTERNAL;
        try(var wrong=new NativeMutationLease(db,catalog.tx).acquire("other-writer")) {
            code("NATIVE_WRITER_LEASE_LOST",()->f.journal.advance(extension,LEASE,wrong,()->fail("Wrong writer reached checks")));
        }
        try(var writer=f.writer()) {
            code("NATIVE_WRITER_LEASE_LOST",()->f.journal.advance(extension,LEASE,writer,writer::close));
        }
        assertEquals("PLANNED",f.state(extension));assertEquals(0,f.creates);
        f.advance(extension);
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(internal,()->fail("Internal mount preceded the formal receipt")));
        assertEquals(1,f.creates);
    }

    @Test void protectedNativeJournalChecksPrefixConflictsBeforeWritingTheExtension(){
        var f=new NativeJournalFixture();
        var live=Map.<String,Object>of("metadata",Map.of("name","foreign-route"),
            "spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(
                Map.of("path",mount+"/tools","pathType","Exact")))))));
        f.foreignRoutes.add(live);
        code("EXISTING_GATEWAY_ROUTE_CONFLICT",()->f.advance(LegacyMcpProtectedNativeJournal.Step.EXTENSION));
        assertEquals(0,f.creates);
        assertStageDidNotApply(f.probe.id());
    }

    @Test void protectedNativeJournalDoesNotAdoptAnExtensionWithALostUpdateResponse(){
        var f=new NativeJournalFixture();f.mount();f.beginRetirement();
        var step=LegacyMcpProtectedNativeJournal.Step.NARROW;
        f.loseResponse="PUT";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertEquals("UPDATING",f.state(step));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(LegacyMcpProtectedNativeJournal.Step.REMOVE_INTERNAL));
        assertEquals(List.of(1,0),List.of(f.updates,f.deletes));
    }

    @Test void protectedNativeJournalResumesReadbackOnlyAfterAnExplicitReceipt(){
        var f=new NativeJournalFixture();
        var extension=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.failReadAfterWrite="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(extension));
        assertEquals("CREATING",f.state(extension));
        assertEquals("confirmed-1",f.receipt(extension));
        assertEquals("1",f.receiptVersion(extension));
        // A status-only native update may change the GET version without changing identity or spec.
        f.metadata(f.live.get(extension.resource)).put("resourceVersion","status-version");
        f.advance(extension);
        assertEquals("1",f.receiptVersion(extension));
        assertEquals("APPLIED",f.state(extension));
        f.mount();f.beginRetirement();
        var narrow=LegacyMcpProtectedNativeJournal.Step.NARROW;
        f.failReadAfterWrite="PUT";
        code("NATIVE_UNAVAILABLE",()->f.advance(narrow));
        assertEquals("UPDATED",f.state(narrow));
        assertEquals("confirmed-1",f.receipt(narrow));
        assertEquals("2",f.receiptVersion(narrow));
        f.advance(narrow);
        var remove=LegacyMcpProtectedNativeJournal.Step.REMOVE_INTERNAL;
        f.failReadAfterWrite="DELETE";
        code("NATIVE_UNAVAILABLE",()->f.advance(remove));
        assertEquals("DELETED",f.state(remove));
        assertEquals("1",f.receiptVersion(remove));
        f.advance(remove);
        f.journal.verifyRetired(LEASE);
        assertEquals(List.of(3,1,1),List.of(f.creates,f.updates,f.deletes));
    }

    @Test void protectedNativeJournalNeverRebuildsMissingReceiptVersionFromGet(){
        var f=new NativeJournalFixture();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.failReadAfterWrite="POST";
        code("NATIVE_UNAVAILABLE",()->f.advance(step));
        assertEquals(1,db.update("UPDATE capability_native_step SET protected_receipt_version=NULL WHERE job_id=? AND step_key=?",
            f.probe.id(),step.key()));
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step));
        assertEquals("CREATING",f.state(step));
        assertEquals(1,f.creates);
        assertNull(f.receiptVersion(step));
    }

    @Test void protectedNativeJournalRejectsInventoryThatDisagreesWithTheNamedRead(){
        var f=new NativeJournalFixture();f.mount();f.beginRetirement();
        f.staleListResource=LegacyMcpProtectedNativeObjects.Resource.FORMAL;
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(LegacyMcpProtectedNativeJournal.Step.NARROW));
        assertEquals(0,f.updates);
    }

    @Test void protectedNativeJournalRechecksTheExtensionAfterIndependentPreconditions(){
        var f=new NativeJournalFixture();
        var extension=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        f.advance(extension);
        var formal=LegacyMcpProtectedNativeJournal.Step.FORMAL;
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(formal,()->
            f.metadata(f.live.get(extension.resource)).put("finalizers",List.of("operator.example/hold"))));
        assertEquals(1,f.creates);
        assertEquals("PLANNED",f.state(formal));
    }

    @Test void protectedNativeJournalRechecksTheFrozenRevisionBeforeSendingAnything(){
        var f=new NativeJournalFixture();
        var step=LegacyMcpProtectedNativeJournal.Step.EXTENSION;
        code("LEGACY_MCP_PROTECTED_BINDING_CHANGED",()->f.advance(step,()->
            db.update("UPDATE capability_revision SET config_digest=? WHERE id=?","0".repeat(64),f.probe.binding().job().revisionId())));
        assertEquals(0,f.creates);
        assertEquals("PLANNED",f.state(step));
    }

    private final class NativeJournalFixture {
        final ProbeFixture probe=probeFixture();
        final Map<LegacyMcpProtectedNativeObjects.Resource,Map<String,Object>> live=new EnumMap<>(LegacyMcpProtectedNativeObjects.Resource.class);
        int creates,updates,deletes;
        final List<LegacyMcpProtectedNativeObjects.Resource> recoveryDeletes=new ArrayList<>();
        Runnable beforeRecoveryDelete=()->{},afterRecoveryDelete=()->{};
        String loseResponse="",failReadAfterWrite="";
        LegacyMcpProtectedNativeObjects.Resource failRead,staleListResource;
        final CapabilityNativeAdapter adapter=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),connection){
            @Override Map<String,Object> protectedLegacyRead(LegacyMcpProtectedNativeObjects objects,LegacyMcpProtectedNativeObjects.Resource r){
                if (r==failRead) {
                    failRead=null;throw new ApiException(503,"NATIVE_UNAVAILABLE","Fixture lost read response");
                }
                return cloneDocument(live.get(r));
            }
            @Override Map<String,Object> protectedLegacyCreate(LegacyMcpProtectedNativeObjects objects,LegacyMcpProtectedNativeObjects.Resource r){
                var doc=json.readValue(objects.create(r).body(),Map.class);
                metadata(doc).put("uid","confirmed-"+(++creates));metadata(doc).put("resourceVersion","1");
                assertNull(live.putIfAbsent(r,doc));afterWrite("POST",r);return cloneDocument(doc);
            }
            @Override Map<String,Object> protectedLegacyRetireExtension(LegacyMcpProtectedNativeObjects objects,Map<String,Object> observed,String uid){
                var r=LegacyMcpProtectedNativeObjects.Resource.EXTENSION;
                assertEquals(live.get(r),observed);
                var doc=json.readValue(objects.retireExtension(observed,uid).body(),Map.class);
                metadata(doc).put("resourceVersion","2");live.put(r,doc);updates++;afterWrite("PUT",r);return cloneDocument(doc);
            }
            @Override void protectedLegacyDeleteInternal(LegacyMcpProtectedNativeObjects objects,Map<String,Object> observed,String uid){
                var r=LegacyMcpProtectedNativeObjects.Resource.INTERNAL;
                assertEquals(live.get(r),observed);
                objects.deleteInternal(observed,uid);live.remove(r);deletes++;afterWrite("DELETE",r);
            }
            @Override void protectedLegacyDeleteConfirmed(LegacyMcpProtectedNativeObjects objects,LegacyMcpProtectedNativeObjects.Resource r,
                      LegacyMcpProtectedNativeObjects.Form form,LegacyMcpProtectedNativeObjects.Identity identity){
                assertEquals("DELETING",recoveryState(r));
                var write=objects.deleteConfirmed(r,identity);
                assertEquals(objects.path(r),write.path());assertEquals("DELETE",write.method());
                var body=json.readValue(write.body(),Map.class);
                assertEquals(Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",
                    Map.of("uid",identity.uid(),"resourceVersion",identity.version())),body);
                beforeRecoveryDelete.run();
                var metadata=metadata(live.get(r));
                if(!identity.uid().equals(metadata.get("uid")) || !identity.version().equals(metadata.get("resourceVersion")))
                    throw new ApiException(409,"NATIVE_VERSION_CONFLICT","Fixture observed a changed resource");
                objects.require(r,form,live.get(r),identity.uid());
                live.remove(r);recoveryDeletes.add(r);afterWrite("DELETE",r);afterRecoveryDelete.run();
            }
        };
        final List<Map<String,Object>> foreignRoutes=new ArrayList<>();
        final GatewayInventory inventory=new GatewayInventory(connection,null){
            @Override Map<String,Object> get(String path,boolean allowMissing) {
                assertEquals(connection.ingress().replaceAll("/$",""),path);
                var routes=new ArrayList<Map<String,Object>>(foreignRoutes);
                live.forEach((resource,document)->{
                    if (resource!=LegacyMcpProtectedNativeObjects.Resource.EXTENSION) {
                        var copy=cloneDocument(document);
                        copy.remove("apiVersion");copy.remove("kind");
                        if (resource==staleListResource) metadata(copy).put("resourceVersion","stale-resource-version");
                        routes.add(copy);
                    }
                });
                return Map.of("apiVersion","networking.k8s.io/v1","kind","IngressList","metadata",Map.of(),"items",routes);
            }
        };
        final LegacyMcpProtectedNativeJournal journal=new LegacyMcpProtectedNativeJournal(adapter,inventory,
            new LegacyMcpProtectedNativeProjection(connection,URI.create("https://plugins.invalid/ext-auth.wasm")),probe.binding());
        Map<String,Object> cloneDocument(Map<String,Object> doc){return doc==null?null:adapter.copy(doc);}
        Map<String,Object> metadata(Map<String,Object> doc){return GatewayInventory.map(doc.get("metadata"));}
        void afterWrite(String method,LegacyMcpProtectedNativeObjects.Resource resource){
            if(method.equals(loseResponse))throw new ApiException(503,"NATIVE_UNAVAILABLE","Fixture lost response");
            if(method.equals(failReadAfterWrite)){
                failReadAfterWrite="";failRead=resource;
            }
        }
        String receipt(LegacyMcpProtectedNativeJournal.Step step){
            return db.queryForObject("SELECT applied_uid FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,probe.id(),step.key());
        }
        String receiptVersion(LegacyMcpProtectedNativeJournal.Step step){
            return db.queryForObject("SELECT protected_receipt_version FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,probe.id(),step.key());
        }
        LegacyMcpProtectedQueue.RecoveryLease claimCancel(){
            assertEquals("ROLLBACK_REQUESTED",requestProtectedCancellation(probe.id()).get("state"));
            var lease=new LegacyMcpProtectedQueue(catalog).claimRecovery();assertNotNull(lease);return lease;
        }
        String recoveryState(LegacyMcpProtectedNativeObjects.Resource resource){
            return db.queryForList("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,
                probe.id(),LegacyMcpProtectedNativeJournal.PREFIX+"CANCEL_"+resource.name()).stream().findFirst().orElse(null);
        }
        NativeMutationLease.Handle writer(){return new NativeMutationLease(db,catalog.tx).acquire(probe.id());}
        void advance(LegacyMcpProtectedNativeJournal.Step step){advance(step,()->{});}
        void advance(LegacyMcpProtectedNativeJournal.Step step,Runnable callback){
            try(var lease=writer()){journal.advance(step,LEASE,lease,callback);}
        }
        void mount(){try(var lease=writer()){mount(lease);}}
        void mount(NativeMutationLease.Handle lease){
            for(var step:List.of(LegacyMcpProtectedNativeJournal.Step.EXTENSION,LegacyMcpProtectedNativeJournal.Step.FORMAL,
                    LegacyMcpProtectedNativeJournal.Step.INTERNAL))journal.advance(step,LEASE,lease,()->{});
            journal.verifyMounted(LEASE);
        }
        void beginRetirement(){assertEquals(1,db.update("UPDATE capability_job SET phase=? WHERE id=?",LegacyMcpProtectedNativeJournal.RETIRE_PHASE,probe.id()));}
        void completePreview(NativeMutationLease.Handle writer)throws Exception {
            mount(writer);
            journal.enterPreview(LEASE,writer,()->{});
            var wire=new PreviewStageWire(this,false,false);
            previewStage(this,wire).verifyAndAdvance(journal,LEASE,writer,(binding,fence)->
                new LegacyMcpProtectedPreviewStage.Mounted(wire.replicas,PREVIEW_TARGET,(attempt,current)->()->{
                    current.run();assertEquals(0,probePermits(probe.id()));assertEquals(6,wire.denied);
                }));
            assertEquals(LegacyMcpProtectedNativeJournal.RETIRE_PHASE,protectedPhase(probe.id()));
        }
        String state(LegacyMcpProtectedNativeJournal.Step step){
            return db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,probe.id(),step.key());
        }
    }

    private static final LegacyMcpProtectedPreviewStage.Target PREVIEW_TARGET=
        new LegacyMcpProtectedPreviewStage.Target("b".repeat(64),"target-"+"c".repeat(32));

    private ProbeFixture probeFixture(){
        String rev=protectedFixture();String id=acceptProtectedStage(rev);
        var owner=observedOwner(rev,"c");
        var observer=mock(LegacyMcpReleaseOwnerObserver.class);
        when(observer.observe(any(),any(),any())).thenReturn(new LegacyMcpReleaseOwnerObserver.Observation("1".repeat(64),owner));
        var stage=new LegacyMcpProtectedOwnerStage(catalog,observer);
        stage.verifyAndAdvance(id,LEASE);
        return new ProbeFixture(id,"/mcp-servers/"+LegacyMcpRevision.previewName(id),stage.verifyBeforeMount(id,LEASE),
            new LegacyMcpReleaseProbePermit(db,vault));
    }
    private void beginProbe(ProbeFixture f){
        // Simulated phase transition only. These tests do not create native routes or attest readiness.
        assertEquals(1,db.update("UPDATE capability_job SET phase=? WHERE id=? AND phase=?",
            LegacyMcpReleaseProbePermit.PHASE,f.id(),LegacyMcpProtectedReleaseAdmission.PREPARE));
    }
    private boolean probeAllowed(ProbeFixture f,LegacyMcpReleaseProbePermit.Permit permit){
        return f.permits().authorize(f.owner(),f.owner().publicAuthority(),f.path(),permit.authorization()).isPresent();
    }

    private String acceptProtectedStage(String rev){return acceptProtectedStage(rev,observedOwner(rev,"c"));}

    private String acceptProtectedStage(String rev,LegacyMcpProtectedReleaseBinding.Owner owner){
        String id=KeyVault.id("release");
        catalog.tx.executeWithoutResult(tx->{
            new LegacyMcpProtectedReleaseAdmission(catalog).reserve(id,cap,actor,rev,null,owner);
            db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?",id,cap);
            db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",rev);
        });
        db.update("UPDATE capability_job SET state='EXECUTING',lease_token=?,lease_until=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)) WHERE id=?",LEASE,id);
        return id;
    }

    private String protectedPhase(String id){return db.queryForObject("SELECT phase FROM capability_job WHERE id=?",String.class,id);}
    private void assertStageDidNotApply(String id){
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
        assertNull(db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",cap).get("active_revision_id"));
        assertEquals("EXECUTING",db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
    }

    @Test void ordinaryUnpublishOrReplacementDoesNotQueueWhenAnOldProtocolMountIsActive(){
        String rev=draft(List.of(legacy()));freeze(rev);
        db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",rev);
        db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",rev,cap);
        code(LegacyMcpRevision.PUBLICATION_UNAVAILABLE,()->catalog.release(actor,cap,null,capVersion(),"down",true,true));
        code(LegacyMcpRevision.PUBLICATION_UNAVAILABLE,()->catalog.release(actor,cap,KeyVault.id("revision"),capVersion(),"replace",true,false));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,cap));
        assertEquals(rev,db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,cap));
        assertNull(db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
    }

    private String protectedFixture(){
        service.put("protocol","HTTPS");
        db.update("UPDATE upstream SET scheme='HTTPS' WHERE id=?",upstream);link().confirm(catalog,upstream);
        String rev=draft(List.of(legacy()));freeze(rev);return rev;
    }

    private LegacyMcpProtectedReleaseBinding.Owner observedOwner(String rev,String pin){
        var iface=CapabilityModels.decode((String)confirmation(rev).get("snapshot_json")).interfaces().getFirst();
        var observed=new LegacyMcpProtectedReleaseBinding.Mount(cap,rev,iface.interfaceId(),mount,"market.example.invalid",
            "/upstream","/upstream/sse",URI.create("https://mcp.invalid:8080"));
        return new LegacyMcpProtectedReleaseBinding.Owner("00000000-0000-0000-0000-000000000001",pin.repeat(64),
            observed,new LegacyMcpProtectedReleaseBinding.Peer("signer","fixture-protected-owner","00000000-0000-0000-0000-000000000002",8443),
            new LegacyMcpProtectedReleaseBinding.Peer("target","fixture-protected-owner","00000000-0000-0000-0000-000000000003",8444),"/sign","/protected");
    }

    @Test void collisionInsideInternalMountRollsBackFormalClaimAndDoesNotQueue(){
        String rev=draft(List.of(legacy()));freeze(rev);
        String id=KeyVault.id("release");
        String other=(String)catalog.create(actor,"Another capability",Type.MCP,Visibility.PRIVATE,"other").get("capabilityId");
        db.update("INSERT INTO capability_path_claim(path,capability_id) VALUES(?,?)",
            "/mcp-servers/"+LegacyMcpRevision.previewName(id)+"/messages/nested",other);
        var admission=new LegacyMcpReleaseAdmission(catalog);
        code("PATH_CONFLICT",()->catalog.tx.executeWithoutResult(tx->admission.reserve(id,cap,actor,rev,null)));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE id=?",Integer.class,id));
        assertEquals("READY",confirmation(rev).get("state"));
    }

    @Test void transactionRollbackAfterDedicatedAdmissionRemovesBothClaimsAndJob(){
        String rev=draft(List.of(legacy()));freeze(rev);
        String id=KeyVault.id("release");var admission=new LegacyMcpReleaseAdmission(catalog);
        catalog.tx.executeWithoutResult(tx->{admission.reserve(id,cap,actor,rev,null);tx.setRollbackOnly();});
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE id=?",Integer.class,id));
    }

    @Test void nativeChangesBlockReviewWithoutReplacingFrozenIntent(){
        String rev=draft(List.of(legacy()));freeze(rev);
        var saved=confirmation(rev);
        suffix="/events";
        code("LEGACY_MCP_SSE_SETTING_CHANGED",()->catalog.reviewRequest(actor,cap,rev,2));
        assertEquals(saved,confirmation(rev));
        suffix="/sse";
        catalog.reviewRequest(actor,cap,rev,2);
        parentUid="new-parent";
        link().confirm(catalog,upstream);
        code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->catalog.review(actor,cap,rev,3,true));
        assertEquals("PENDING",confirmation(rev).get("review_state"));
        assertEquals(saved.get("legacy_mcp_intent"),confirmation(rev).get("legacy_mcp_intent"));
        assertEquals("REJECTED",catalog.review(actor,cap,rev,3,false).get("reviewState"));
    }

    @Test void frozenIntentCannotBeCopiedToAnotherRevisionOrUsedWithAnEditedSnapshot(){
        String first=draft(List.of(legacy()));freeze(first);
        String second=draft(List.of(legacy()));freeze(second);
        var saved=confirmation(first);
        db.update("UPDATE capability_revision SET legacy_mcp_intent=? WHERE id=?",saved.get("legacy_mcp_intent"),second);
        code("LEGACY_MCP_INTENT_CONFLICT",()->catalog.reviewRequest(actor,cap,second,2));
        db.update("UPDATE capability_revision SET snapshot_json=? WHERE id=?",
            saved.get("snapshot_json").toString().replace("/upstream/sse","/changed/sse"),first);
        code("LEGACY_MCP_INTENT_CONFLICT",()->catalog.reviewRequest(actor,cap,first,2));
    }

    private Map<String,Object> releasePhase(String revision) {
        return new java.util.HashMap<>(Map.of("id",KeyVault.id("release"),"kind","RELEASE","capability_id",cap,"revision_id",revision));
    }

    @Test void eachReleasePhaseRendersOnlyTheSealedTargetAndRejectsNativeChanges(){
        String rev=draft(List.of(legacy()));freeze(rev);
        var phase=releasePhase(rev);
        var resolver=new LegacyMcpRevision(catalog);
        var rendered=resolver.releaseMounts(phase);
        assertEquals(mount,rendered.routes().formal().mount().publicPrefix());
        assertEquals("mcp-server-"+mount.substring("/mcp-servers/".length())+".internal",rendered.routes().formal().name());
        assertTrue(rendered.routes().preview().name().startsWith(LegacyMcpIngress.PREVIEW_NAME_PREFIX));
        assertEquals(rendered,resolver.releaseMounts(phase));
        assertNotEquals(rendered.routes().preview().name(),resolver.releaseMounts(releasePhase(rev)).routes().preview().name());
        suffix="/new-sse";
        code("LEGACY_MCP_SSE_SETTING_CHANGED",()->resolver.releaseMounts(phase));
        suffix="/sse";
        parentUid="new-parent";
        link().confirm(catalog,upstream);
        code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->resolver.releaseMounts(phase));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id WHERE j.capability_id=?",Integer.class,cap));
    }

    @Test void releasePhaseDoesNotSilentlyDropMixedInterfacesOrMoveAnActiveMount(){
        String mixed=draft(List.of(legacy(),new InterfaceInput("exact",mount+"-separate",MCP_STREAMABLE_HTTP,upstream,"/mcp",new Probe("POST","{}",200,true))));freeze(mixed);
        var resolver=new LegacyMcpRevision(catalog);
        code("LEGACY_MCP_RELEASE_SCOPE_UNSUPPORTED",()->resolver.releaseMounts(releasePhase(mixed)));
        String old=draft(List.of(legacy()));freeze(old);
        db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",old);
        String moved=draft(List.of(new InterfaceInput("entry",mount+"-moved",MCP_LEGACY_HTTP_SSE,upstream,"/upstream/sse",null)));freeze(moved);
        var phase=releasePhase(moved);phase.put("previous_revision_id",old);
        code("LEGACY_MCP_RELEASE_SCOPE_UNSUPPORTED",()->resolver.releaseMounts(phase));
    }

    @Test void releasePhaseDoesNotSilentlyDropGovernance(){
        var original=legacy();
        var configured=new InterfaceInput(original.key(),original.path(),original.protocol(),original.upstreamId(),original.upstreamPath(),
            null,null,new Cors(List.of("https://fixture.invalid"),List.of("GET"),List.of(),List.of(),false,30));
        String rev=draft(List.of(configured));freeze(rev);
        code("LEGACY_MCP_RELEASE_POLICY_UNSUPPORTED",()->new LegacyMcpRevision(catalog).releaseMounts(releasePhase(rev)));
    }

    @Test void mountCollisionRollsBackFreezeAndExactSnapshotsKeepTheirOriginalDigest(){
        String conflicting=draft(List.of(legacy(),new InterfaceInput("exact",mount+"/message",HTTP,upstream,"/echo",new Probe("GET","",200,true))));
        code("PATH_CONFLICT",()->freeze(conflicting));
        assertEquals("DRAFT",confirmation(conflicting).get("state"));
        assertNull(confirmation(conflicting).get("legacy_mcp_intent"));
        String exact=draft(List.of(new InterfaceInput("exact",mount+"/message",MCP_STREAMABLE_HTTP,upstream,"/mcp",new Probe("POST","{}",200,true))));
        var frozen=freeze(exact);
        assertEquals(vault.fingerprint(encode(frozen.get("configuration"))),frozen.get("configurationDigest"));
        assertNull(confirmation(exact).get("legacy_mcp_intent"));
    }

    @Test void authJournalChecksSealedStageOrderAndNoOpReentryWithUnrelatedNativeChanges(){
        var job=authJob(null);var routes=authRoutes(job);var n=new AuthNative();var writer=new LegacyMcpAuthJournal(n);
        code("NATIVE_SCOPE_CONFLICT",()->writer.advance(job,routes,LegacyMcpKeyAuth.Change.SWITCH,()->{}));
        var notThisJob=authRoutes(releasePhase(job.get("revision_id").toString()));
        code("NATIVE_SCOPE_CONFLICT",()->writer.advance(job,notThisJob,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        assertEquals(0,n.writes);
        for(var change:LegacyMcpKeyAuth.Change.values()){
            writer.advance(job,routes,change,()->{});
            int written=n.writes;
            writer.verify(job,routes,change,()->{});
            writer.advance(job,routes,change,()->{});
            assertEquals(written,n.writes);
        }
        n.addRule("administrator-route");
        writer.verify(job,routes,LegacyMcpKeyAuth.Change.REMOVE_PREVIEW,()->{});
        assertEquals(4,n.writes);
        code("ROLLBACK_NATIVE_CONFLICT",()->n.rollback(job,()->{}));
        assertEquals(4,n.writes);
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='APPLIED'",Integer.class,job.get("id")));
    }

    @Test void authJournalRejectsSameNameReplacementAndUsesPreviousSuccessfulScopeOnly(){
        var first=authJob(null);var routes=authRoutes(first);var n=new AuthNative();var writer=new LegacyMcpAuthJournal(n);
        for(var change:LegacyMcpKeyAuth.Change.values())writer.advance(first,routes,change,()->{});
        db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",first.get("revision_id"));
        var next=authJob(first.get("revision_id").toString());var nextRoutes=authRoutes(next);
        code("NATIVE_SCOPE_CONFLICT",()->writer.advance(next,nextRoutes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        db.update("UPDATE capability_job SET state='SUCCEEDED' WHERE id=?",first.get("id"));
        n.meta().put("uid","externally-recreated");
        code("NATIVE_SCOPE_CONFLICT",()->writer.advance(next,nextRoutes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        assertEquals(4,n.writes);
        n.meta().put("uid","auth-original");
        n.addRule("native-changed");
        writer.advance(next,nextRoutes,LegacyMcpKeyAuth.Change.PREPARE,()->{});
        assertTrue(n.rules().stream().anyMatch(rule->List.of("native-changed").equals(GatewayInventory.map(rule).get("ingress"))));
        assertEquals(5,n.writes);
    }

    @Test void authJournalRecoversTheExactlyAppliedAmbiguousWriteWithoutAnotherPut(){
        var job=authJob(null);var routes=authRoutes(job);var n=new AuthNative();var writer=new LegacyMcpAuthJournal(n);
        n.loseResponse=true;
        code("NATIVE_UNAVAILABLE",()->writer.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        assertEquals("PLANNED",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,job.get("id")));
        assertEquals(1,n.writes);
        writer.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{});
        assertEquals("APPLIED",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,job.get("id")));
        assertEquals(1,n.writes);
        n.addRule(routes.preview().name());
        code("NATIVE_SCOPE_CONFLICT",()->writer.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
    }

    @Test void authJournalPreservesAdministratorEditsAfterTheConditionalWriteIsPlanned(){
        var job=authJob(null);var routes=authRoutes(job);var n=new AuthNative();var writer=new LegacyMcpAuthJournal(n);
        n.race=true;
        code("NATIVE_VERSION_CONFLICT",()->writer.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        assertEquals("PLANNED",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,job.get("id")));
        code("NATIVE_SCOPE_CONFLICT",()->writer.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        assertEquals(0,n.writes);
        assertTrue(n.rules().stream().anyMatch(rule->List.of("admin-race").equals(GatewayInventory.map(rule).get("ingress"))));
    }

    @Test void withdrawalRecoversAmbiguousForwardAndBackwardWritesWithoutReissuingKey(){
        var job=authJob(null);var routes=authRoutes(job);var n=new AuthNative();var journal=new LegacyMcpAuthJournal(n);
        journal.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{});
        n.loseResponse=true;
        code("NATIVE_UNAVAILABLE",()->journal.advance(job,routes,LegacyMcpKeyAuth.Change.SWITCH,()->{}));
        assertEquals(2,n.writes);
        code("NATIVE_SCOPE_CONFLICT",()->journal.withdraw(job,routes,()->{}));
        rollingBack(job);
        n.loseResponse=true;
        code("NATIVE_UNAVAILABLE",()->journal.withdraw(job,routes,()->{}));
        n.addRule("outside-withdrawal");
        journal.withdraw(job,routes,()->{});
        assertEquals(3,n.writes);
        assertTrue(n.consumers().isEmpty());
        assertEquals(Set.of(routes.preview().name(),routes.formal().name()),n.deniedRoutes());
        assertTrue(n.rules().stream().anyMatch(rule->List.of("outside-withdrawal").equals(GatewayInventory.map(rule).get("ingress"))));
        assertEquals("APPLIED",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,
            job.get("id"),LegacyMcpAuthJournal.PREFIX+"withdraw"));
        code("NATIVE_SCOPE_CONFLICT",()->journal.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{}));
        assertEquals(3,n.writes);
    }

    @Test void withdrawalDoesNotAdoptNewUidAndCanReplanOnlyDisjointNativeChanges(){
        var job=authJob(null);var routes=authRoutes(job);var n=new AuthNative();var journal=new LegacyMcpAuthJournal(n);
        journal.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{});
        rollingBack(job);
        n.meta().put("uid","admin-replacement");
        code("NATIVE_SCOPE_CONFLICT",()->journal.withdraw(job,routes,()->{}));
        assertEquals(1,n.writes);
        n.meta().put("uid","auth-original");n.race=true;
        code("NATIVE_VERSION_CONFLICT",()->journal.withdraw(job,routes,()->{}));
        assertEquals(1,n.writes);
        journal.withdraw(job,routes,()->{});
        assertEquals(2,n.writes);
        assertTrue(n.consumers().isEmpty());
        assertEquals(Set.of(routes.preview().name()),n.deniedRoutes());
        assertTrue(n.rules().stream().anyMatch(rule->List.of("admin-race").equals(GatewayInventory.map(rule).get("ingress"))));
    }

    @Test void withdrawalRefusesAConcurrentEditToItsOwnSelector(){
        var job=authJob(null);var routes=authRoutes(job);var n=new AuthNative();var journal=new LegacyMcpAuthJournal(n);
        journal.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{});
        rollingBack(job);
        n.rules().set(0,Map.of("ingress",List.of(routes.preview().name()),"config",Map.of("allow",List.of("administrator-consumer"))));
        n.bump();
        code("NATIVE_SCOPE_CONFLICT",()->journal.withdraw(job,routes,()->{}));
        assertEquals(1,n.writes);
        assertEquals(1,n.consumers().size());
    }

    private void rollingBack(Map<String,Object> job){db.update("UPDATE capability_job SET state='ROLLING_BACK' WHERE id=?",job.get("id"));}

    @Test void protectionRequiresConfirmedUidAndKeepsUnrelatedNativeScopeAcrossPhases(){
        var job=authJob(null);var routes=authRoutes(job);var n=new ProtectionNative();var journal=new LegacyMcpProtectionJournal(n);
        var prepare=LegacyMcpProtectionJournal.Phase.PREPARE;var remove=LegacyMcpProtectionJournal.Phase.REMOVE_PREVIEW;
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.advance(job,routes,remove,()->{}));
        assertEquals(0,n.creates);
        journal.advance(job,routes,prepare,()->{});
        assertEquals(2,n.creates);
        assertEquals(2,journal.verify(job,routes,prepare,()->{}).size());
        n.addUnrelated("clean");
        journal.advance(job,routes,prepare,()->{});
        assertEquals(0,n.updates);
        journal.advance(job,routes,remove,()->{});
        assertEquals(2,n.updates);
        assertEquals(2,journal.verify(job,routes,remove,()->{}).size());
        assertTrue(n.hasRule("clean","administrator-route"));
        assertTrue(n.hasRule("clean",routes.formal().name()));
        assertFalse(n.hasRule("clean",routes.preview().name()));
        n.meta("check").put("uid","external-check-replacement");
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.verify(job,routes,remove,()->{}));
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.advance(job,routes,remove,()->{}));
        code("ROLLBACK_NATIVE_CONFLICT",()->n.rollback(job,()->{}));
        assertEquals(2,n.updates);
    }

    @Test void protectionRefusesAnExistingEqualPluginAndWillNotRetryAnUnconfirmedCreation(){
        var job=authJob(null);var routes=authRoutes(job);var n=new ProtectionNative();var journal=new LegacyMcpProtectionJournal(n);
        var prepare=LegacyMcpProtectionJournal.Phase.PREPARE;
        var nativeFixture=new NativeAuthBoundary(n,true).merge(null,"clean",List.of(routes.formal().name()),List.of(routes.formal().name()));
        n.install("clean",nativeFixture,"created-by-admin");
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.advance(job,routes,prepare,()->{}));
        assertEquals(0,n.updates+n.creates);
        n.resources.clear();n.loseCreate=true;
        code("NATIVE_UNAVAILABLE",()->journal.advance(job,routes,prepare,()->{}));
        assertEquals("CREATING",db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,job.get("id")));
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.advance(job,routes,prepare,()->{}));
        n.resources.clear(); // No proof the first POST did not apply before this external removal.
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.advance(job,routes,prepare,()->{}));
        assertEquals(1,n.creates);assertEquals(0,n.updates);
    }

    @Test void protectionUsesCompareAndSwapAndBlocksScopeEditsDuringTheWrite(){
        var job=authJob(null);var routes=authRoutes(job);var n=new ProtectionNative();var journal=new LegacyMcpProtectionJournal(n);
        var prepare=LegacyMcpProtectionJournal.Phase.PREPARE;var remove=LegacyMcpProtectionJournal.Phase.REMOVE_PREVIEW;
        journal.advance(job,routes,prepare,()->{});
        n.race=true;
        code("NATIVE_VERSION_CONFLICT",()->journal.advance(job,routes,remove,()->{}));
        assertTrue(n.hasRule("clean","administrator-route"));
        assertTrue(n.hasRule("clean",routes.preview().name()));
        code("AUTH_BOUNDARY_SCOPE_CONFLICT",()->journal.advance(job,routes,remove,()->{}));
        assertEquals(0,n.updates);
    }

    @Test void retireKeyAdvancesOnlyWhenBothOriginalStreamsAndNativeScopesAreVerified()throws Exception{
        var f=new RetirementFixture();
        var a=f.witness(REPLICA_A);var b=f.witness(REPLICA_B);
        doAnswer(ignored->{assertTrue(f.n.consumers().isEmpty());assertEquals(LegacyMcpKeyRetirement.PHASE,f.phase());return null;}).when(b).verify();
        f.retire(LEASE);
        assertEquals(LegacyMcpKeyRetirement.NEXT,f.phase());assertEquals(3,f.n.writes);
        var order=inOrder(a,b);order.verify(a).verify();order.verify(b).verify();order.verify(b).close();order.verify(a).close();
        code("LEGACY_MCP_RETIREMENT_CONFLICT",()->f.retire(LEASE));
        assertEquals(3,f.n.writes);
    }

    @Test void lostOriginalWitnessDoesNotReissueKeyOrAdvanceAfterReentry()throws Exception{
        var f=new RetirementFixture();
        var a=f.witness(REPLICA_A);var b=f.witness(REPLICA_B);
        doThrow(new IOException("fixture stream disappeared")).when(b).verify();
        code("LEGACY_MCP_RETIREMENT_PENDING",()->f.retire(LEASE));
        assertEquals(LegacyMcpKeyRetirement.PHASE,f.phase());assertTrue(f.n.consumers().isEmpty());
        verify(a).close();verify(b).close();clearInvocations(f.probe);
        code("LEGACY_MCP_RETIREMENT_WITNESS_CONFLICT",()->f.retire(LEASE));
        assertEquals(3,f.n.writes);verifyNoInteractions(f.probe);
    }

    @Test void originalStreamSuccessCannotAdvanceAJobClaimedByAnotherWorker()throws Exception{
        var f=new RetirementFixture();
        code("LEGACY_MCP_RETIREMENT_CONFLICT",()->f.retire("other-worker"));
        verifyNoInteractions(f.probe);assertEquals(2,f.n.writes);
        f.witness(REPLICA_A);var b=f.witness(REPLICA_B);
        doAnswer(ignored->{db.update("UPDATE capability_job SET lease_token='new-worker' WHERE id=?",f.job.get("id"));return null;}).when(b).verify();
        code("LEGACY_MCP_RETIREMENT_CONFLICT",()->f.retire(LEASE));
        assertEquals(3,f.n.writes);assertEquals(LegacyMcpKeyRetirement.PHASE,f.phase());
    }

    @Test void nativeScopeChangedWhileOpeningStreamsPreventsWithdrawalWrite()throws Exception{
        var f=new RetirementFixture();var a=f.witness(REPLICA_A);
        var b=mock(LegacyMcpReadiness.RetirementWitness.class);
        when(f.probe.prepareRetirement(URI.create(REPLICA_B),mount,suffix,f.key,f.revision())).thenAnswer(ignored->{
            f.n.addUnrelated("clean");return b;
        });
        code("LEGACY_MCP_RETIREMENT_CONFLICT",()->f.retire(LEASE));
        assertEquals(2,f.n.writes);assertEquals(1,f.n.consumers().size());
        assertEquals(LegacyMcpKeyRetirement.PHASE,f.phase());verify(b).close();verify(a).close();
    }

    @Test void previewRemovalUsesConfirmedDeleteAndKeepsDenyRulesUntilBothReplicasConfirmAbsence()throws Exception{
        var f=new RetirementFixture();f.witness(REPLICA_A);f.witness(REPLICA_B);f.retire(LEASE);
        String preview=f.routes.preview().name();String prefix=f.routes.preview().mount().publicPrefix();
        doAnswer(ignored->{assertEquals(1,f.previewDeletes);assertTrue(f.n.deniedRoutes().contains(preview));return null;})
            .when(f.probe).verifyEntryAbsent(URI.create(REPLICA_A),prefix,suffix,f.key);
        doThrow(new IOException("test preview response still present")).doNothing()
            .when(f.probe).verifyEntryAbsent(URI.create(REPLICA_B),prefix,suffix,f.key);
        code("LEGACY_MCP_PREVIEW_STILL_ACTIVE",f::removePreview);
        assertEquals(LegacyMcpPreviewRemoval.PHASE,f.phase());assertEquals(1,f.previewDeletes);
        f.removePreview();
        assertEquals(LegacyMcpPreviewRemoval.NEXT,f.phase());assertEquals(1,f.previewDeletes);
        assertTrue(f.n.deniedRoutes().contains(preview));
        assertTrue(f.n.hasRule("clean",preview));assertTrue(f.n.hasRule("check",preview));
        assertTrue(f.live.containsKey(f.n.ingress+f.routes.formal().name()));
        assertFalse(f.live.containsKey(f.n.ingress+preview));assertEquals(3,f.n.writes);
    }

    @Test void previewRemovalRequiresWithdrawalPhaseAndNeverDeletesAnAdministratorReplacement()throws Exception{
        var f=new RetirementFixture();
        code("LEGACY_MCP_PREVIEW_REMOVAL_CONFLICT",f::removePreview);
        assertEquals(0,f.previewDeletes);verifyNoInteractions(f.probe);
        f.witness(REPLICA_A);f.witness(REPLICA_B);f.retire(LEASE);
        String preview=f.routes.preview().name();
        f.n.map(f.live.get(f.n.ingress+preview).get("metadata")).put("uid","administrator-replacement");
        clearInvocations(f.probe);
        code("NATIVE_OWNERSHIP_CONFLICT",f::removePreview);
        assertEquals(0,f.previewDeletes);assertTrue(f.n.deniedRoutes().contains(preview));
        assertEquals(LegacyMcpPreviewRemoval.PHASE,f.phase());verifyNoInteractions(f.probe);
    }

    @Test void legacyJobCannotFallThroughToTheOrdinaryWorkerBeforeItsExecutorExists(){
        var job=authJob(null);Object id=job.get("id");
        db.update("UPDATE capability_job SET phase=?,created_at='2000-01-01 00:00:00' WHERE id=?",LegacyMcpPreviewRules.PHASE,id);
        var adapter=spy(new AuthNative());var worker=new CapabilityExecution(catalog,adapter);
        try{assertTrue(worker.runOne());}finally{worker.close();}
        var result=db.queryForMap("SELECT state,phase,error_code FROM capability_job WHERE id=?",id);
        assertEquals(Map.of("state","BLOCKED","phase",LegacyMcpPreviewRules.PHASE,"error_code","LEGACY_MCP_EXECUTOR_CONFLICT"),result);
        verify(adapter,never()).execute(anyMap(),any());verify(adapter,never()).rollback(anyMap(),any());
    }

    @Test void legacyReceiptCannotFallThroughToOrdinaryRollbackEvenIfThePhaseWasLost()throws Exception{
        var f=new RetirementFixture();f.readyForRuleCleanup();Object id=f.job.get("id");
        int receipts=db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id);
        assertTrue(receipts>0);
        db.update("""
          UPDATE capability_job SET phase='PREPARE',state='ROLLBACK_REQUESTED',lease_until=NULL,lease_token=NULL,
          execution_profile='ORDINARY',created_at='2000-01-01 00:00:00' WHERE id=?
          """,id);
        var adapter=spy(f.n);var worker=new CapabilityExecution(catalog,adapter);
        try{assertTrue(worker.runOne());}finally{worker.close();}
        var result=db.queryForMap("SELECT state,phase,error_code FROM capability_job WHERE id=?",id);
        assertEquals(Map.of("state","BLOCKED","phase","PREPARE","error_code","LEGACY_MCP_EXECUTOR_CONFLICT"),result);
        verify(adapter,never()).execute(anyMap(),any());verify(adapter,never()).rollback(anyMap(),any());
        assertEquals(receipts,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
    }

    @Test void ordinaryDispatchSkipsAnOlderDedicatedRollbackEvenWithAnAmbiguousPhase(){
        String rev=draft(List.of(legacy()));freeze(rev);
        String id=KeyVault.id("release");var admission=new LegacyMcpReleaseAdmission(catalog);
        catalog.tx.executeWithoutResult(tx->admission.reserve(id,cap,actor,rev,null));
        // The dedicated rollback has no receipts, a reset phase, and would otherwise be first in queue.
        db.update("""
          UPDATE capability_job SET phase='PREPARE',state='ROLLBACK_REQUESTED',created_at='1999-01-01 00:00:00' WHERE id=?
          """,id);
        // A historical row intentionally misclassified as ordinary exercises the downstream backstop.
        var historical=authJob(null);
        db.update("UPDATE capability_job SET phase=?,created_at='2000-01-01 00:00:00' WHERE id=?",
            LegacyMcpPreviewRules.PHASE,historical.get("id"));
        String fields="SELECT state,phase,error_code,attempts,lease_token,lease_until,encrypted_context FROM capability_job WHERE id=?";
        var before=db.queryForMap(fields,id);
        var adapter=spy(new AuthNative());var worker=new CapabilityExecution(catalog,adapter);
        try{assertTrue(worker.runOne());}finally{worker.close();}
        assertEquals(before,db.queryForMap(fields,id));
        assertEquals("ROLLBACK_REQUESTED",before.get("state"));assertNull(before.get("encrypted_context"));
        assertEquals("LEGACY_MCP_EXECUTOR_CONFLICT",db.queryForObject(
            "SELECT error_code FROM capability_job WHERE id=?",String.class,historical.get("id")));
        verifyNoInteractions(adapter);
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
    }

    @Test void previewRulesWaitForCompleteReplicaRouteAbsenceBeforeAnyFilterChange()throws Exception{
        var f=new RetirementFixture();f.readyForRuleCleanup();String preview=f.routes.preview().name();
        var unavailable=new ApiException(503,"MOUNT_STILL_ACTIVE","fixture did not confirm removal of full mount");
        code("MOUNT_STILL_ACTIVE",()->f.cleanRules((replicas,lease)->{
            assertEquals(List.of(URI.create(REPLICA_A),URI.create(REPLICA_B)),replicas.origins());throw unavailable;
        }));
        assertEquals(LegacyMcpPreviewRules.PHASE,f.phase());assertEquals(0,f.n.updates);assertEquals(3,f.n.writes);
        assertTrue(f.n.deniedRoutes().contains(preview));assertTrue(f.n.hasRule("clean",preview));assertTrue(f.n.hasRule("check",preview));
    }

    @Test void leasedRetirementDoesNotActForASupersededCapabilityOperation(){
        var f=new RetirementFixture();
        db.update("UPDATE capability SET active_operation_id=? WHERE id=?",KeyVault.id("release"),cap);
        code("LEGACY_MCP_RETIREMENT_CONFLICT",()->f.retire(LEASE));
        assertEquals(LegacyMcpKeyRetirement.PHASE,f.phase());
        assertEquals(2,f.n.writes);verifyNoInteractions(f.probe);
    }

    @Test void previewRemovalDoesNotDeleteWithoutTheWholeInternalMountReservation()throws Exception{
        var f=new RetirementFixture();f.witness(REPLICA_A);f.witness(REPLICA_B);f.retire(LEASE);
        db.update("DELETE FROM capability_mcp_mount_claim WHERE path=?",f.routes.preview().mount().publicPrefix());
        clearInvocations(f.probe);
        code("LEGACY_MCP_PREVIEW_REMOVAL_CONFLICT",f::removePreview);
        assertEquals(LegacyMcpPreviewRemoval.PHASE,f.phase());assertEquals(0,f.previewDeletes);
        assertTrue(f.n.deniedRoutes().contains(f.routes.preview().name()));verifyNoInteractions(f.probe);
    }

    @Test void previewCleanupStopsBeforeTheNativeWriteIfPublicationScopeDisappears()throws Exception{
        var f=new RetirementFixture();f.readyForRuleCleanup();String preview=f.routes.preview().name();
        var observations=new java.util.concurrent.atomic.AtomicInteger();
        code("LEGACY_MCP_PREVIEW_RULES_CONFLICT",()->f.cleanRules((replicas,lease)->{
            if(observations.incrementAndGet()==2)db.update("DELETE FROM capability_mcp_mount_claim WHERE path=?",mount);
            return Set.of("instance-a","instance-b");
        }));
        assertEquals(2,observations.get());assertEquals(LegacyMcpPreviewRules.PHASE,f.phase());
        assertEquals(0,f.n.updates);assertEquals(3,f.n.writes);assertTrue(f.n.deniedRoutes().contains(preview));
        assertTrue(f.n.hasRule("clean",preview));assertTrue(f.n.hasRule("check",preview));
    }

    @Test void previewRulesKeepAllFiltersIfAReplicaRestartsBeforeFirstWrite()throws Exception{
        var f=new RetirementFixture();f.readyForRuleCleanup();String preview=f.routes.preview().name();
        var observations=new java.util.concurrent.atomic.AtomicInteger();
        code("LEGACY_MCP_ROUTE_OBSERVER_REPLICA_CHANGED",()->f.cleanRules((replicas,lease)->
            Set.of("instance-a",observations.incrementAndGet()==1?"instance-b":"instance-b-after-restart")));
        assertEquals(LegacyMcpPreviewRules.PHASE,f.phase());assertEquals(0,f.n.updates);assertEquals(3,f.n.writes);
        assertEquals(2,observations.get());assertTrue(f.n.deniedRoutes().contains(preview));
        assertTrue(f.n.hasRule("clean",preview));assertTrue(f.n.hasRule("check",preview));
    }

    @Test void previewRulesRetryAfterFilterAndAuthWriteLossWithoutOverwritingTheRest()throws Exception{
        var f=new RetirementFixture();f.readyForRuleCleanup();String preview=f.routes.preview().name(),formal=f.routes.formal().name();
        f.n.addUnrelated("check");f.n.addRule("administrator-route");f.n.loseFilterResponse=true;
        code("NATIVE_UNAVAILABLE",()->f.cleanRules((replicas,lease)->{lease.run();return java.util.Set.of("instance-a","instance-b");}));
        assertFalse(f.n.hasRule("clean",preview));assertTrue(f.n.hasRule("check",preview));assertTrue(f.n.deniedRoutes().contains(preview));
        assertEquals(LegacyMcpPreviewRules.PHASE,f.phase());
        f.n.loseResponse=true;
        code("NATIVE_UNAVAILABLE",()->f.cleanRules((replicas,lease)->{lease.run();return java.util.Set.of("instance-a","instance-b");}));
        assertEquals(2,f.n.updates);assertEquals(4,f.n.writes);assertEquals(LegacyMcpPreviewRules.PHASE,f.phase());
        f.cleanRules((replicas,lease)->{lease.run();return java.util.Set.of("instance-a","instance-b");});
        assertEquals(2,f.n.updates);assertEquals(4,f.n.writes);assertEquals(LegacyMcpPreviewRules.NEXT,f.phase());
        assertFalse(f.n.hasRule("clean",preview));assertFalse(f.n.hasRule("check",preview));assertFalse(f.n.deniedRoutes().contains(preview));
        assertTrue(f.n.hasRule("clean",formal));assertTrue(f.n.hasRule("check",formal));assertTrue(f.n.deniedRoutes().contains(formal));
        assertTrue(f.n.hasRule("check","administrator-route"));
        assertTrue(f.n.rules().stream().anyMatch(rule->List.of("administrator-route").equals(GatewayInventory.map(rule).get("ingress"))));
    }

    @Test void previewRulesDoNotRemoveDenyIfOriginalNativeMountsChangeDuringObservation()throws Exception{
        var f=new RetirementFixture();f.readyForRuleCleanup();String preview=f.routes.preview().name(),formal=f.routes.formal().name();
        var replacement=f.n.copy(f.routes.preview().resource());var meta=f.n.map(replacement.get("metadata"));
        meta.put("uid","administrator-preview");meta.put("resourceVersion","2");
        code("NATIVE_OWNERSHIP_CONFLICT",()->f.cleanRules((replicas,lease)->{f.live.put(f.n.ingress+preview,replacement);return java.util.Set.of("instance-a","instance-b");}));
        assertEquals(LegacyMcpPreviewRules.PHASE,f.phase());assertEquals(0,f.n.updates);assertEquals(3,f.n.writes);
        assertTrue(f.n.deniedRoutes().contains(preview));assertTrue(f.n.hasRule("clean",formal));assertTrue(f.n.hasRule("check",preview));
        assertSame(replacement,f.live.get(f.n.ingress+preview));
    }

    @Test void finalMarketCommitPublishesTheRevisionAndRetainsOnlyTheFormalMount()throws Exception{
        var f=new RetirementFixture();f.finalVerificationReady();
        long version=capVersion();
        f.commitFence().commitVerifiedPublication(catalog);
        var current=db.queryForMap("SELECT status,health_state,first_review_approved,active_revision_id,active_operation_id,version FROM capability WHERE id=?",cap);
        assertEquals("PUBLISHED",current.get("status"));assertEquals("HEALTHY",current.get("health_state"));
        assertEquals(Boolean.TRUE,current.get("first_review_approved"));assertEquals(f.revision(),current.get("active_revision_id"));
        assertNull(current.get("active_operation_id"));assertEquals(version+1,((Number)current.get("version")).longValue());
        assertEquals("RELEASED",confirmation(f.revision()).get("state"));
        assertEquals(List.of(f.routes.formal().mount().publicPrefix()),db.queryForList(
            "SELECT path FROM capability_mcp_mount_claim WHERE capability_id=?",String.class,cap));
        var completed=db.queryForMap("SELECT state,phase,lease_until,lease_token FROM capability_job WHERE id=?",f.job.get("id"));
        assertEquals("SUCCEEDED",completed.get("state"));assertEquals("COMPLETE",completed.get("phase"));
        assertNull(completed.get("lease_until"));assertNull(completed.get("lease_token"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE actor_id=? AND resource_id=? AND action='capability.release.complete'",Integer.class,actor,cap));
        code("LEGACY_MCP_FINAL_FIXTURE_CONFLICT",()->f.commitFence().commitVerifiedPublication(catalog));
    }

    @Test void finalMarketCommitCannotPublishWithoutTheWholePreviewClaim()throws Exception{
        var f=new RetirementFixture();f.finalVerificationReady();
        db.update("DELETE FROM capability_mcp_mount_claim WHERE capability_id=? AND path=?",cap,f.routes.preview().mount().publicPrefix());
        code("LEGACY_MCP_FINAL_FIXTURE_CONFLICT",()->f.commitFence().commitVerifiedPublication(catalog));
        assertEquals(LegacyMcpPreviewRules.NEXT,f.phase());assertEquals("RELEASING",confirmation(f.revision()).get("state"));
        var current=db.queryForMap("SELECT status,active_revision_id,active_operation_id FROM capability WHERE id=?",cap);
        assertEquals("PUBLISHING",current.get("status"));assertNull(current.get("active_revision_id"));
        assertEquals(f.job.get("id"),current.get("active_operation_id"));
    }

    @Test void leaseLostAtTheEndRollsBackThePointerClaimsAndAudit()throws Exception{
        var f=new RetirementFixture();f.finalVerificationReady();
        var observed=spy(catalog);
        doAnswer(call->{
            call.callRealMethod();
            assertEquals(f.revision(),db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,cap));
            db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?",f.job.get("id"));
            return null;
        }).when(observed).audit(actor,"capability.release.complete",cap);
        code("LEGACY_MCP_FINAL_FIXTURE_CONFLICT",()->f.commitFence().commitVerifiedPublication(observed));
        assertEquals(LegacyMcpPreviewRules.NEXT,f.phase());assertEquals("RELEASING",confirmation(f.revision()).get("state"));
        assertNull(db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,cap));
        assertEquals(f.job.get("id"),db.queryForObject("SELECT active_operation_id FROM capability WHERE id=?",String.class,cap));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM capability_mcp_mount_claim WHERE capability_id=?",Integer.class,cap));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE resource_id=? AND action='capability.release.complete'",Integer.class,cap));
    }

    private final class RetirementFixture {
        final Map<String,Object> job=authJob(null);
        final Map<String,Map<String,Object>> live=new LinkedHashMap<>();
        int previewDeletes;
        final ProtectionNative n=new ProtectionNative(){
            @Override Map<String,Object> journalRequest(boolean strict,String path,String method,Object body,String capability){
                assertTrue(strict);assertEquals(cap,capability);
                if(method.equals("GET"))return live.containsKey(path)?copy(live.get(path)):null;
                if(method.equals("DELETE")){
                    assertEquals(ingress+LegacyMcpRevision.previewName(job.get("id")),path);
                    var current=map(live.get(path).get("metadata"));
                    assertEquals(Map.of("uid",current.get("uid"),"resourceVersion",current.get("resourceVersion")),map(body).get("preconditions"));
                    live.remove(path);previewDeletes++;return Map.of();
                }
                assertEquals("POST",method);assertFalse(live.containsKey(path));
                var stored=copy(map(body));var meta=map(stored.get("metadata"));
                meta.put("uid",KeyVault.id("fixture"));meta.put("resourceVersion","1");
                live.put(path,stored);return copy(stored);
            }
        };
        final GatewayInventory inventory=new GatewayInventory(connection,null){
            @Override Map<String,Object> get(String path,boolean allowMissing){
                assertTrue(path.endsWith("/ingresses"));assertFalse(allowMissing);
                return Map.of("apiVersion","networking.k8s.io/v1","kind","IngressList","metadata",Map.of(),"items",List.copyOf(live.values()));
            }
        };
        final LegacyMcpReadiness probe=mock(LegacyMcpReadiness.class);
        final String key=(String)n.context(job).get("probeKey");
        final LegacyMcpIngress.Routes routes=authRoutes(job);
        RetirementFixture(){
            catalog.tx.executeWithoutResult(tx->{
                catalog.db.queryForMap("SELECT id FROM capability WHERE id=? FOR UPDATE",cap);
                new OperationClaims(catalog).check(cap,new Snapshot(List.of()),List.of(routes.formal().mount(),routes.preview().mount()),true);
                catalog.db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?",job.get("id"),cap);
                catalog.db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",revision());
                catalog.db.update("UPDATE capability_job SET execution_profile=? WHERE id=?",LegacyMcpReleaseAdmission.PROFILE,job.get("id"));
            });
            new LegacyMcpProtectionJournal(n).advance(job,routes,LegacyMcpProtectionJournal.Phase.PREPARE,()->{});
            var auth=new LegacyMcpAuthJournal(n);
            auth.advance(job,routes,LegacyMcpKeyAuth.Change.PREPARE,()->{});
            var preview=new CapabilityNativeAdapter.LegacyStageMount("prepare",routes.preview(),false);
            mount(preview,List.of());
            auth.advance(job,routes,LegacyMcpKeyAuth.Change.SWITCH,()->{});
            mount(new CapabilityNativeAdapter.LegacyStageMount("publish",routes.formal(),false),List.of(preview));
            job.put("phase",LegacyMcpKeyRetirement.PHASE);
            db.update("UPDATE capability_job SET phase=?,lease_token=?,lease_until=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)) WHERE id=?",
                job.get("phase"),LEASE,job.get("id"));
        }
        void mount(CapabilityNativeAdapter.LegacyStageMount stage,List<CapabilityNativeAdapter.LegacyStageMount> completed){
            n.legacyIngressStep(job,stage.stage(),stage.route(),false,n.observeLegacyMutationStage(inventory,job,stage,completed,()->{}),()->{});
        }
        String revision(){return (String)job.get("revision_id");}
        String phase(){return db.queryForObject("SELECT phase FROM capability_job WHERE id=?",String.class,job.get("id"));}
        void retire(String lease){new LegacyMcpKeyRetirement(n,inventory,probe).retire(job,lease,()->{});}
        void removePreview(){
            job.put("phase",phase());new LegacyMcpPreviewRemoval(n,inventory,probe).remove(job,LEASE,()->{});
        }
        void readyForRuleCleanup()throws Exception{
            witness(REPLICA_A);witness(REPLICA_B);retire(LEASE);removePreview();
        }
        void cleanRules(LegacyMcpPreviewRules.RouteConvergence convergence){
            job.put("phase",phase());new LegacyMcpPreviewRules(n,inventory,probe,convergence).clean(job,LEASE,()->{});
        }
        void finalVerificationReady()throws Exception{
            readyForRuleCleanup();cleanRules((replicas,lease)->Set.of("fixture-a","fixture-b"));
            assertEquals(LegacyMcpPreviewRules.NEXT,phase());job.put("phase",phase());
        }
        LegacyMcpExecutionFence commitFence(){
            return new LegacyMcpExecutionFence(db,job,LegacyMcpPreviewRules.NEXT,LEASE,routes,
                ()->new ApiException(409,"LEGACY_MCP_FINAL_FIXTURE_CONFLICT","final market commit fixture"));
        }
        LegacyMcpReadiness.RetirementWitness witness(String replica)throws Exception{
            var result=mock(LegacyMcpReadiness.RetirementWitness.class);
            when(probe.prepareRetirement(URI.create(replica),mount,suffix,key,revision())).thenReturn(result);
            return result;
        }
    }

    private class ProtectionNative extends AuthNative {
        final Map<String,Map<String,Object>> resources=new HashMap<>();
        int creates,updates;boolean loseCreate,loseFilterResponse,race;
        ProtectionNative(){
            authBoundaryPluginUrl="http://plugins.internal/"+"a".repeat(64)+".wasm";
        }
        String nativeName(String filter){return new NativeAuthBoundary(this,true).name(filter);}
        Map<String,Object> meta(String filter){return map(resources.get(nativeName(filter)).get("metadata"));}
        @SuppressWarnings("unchecked") List<Object> selectors(String filter){return (List<Object>)map(resources.get(nativeName(filter)).get("spec")).get("matchRules");}
        boolean hasRule(String filter,String route){return selectors(filter).stream().anyMatch(r->List.of(route).equals(map(r).get("ingress")));}
        void addUnrelated(String filter){selectors(filter).add(Map.of("ingress",List.of("administrator-route"),"configDisable",false,"config",Map.of("stage",filter)));bump(filter);}
        void bump(String filter){var m=meta(filter);m.put("resourceVersion",Integer.toString(1+Integer.parseInt(m.get("resourceVersion").toString())));}
        void install(String filter,Map<String,Object> value,String uid){
            resources.put(nativeName(filter),copy(value));meta(filter).put("uid",uid);meta(filter).put("resourceVersion","1");
        }
        @Override Map<String,Object> request(String path,String method,Object body){
            if(path.equals(wasm+LegacyMcpKeyAuth.NAME))return super.request(path,method,body);
            if(method.equals("POST")){
                assertEquals(wasm.substring(0,wasm.length()-1),path);
                var value=map(body);String name=map(value.get("metadata")).get("name").toString();
                assertTrue(NativeGatewayConnection.ownedPlugin(name));assertFalse(resources.containsKey(name));
                String filter=name.endsWith("-clean")?"clean":"check";
                install(filter,value,"from-api-"+(++creates));
                if(loseCreate){loseCreate=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost the create response");}
                return copy(resources.get(name));
            }
            assertTrue(path.startsWith(wasm));String name=path.substring(wasm.length());
            if(method.equals("GET"))return resources.containsKey(name)?copy(resources.get(name)):null;
            assertEquals("PUT",method);String filter=name.endsWith("-clean")?"clean":"check";
            if(race){race=false;addUnrelated(filter);}
            var value=map(body);var observed=map(value.get("metadata"));
            if(!Objects.equals(meta(filter).get("uid"),observed.get("uid"))||!Objects.equals(meta(filter).get("resourceVersion"),observed.get("resourceVersion")))
                throw new ApiException(409,"NATIVE_VERSION_CONFLICT","fixture CAS rejected");
            resources.put(name,copy(value));bump(filter);updates++;
            if(loseFilterResponse){loseFilterResponse=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost filter write response");}
            return copy(resources.get(name));
        }
    }

    private Map<String,Object> authJob(String prior){
        String revision=draft(List.of(legacy()));freeze(revision);var job=releasePhase(revision);String id=(String)job.get("id");
        String secret=vault.encrypt(encode(Map.of("probeKey",vault.generate())),id);
        job.put("encrypted_context",secret);job.put("previous_revision_id",prior);
        db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,encrypted_context,state)
            VALUES(?,?,?,'RELEASE',?,?,?,'EXECUTING')
            """,id,cap,actor,revision,prior,secret);
        return job;
    }
    private LegacyMcpIngress.Routes authRoutes(Map<String,Object> job){return new LegacyMcpRevision(catalog).releaseMounts(job).routes();}

    private class AuthNative extends CapabilityNativeAdapter {
        private Map<String,Object> keyAuth;
        int writes;boolean loseResponse,race;
        AuthNative(){
            super(LegacyMcpRevisionDatabaseTest.this.catalog,new NativeCaptureConfiguration(false,""),LegacyMcpRevisionDatabaseTest.this.connection);
            sharedNativeAuth=true;
            keyAuth=copy(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",
              Map.of("name",LegacyMcpKeyAuth.NAME,"namespace",connection.namespace,"uid","auth-original","resourceVersion","1"),
              "spec",Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_OPEN","defaultConfigDisable",false,
                "defaultConfig",Map.of("global_auth",false,"consumers",List.of()),"matchRules",List.of())));
        }
        Map<String,Object> meta(){return map(keyAuth.get("metadata"));}
        @SuppressWarnings("unchecked") List<Object> rules(){return (List<Object>)map(keyAuth.get("spec")).get("matchRules");}
        List<?> consumers(){return (List<?>)map(map(keyAuth.get("spec")).get("defaultConfig")).get("consumers");}
        Set<String> deniedRoutes(){
            var result=new HashSet<String>();
            for(var raw:rules()){
                var rule=map(raw);
                if(List.of("platform-deny-ungranted").equals(map(rule.getOrDefault("config",Map.of())).get("allow")))
                    result.add((String)((List<?>)rule.get("ingress")).getFirst());
            }
            return result;
        }
        void addRule(String name){rules().add(Map.of("ingress",List.of(name),"configDisable",true));bump();}
        void bump(){var m=meta();m.put("resourceVersion",Integer.toString(1+Integer.parseInt(m.get("resourceVersion").toString())));}
        @Override Map<String,Object> request(String path,String method,Object body){
            assertEquals(wasm+LegacyMcpKeyAuth.NAME,path);
            if(method.equals("GET"))return copy(keyAuth);
            assertEquals("PUT",method);
            if(race){race=false;addRule("admin-race");}
            var replacement=map(body);var observed=map(replacement.get("metadata"));
            if(!meta().get("uid").equals(observed.get("uid"))||!meta().get("resourceVersion").equals(observed.get("resourceVersion")))
                throw new ApiException(409,"NATIVE_VERSION_CONFLICT","fixture CAS rejected");
            keyAuth=copy(replacement);bump();writes++;
            if(loseResponse){loseResponse=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost write response");}
            return copy(keyAuth);
        }
    }

}
