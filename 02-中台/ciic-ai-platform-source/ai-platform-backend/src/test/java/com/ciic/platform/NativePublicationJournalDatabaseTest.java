package com.ciic.platform;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Flyway/encrypted journal with a CAS-aware, non-network Kubernetes fixture. */
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class NativePublicationJournalDatabaseTest {
    @TempDir Path files;
    CapabilityDatabaseTest f;
    Native nativeApi;
    Snapshot snapshot;
    String route, auth, step, name, frozenRevision;

    private static HikariDataSource pool;

    @BeforeAll static void openFixture() {
        var endpoint=CapabilityDatabaseTest.disposableEndpoint();
        var config=new HikariConfig();
        config.setJdbcUrl(endpoint.getUrl());
        config.setUsername(endpoint.getUsername());
        config.setPassword(endpoint.getPassword());
        config.setPoolName("native-journal-disposable-test");
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(10_000);
        config.addDataSourceProperty("socketTimeout","12000");
        pool=new HikariDataSource(config);
        Flyway.configure().dataSource(pool).locations("classpath:db/migration").load().migrate();
    }

    @AfterAll static void closeFixture() { if(pool!=null)pool.close(); }

    @BeforeEach void setup() throws Exception {
        f = new CapabilityDatabaseTest();
        f.setupMigrated(pool);
        var store = KeyStore.getInstance(KeyStore.getDefaultType());
        try (var in = Files.newInputStream(Path.of(System.getProperty("java.home"), "lib", "security", "cacerts"))) {
            store.load(in, null);
        }
        Path ca = Files.write(files.resolve("fixture-ca.der"), store.getCertificate(store.aliases().nextElement()).getEncoded());
        Path token = Files.writeString(files.resolve("fixture-token"), "fixture-identity-no-network");
        var settings = new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
                "fixture", "https://127.0.0.1:1", "https://127.0.0.1:1", "higress-fixture", "higress-fixture",
                "platform-fixture", "key-auth.internal", "call-recorder", "default", token.toString(), ca.toString(), "");
        nativeApi = new Native(new NativeGatewayConnection(settings));
        nativeApi.sharedNativeAuth = true;
        frozenRevision = f.revisionId(f.frozen());
        snapshot = decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?", String.class, frozenRevision));
        var iface = snapshot.interfaces().getFirst();
        name = nativeApi.stable(iface);
        route = nativeApi.ingress + name;
        step = "stable:" + iface.interfaceId();
        auth = nativeApi.wasm + nativeApi.connection.authPlugin;
    }

    private Map<String,Object> job(String kind, String revision, String previous) {
        String id = KeyVault.id("release");
        f.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id,previous_revision_id) VALUES(?,?,?,?,'EXECUTING','PREPARE',?,?)",
                id,f.cap,f.actor,kind,revision,previous);
        return f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",id);
    }

    private void finish(Map<String,Object> job){f.db.update("UPDATE capability_job SET state='SUCCEEDED' WHERE id=?",job.get("id"));}
    private Map<String,Object> target(String revision, String policy){
        return nativeApi.resource("networking.k8s.io/v1","Ingress",name,f.cap,
                Map.of("ingressClassName","higress-fixture"),Map.of("test/revision",revision,"test/policy",policy));
    }
    private Map<String,Object> annotations(){return nativeApi.map(nativeApi.map(nativeApi.objects.get(route).get("metadata")).get("annotations"));}
    private void apply(Map<String,Object> job,String revision,String policy){nativeApi.step(job,step,route,c->target(revision,policy),false,()->{});}

    private static final String STAGE_ROUTER = "https://assets.test/" + RestMcpAggregateProjection.ROUTER_SHA + ".wasm";
    private Interface stageInterface() {
        return new Interface("aggregate-fixture", "tools", "/mcp/tools", CapturePlans.Protocol.MCP_STREAMABLE_HTTP,
            "source-one", null, McpRestNative.probeDefinition()).withRestMcp(new RestMcp(null,null,null,List.of(
                new RestMcpTool("find", "Find", "/find", List.of()),
                new RestMcpTool("estimate", "Estimate", "/estimate", List.of(),"source-two"))));
    }
    private RestMcpAggregateStage.Prepared stage(Map<String,Object> job) { return stage(job, ".test"); }
    private RestMcpAggregateStage.Prepared stage(Map<String,Object> job, String hostSuffix) {
        nativeApi.mcpRestPluginUrl = "https://assets.test/" + McpRestNative.SHA + ".wasm";
        return RestMcpAggregateStage.prepare(nativeApi,job,stageInterface(),STAGE_ROUTER, id ->
            RestMcpAggregateProjection.Target.fromVerifiedSource(id,Map.of("id",id,"scheme","HTTPS","host",id+hostSuffix,
                "port",443,"auth_mode","FIXED_UPSTREAM_CREDENTIAL"),id+".dns:443","fixture-only-credential"),()->{});
    }
    private String firstMember(Map<String,Object> job) {
        var plan=RestMcpAggregateProjection.compile(stageInterface(),frozenRevision,nativeApi.hidden(job,stageInterface()));
        return nativeApi.ingress+plan.members().getFirst().ingress();
    }
    private List<Map<String,Object>> stageJournal(Map<String,Object> job) {
        return f.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? ORDER BY sequence_id",job.get("id"));
    }

    @Test void restStageCreatesOnlyPrivateResourcesAndRetriesAndCleansUpInReverse() {
        var job=job("RELEASE",frozenRevision,null);
        var prepared=stage(job);
        var memberPaths=prepared.plan().members().stream().map(m->nativeApi.ingress+m.ingress()).toList();
        var formatter=nativeApi.wasm+prepared.formatter(); var router=nativeApi.wasm+prepared.router();
        assertEquals(List.of("POST " + memberPaths.getFirst(), "POST " + memberPaths.getLast(), "POST " + formatter, "POST " + router),nativeApi.stageWrites);
        assertEquals(Set.of(memberPaths.getFirst(),memberPaths.getLast(),formatter,router),nativeApi.objects.keySet());
        assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+prepared.plan().entryIngress()));
        assertEquals(true,nativeApi.map(nativeApi.objects.get(formatter).get("spec")).get("defaultConfigDisable"));
        assertEquals(List.of(Map.of("ingress",List.of(prepared.plan().entryIngress()),"configDisable",false,"config",Map.of("enable",false))),
            nativeApi.map(nativeApi.objects.get(router).get("spec")).get("matchRules"));
        var records=stageJournal(job);
        assertEquals(4,records.size());
        for(var row:records){
            var live=nativeApi.objects.get(row.get("resource_path"));
            assertEquals("APPLIED",row.get("state"));
            assertNull(row.get("resource_uid"));
            assertEquals(nativeApi.uid(live),row.get("applied_uid"));
            assertEquals(nativeApi.map(live.get("metadata")).get("resourceVersion"),row.get("rest_mcp_stage_create_version"));
            assertFalse(row.get("encrypted_target").toString().contains("fixture-only-credential"));
        }
        assertEquals(prepared,stage(job));
        assertEquals(4,nativeApi.writes);
        nativeApi.rollback(job,()->{});
        assertTrue(nativeApi.objects.isEmpty());
        assertEquals(List.of("DELETE " + router, "DELETE " + formatter, "DELETE " + memberPaths.getLast(), "DELETE " + memberPaths.getFirst()),
            nativeApi.stageWrites.subList(4,8));
        assertTrue(stageJournal(job).stream().allMatch(row->"COMPENSATED".equals(row.get("state"))));
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=?",Integer.class,f.cap));
        nativeApi.rollback(job,()->{});
        assertEquals(8,nativeApi.writes);
    }

    @Test void restStageDoesNotRebindHttpsMembersWhenTheVerifiedSourceChangesOnRetry() {
        var job=job("RELEASE",frozenRevision,null);
        var prepared=stage(job);
        for(var member:prepared.plan().members()){
            var live=nativeApi.objects.get(nativeApi.ingress+member.ingress());
            var a=nativeApi.map(nativeApi.map(live.get("metadata")).get("annotations"));
            assertEquals(member.sourceId()+".test",a.get("higress.io/upstream-vhost"));
        }
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->stage(job,".changed.test")).code);
        assertEquals(4,nativeApi.stageWrites.size());
        assertEquals(prepared,stage(job));
        assertEquals(4,nativeApi.stageWrites.size());
        nativeApi.rollback(job,()->{});
        assertTrue(nativeApi.objects.isEmpty());
    }

    private record FrozenAggregate(Map<String,Object> job, Interface iface, String secondary) {}
    private record AggregateDraft(String revision, Interface iface, String secondary) {}

    private AggregateDraft aggregateDraft(boolean freeze) {
        f.db.update("UPDATE capability SET type='MCP' WHERE id=?",f.cap);
        String second=(String)f.catalog.upstream(f.actor,new UpstreamInput("secondary","saved.invalid",443,"HTTPS",
            AuthMode.FIXED_UPSTREAM_CREDENTIAL,"fixture-secret"),"aggregate-second").get("upstreamId");
        var base=new InterfaceInput("aggregate","/aggregate-"+f.cap,CapturePlans.Protocol.MCP_STREAMABLE_HTTP,f.up,null,null)
            .withRestMcp(new RestMcp(null,null,null,List.of(new RestMcpTool("find","Find","/find",List.of()),
                new RestMcpTool("estimate","Estimate","/estimate",List.of(),second))));
        long version=((Number)f.catalog.get(f.actor,f.cap).get("version")).longValue();
        var draft=f.catalog.createRevision(f.actor,f.cap,version,"aggregate-draft",List.of(base));
        String revision=(String)draft.get("revisionId");
        if(freeze)f.catalog.validateRevision(f.actor,f.cap,revision,1);
        return new AggregateDraft(revision,((Snapshot)draft.get("configuration")).interfaces().getFirst(),second);
    }

    private FrozenAggregate frozenAggregate(boolean freeze) {
        var draft=aggregateDraft(freeze);
        String revision=draft.revision();
        nativeApi.mcpRestPluginUrl="https://assets.test/"+McpRestNative.SHA+".wasm";
        var job=job("RELEASE",revision,null);
        String token=KeyVault.id("lease");
        f.db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?",job.get("id"),f.cap);
        f.db.update("UPDATE capability_job SET lease_token=?,lease_until=TIMESTAMPADD(MINUTE,5,CURRENT_TIMESTAMP(6)) WHERE id=?",token,job.get("id"));
        job.put("lease_token",token);
        if(freeze)f.db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",revision);
        return new FrozenAggregate(job,draft.iface(),draft.secondary());
    }

    private Map<String,Object> aggregateRegistry(String name,String host) {
        return Map.of("name",name,"type","dns","domain",host,"port",443,"protocol","https");
    }

    @SafeVarargs private final void installAggregateRegistry(Map<String,Object>... entries) {
        nativeApi.objects.put(nativeApi.bridge,nativeApi.copy(Map.of("apiVersion","networking.higress.io/v1","kind","McpBridge",
            "metadata",Map.of("name","default","namespace","higress-fixture","uid","aggregate-bridge","resourceVersion","1"),
            "spec",Map.of("registries",List.of(entries)))));
    }

    private void bindAggregateSource(String upstream, Map<String,Object> entry) {
        var link=NativeRegistryLink.observed(new NativeServiceSources(nativeApi),"aggregate-bridge",entry);
        if(GatewaySourceRuntime.binding(f.catalog,upstream).isEmpty())
            link.insert(f.catalog,upstream,(String)entry.get("name"),null,f.actor);
        else link.confirm(f.catalog,upstream);
    }

    private RestMcpAggregateStage.Prepared prepareFrozen(FrozenAggregate frozen) {
        return RestMcpAggregateStage.prepareFrozen(nativeApi,frozen.job(),frozen.iface().interfaceId(),STAGE_ROUTER,()->{});
    }

    private FrozenAggregate configuredAggregate() {
        var frozen=frozenAggregate(true);
        var one=aggregateRegistry("native-a","live-a.example");
        var two=aggregateRegistry("native-b","live-b.example");
        installAggregateRegistry(one,two);
        bindAggregateSource(f.up,one);
        bindAggregateSource(frozen.secondary(),two);
        return frozen;
    }

    private static final String RECEIVER = "private-proof.test:8443";
    private static final String RECEIVER_SETTING = RECEIVER + ",proof-fixture,8443,higress-fixture/proof-client";

    private FrozenAggregate configuredProtectedAggregate() {
        configureAggregateReceiver();
        return configuredAggregate();
    }

    private void configureAggregateReceiver() {configureAggregateReceiver(RECEIVER_SETTING);}

    private void configureAggregateReceiver(String receiver) {
        configureAggregateReceiver(receiver,"");
    }

    private void configureAggregateReceiver(String receiver,String retirementOrigins) {
        var c=nativeApi.connection;
        var settings=new NativeGatewayConnection.Settings(c.mode,c.clusterId,c.base,c.gateway,c.namespace,
            c.ingressClass,c.managedBy,c.authPlugin,c.capturePlugin,c.bridgeName,c.tokenFile.toString(),
            files.resolve("fixture-ca.der").toString(),"");
        nativeApi=new Native(new NativeGatewayConnection(settings,"","","","","",retirementOrigins,receiver){
            @Override java.net.http.HttpResponse<Void> probeUrl(String url,String method,InterfaceContracts.Wire wire,String key,boolean mcp){
                assertTrue(mcp);
                assertNull(key,"withdrawal must not send any user's Key");
                assertEquals("POST",method);
                return nativeApi.retirementProbe.apply(url);
            }
        });
        nativeApi.sharedNativeAuth=true;
    }

    private RestMcpGuardedCall.Binding receiverBinding(RestMcpAggregateProjection.Member member, String version,
                                                       String businessHost) {
        return new RestMcpGuardedCall.Binding("a".repeat(64),version.repeat(64),member.sourceId(),member.ingress(),
            RECEIVER,"/redeem/"+member.ingress(),java.net.URI.create("https://"+businessHost+":443"));
    }

    private RestMcpGuardedCall.Binding receiverBinding(RestMcpAggregateProjection.Member member, String version) {
        return receiverBinding(member,version,member.sourceId().equals(f.up)?"live-a.example":"live-b.example");
    }

    private RestMcpAggregateStage.Prepared prepareProtected(FrozenAggregate frozen, RestMcpAggregateStage.ProtectedBindings bindings) {
        return RestMcpAggregateStage.prepareProtected(nativeApi,frozen.job(),frozen.iface().interfaceId(),STAGE_ROUTER,bindings,()->{});
    }

    @Test void restAggregateMarketReservationWaitsForDeploymentAndCancelsWithoutNativeWrites() throws Exception {
        configureAggregateReceiver();
        var draft=aggregateDraft(true);
        var one=aggregateRegistry("native-a","live-a.example");
        var two=aggregateRegistry("native-b","live-b.example");
        installAggregateRegistry(one,two);
        bindAggregateSource(f.up,one);
        bindAggregateSource(draft.secondary(),two);
        f.catalog.reviewRequest(f.actor,f.cap,draft.revision(),2);
        f.catalog.review(f.actor,f.cap,draft.revision(),3,true);
        long version=f.version();
        assertEquals(McpRestNative.MULTI_SOURCE_UNVERIFIED,assertThrows(ApiException.class,
            ()->f.catalog.release(f.actor,f.cap,draft.revision(),version,"aggregate-off",true,false)).code);
        assertNull(f.catalog.owned(f.actor,f.cap,false).get("active_operation_id"));
        f.catalog.restMcpDeploymentHandoffEnabled=true;
        var accepted=f.catalog.release(f.actor,f.cap,draft.revision(),version,"aggregate-release",true,false);
        String id=accepted.get("operationId").toString();
        assertEquals("ACCEPTED",accepted.get("state"));
        assertEquals(RestMcpReleaseHandoff.PROFILE,f.db.queryForObject("SELECT execution_profile FROM capability_job WHERE id=?",String.class,id));
        var worker=new CapabilityExecution(f.catalog,nativeApi);
        try {
            assertTrue(worker.runOne());
            var waiting=f.catalog.operation(f.actor,id);
            assertEquals("RETRY_WAIT",waiting.get("state"),waiting::toString);
            assertEquals(RestMcpReleaseHandoff.WAIT,waiting.get("phase"),waiting::toString);
            assertNull(waiting.get("errorCode"));
            assertEquals("PUBLISHING",f.catalog.owned(f.actor,f.cap,false).get("status"));
            assertNull(f.catalog.owned(f.actor,f.cap,false).get("active_revision_id"));
            assertEquals("RELEASING",f.catalog.revision(f.actor,f.cap,draft.revision()).get("state"));
            var manifest=f.db.queryForObject("SELECT manifest_json FROM capability_rest_mcp_deployment_request WHERE job_id=?",String.class,id);
            assertTrue(manifest.contains(id));
            assertTrue(manifest.contains(nativeApi.stable(draft.iface())));
            assertTrue(manifest.contains(nativeApi.hidden(Map.of("id",id),draft.iface())));
            assertTrue(manifest.contains("https://live-a.example:443"));
            assertTrue(manifest.contains("https://live-b.example:443"));
            assertFalse(manifest.contains("fixture-secret"));
            assertFalse(encode(waiting).contains("live-a.example"));
            assertFalse(worker.runOne());
            assertEquals(id,f.catalog.release(f.actor,f.cap,draft.revision(),version,"aggregate-release",true,false).get("operationId"));
            assertEquals(1,f.db.queryForObject("SELECT attempts FROM capability_job WHERE id=?",Integer.class,id));
            assertEquals(0,nativeApi.writes);
            assertTrue(stageJournal(Map.of("id",id)).isEmpty());
            try (var owner = new RestMcpOwnerFixture(files,f.db,f.vault,id,draft.iface().interfaceId())) {
                owner.verifyWaiting();
                f.catalog.cancel(f.actor,id,f.version(),"aggregate-cancel");
                owner.verifyCancelled();
            }
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_request WHERE job_id=?",Integer.class,id));
            assertTrue(worker.runOne());
            assertEquals("CANCELLED",f.catalog.operation(f.actor,id).get("state"));
            assertNull(f.catalog.owned(f.actor,f.cap,false).get("active_operation_id"));
            assertEquals("READY",f.catalog.revision(f.actor,f.cap,draft.revision()).get("state"));
            assertEquals(0,nativeApi.writes);
            assertNotEquals(id,f.catalog.release(f.actor,f.cap,draft.revision(),f.version(),"aggregate-resubmit",true,false).get("operationId"));
        } finally {worker.close();}
    }

    @Test void restAggregateWorkerConfirmsLiveOwnerAndRejectsCancelledObservation() throws Exception {
        int port;
        try (var socket=new java.net.ServerSocket(0,8,java.net.InetAddress.getByAddress(new byte[]{127,0,0,1}))) { port=socket.getLocalPort(); }
        configureAggregateReceiver(RestMcpOwnerFixture.TARGET_NAME+":"+port+",proof-fixture,"+port+",higress-fixture/proof-client");
        var draft=aggregateDraft(true);
        var one=aggregateRegistry("native-a","live-a.example");
        var two=aggregateRegistry("native-b","live-b.example");
        installAggregateRegistry(one,two);
        bindAggregateSource(f.up,one);
        bindAggregateSource(draft.secondary(),two);
        f.catalog.reviewRequest(f.actor,f.cap,draft.revision(),2);
        f.catalog.review(f.actor,f.cap,draft.revision(),3,true);
        f.catalog.restMcpDeploymentHandoffEnabled=true;
        var id=f.catalog.release(f.actor,f.cap,draft.revision(),f.version(),"aggregate-live",true,false).get("operationId").toString();
        var reserve=new CapabilityExecution(f.catalog,nativeApi);
        try {
            assertTrue(reserve.runOne());
            try (var owner=new RestMcpOwnerFixture(files,f.db,f.vault,id,draft.iface().interfaceId(),port)) {
                var witness=owner.witness();
                var worker=new CapabilityExecution(f.catalog,nativeApi,new GatewayInventory(nativeApi.connection,null),witness);
                try {
                    owner.registerTarget("0".repeat(64));
                    assertTrue(worker.runOne());
                    assertEquals(RestMcpReleaseHandoff.WAIT,f.catalog.operation(f.actor,id).get("phase"));
                    assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_verified WHERE job_id=?",Integer.class,id));
                    var receipt=owner.attest();
                    owner.registerTarget(null);
                    f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
                    assertTrue(worker.runOne());
                    assertEquals(RestMcpReleaseHandoff.VERIFIED,f.catalog.operation(f.actor,id).get("phase"));
                    assertEquals(receipt.generation(),f.db.queryForObject("SELECT generation FROM capability_rest_mcp_deployment_verified WHERE job_id=?",String.class,id));
                    assertEquals(receipt.manifestDigest(),f.db.queryForObject("SELECT manifest_digest FROM capability_rest_mcp_deployment_verified WHERE job_id=?",String.class,id));
                    assertFalse(new RestMcpDeploymentStore(f.db).admitted(owner.claim(),receipt.generation()));
                    assertEquals(0,nativeApi.writes);
                    assertTrue(worker.runOne(),"verified job must be picked up only by its dedicated branch");
                    assertEquals(RestMcpReleaseHandoff.VERIFIED,f.catalog.operation(f.actor,id).get("phase"));
                    assertEquals("REST_MCP_PREPARATION_UNAVAILABLE",f.catalog.operation(f.actor,id).get("errorCode"));
                    assertEquals(0,nativeApi.writes);
                    f.catalog.cancel(f.actor,id,f.version(),"aggregate-live-cancel");
                    var confirm=new RestMcpReleaseHandoff(f.catalog,nativeApi,worker);
                    assertFalse(confirm.confirm(id,List.of(owner.claim()),List.of(receipt)),"late genuine response cannot resurrect the cancelled operation");
                    assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_verified WHERE job_id=?",Integer.class,id));
                    assertTrue(worker.runOne());
                    assertEquals("CANCELLED",f.catalog.operation(f.actor,id).get("state"));
                    assertEquals("READY",f.catalog.revision(f.actor,f.cap,draft.revision()).get("state"));
                    assertEquals(0,nativeApi.writes);
                } finally {worker.close();}
            }
        } finally {reserve.close();}
    }

    @Test void restAggregateVerifiedWorkerPreparesPrivatelyAndCompensatesInReverse() throws Exception {
        verifyMarketPreparation(false,null,null);
    }

    @Test void restAggregateVerifiedWorkerRefusesToUndoAdministratorEdit() throws Exception {
        verifyMarketPreparation(true,null,null);
    }

    @Test void restStablePluginPromotionResumesFromStoredReceiptAndPreservesAdminEdit() throws Exception {
        verifyMarketPreparation(false,false,null);
    }

    @Test void restStablePluginPromotionDoesNotAdoptMatchingObjectWithoutWriteReceipt() throws Exception {
        verifyMarketPreparation(false,true,null);
    }

    @Test void restStableClosedEntryResumesAfterAcknowledgedWriteAndPreservesAdminEdit() throws Exception {
        verifyMarketPreparation(false,null,null,false);
    }

    @Test void restStableClosedEntryDoesNotAdoptUnknownCreate() throws Exception {
        verifyMarketPreparation(false,null,null,true);
    }

    @Test void restStableRouterWaitsForClosedDeliveryAndResumesAcknowledgedEnable() throws Exception {
        verifyMarketPreparation(false,null,null,null,false);
    }

    @Test void restStableRouterDoesNotAdoptAnUnacknowledgedEnable() throws Exception {
        verifyMarketPreparation(false,null,null,null,true);
    }

    private enum StableCancel { DELETE_REPLY_LOST, ADMIN_EDIT, UNKNOWN_PUT, RECREATED }
    private enum PublicWithdrawal { REPLICA_PENDING, LOST_REPLY, ADMIN_EDIT, RECREATED, REPLACE_RESUME, REPLACE_LOST_REPLY, REPLACE_ADMIN, REPLACE_ADMISSION, REPLACE_FILTERS, REPLACE_FILTER_UNKNOWN, REPLACE_DISPATCH, REPLACE_PLANNED_PREFLIGHT,
        CANDIDATE_ENABLED, CANDIDATE_PRIVATE, CANDIDATE_UNSENT_ENABLE, CANDIDATE_UNKNOWN_RETIREMENT, CANDIDATE_UNKNOWN_ENABLE, RECOVER_FIRST, RECOVER_DISPATCH, RECOVER_DISPATCH_ADMIN, RECOVER_DISPATCH_UNSENT_ENABLE, RECOVER_DISPATCH_OMITTED_EMPTY_ANNOTATIONS }

    @Test void restStablePublicRecoveryKeepsSameServingPairAndResumesAcknowledgedWithdrawal() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.RECOVER_FIRST);
    }

    @Test void restStablePublicRollbackDispatcherResumesAfterPrivateDeleteReplyLoss() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.RECOVER_DISPATCH);
    }

    @Test void restStablePublicRollbackDispatcherDoesNotDeleteEditedRetiredFilter() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.RECOVER_DISPATCH_ADMIN);
    }

    @Test void restStablePublicRollbackDispatcherCancelsPromotedBatchWithUnsentEnable() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.RECOVER_DISPATCH_UNSENT_ENABLE);
    }

    @Test void restStablePublicRollbackDispatcherCancelsWithNativeOmittedEmptyAnnotations() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.RECOVER_DISPATCH_OMITTED_EMPTY_ANNOTATIONS);
    }

    @Test void restStableCandidateRetiresEnabledRouterFromAcknowledgedHead() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.CANDIDATE_ENABLED);
    }

    @Test void restStableCandidateLeavesPrivateUnpromotedRouterUntouched() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.CANDIDATE_PRIVATE);
    }

    @Test void restStableCandidateRetiresFromPromotionWhenEnableWasNotSent() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.CANDIDATE_UNSENT_ENABLE);
    }

    @Test void restStableCandidateNeverAdoptsUnknownRetirement() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.CANDIDATE_UNKNOWN_RETIREMENT);
    }

    @Test void restStableCandidateNeverMovesAnyFilterWithUnknownEnable() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.CANDIDATE_UNKNOWN_ENABLE);
    }

    @Test void restStableFilterHandoffRequiresAllHeadsAndBothReplicasBeforeRestoring() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_FILTERS);
    }

    @Test void restStableFilterHandoffNeverAdoptsUnknownWrite() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_FILTER_UNKNOWN);
    }

    @Test void restStablePublicReplacementRollbackDispatcherCommitsRestoredBaseline() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_DISPATCH);
    }

    @Test void restStableReplacementValidatesPlannedEntryBeforeRetiringOldFilters() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_PLANNED_PREFLIGHT);
    }

    @Test void restStableReplacementRestoresAndCarriesAcknowledgedVersion() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_RESUME);
    }

    @Test void restStableReplacementNeverAdoptsUnknownRestore() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_LOST_REPLY);
    }

    @Test void restStableReplacementPreservesSameContentAdministratorEdit() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_ADMIN);
    }

    @Test void restStableReplacementDoesNotRestoreAnUnadmittedHistoricalRelease() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLACE_ADMISSION);
    }

    @Test void restStableFirstWithdrawalRequiresBothReplicasAndDoesNotReplayDelete() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.REPLICA_PENDING);
    }

    @Test void restStableFirstWithdrawalProvesAbsenceAfterLostReply() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.LOST_REPLY);
    }

    @Test void restStableFirstWithdrawalPreservesAdminEdit() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.ADMIN_EDIT);
    }

    @Test void restStableFirstWithdrawalPreservesSameNameRecreationDuringObservation() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,PublicWithdrawal.RECREATED);
    }

    @Test void restStablePreparationCancelResumesAfterDeleteReplyLoss() throws Exception {
        verifyMarketPreparation(false,null,StableCancel.DELETE_REPLY_LOST);
    }

    @Test void restStablePreparationCancelPreflightsBothPluginsBeforeDeleting() throws Exception {
        verifyMarketPreparation(false,null,StableCancel.ADMIN_EDIT);
    }

    @Test void restStablePreparationCancelRejectsUnknownPutEvenIfPluginIsGone() throws Exception {
        verifyMarketPreparation(false,null,StableCancel.UNKNOWN_PUT);
    }

    @Test void restStablePreparationCancelPreservesSameNameRecreation() throws Exception {
        verifyMarketPreparation(false,null,StableCancel.RECREATED);
    }

    private void verifyMarketPreparation(boolean edit,Boolean loseStableReply,StableCancel stableCancel) throws Exception {
        verifyMarketPreparation(edit,loseStableReply,stableCancel,null);
    }

    private void verifyMarketPreparation(boolean edit,Boolean loseStableReply,StableCancel stableCancel,Boolean entryUnknown) throws Exception {
        verifyMarketPreparation(edit,loseStableReply,stableCancel,entryUnknown,null);
    }

    private void verifyMarketPreparation(boolean edit,Boolean loseStableReply,StableCancel stableCancel,Boolean entryUnknown,Boolean enableUnknown) throws Exception {
        verifyMarketPreparation(edit,loseStableReply,stableCancel,entryUnknown,enableUnknown,null);
    }

    private void verifyMarketPreparation(boolean edit,Boolean loseStableReply,StableCancel stableCancel,Boolean entryUnknown,Boolean enableUnknown,
                                         PublicWithdrawal withdrawal) throws Exception {
        verifyMarketPreparation(edit,loseStableReply,stableCancel,entryUnknown,enableUnknown,withdrawal,false);
    }

    @Test void marketAggregatePublicationResumesAcknowledgedRouterAndRequiresTwoReplicas() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,null,true);
    }

    private enum AggregateRetirement { LIFECYCLE, ADMIN_EDIT, RECREATION }

    @Test void marketAggregateUnpublishAndRepublishSameFrozenRevision() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,null,true,AggregateRetirement.LIFECYCLE);
    }
    @Test void marketAggregateUnpublishPreservesSuperadminVersion() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,null,true,AggregateRetirement.ADMIN_EDIT);
    }
    @Test void marketAggregateUnpublishPreservesRecreatedIngressAfterLostReply() throws Exception {
        verifyMarketPreparation(false,null,null,null,null,null,true,AggregateRetirement.RECREATION);
    }

    private void verifyMarketPreparation(boolean edit,Boolean loseStableReply,StableCancel stableCancel,Boolean entryUnknown,Boolean enableUnknown,
                                         PublicWithdrawal withdrawal,boolean publish) throws Exception {
        verifyMarketPreparation(edit,loseStableReply,stableCancel,entryUnknown,enableUnknown,withdrawal,publish,null);
    }

    private void verifyMarketPreparation(boolean edit,Boolean loseStableReply,StableCancel stableCancel,Boolean entryUnknown,Boolean enableUnknown,
                                         PublicWithdrawal withdrawal,boolean publish,AggregateRetirement retirement) throws Exception {
        int port;
        try (var socket=new java.net.ServerSocket(0,8,java.net.InetAddress.getByAddress(new byte[]{127,0,0,1}))) { port=socket.getLocalPort(); }
        configureAggregateReceiver(RestMcpOwnerFixture.TARGET_NAME+":"+port+",proof-fixture,"+port+",higress-fixture/proof-client",
            retirement!=null?"https://replica-a.test,https://replica-b.test":"");
        nativeApi.omitEmptyWasmAnnotations=withdrawal==PublicWithdrawal.RECOVER_DISPATCH_OMITTED_EMPTY_ANNOTATIONS;
        nativeApi.mcpRestPluginUrl="https://assets.test/"+McpRestNative.SHA+".wasm";
        nativeApi.restMcpStageRouterUrl=STAGE_ROUTER;
        nativeApi.restMcpStableExtAuthUrl="https://assets.test/"+LegacyMcpProtectedNativeProjection.EXT_AUTH_SHA+".wasm";
        var cluster=new RestMcpDeploymentWitness.Cluster("issuer-cluster.rest-mcp.fixture.invalid",9450);
        var draft=aggregateDraft(true);
        var one=aggregateRegistry("native-a","live-a.example");
        var two=aggregateRegistry("native-b","live-b.example");
        installAggregateRegistry(one,two);
        bindAggregateSource(f.up,one);
        bindAggregateSource(draft.secondary(),two);
        f.catalog.reviewRequest(f.actor,f.cap,draft.revision(),2);
        f.catalog.review(f.actor,f.cap,draft.revision(),3,true);
        f.catalog.restMcpDeploymentHandoffEnabled=true;
        var id=f.catalog.release(f.actor,f.cap,draft.revision(),f.version(),"aggregate-verified-native",true,false).get("operationId").toString();
        var reserve=new CapabilityExecution(f.catalog,nativeApi);
        try {
            assertTrue(reserve.runOne());
            firstRelease: try (var owner=new RestMcpOwnerFixture(files,f.db,f.vault,id,draft.iface().interfaceId(),port)) {
                owner.registerTarget(null,cluster);
                var worker=new CapabilityExecution(f.catalog,nativeApi,new GatewayInventory(nativeApi.connection,null),owner.witness());
                try {
                    assertTrue(worker.runOne());
                    assertEquals(RestMcpReleaseHandoff.VERIFIED,f.catalog.operation(f.actor,id).get("phase"));
                    var directReceipt=owner.attest();
                    var claimed=owner.claim();
                    var claim=claimed.request();
                    var receipt=owner.witness().verify(List.of(claimed),nativeApi.connection.restMcpReceiver).getFirst();
                    assertEquals(directReceipt,receipt.withIssuerRoute(null));
                    assertEquals("/issue",receipt.issuePath());
                    assertEquals(cluster,receipt.issuerRoute().cluster());
                    var member=claim.enrollment().tools().getFirst().ingress();
                    var key="mcp-rest-stage-protected:"+member;
                    var memberPath=nativeApi.ingress+member;
                    var outsideClaim=Map.<String,Object>of("id",id,"execution_profile",RestMcpReleaseHandoff.PROFILE,
                        "phase",RestMcpReleaseHandoff.VERIFIED,"kind","RELEASE");
                    assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,
                        ()->nativeApi.step(outsideClaim,key,memberPath,ignored->null,false,()->{})).code);
                    assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,
                        ()->nativeApi.protectedRestMcpStageStep(outsideClaim,key,memberPath,Map.of(),()->{})).code);
                    assertEquals(0,nativeApi.writes);
                    owner.registerTarget("0".repeat(64),cluster);
                    assertTrue(worker.runOne());
                    assertEquals("REST_MCP_RECEIVER_NOT_READY",f.catalog.operation(f.actor,id).get("errorCode"));
                    assertEquals(0,nativeApi.writes);
                    if (!edit) {
                        owner.registerTarget(null,new RestMcpDeploymentWitness.Cluster("other-cluster.rest-mcp.fixture.invalid",9450));
                        f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
                        assertTrue(worker.runOne());
                        assertEquals("REST_MCP_ISSUER_ROUTE_NOT_READY",f.catalog.operation(f.actor,id).get("errorCode"));
                        assertEquals(0,nativeApi.writes);
                    }
                    owner.registerTarget(null,cluster);
                    f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
                    nativeApi.afterStageCreate=()-> {
                        assertEquals(id,f.db.queryForObject("SELECT owner_id FROM native_mutation_lease WHERE id=1 AND lease_until>CURRENT_TIMESTAMP(6)",String.class));
                        assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE id=? AND state='EXECUTING' AND phase=? AND lease_until>CURRENT_TIMESTAMP(6)",Integer.class,id,RestMcpReleaseHandoff.VERIFIED));
                    };
                    assertTrue(worker.runOne());
                    var operation=f.catalog.operation(f.actor,id);
                    assertEquals(RestMcpReleaseHandoff.PREPARED,operation.get("phase"),operation.toString());
                    assertEquals("RETRY_WAIT",operation.get("state"));
                    var enrollment=owner.claim().request().enrollment();
                    var paths=stageJournal(Map.of("id",id)).stream().map(r->(String)r.get("resource_path")).toList();
                    assertEquals(4,paths.size());
                    assertEquals(paths.stream().map(path->"POST "+path).toList(),nativeApi.stageWrites);
                    assertEquals(enrollment.tools().stream().map(t->nativeApi.ingress+t.ingress()).toList(),paths.subList(0,2));
                    assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+enrollment.release().entryIngress()));
                    assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+owner.claim().request().stableEntry()));
                    assertFalse(new RestMcpDeploymentStore(f.db).admitted(owner.claim(),receipt.generation()));
                    assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_admission WHERE job_id=?",Integer.class,id));
                    assertEquals(directReceipt,owner.attest());
                    assertFalse(worker.runOne(),"prepared job must not enter the ordinary publisher");
                    if(publish) {
                        verifyMarketPublication(id,draft,owner,receipt);
                        owner.observePublishedRestart(f.db,f.vault,f.actor);
                        if(retirement!=null)verifyAggregateUnpublish(id,draft,owner,retirement);
                        if(retirement==AggregateRetirement.LIFECYCLE)break firstRelease;
                        return;
                    }
                    var representative=receipt.gatewayPins().stream().min(String::compareTo).orElseThrow();
                    var bindings=RestMcpDeploymentBindings.protectedBindings(enrollment,representative,
                        nativeApi.connection.restMcpReceiver.authority(),receipt.generation());
                    var inputs=new RestMcpStableEntry.Inputs(claim,receipt,nativeApi.restMcpStableExtAuthUrl,nativeApi.restMcpStableTlsSecret);
                    var lease=KeyVault.id("lease");
                    // Only the future activation claimant can read these receipts. This exclusively scoped
                    // SQL transition is a test of that boundary, not an actual activation run.
                    f.db.update("UPDATE capability_job SET state='EXECUTING',lease_token=?,lease_until=TIMESTAMPADD(MINUTE,1,CURRENT_TIMESTAMP(6)) WHERE id=?",lease,id);
                    var preparedJob=f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",id);
                    var stablePlan=new ArrayList<String>();
                    try {
                        var stable=RestMcpAggregateStage.inspectProtected(nativeApi,preparedJob,draft.iface().interfaceId(),STAGE_ROUTER,bindings,inputs,()->{});
                        assertEquals(claim.stableEntry(),stable.projection().entry());
                        assertEquals(enrollment.release().entryIngress(),stable.preparation().entry());
                        assertEquals(4,stable.preparation().resources().size());
                        assertEquals("outbound|9450||issuer-cluster.rest-mcp.fixture.invalid",stable.projection().issuer().cluster().envoyName());
                        var changed=new RestMcpStableEntry.Inputs(claim,receipt,nativeApi.restMcpStableExtAuthUrl,"another-public-tls");
                        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->RestMcpAggregateStage.inspectProtected(
                            nativeApi,preparedJob,draft.iface().interfaceId(),STAGE_ROUTER,bindings,changed,()->{})).code);
                        assertEquals(4,nativeApi.writes);
                        if(loseStableReply!=null) {
                            verifyStablePromotion(preparedJob,stable,draft.iface().interfaceId(),bindings,inputs,loseStableReply);
                            return;
                        }
                        if(entryUnknown!=null) {
                            verifyStableClosedEntry(preparedJob,stable,entryUnknown);
                            return;
                        }
                        if(enableUnknown!=null) {
                            verifyStableActivation(preparedJob,stable,draft.iface().interfaceId(),bindings,inputs,enableUnknown);
                            return;
                        }
                        if(withdrawal!=null) {
                            if(withdrawal.name().startsWith("REPLACE_"))verifyStableReplacement(preparedJob,stable,draft.iface().interfaceId(),withdrawal);
                            else if(withdrawal.name().startsWith("CANDIDATE_") || withdrawal.name().startsWith("RECOVER_"))
                                verifyCandidateRetirement(preparedJob,stable,withdrawal);
                            else verifyStableFirstWithdrawal(preparedJob,stable,withdrawal);
                            return;
                        }
                        if(stableCancel!=null) {
                            for(var resource:stable.preparation().resources())
                                if(RestMcpAggregateStage.formatterName(resource.name())) stablePlan.add(nativeApi.wasm+resource.name());
                            assertEquals(1,stablePlan.size());
                            try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
                                var journal=new RestMcpStablePluginJournal(nativeApi);
                                if(stableCancel==StableCancel.UNKNOWN_PUT) {
                                    nativeApi.losePutReply=true;
                                    assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,
                                        ()->journal.promote(preparedJob,stable,false,writer,writer::renew)).code);
                                    nativeApi.losePutReply=false;
                                    nativeApi.objects.remove(stablePlan.getFirst()); // Absence does not settle an unacknowledged PUT.
                                } else {
                                    journal.promote(preparedJob,stable,false,writer,writer::renew);
                                    var router=journal.promote(preparedJob,stable,true,writer,writer::renew);
                                    stablePlan.add(nativeApi.wasm+router.name());
                                }
                            }
                        }
                    } finally {
                        f.db.update("UPDATE capability_job SET state='RETRY_WAIT',lease_token=NULL,lease_until=NULL WHERE id=?",id);
                    }
                    if(stableCancel!=null) {
                        verifyStableCancellation(stableCancel,id,draft,paths,stablePlan,owner);
                        return;
                    }
                    String editedPath=paths.getLast();
                    Map<String,Object> edited=null;
                    if (edit) {
                        var metadata=nativeApi.map(nativeApi.objects.get(editedPath).get("metadata"));
                        metadata.put("resourceVersion","admin-version");
                        nativeApi.map(metadata.get("annotations")).put("fixture/test-note","keep this change");
                        edited=nativeApi.copy(nativeApi.objects.get(editedPath));
                    }
                    f.catalog.cancel(f.actor,id,f.version(),"aggregate-verified-native-cancel");
                    assertTrue(new RestMcpDeploymentStore(f.db).pendingBatch(id,false).isEmpty());
                    assertThrows(java.io.IOException.class,owner::attest);
                    assertTrue(worker.runOne());
                    var cancelled=f.catalog.operation(f.actor,id);
                    if (edit) {
                        assertEquals("BLOCKED",cancelled.get("state"));
                        assertEquals("ROLLBACK_NATIVE_CONFLICT",cancelled.get("errorCode"));
                        assertEquals(edited,nativeApi.objects.get(editedPath));
                        assertEquals(4,nativeApi.writes);
                    } else {
                        assertEquals("CANCELLED",cancelled.get("state"));
                        assertEquals("READY",f.catalog.revision(f.actor,f.cap,draft.revision()).get("state"));
                        assertEquals(Set.of(nativeApi.bridge),nativeApi.objects.keySet());
                        assertEquals(paths.reversed().stream().map(path->"DELETE "+path).toList(),nativeApi.stageWrites.subList(4,8));
                        assertTrue(stageJournal(Map.of("id",id)).stream().allMatch(r->"COMPENSATED".equals(r.get("state"))));
                    }
                } finally {worker.close();}
            }
            verifyAggregateRepublish(draft,port,cluster,reserve);
        } finally {reserve.close();}
    }

    private void verifyMarketPublication(String id,AggregateDraft draft,RestMcpOwnerFixture owner,
        RestMcpOwnerAttestation.Verified receipt) throws Exception {
        var request=owner.claim().request();
        var admission=new RestMcpDeploymentStore(f.db);
        var claimed=owner.claim();
        var stable=List.of("a".repeat(64),"b".repeat(64));
        var replaced=List.of(stable.getFirst(),"c".repeat(64));
        var observed=new ArrayList<Boolean>();
        var writesBefore=nativeApi.writes;
        for(int attempt=0;attempt<3;attempt++) {
            int round=attempt;
            var delivery=(RestMcpReleaseHandoff.PublicationDelivery)(job,path,formatter,projection,enabled,pins,lease)->{
                lease.run();
                assertEquals(id,job);
                assertEquals(request.publicPath(),path);
                assertEquals(request.stableEntry(),projection.entry());
                assertEquals(receipt.gatewayPins(),pins);
                assertTrue(RestMcpAggregateStage.formatterName(formatter));
                assertFalse(admission.admitted(claimed,receipt.generation()),"observer must precede SQL admission");
                assertEquals(writesBefore+(enabled?5:4),nativeApi.writes);
                observed.add(enabled);
                if(!enabled)return stable;
                if(round==0)return replaced;
                if(round==1)return List.of(stable.getFirst(),stable.getFirst());
                return stable.reversed();
            };
            f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
            var worker=new CapabilityExecution(f.catalog,nativeApi,new GatewayInventory(nativeApi.connection,null),owner.witness(),null,delivery);
            try { assertTrue(worker.runOne()); } finally { worker.close(); }
            var operation=f.catalog.operation(f.actor,id);
            if(round<2) {
                assertEquals("REST_MCP_STABLE_OBSERVER_PENDING",operation.get("errorCode"),operation.toString());
                assertEquals("RETRY_WAIT",operation.get("state"));
                assertEquals(RestMcpReleaseHandoff.PREPARED,operation.get("phase"));
                assertNull(f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.cap));
                assertFalse(admission.admitted(claimed,receipt.generation()));
                assertEquals(1,f.db.queryForObject("""
                    SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND step_key LIKE ?
                      AND state='APPLIED' AND rest_mcp_stable_write_version IS NOT NULL
                    """,Integer.class,id,RestMcpStablePluginJournal.ENABLE_PREFIX+"%"));
            } else {
                assertEquals("SUCCEEDED",operation.get("state"),operation.toString());
                assertEquals("COMPLETE",operation.get("phase"));
                assertEquals(draft.revision(),f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.cap));
                assertTrue(admission.admitted(claimed,receipt.generation()));
                assertEquals("RELEASED",f.catalog.revision(f.actor,f.cap,draft.revision()).get("state"));
            }
            assertEquals(writesBefore+5,nativeApi.writes,"reclaim must not resend any acknowledged native write");
        }
        assertEquals(List.of(false,true,true,true),observed);
    }

    private void verifyAggregateUnpublish(String release,AggregateDraft draft,RestMcpOwnerFixture owner,AggregateRetirement scenario) {
        f.catalog.legacyMcpInventory=new GatewayInventory(nativeApi.connection,null);
        var writes=nativeApi.writes;
        var version=f.version();
        var request=f.catalog.release(f.actor,f.cap,null,version,"aggregate-retire",true,true);
        var id=(String)request.get("operationId");
        var job=f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",id);
        assertEquals("UNPUBLISH",job.get("kind"));
        assertEquals(draft.revision(),job.get("previous_revision_id"));
        assertEquals(release,f.db.queryForObject("SELECT job_id FROM capability_rest_mcp_deployment_admission WHERE capability_id=? AND interface_id=?",
            String.class,f.cap,draft.iface().interfaceId()));
        assertEquals(request.get("operationId"),f.catalog.release(f.actor,f.cap,null,version,"aggregate-retire",true,true).get("operationId"));
        assertEquals(writes,nativeApi.writes,"reserving a retirement must not write gateway resources");
        assertEquals(RestMcpReleaseHandoff.PROFILE,job.get("execution_profile"),"an admitted aggregate must not enter ordinary route deletion");
        var enrollment=owner.claim().request();
        var route=nativeApi.ingress+enrollment.stableEntry();
        var before=Set.copyOf(nativeApi.objects.keySet());
        assertTrue(before.contains(route));
        var original=nativeApi.copy(nativeApi.objects.get(route));
        var a="a".repeat(64);
        var b="b".repeat(64);
        var c="c".repeat(64);
        var observe=new ArrayList<List<String>>();
        var probes=new ArrayList<String>();
        var ready=new java.util.concurrent.atomic.AtomicBoolean();
        nativeApi.retirementProbe=url->{
            assertFalse(nativeApi.objects.containsKey(route));
            assertTrue(Set.of("https://replica-a.test:443","https://replica-b.test:443").stream().anyMatch(origin->url.equals(origin+enrollment.publicPath())),url);
            probes.add(url);
            @SuppressWarnings("unchecked") var reply=(java.net.http.HttpResponse<Void>)org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
            // Initially only one replica has actually stopped serving the path.
            var absent=ready.get() || url.startsWith("https://replica-a.test:443/");
            org.mockito.Mockito.when(reply.statusCode()).thenReturn(absent?404:403);
            org.mockito.Mockito.when(reply.headers()).thenReturn(java.net.http.HttpHeaders.of(
                Map.of("Content-Length",List.of("0"),"Server",List.of("istio-envoy")),(k,v)->true));
            return reply;
        };
        var recovery=new RestMcpPublicRecovery(nativeApi,null,(retiredRelease,path,stable,lease)->{
            lease.run();
            assertEquals(release,retiredRelease);
            assertEquals(enrollment.publicPath(),path);
            assertEquals(enrollment.stableEntry(),stable);
            assertFalse(nativeApi.objects.containsKey(route));
            assertAggregateAdmission(release,draft);
            var seen=switch (observe.size()) {case 0 -> List.of(a);case 3 -> List.of(a,c);default -> List.of(a,b);};
            observe.add(seen);
            return seen;
        },null);
        var worker=new CapabilityExecution(f.catalog,nativeApi,f.catalog.legacyMcpInventory,owner.witness(),recovery);
        try {
            if(scenario==AggregateRetirement.ADMIN_EDIT) {
                // A same-content superadmin write must still change the CAS identity.
                nativeApi.map(nativeApi.objects.get(route).get("metadata")).put("resourceVersion","91000");
                var edited=nativeApi.copy(nativeApi.objects.get(route));
                assertTrue(worker.runOne());
                assertEquals("BLOCKED",f.catalog.operation(f.actor,id).get("state"));
                assertEquals("REST_MCP_RETIREMENT_CONFLICT",f.catalog.operation(f.actor,id).get("errorCode"));
                assertEquals(edited,nativeApi.objects.get(route));
                assertEquals(writes,nativeApi.writes);
                assertEquals(0,retirementJournal(id));
                assertAggregateAdmission(release,draft);
                return;
            }
            nativeApi.loseDeleteReply=true;
            try { assertTrue(worker.runOne()); } finally { nativeApi.loseDeleteReply=false; }
            assertEquals("NATIVE_UNAVAILABLE",f.catalog.operation(f.actor,id).get("errorCode"));
            assertEquals("RETRY_WAIT",f.catalog.operation(f.actor,id).get("state"));
            assertFalse(nativeApi.objects.containsKey(route));
            assertEquals(writes+1,nativeApi.writes);
            assertEquals(1,retirementJournal(id));
            assertAggregateAdmission(release,draft);
            if(scenario==AggregateRetirement.RECREATION){
                var meta=nativeApi.map(original.get("metadata"));
                meta.put("uid","fixture-new-identity");
                meta.put("resourceVersion","92000");
                nativeApi.objects.put(route,original);
                runAggregateNow(worker,id);
                assertEquals("BLOCKED",f.catalog.operation(f.actor,id).get("state"));
                assertEquals("REST_MCP_RETIREMENT_CONFLICT",f.catalog.operation(f.actor,id).get("errorCode"));
                assertEquals(original,nativeApi.objects.get(route));
                assertEquals(writes+1,nativeApi.writes);
                assertAggregateAdmission(release,draft);
                return;
            }
            // No retries may send the delete again. No private cleanup until both stock observations
            // and the anonymous requests agree that the public route is absent.
            for(int i=0;i<2;i++){
                runAggregateNow(worker,id);
                assertEquals("REST_MCP_RETIREMENT_PENDING",f.catalog.operation(f.actor,id).get("errorCode"));
                assertEquals(writes+1,nativeApi.writes);
                assertEquals(1,retirementJournal(id));
                assertAggregateAdmission(release,draft);
            }
            assertEquals(2,probes.size());
            ready.set(true);
            runAggregateNow(worker,id);
            assertEquals("REST_MCP_RETIREMENT_PENDING",f.catalog.operation(f.actor,id).get("errorCode"));
            assertAggregateAdmission(release,draft);
            assertEquals(Set.of(nativeApi.bridge),nativeApi.objects.keySet());
            assertEquals(writes+before.size()-1,nativeApi.writes);
            assertEquals(before.size()-1,retirementJournal(id));
            runAggregateNow(worker,id);
            assertEquals("SUCCEEDED",f.catalog.operation(f.actor,id).get("state"));
            assertEquals("OFFLINE",f.db.queryForObject("SELECT status FROM capability WHERE id=?",String.class,f.cap));
            assertNull(f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.cap));
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",Integer.class,f.cap));
            assertEquals(8,probes.size());
            assertEquals(writes+before.size()-1,nativeApi.writes);
        } finally { worker.close(); }
    }

    private void assertAggregateAdmission(String release,AggregateDraft draft) {
        assertEquals(draft.revision(),f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.cap));
        assertEquals(release,f.db.queryForObject("SELECT job_id FROM capability_rest_mcp_deployment_admission WHERE capability_id=? AND interface_id=?",
            String.class,f.cap,draft.iface().interfaceId()));
    }

    private int retirementJournal(String id) {
        return f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id);
    }

    private void runAggregateNow(CapabilityExecution worker,String id) {
        f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
        assertTrue(worker.runOne());
    }

    private void verifyAggregateRepublish(AggregateDraft draft,int port,RestMcpDeploymentWitness.Cluster cluster,
        CapabilityExecution reserve) throws Exception {
        var id=(String)f.catalog.release(f.actor,f.cap,draft.revision(),f.version(),"aggregate-republish",true,false).get("operationId");
        assertTrue(reserve.runOne());
        nativeApi.afterStageCreate=()->{};
        try(var owner=new RestMcpOwnerFixture(Files.createDirectory(files.resolve("republish-owner")),f.db,f.vault,id,draft.iface().interfaceId(),port)){
            owner.registerTarget(null,cluster);
            var worker=new CapabilityExecution(f.catalog,nativeApi,f.catalog.legacyMcpInventory,owner.witness());
            try {
                assertTrue(worker.runOne());
                assertEquals(RestMcpReleaseHandoff.VERIFIED,f.catalog.operation(f.actor,id).get("phase"));
                var receipt=owner.witness().verify(List.of(owner.claim()),nativeApi.connection.restMcpReceiver).getFirst();
                runAggregateNow(worker,id);
                assertEquals(RestMcpReleaseHandoff.PREPARED,f.catalog.operation(f.actor,id).get("phase"));
                verifyMarketPublication(id,draft,owner,receipt);
                assertAggregateAdmission(id,draft);
            } finally { worker.close(); }
        }
    }

    private void verifyStableCancellation(StableCancel scenario,String id,AggregateDraft draft,List<String> created,
        List<String> promoted,RestMcpOwnerFixture owner) throws Exception {
        var activeBefore=f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.cap);
        var admissionBefore=f.db.queryForList("SELECT * FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",f.cap);
        String formatter=promoted.getFirst(), router=promoted.getLast();
        if(scenario==StableCancel.ADMIN_EDIT)
            nativeApi.map(nativeApi.objects.get(formatter).get("metadata")).put("resourceVersion","admin-version");
        if(scenario==StableCancel.RECREATED) {
            // Put the replacement back between our conditional DELETE and the confirmation GET.
            var replacement=nativeApi.copy(nativeApi.objects.get(router));
            var metadata=nativeApi.map(replacement.get("metadata"));
            metadata.put("uid","admin-recreated-uid");
            metadata.put("resourceVersion","admin-recreated-rv");
            nativeApi.afterStageDelete=path->{if(router.equals(path))nativeApi.objects.put(path,replacement);};
        }
        var before=new LinkedHashMap<String,Map<String,Object>>();
        nativeApi.objects.forEach((k,v)->before.put(k,nativeApi.copy(v)));
        f.catalog.cancel(f.actor,id,f.version(),"stable-preparation-cancel");
        assertThrows(java.io.IOException.class,owner::attest);
        nativeApi.loseDeleteReply=scenario==StableCancel.DELETE_REPLY_LOST;
        var first=new CapabilityExecution(f.catalog,nativeApi);
        try {assertTrue(first.runOne());} finally {first.close();}
        var op=f.catalog.operation(f.actor,id);
        if(scenario==StableCancel.DELETE_REPLY_LOST) {
            assertEquals("ROLLBACK_REQUESTED",op.get("state"),op.toString());
            assertEquals("NATIVE_UNAVAILABLE",op.get("errorCode"));
            assertEquals(List.of("DELETE "+router),nativeApi.stageWrites.subList(4,5));
            assertFalse(nativeApi.objects.containsKey(router));
            assertTrue(f.db.queryForList("SELECT state FROM capability_native_step WHERE job_id=?",id)
                .stream().allMatch(row->"APPLIED".equals(row.get("state"))));
            nativeApi.loseDeleteReply=false;
            f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
            var resumed=new CapabilityExecution(f.catalog,nativeApi);
            try {assertTrue(resumed.runOne());} finally {resumed.close();}
            op=f.catalog.operation(f.actor,id);
            assertEquals("CANCELLED",op.get("state"),op.toString());
            assertEquals("READY",f.catalog.revision(f.actor,f.cap,draft.revision()).get("state"));
            assertEquals(Set.of(nativeApi.bridge),nativeApi.objects.keySet());
            assertEquals(List.of("DELETE "+router,"DELETE "+formatter,"DELETE "+created.get(1),"DELETE "+created.getFirst()),
                nativeApi.stageWrites.subList(4,nativeApi.stageWrites.size()));
            assertEquals(6,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,id));
        } else {
            assertEquals("BLOCKED",op.get("state"),op.toString());
            assertEquals("ROLLBACK_NATIVE_CONFLICT",op.get("errorCode"));
            if(scenario==StableCancel.RECREATED) {
                assertEquals(List.of("DELETE "+router),nativeApi.stageWrites.subList(4,nativeApi.stageWrites.size()));
                assertEquals("admin-recreated-uid",nativeApi.uid(nativeApi.objects.get(router)));
                before.remove(router);
            } else assertEquals(4,nativeApi.stageWrites.size(),"do not start deleting if any promoted head is unverified");
            before.forEach((path,value)->assertEquals(value,nativeApi.objects.get(path),path));
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,id));
        }
        assertEquals(activeBefore,f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.cap));
        assertEquals(admissionBefore,f.db.queryForList("SELECT * FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",f.cap));
    }

    private void verifyStableFirstWithdrawal(Map<String,Object> job,RestMcpAggregateStage.StablePreparation stable,PublicWithdrawal scenario) {
        String id=(String)job.get("id");
        var objects=new RestMcpStableNativeObjects(nativeApi.connection,(String)job.get("capability_id"),id,stable);
        var journal=new RestMcpStableEntryJournal(nativeApi);
        var entry=RestMcpStableNativeObjects.Resource.ENTRY;
        var path=objects.path(entry);
        var key=RestMcpStableEntryJournal.PREFIX+objects.entry();
        var epochs=List.of("a".repeat(64),"b".repeat(64));
        var reads=new java.util.concurrent.atomic.AtomicInteger();
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            journal.apply(job,objects,RestMcpStableNativeObjects.Resource.AUTHORIZER,writer,writer::renew);
            var receipt=journal.apply(job,objects,entry,writer,writer::renew);
            assertThrows(ApiException.class,()->journal.withdrawFirstEntry(job,objects,writer,writer::renew,(a,b,c,d)->epochs),
                "an executing claimant cannot withdraw the entry");
            var before=nativeApi.copy(nativeApi.objects.get(path));
            var other=new LinkedHashMap<String,Map<String,Object>>();
            nativeApi.objects.forEach((name,value)->{if(!name.equals(path))other.put(name,nativeApi.copy(value));});
            int writes=nativeApi.writes;
            f.db.update("UPDATE capability_job SET state='ROLLING_BACK' WHERE id=?",id);
            // Actual cancellation invalidates owner enrollment. Recover only from the frozen revision and the encrypted write receipt.
            f.db.update("DELETE FROM capability_rest_mcp_deployment_request WHERE job_id=?",id);
            var targets=journal.recoveryTargets(job,writer,writer::renew);
            assertEquals(1,targets.size());
            var recovered=targets.getFirst();
            assertEquals(stable.preparation().entry(),recovered.hidden());
            assertEquals(objects.entry(),recovered.stable());
            assertEquals(RestMcpStableEntryJournal.EntryWrite.ACKNOWLEDGED,recovered.write());
            assertEquals(objects.target(entry),recovered.entry().target(entry));
            assertThrows(ApiException.class,()->recovered.entry().target(RestMcpStableNativeObjects.Resource.AUTHORIZER));
            assertThrows(ApiException.class,()->recovered.entry().write(entry,null));
            if(scenario==PublicWithdrawal.ADMIN_EDIT)
                nativeApi.map(nativeApi.objects.get(path).get("metadata")).put("resourceVersion","superadmin-same-content");
            if(scenario==PublicWithdrawal.LOST_REPLY)nativeApi.loseDeleteReply=true;
            RestMcpStableEntryJournal.Withdrawal observe=(jobId,publicPath,name,lease)->{
                lease.run();
                assertEquals(id,jobId);
                assertEquals(objects.publicPath(),publicPath);
                assertEquals(objects.entry(),name);
                assertFalse(nativeApi.objects.containsKey(path));
                int attempt=reads.incrementAndGet();
                if(scenario==PublicWithdrawal.REPLICA_PENDING && attempt==1) return List.of(epochs.getFirst());
                if(scenario==PublicWithdrawal.RECREATED) {
                    nativeApi.map(before.get("metadata")).put("uid","superadmin-new-object");
                    nativeApi.objects.put(path,before);
                }
                return epochs;
            };
            assertThrows(ApiException.class,()->journal.withdrawFirstEntry(job,recovered.entry(),writer,writer::renew,observe));
            nativeApi.loseDeleteReply=false;
            if(scenario==PublicWithdrawal.ADMIN_EDIT) {
                assertEquals("APPLIED",stableEntryState(id,key));
                assertEquals(0,reads.get());
                assertEquals(writes,nativeApi.writes);
                assertEquals(receipt.uid(),nativeApi.uid(nativeApi.objects.get(path)));
                assertEquals("superadmin-same-content",nativeApi.map(nativeApi.objects.get(path).get("metadata")).get("resourceVersion"));
            } else {
                assertEquals("STABLE_WITHDRAWING",stableEntryState(id,key));
                assertEquals(writes+1,nativeApi.writes);
                if(scenario==PublicWithdrawal.RECREATED) {
                    assertThrows(ApiException.class,()->journal.withdrawFirstEntry(job,recovered.entry(),writer,writer::renew,observe));
                    assertEquals(writes+1,nativeApi.writes);
                    assertEquals(1,reads.get());
                    assertEquals("superadmin-new-object",nativeApi.uid(nativeApi.objects.get(path)));
                    assertEquals("STABLE_WITHDRAWING",stableEntryState(id,key));
                } else {
                    assertEquals(epochs,new RestMcpStableEntryJournal(nativeApi).withdrawFirstEntry(job,recovered.entry(),writer,writer::renew,observe));
                    assertEquals("COMPENSATED",stableEntryState(id,key));
                    assertEquals(writes+1,nativeApi.writes);
                    assertFalse(nativeApi.objects.containsKey(path));
                }
            }
            other.forEach((name,value)->assertEquals(value,nativeApi.objects.get(name),name));
        }
    }

    private void verifyStableReplacement(Map<String,Object> prepared,RestMcpAggregateStage.StablePreparation stable,String interfaceId,PublicWithdrawal scenario) {
        var job=new LinkedHashMap<>(prepared);
        var id=(String)job.get("id");var cap=(String)job.get("capability_id");var revision=(String)job.get("revision_id");
        var objects=new RestMcpStableNativeObjects(nativeApi.connection,cap,id,stable);
        var entry=RestMcpStableNativeObjects.Resource.ENTRY;
        var path=objects.path(entry);
        var priorRevision=KeyVault.id("rev");var prior=KeyVault.id("release");
        var key=RestMcpStableEntryJournal.PREFIX+objects.entry();
        var restoreKey="rest-mcp-stable-restore:"+objects.entry();
        var before=nativeApi.copy(objects.target(entry));
        var meta=nativeApi.map(before.get("metadata"));
        var uid="previous-entry-uid";var version="previous-entry-version";
        meta.put("uid",uid);meta.put("resourceVersion",version);
        nativeApi.map(meta.get("annotations")).put(CallGuidePublication.RESPONSE_HEADER,
            RestMcpRouteWitness.HEADER+" "+RestMcpStableEntry.marker(prior,objects.entry()));
        nativeApi.objects.put(path,before);
        // Fixture seeds the established prior admission and write receipt; candidate CAS uses the real journal.
        f.db.update("""
            INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json,config_digest)
            SELECT ?,capability_id,number+100,'RELEASED',snapshot_json,config_digest FROM capability_revision WHERE id=?
            """,priorRevision,revision);
        f.db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,state,phase,execution_profile)
            SELECT ?,capability_id,actor_id,'RELEASE',?,'SUCCEEDED','COMPLETE',execution_profile FROM capability_job WHERE id=?
            """,prior,priorRevision,id);
        var oldTarget=objects.previousEntry(prior,before);
        f.db.update("""
            INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,baseline_digest,desired_digest,
                encrypted_target,state,applied_uid,rest_mcp_stable_write_version) VALUES(?,?,?,FALSE,?,?,?,'APPLIED',?,?)
            """,prior,key,path,nativeApi.digest(null),nativeApi.digest(oldTarget),f.catalog.vault.encrypt(encode(oldTarget),prior+":"+key),uid,version);
        f.db.update("INSERT INTO capability_rest_mcp_deployment_admission(capability_id,interface_id,job_id,manifest_digest,generation) VALUES(?,?,?,?,?)",
            cap,interfaceId,prior,"a".repeat(64),"b".repeat(64));
        f.db.update("UPDATE capability SET active_revision_id=? WHERE id=?",priorRevision,cap);
        f.db.update("UPDATE capability_job SET previous_revision_id=? WHERE id=?",priorRevision,id);
        job.put("previous_revision_id",priorRevision);
        if(scenario==PublicWithdrawal.REPLACE_PLANNED_PREFLIGHT){
            verifyStableReplacementPreflight(job,objects,before,oldTarget,uid,version,key);
            return;
        }
        if(scenario==PublicWithdrawal.REPLACE_DISPATCH){
            verifyPublicReplacementRollbackDispatcher(job,prior,objects,stable,oldTarget);
            return;
        }
        if(scenario==PublicWithdrawal.REPLACE_FILTERS || scenario==PublicWithdrawal.REPLACE_FILTER_UNKNOWN){
            verifyStableFilterHandoff(job,prior,objects,stable,scenario==PublicWithdrawal.REPLACE_FILTER_UNKNOWN);
            return;
        }
        var journal=new RestMcpStableEntryJournal(nativeApi);
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            var unrelatedId=KeyVault.id("interface");
            if(scenario==PublicWithdrawal.REPLACE_ADMISSION){
                f.db.update("UPDATE capability_rest_mcp_deployment_admission SET interface_id=? WHERE capability_id=?",unrelatedId,cap);
                assertThrows(ApiException.class,()->RestMcpPriorAdmission.resolve(nativeApi,job,objects.entry()),
                    "a successful job admitted on another interface cannot authorize this entry's replacement");
                f.db.update("UPDATE capability_rest_mcp_deployment_admission SET interface_id=? WHERE capability_id=?",interfaceId,cap);
            }
            journal.apply(job,objects,RestMcpStableNativeObjects.Resource.AUTHORIZER,writer,writer::renew);
            var candidate=journal.apply(job,objects,entry,writer,writer::renew);
            assertEquals(uid,candidate.uid());
            f.db.update("UPDATE capability_job SET state='ROLLING_BACK' WHERE id=?",id);
            f.db.update("DELETE FROM capability_rest_mcp_deployment_request WHERE job_id=?",id);
            var recovered=journal.recoveryTargets(job,writer,writer::renew).getFirst();
            assertEquals(RestMcpStableEntryJournal.EntryWrite.ACKNOWLEDGED,recovered.write());
            var writes=nativeApi.writes;
            if(scenario==PublicWithdrawal.REPLACE_ADMIN)nativeApi.map(nativeApi.objects.get(path).get("metadata")).put("resourceVersion","superadmin-edit");
            if(scenario==PublicWithdrawal.REPLACE_ADMISSION)
                f.db.update("UPDATE capability_rest_mcp_deployment_admission SET job_id=? WHERE capability_id=?",KeyVault.id("release"),cap);
            if(scenario==PublicWithdrawal.REPLACE_LOST_REPLY)nativeApi.losePutReply=true;
            if(scenario==PublicWithdrawal.REPLACE_RESUME)nativeApi.failReadAfterWrite=true;
            assertThrows(ApiException.class,()->journal.restoreReplacementEntry(job,recovered.entry(),writer,writer::renew));
            nativeApi.losePutReply=false;nativeApi.failReadAfterWrite=false;
            assertEquals(version,f.db.queryForObject("SELECT rest_mcp_stable_write_version FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,prior,key));
            assertEquals("APPLIED",stableEntryState(id,key));
            switch(scenario) {
                case REPLACE_RESUME -> {
                    assertEquals("APPLIED",stableEntryState(id,restoreKey));
                    var resuming=new RestMcpStableEntryJournal(nativeApi);
                    var receipt=resuming.restoreReplacementEntry(job,recovered.entry(),writer,writer::renew);
                    var restored=objects.require(oldTarget,nativeApi.objects.get(path));
                    assertNotEquals(candidate.version(),restored.version());
                    assertEquals(writes+1,nativeApi.writes);
                    assertThrows(ApiException.class,()->resuming.verifyRestoredEntry(job,recovered.entry(),writer,writer::renew,receipt,
                        (old,lease)->List.of("a".repeat(64))));
                    var verified=resuming.verifyRestoredEntry(job,recovered.entry(),writer,writer::renew,receipt,(old,lease)->{
                        lease.run();assertEquals(prior,old);
                        return List.of("a".repeat(64),"b".repeat(64));
                    });
                    assertThrows(ApiException.class,()->resuming.carryRestoredEntry(job,recovered.entry(),writer,verified));
                    f.catalog.tx.executeWithoutResult(tx->resuming.carryRestoredEntry(job,recovered.entry(),writer,verified));
                    assertEquals(restored.version(),f.db.queryForObject("SELECT rest_mcp_stable_write_version FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,prior,key));
                    assertEquals("COMPENSATED",stableEntryState(id,key));
                    assertEquals("COMPENSATED",stableEntryState(id,restoreKey));
                    assertEquals(prior,f.db.queryForObject("SELECT job_id FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",String.class,cap));
                }
                case REPLACE_LOST_REPLY -> {
                    assertEquals("STABLE_RESTORING",stableEntryState(id,restoreKey));
                    assertEquals(nativeApi.digest(oldTarget),nativeApi.digest(nativeApi.objects.get(path)));
                    assertThrows(ApiException.class,()->journal.restoreReplacementEntry(job,recovered.entry(),writer,writer::renew));
                    assertEquals(writes+1,nativeApi.writes);
                }
                case REPLACE_ADMIN -> {
                    assertEquals(writes,nativeApi.writes);
                    assertEquals("superadmin-edit",nativeApi.map(nativeApi.objects.get(path).get("metadata")).get("resourceVersion"));
                }
                case REPLACE_ADMISSION -> {
                    assertEquals(writes,nativeApi.writes);
                    assertEquals(candidate,objects.require(entry,nativeApi.objects.get(path)));
                }
                default -> fail("not a replacement fixture");
            }
        }
    }

    private void verifyStableReplacementPreflight(Map<String,Object> job,RestMcpStableNativeObjects objects,
        Map<String,Object> before,Map<String,Object> oldTarget,String uid,String version,String key) {
        var db=f.db;
        var id=objects.jobId();
        var resource=RestMcpStableNativeObjects.Resource.ENTRY;
        var path=objects.path(resource);
        var target=objects.target(resource);
        var vault=f.catalog.vault;
        String context=id+":"+key;
        var pinned=vault.encrypt(encode(before),context);
        var sealedTarget=vault.encrypt(encode(target),context);
        db.update("""
            INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                baseline_digest,desired_digest,encrypted_baseline,encrypted_target,rest_mcp_stable_base_version)
            VALUES(?,?,?,FALSE,?,?,?,?,?,?)
            """,id,key,path,uid,nativeApi.digest(before),nativeApi.digest(target),pinned,sealedTarget,version);
        var journal=new RestMcpStableEntryJournal(nativeApi);
        var writes=nativeApi.writes;
        var oldMarkers=List.copyOf(nativeApi.stableFilterWrites);
        try(var writer=new NativeMutationLease(db,f.catalog.tx).acquire(id)) {
            assertDoesNotThrow(()->journal.requirePublishable(job,objects,writer::renew));
            var driftCases=Map.of(
                "encrypted_target",List.of(vault.encrypt(encode(oldTarget),context),sealedTarget),
                "encrypted_baseline",List.of(vault.encrypt(encode(oldTarget),context),pinned),
                "baseline_digest",List.of("0".repeat(64),nativeApi.digest(before)),
                "rest_mcp_stable_base_version",List.of("wrong-version",version),
                "resource_uid",List.of("wrong-uid",uid),
                "applied_uid",Arrays.asList(uid,null));
            for(var drift:driftCases.entrySet()) {
                int changed=db.update("UPDATE capability_native_step SET "+drift.getKey()+"=? WHERE job_id=? AND step_key=?",
                    drift.getValue().getFirst(),id,key);
                assertEquals(1,changed);
                assertEquals("REST_MCP_STABLE_ENTRY_UNVERIFIED",
                    assertThrows(ApiException.class,()->journal.requirePublishable(job,objects,writer::renew),drift.getKey()).code);
                db.update("UPDATE capability_native_step SET "+drift.getKey()+"=? WHERE job_id=? AND step_key=?",
                    drift.getValue().getLast(),id,key);
            }
            assertDoesNotThrow(()->journal.requirePublishable(job,objects,writer::renew));
            assertEquals("PLANNED",stableEntryState(id,key));
            assertEquals(writes,nativeApi.writes);
            assertEquals(oldMarkers,nativeApi.stableFilterWrites);
            assertEquals(version,nativeApi.map(nativeApi.objects.get(path).get("metadata")).get("resourceVersion"));
            assertEquals(nativeApi.digest(before),nativeApi.digest(nativeApi.objects.get(path)));
        }
    }

    private void verifyPublicReplacementRollbackDispatcher(Map<String,Object> job,String prior,RestMcpStableNativeObjects objects,
            RestMcpAggregateStage.StablePreparation stable,Map<String,Object> oldEntry) {
        var id=(String)job.get("id");var cap=(String)job.get("capability_id");
        var previous=(String)job.get("previous_revision_id");
        var priorFilters=seedStableOldFilters(job,prior,objects,stable).filters();
        var entry=RestMcpStableNativeObjects.Resource.ENTRY;
        var entryPath=objects.path(entry);
        var oldPaths=new LinkedHashMap<String,String>();
        oldPaths.put(entryPath,RestMcpStableEntryJournal.PREFIX+objects.entry());
        priorFilters.forEach((filter,key)->oldPaths.put(filter.path,key));
        var original=oldPaths.values().stream().map(key->stableWriteVersion(prior,key)).toList();
        var admission=f.db.queryForMap("SELECT * FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",cap);
        var pair=List.of("a".repeat(64),"b".repeat(64));
        var candidatePaths=new HashSet<String>();
        candidatePaths.add(objects.path(RestMcpStableNativeObjects.Resource.AUTHORIZER));
        for(var resource:stable.preparation().resources())candidatePaths.add((RestMcpAggregateStage.formatterName(resource.name())
            || RestMcpAggregateStage.routerName(resource.name())?nativeApi.wasm:nativeApi.ingress)+resource.name());
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            var plugins=new RestMcpStablePluginJournal(nativeApi);
            var entries=new RestMcpStableEntryJournal(nativeApi);
            new RestMcpStableFilterHandoff(nativeApi).retireOld(job,objects.entry(),writer,writer::renew);
            entries.apply(job,objects,RestMcpStableNativeObjects.Resource.AUTHORIZER,writer,writer::renew);
            entries.apply(job,objects,entry,writer,writer::renew);
            plugins.promote(job,stable,false,writer,writer::renew);
            plugins.promote(job,stable,true,writer,writer::renew);
            plugins.activateRouter(job,stable,writer,writer::renew,(j,p,n,s,e,l)->pair);
        }
        assertTrue(candidatePaths.stream().allMatch(nativeApi.objects::containsKey));
        f.db.update("UPDATE capability_job SET lease_until=NULL WHERE id=?",id);
        f.catalog.cancel(f.actor,id,f.version(),"recover-public-replacement-dispatch");
        assertEquals("ROLLBACK_REQUESTED",f.catalog.operation(f.actor,id).get("state"));
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_request WHERE job_id=?",Integer.class,id));
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_verified WHERE job_id=?",Integer.class,id));
        var pending=new java.util.concurrent.atomic.AtomicBoolean(true);
        var observations=new java.util.concurrent.atomic.AtomicInteger();
        var recovery=new RestMcpPublicRecovery(nativeApi,(s,formatter,hidden,lease)->{
            lease.run();
            assertEquals(objects.entry(),s);
            assertEquals(stable.preparation().entry(),hidden);
            return pair;
        },(j,p,s,l)->fail("replacement must not withdraw the shared entry"),(j,p,s,formatter,format,router,auth,lease)->{
            lease.run();
            assertEquals(prior,j);
            assertEquals(objects.publicPath(),p);
            assertEquals(objects.entry(),s);
            assertNotNull(objects.require(oldEntry,nativeApi.objects.get(entryPath)));
            for(var filter:priorFilters.keySet())assertNotNull(filter.require(nativeApi.objects.get(filter.path),false));
            assertEquals(original,oldPaths.values().stream().map(key->stableWriteVersion(prior,key)).toList());
            assertEquals("ROLLING_BACK",f.catalog.operation(f.actor,id).get("state"));
            observations.incrementAndGet();
            // The production observer never returns an incomplete pair to recovery.
            if(pending.get())throw new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","fixture has only one observed replica");
            return pair.reversed();
        });
        int before=nativeApi.writes;
        runPublicRollbackWorker(recovery);
        var incomplete=f.catalog.operation(f.actor,id);
        assertEquals("ROLLBACK_REQUESTED",incomplete.get("state"),incomplete.toString());
        assertEquals("REST_MCP_STABLE_OBSERVER_PENDING",incomplete.get("errorCode"));
        assertEquals(1,observations.get(),incomplete.toString());
        assertEquals(before+7,nativeApi.writes,"only retire three candidate filters, restore entry and three old filters");
        assertEquals(original,oldPaths.values().stream().map(key->stableWriteVersion(prior,key)).toList());
        assertTrue(candidatePaths.stream().allMatch(nativeApi.objects::containsKey));
        assertEquals(admission,f.db.queryForMap("SELECT * FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",cap));
        pending.set(false);
        f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
        runPublicRollbackWorker(recovery);
        var done=f.catalog.operation(f.actor,id);
        assertEquals("CANCELLED",done.get("state"),done.toString());
        assertEquals("RESTORED",done.get("phase"));
        assertEquals(3,observations.get(),"confirm restored delivery before and after private cleanup");
        assertTrue(candidatePaths.stream().noneMatch(nativeApi.objects::containsKey));
        assertEquals(before+7+candidatePaths.size(),nativeApi.writes,"no acknowledged restore is repeated");
        oldPaths.forEach((path,key)->assertEquals(nativeApi.map(nativeApi.objects.get(path).get("metadata")).get("resourceVersion"),
            stableWriteVersion(prior,key)));
        assertEquals("READY",f.catalog.revision(f.actor,cap,(String)job.get("revision_id")).get("state"));
        var capability=f.db.queryForMap("SELECT active_revision_id,active_operation_id,status FROM capability WHERE id=?",cap);
        assertEquals(previous,capability.get("active_revision_id"));
        assertNull(capability.get("active_operation_id"));
        assertEquals("PUBLISHED",capability.get("status"));
        assertEquals(admission,f.db.queryForMap("SELECT * FROM capability_rest_mcp_deployment_admission WHERE capability_id=?",cap));
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state<>'COMPENSATED'",Integer.class,id));
    }

    private String stableWriteVersion(String job,String key) {
        return f.db.queryForObject("SELECT rest_mcp_stable_write_version FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,job,key);
    }

    private void runPublicRollbackWorker(RestMcpPublicRecovery recovery) {
        var worker=new CapabilityExecution(f.catalog,nativeApi,new GatewayInventory(nativeApi.connection,null),
            new RestMcpDeploymentWitness("",""),recovery);
        try {assertTrue(worker.runOne());} finally {worker.close();}
    }

    private record OldFilters(String hidden,Map<RestMcpStableFilter,String> filters) {}

    private OldFilters seedStableOldFilters(Map<String,Object> job,String prior,RestMcpStableNativeObjects objects,
            RestMcpAggregateStage.StablePreparation stage) {
        var previous=(String)job.get("previous_revision_id");
        var iface=CapabilityModels.decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,previous))
            .interfaces().stream().filter(i -> objects.entry().equals(nativeApi.stable(i))).findFirst().orElseThrow();
        var priorScope=Map.<String,Object>of("id",prior,"capability_id",job.get("capability_id"),"revision_id",previous);
        var oldHidden=nativeApi.hidden(priorScope,iface);
        var batch=RestMcpAggregateStage.batchSuffix(nativeApi,priorScope,oldHidden);
        // An unrelated formatter in the very same job must not select or prevent rollback of this interface.
        var otherFormat=RestMcpStableFilter.Role.FORMATTER.name((batch.startsWith("a")?"b":"a").repeat(24));
        var otherKey=RestMcpStablePluginJournal.PREFIX+otherFormat;
        var otherTarget=Map.<String,Object>of("metadata",Map.of("name",otherFormat),"spec",Map.of());
        f.db.update("""
            INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,baseline_digest,desired_digest,encrypted_target)
            VALUES(?,?,?,FALSE,?,?,?)
            """,prior,otherKey,nativeApi.wasm+otherFormat,nativeApi.digest(null),nativeApi.digest(otherTarget),
            f.catalog.vault.encrypt(encode(otherTarget),prior+":"+otherKey));
        var filters=new LinkedHashMap<RestMcpStableFilter,String>();
        for(var role:RestMcpStableFilter.Role.values()){
            var name=role.name(batch);
            var base=switch(role){
                case ROUTER -> stage.preparation().resources().stream().filter(r->RestMcpAggregateStage.routerName(r.name())).findFirst().orElseThrow().name();
                case FORMATTER -> stage.preparation().resources().stream().filter(r->RestMcpAggregateStage.formatterName(r.name())).findFirst().orElseThrow().name();
                case AUTHORIZER -> null;
            };
            var live=nativeApi.copy(base==null?objects.target(RestMcpStableNativeObjects.Resource.AUTHORIZER):nativeApi.objects.get(nativeApi.wasm+base));
            var meta=nativeApi.map(live.get("metadata"));
            meta.put("name",name);meta.put("uid","prior-"+name);meta.put("resourceVersion","head-"+role);
            var spec=nativeApi.map(live.get("spec"));
            var rules=(List<?>)spec.get("matchRules");
            var last=nativeApi.map(rules.getLast());
            last.put("ingress",List.of(objects.entry()));
            if(role==RestMcpStableFilter.Role.ROUTER)last.put("config",Map.of("enable",true));
            var filter=new RestMcpStableFilter(nativeApi.connection,role,batch,(String)job.get("capability_id"),objects.entry(),oldHidden,live);
            var key=switch(role){
                case ROUTER -> RestMcpStablePluginJournal.ENABLE_PREFIX+name;
                case FORMATTER -> RestMcpStablePluginJournal.PREFIX+name;
                case AUTHORIZER -> RestMcpStableEntryJournal.PREFIX+name;
            };
            insertFilterHead(prior,key,filter,filter.target(false),filter.target(true),"head-"+role);
            if(base!=null)insertFilterHead(prior,RestMcpAggregateStage.protectedStep(name),filter,filter.target(true),null,"created-"+role);
            filters.put(filter,key);
            nativeApi.objects.put(filter.path,live);
        }
        return new OldFilters(oldHidden,filters);
    }

    private void verifyStableFilterHandoff(Map<String,Object> job,String prior,RestMcpStableNativeObjects objects,
            RestMcpAggregateStage.StablePreparation stage,boolean lostReply) {
        var id=(String)job.get("id");
        var old=seedStableOldFilters(job,prior,objects,stage);
        var oldHidden=old.hidden();
        var filters=old.filters().keySet().stream().toList();
        var keys=old.filters().values().stream().toList();
        var handoff=new RestMcpStableFilterHandoff(nativeApi);
        var router=filters.getFirst();var format=filters.get(1);var auth=filters.getLast();
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)){
            var liveWrites=nativeApi.stableFilterWrites;
            for(var filter:filters){
                var meta=nativeApi.map(nativeApi.objects.get(filter.path).get("metadata"));
                var original=meta.put("resourceVersion","administrator-same-content");
                assertThrows(ApiException.class,()->handoff.retireOld(job,objects.entry(),writer,writer::renew));
                assertTrue(liveWrites.isEmpty());
                assertEquals("administrator-same-content",meta.put("resourceVersion",original));
            }
            nativeApi.objects.put(nativeApi.ingress+oldHidden,Map.of("kind","Ingress"));
            assertThrows(ApiException.class,()->handoff.retireOld(job,objects.entry(),writer,writer::renew));
            assertTrue(liveWrites.isEmpty());
            nativeApi.objects.remove(nativeApi.ingress+oldHidden);
            nativeApi.losePutReply=lostReply;
            nativeApi.failReadAfterWrite=!lostReply;
            assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,
                ()->handoff.retireOld(job,objects.entry(),writer,writer::renew)).code);
            assertEquals(List.of(router.name),liveWrites);
            nativeApi.losePutReply=false;
            nativeApi.failReadAfterWrite=false;
            if(lostReply){
                assertEquals("STABLE_WRITING",stableEntryState(id,"rest-mcp-retire-old:"+router.name));
                assertThrows(ApiException.class,()->handoff.retireOld(job,objects.entry(),writer,writer::renew));
                f.db.update("UPDATE capability_job SET state='ROLLING_BACK' WHERE id=?",id);
                assertThrows(ApiException.class,()->handoff.restoreOld(job,objects.entry(),writer,writer::renew,lease->fail("unknown write cannot be restored")));
                assertEquals(List.of(router.name),liveWrites);
                return;
            }
            assertEquals("APPLIED",stableEntryState(id,"rest-mcp-retire-old:"+router.name));
            // A crash/retry starts from the known head and doesn't issue another router PUT.
            handoff.retireOld(job,objects.entry(),writer,writer::renew);
            assertEquals(List.of(router.name,format.name,auth.name),liveWrites);
            filters.forEach(filter->filter.require(nativeApi.objects.get(filter.path),true));
            f.db.update("UPDATE capability_job SET state='ROLLING_BACK' WHERE id=?",id);
            var one="a".repeat(64);var two="b".repeat(64);
            assertThrows(ApiException.class,()->handoff.restoreOld(job,objects.entry(),writer,writer::renew,lease->List.of(one)));
            assertThrows(ApiException.class,()->handoff.restoreOld(job,objects.entry(),writer,writer::renew,lease->List.of(one,one)));
            assertEquals(List.of(router.name,format.name,auth.name),liveWrites);
            var restored=handoff.restoreOld(job,objects.entry(),writer,writer::renew,lease->{lease.run();return List.of(one,two);});
            assertEquals(List.of(router.name,format.name,auth.name,auth.name,format.name,router.name),liveWrites);
            assertThrows(ApiException.class,()->handoff.carryRestoredOld(job,objects.entry(),writer,restored));
            var reread=handoff.requireRestoredOld(job,objects.entry(),writer,writer::renew);
            f.catalog.tx.executeWithoutResult(tx->handoff.carryRestoredOld(job,objects.entry(),writer,reread));
            for(int i=0;i<filters.size();i++){
                var filter=filters.get(i);
                var head=filter.require(nativeApi.objects.get(filter.path),false);
                assertEquals(head.version(),f.db.queryForObject("SELECT rest_mcp_stable_write_version FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,prior,keys.get(i)));
                assertEquals("COMPENSATED",stableEntryState(id,"rest-mcp-retire-old:"+filter.name));
                assertEquals("COMPENSATED",stableEntryState(id,"rest-mcp-restore-old:"+filter.name));
            }
        }
    }

    private void insertFilterHead(String job,String key,RestMcpStableFilter filter,Map<String,Object> target,Map<String,Object> baseline,String version){
        f.db.update("""
            INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,baseline_digest,desired_digest,
                encrypted_baseline,encrypted_target,state,applied_uid,rest_mcp_stable_write_version)
            VALUES(?,?,?,FALSE,?,?,?,?,'APPLIED',?,?)
            """,job,key,filter.path,nativeApi.digest(baseline),nativeApi.digest(target),
            baseline==null?null:f.catalog.vault.encrypt(encode(baseline),job+":"+key),f.catalog.vault.encrypt(encode(target),job+":"+key),
            "prior-"+filter.name,version);
    }

    private void verifyCandidateRetirement(Map<String,Object> job,RestMcpAggregateStage.StablePreparation stable,PublicWithdrawal scenario) {
        String id=(String)job.get("id"),cap=(String)job.get("capability_id");
        var objects=new RestMcpStableNativeObjects(nativeApi.connection,cap,id,stable);
        var hidden=stable.preparation().entry();
        var formatter=stable.preparation().resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name)
            .filter(RestMcpAggregateStage::formatterName).findFirst().orElseThrow();
        var router=stable.preparation().resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name)
            .filter(RestMcpAggregateStage::routerName).findFirst().orElseThrow();
        var authPath=objects.path(RestMcpStableNativeObjects.Resource.AUTHORIZER);
        var auth=authPath.substring(nativeApi.wasm.length());
        var route=objects.path(RestMcpStableNativeObjects.Resource.ENTRY);
        var epochs=List.of("a".repeat(64),"b".repeat(64));
        var expected=scenario==PublicWithdrawal.CANDIDATE_PRIVATE?List.of(formatter):List.of(router,formatter,auth);
        boolean nativeAnnotationsOmitted=scenario==PublicWithdrawal.RECOVER_DISPATCH_OMITTED_EMPTY_ANNOTATIONS;
        boolean cancelUnsent=scenario==PublicWithdrawal.RECOVER_DISPATCH_UNSENT_ENABLE || nativeAnnotationsOmitted;
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            var plugins=new RestMcpStablePluginJournal(nativeApi);
            var entry=new RestMcpStableEntryJournal(nativeApi);
            plugins.promote(job,stable,false,writer,writer::renew);
            if(scenario!=PublicWithdrawal.CANDIDATE_PRIVATE) {
                plugins.promote(job,stable,true,writer,writer::renew);
                entry.apply(job,objects,RestMcpStableNativeObjects.Resource.AUTHORIZER,writer,writer::renew);
                entry.apply(job,objects,RestMcpStableNativeObjects.Resource.ENTRY,writer,writer::renew);
                if(scenario==PublicWithdrawal.CANDIDATE_UNSENT_ENABLE || cancelUnsent) {
                    assertEquals("FIXTURE_DELIVERY_PENDING",assertThrows(ApiException.class,()->plugins.activateRouter(job,stable,writer,
                        writer::renew,(j,p,n,s,e,l)->{throw new ApiException(503,"FIXTURE_DELIVERY_PENDING","fixture");})).code);
                    assertEquals("PLANNED",stableEntryState(id,RestMcpStablePluginJournal.ENABLE_PREFIX+router));
                }else if(scenario==PublicWithdrawal.CANDIDATE_UNKNOWN_ENABLE){
                    nativeApi.losePutReply=true;
                    assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->plugins.activateRouter(job,stable,writer,
                        writer::renew,(j,p,n,s,e,l)->epochs)).code);
                    nativeApi.losePutReply=false;
                }else plugins.activateRouter(job,stable,writer,writer::renew,(j,p,n,s,e,l)->epochs);
            }
            if(scenario==PublicWithdrawal.RECOVER_DISPATCH || scenario==PublicWithdrawal.RECOVER_DISPATCH_ADMIN || cancelUnsent) {
                if(nativeAnnotationsOmitted) {
                    for(var name:List.of(router,formatter)) {
                        var createKey=RestMcpAggregateStage.protectedStep(name);
                        var promoteKey=RestMcpStablePluginJournal.PREFIX+name;
                        var encryptedTarget=f.db.queryForObject("""
                            SELECT encrypted_target FROM capability_native_step WHERE job_id=? AND step_key=?
                            """,String.class,id,createKey);
                        var encryptedBaseline=f.db.queryForObject("""
                            SELECT encrypted_baseline FROM capability_native_step WHERE job_id=? AND step_key=?
                            """,String.class,id,promoteKey);
                        var intent=nativeApi.json.readValue(f.vault.decrypt(encryptedTarget,id+":"+createKey),Map.class);
                        var baseline=nativeApi.json.readValue(f.vault.decrypt(encryptedBaseline,id+":"+promoteKey),Map.class);
                        assertEquals(Map.of(),nativeApi.map(intent.get("metadata")).get("annotations"));
                        assertFalse(nativeApi.map(baseline.get("metadata")).containsKey("annotations"));
                        assertEquals(nativeApi.digest(intent),nativeApi.digest(baseline));
                        if(name.equals(router)) {
                            var role=RestMcpStableFilter.Role.ROUTER;
                            var shape=new RestMcpStableFilter(nativeApi.connection,role,router.substring(role.prefix.length()),
                                cap,objects.entry(),hidden,RestMcpStablePluginJournal.move(intent,hidden,objects.entry()));
                            var identity=shape.require(baseline,true);
                            var changed=nativeApi.copy(baseline);
                            var changedMeta=nativeApi.map(changed.get("metadata"));
                            assertEquals(identity.uid(),changedMeta.get("uid"));
                            assertEquals(identity.version(),changedMeta.get("resourceVersion"));
                            for(var annotations:List.of(Map.of("fixture/admin","keep"),Map.of("fixture/invalid",1),List.of())) {
                                changedMeta.put("annotations",annotations);
                                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,()->shape.require(changed,true)).code);
                            }
                            changedMeta.put("annotations",null);
                            assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,()->shape.require(changed,true)).code);
                        }
                    }
                }
                if(cancelUnsent) {
                    assertEquals(List.of("APPLIED", "PLANNED"),f.db.queryForList("""
                        SELECT DISTINCT state FROM capability_native_step WHERE job_id=? ORDER BY state
                        """,String.class,id));
                    assertEquals(8,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='APPLIED'",Integer.class,id));
                    assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='PLANNED'",Integer.class,id));
                    assertEquals(0,f.db.queryForObject("""
                        SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND step_key=? AND rest_mcp_stable_write_version IS NOT NULL
                        """,Integer.class,id,RestMcpStablePluginJournal.ENABLE_PREFIX+router));
                }
                writer.close(); // The real worker must acquire both leases, not inherit this fixture claim.
                f.db.update("UPDATE capability_job SET lease_until=NULL WHERE id=?",id);
                f.catalog.cancel(f.actor,id,f.version(),"recover-public-dispatch");
                assertEquals("ROLLBACK_REQUESTED",f.catalog.operation(f.actor,id).get("state"));
                assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_request WHERE job_id=?",Integer.class,id));
                var routerPath=nativeApi.wasm+router;
                var loseReply=new java.util.concurrent.atomic.AtomicBoolean(!cancelUnsent);
                var admin=scenario==PublicWithdrawal.RECOVER_DISPATCH_ADMIN;
                var recovery=new RestMcpPublicRecovery(nativeApi,(e,f,h,l)->{
                    assertEquals(expected,nativeApi.stableFilterWrites);
                    return epochs;
                },(j,p,e,l)->{
                    assertFalse(nativeApi.objects.containsKey(route));
                    if(admin)nativeApi.map(nativeApi.objects.get(routerPath).get("metadata")).put("resourceVersion","superadmin-retired-edit");
                    return epochs.reversed();
                },(a,b,c,d,e,g,h,l)->fail("a first release has no old delivery"));
                var candidatePaths=new HashSet<String>();
                candidatePaths.add(authPath);
                for(var resource:stable.preparation().resources())candidatePaths.add(
                    (RestMcpAggregateStage.formatterName(resource.name()) || RestMcpAggregateStage.routerName(resource.name())
                        ?nativeApi.wasm:nativeApi.ingress)+resource.name());
                int before=nativeApi.writes;
                nativeApi.afterPrivateFilterDelete=path->{
                    if(path.equals(routerPath) && loseReply.getAndSet(false))
                        throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost the private router delete reply");
                };
                for(int round=0;round<(admin||cancelUnsent?1:2);round++) {
                    var worker=new CapabilityExecution(f.catalog,nativeApi,new GatewayInventory(nativeApi.connection,null),
                        new RestMcpDeploymentWitness("",""),recovery);
                    try {assertTrue(worker.runOne());} finally {worker.close();}
                    if(round==0 && !cancelUnsent) {
                        assertEquals("ROLLBACK_REQUESTED",f.catalog.operation(f.actor,id).get("state"));
                        assertFalse(nativeApi.objects.containsKey(route));
                        if(admin) {
                            assertEquals("superadmin-retired-edit",nativeApi.map(nativeApi.objects.get(routerPath).get("metadata")).get("resourceVersion"));
                            assertTrue(candidatePaths.stream().allMatch(nativeApi.objects::containsKey));
                            assertEquals(before+4,nativeApi.writes);
                            return;
                        }
                        assertEquals("NATIVE_UNAVAILABLE",f.catalog.operation(f.actor,id).get("errorCode"));
                        assertFalse(nativeApi.objects.containsKey(routerPath));
                        assertEquals(before+5,nativeApi.writes);
                        f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
                    }
                }
                var result=f.catalog.operation(f.actor,id);
                assertEquals("CANCELLED",result.get("state"),()->String.valueOf(result.get("errorCode")));
                assertEquals("RESTORED",result.get("phase"));
                assertTrue(candidatePaths.stream().noneMatch(nativeApi.objects::containsKey));
                assertEquals(before+4+candidatePaths.size(),nativeApi.writes,"entry and each candidate resource are deleted at most once");
                assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state<>'COMPENSATED'",Integer.class,id));
                return;
            }
            if(scenario==PublicWithdrawal.RECOVER_FIRST) {
                f.db.update("UPDATE capability_job SET lease_until=NULL WHERE id=?",id);
                f.catalog.cancel(f.actor,id,f.version(),"recover-public-first");
                assertEquals("ROLLBACK_REQUESTED",f.catalog.operation(f.actor,id).get("state"));
                assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_request WHERE job_id=?",Integer.class,id));
                var claim=KeyVault.id("lease");
                f.db.update("UPDATE capability_job SET state='ROLLING_BACK',lease_token=?,lease_until=TIMESTAMPADD(SECOND,45,CURRENT_TIMESTAMP(6)) WHERE id=?",claim,id);
                var rollback=f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",id);
                var replacedPair=new java.util.concurrent.atomic.AtomicBoolean(true);
                var recovery=new RestMcpPublicRecovery(nativeApi,(s,f,h,l) -> {
                    assertEquals(expected,nativeApi.stableFilterWrites);
                    return epochs;
                },(j,p,s,l) -> {
                    assertFalse(nativeApi.objects.containsKey(route));
                    assertEquals(expected,nativeApi.stableFilterWrites);
                    return replacedPair.get()?List.of(epochs.getFirst(),"c".repeat(64)):epochs.reversed();
                },(a,b,c,d,e,g,h,l) -> fail("a first release has no old delivery"));
                int before=nativeApi.writes;
                assertThrows(ApiException.class,()->recovery.recover(rollback,writer,writer::renew));
                assertEquals(before+4,nativeApi.writes,"candidate filters retire before the one guarded route deletion");
                assertEquals("STABLE_WITHDRAWING",stableEntryState(id,RestMcpStableEntryJournal.PREFIX+objects.entry()));
                replacedPair.set(false);
                var recovered=recovery.recover(rollback,writer,writer::renew);
                assertEquals(before+4,nativeApi.writes,"withdrawal is only observed on re-entry; never re-sent");
                f.catalog.tx.executeWithoutResult(tx->recovery.carry(rollback,writer,recovered));
                assertEquals("COMPENSATED",stableEntryState(id,RestMcpStableEntryJournal.PREFIX+objects.entry()));
                assertEquals("ROLLING_BACK",f.catalog.operation(f.actor,id).get("state"),"cleanup must still finish before cancellation");
                return;
            }
            f.db.update("UPDATE capability_job SET state='ROLLING_BACK' WHERE id=?",id);
            var journal=new RestMcpStableFilterHandoff(nativeApi);
            var routeBefore=nativeApi.objects.get(route);
            var editPath=scenario==PublicWithdrawal.CANDIDATE_PRIVATE?nativeApi.wasm+router:authPath;
            var metadata=nativeApi.map(nativeApi.objects.get(editPath).get("metadata"));
            var version=metadata.put("resourceVersion","superadmin-same-content");
            assertThrows(ApiException.class,()->journal.retireCandidate(job,objects.entry(),hidden,writer,writer::renew,(s,f,h,l)->fail("unexpected witness")));
            assertTrue(nativeApi.stableFilterWrites.isEmpty());
            assertEquals("superadmin-same-content",metadata.put("resourceVersion",version));
            if(scenario==PublicWithdrawal.CANDIDATE_UNKNOWN_ENABLE){
                assertThrows(ApiException.class,()->journal.retireCandidate(job,objects.entry(),hidden,writer,writer::renew,(s,f,h,l)->fail("unknown enable")));
                assertTrue(nativeApi.stableFilterWrites.isEmpty());
                return;
            }
            boolean lost=scenario==PublicWithdrawal.CANDIDATE_UNKNOWN_RETIREMENT;
            nativeApi.failReadAfterWrite=!lost;
            nativeApi.losePutReply=lost;
            assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->journal.retireCandidate(job,objects.entry(),hidden,writer,
                writer::renew,(s,f,h,l)->fail("unconfirmed native retirement"))).code);
            nativeApi.failReadAfterWrite=nativeApi.losePutReply=false;
            assertEquals(expected.subList(0,1),nativeApi.stableFilterWrites);
            var firstKey=RestMcpStableFilterHandoff.RETIRE_CANDIDATE+expected.getFirst();
            assertEquals(lost?"STABLE_WRITING":"APPLIED",stableEntryState(id,firstKey));
            if(lost){
                assertThrows(ApiException.class,()->journal.retireCandidate(job,objects.entry(),hidden,writer,writer::renew,(s,f,h,l)->fail("unknown PUT")));
                assertEquals(List.of(router),nativeApi.stableFilterWrites);
                return;
            }
            assertThrows(ApiException.class,()->journal.retireCandidate(job,objects.entry(),hidden,writer,writer::renew,(s,f,h,l)->List.of(epochs.getFirst())));
            assertEquals(expected,nativeApi.stableFilterWrites);
            assertEquals(epochs,journal.retireCandidate(job,objects.entry(),hidden,writer,writer::renew,(e,name,selector,lease)->{
                lease.run();
                assertEquals(objects.entry(),e);
                assertEquals(formatter,name);
                assertEquals(hidden,selector);
                for(var filter:expected){
                    var spec=nativeApi.map(nativeApi.objects.get(nativeApi.wasm+filter).get("spec"));
                    var rules=(List<?>)spec.get("matchRules");
                    assertEquals(List.of(hidden),nativeApi.map(rules.getLast()).get("ingress"));
                    if(filter.equals(router))assertEquals(Map.of("enable",false),nativeApi.map(rules.getLast()).get("config"));
                }
                return epochs;
            }));
            assertEquals(expected,nativeApi.stableFilterWrites);
            assertEquals(routeBefore,nativeApi.objects.get(route));
        }
    }

    private String stableEntryState(String id,String key) {
        return f.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",String.class,id,key);
    }

    private void verifyStableActivation(Map<String,Object> job,RestMcpAggregateStage.StablePreparation stable,String iface,
        RestMcpAggregateStage.ProtectedBindings bindings,RestMcpStableEntry.Inputs inputs,boolean unknown) {
        String id=(String)job.get("id"),cap=(String)job.get("capability_id");
        var objects=new RestMcpStableNativeObjects(nativeApi.connection,cap,id,stable);
        var entry=new RestMcpStableEntryJournal(nativeApi);
        var seen=new ArrayList<Boolean>();
        var epochs=List.of("a".repeat(64),"b".repeat(64));
        var block=new java.util.concurrent.atomic.AtomicBoolean(true);
        var formatter=stable.preparation().resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name)
            .filter(RestMcpAggregateStage::formatterName).findFirst().orElseThrow();
        var router=stable.preparation().resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name)
            .filter(RestMcpAggregateStage::routerName).findFirst().orElseThrow();
        String routerPath=nativeApi.wasm+router, key=RestMcpStablePluginJournal.ENABLE_PREFIX+router;
        RestMcpStablePluginJournal.Delivery delivery=(jobId,path,name,projection,enabled,lease)->{
            lease.run();
            assertEquals(id,jobId);
            assertEquals(objects.publicPath(),path);
            assertEquals(formatter,name);
            assertEquals(stable.projection(),projection);
            assertEquals(enabled?projection.enabledRouter():projection.disabledRouter(),nativeApi.objects.get(routerPath).get("spec"));
            seen.add(enabled);
            if(block.get())throw new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","fixture has not converged");
            return epochs;
        };
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            var journal=new RestMcpStablePluginJournal(nativeApi);
            journal.promote(job,stable,false,writer,writer::renew);
            journal.promote(job,stable,true,writer,writer::renew);
            assertEquals("REST_MCP_STABLE_ENTRY_UNVERIFIED",assertThrows(ApiException.class,
                ()->journal.activateRouter(job,stable,writer,writer::renew,delivery)).code);
            assertTrue(seen.isEmpty());
            assertEquals(6,nativeApi.writes);
            entry.apply(job,objects,RestMcpStableNativeObjects.Resource.AUTHORIZER,writer,writer::renew);
            entry.apply(job,objects,RestMcpStableNativeObjects.Resource.ENTRY,writer,writer::renew);
            assertEquals("REST_MCP_STABLE_OBSERVER_PENDING",assertThrows(ApiException.class,
                ()->journal.activateRouter(job,stable,writer,writer::renew,delivery)).code);
            assertEquals(List.of(false),seen);
            assertEquals(8,nativeApi.writes);
            var row=f.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
            assertEquals("PLANNED",row.get("state"));
            block.set(false);
            nativeApi.losePutReply=unknown;
            nativeApi.failReadAfterWrite=!unknown;
            assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,
                ()->journal.activateRouter(job,stable,writer,writer::renew,delivery)).code);
            nativeApi.losePutReply=nativeApi.failReadAfterWrite=false;
            assertEquals(9,nativeApi.writes);
            assertEquals(List.of(false,false),seen,"must not claim a data-plane observation if readback failed");
            row=f.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
            assertEquals("6",row.get("rest_mcp_stable_base_version"));
            assertEquals(stable.projection().enabledRouter(),nativeApi.objects.get(routerPath).get("spec"));
            if(unknown) {
                assertEquals("STABLE_WRITING",row.get("state"));
                assertNull(row.get("rest_mcp_stable_write_version"));
                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,
                    ()->new RestMcpStablePluginJournal(nativeApi).activateRouter(job,stable,writer,writer::renew,delivery)).code);
                assertEquals(List.of(false,false),seen);
            } else {
                assertEquals("APPLIED",row.get("state"));
                assertEquals("9",row.get("rest_mcp_stable_write_version"));
                var rechecked=RestMcpAggregateStage.inspectProtected(nativeApi,job,iface,STAGE_ROUTER,bindings,inputs,writer::renew);
                assertEquals(stable.preparation(),rechecked.preparation());
                assertEquals(epochs,new RestMcpStablePluginJournal(nativeApi).activateRouter(job,rechecked,writer,writer::renew,delivery));
                assertEquals(List.of(false,false,true),seen);
                nativeApi.map(nativeApi.objects.get(routerPath).get("metadata")).put("resourceVersion","admin-identical-edit");
                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,
                    ()->journal.activateRouter(job,stable,writer,writer::renew,delivery)).code);
                assertEquals("admin-identical-edit",nativeApi.map(nativeApi.objects.get(routerPath).get("metadata")).get("resourceVersion"));
            }
            assertEquals(9,nativeApi.writes);
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_admission WHERE job_id=?",Integer.class,id));
        }
    }

    private void verifyStableClosedEntry(Map<String,Object> job,RestMcpAggregateStage.StablePreparation stable,boolean unknown) {
        String id=(String)job.get("id");
        var objects=new RestMcpStableNativeObjects(nativeApi.connection,(String)job.get("capability_id"),id,stable);
        var journal=new RestMcpStableEntryJournal(nativeApi);
        var route=RestMcpStableNativeObjects.Resource.ENTRY;
        var authorizer=RestMcpStableNativeObjects.Resource.AUTHORIZER;
        var path=objects.path(route);
        try(var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            assertEquals("REST_MCP_STABLE_ENTRY_UNVERIFIED",assertThrows(ApiException.class,
                ()->journal.apply(job,objects,route,writer,writer::renew)).code);
            assertEquals(4,nativeApi.writes);
            assertFalse(nativeApi.objects.containsKey(path));
            journal.apply(job,objects,authorizer,writer,writer::renew);
            assertEquals(5,nativeApi.writes);
            nativeApi.loseCreateReply=unknown;
            nativeApi.failReadAfterWrite=!unknown;
            assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,
                ()->journal.apply(job,objects,route,writer,writer::renew)).code);
            nativeApi.loseCreateReply=nativeApi.failReadAfterWrite=false;
            assertEquals(6,nativeApi.writes);
            assertTrue(nativeApi.objects.containsKey(path));
            if(unknown) {
                assertEquals("STABLE_WRITING",f.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND resource_path=?",String.class,id,path));
                assertEquals("REST_MCP_STABLE_ENTRY_UNVERIFIED",assertThrows(ApiException.class,
                    ()->journal.apply(job,objects,route,writer,writer::renew)).code);
            } else {
                var confirmed=journal.apply(job,objects,route,writer,writer::renew);
                assertEquals("6",confirmed.version());
                nativeApi.map(nativeApi.objects.get(path).get("metadata")).put("resourceVersion","admin-identical-edit");
                assertEquals("REST_MCP_STABLE_ENTRY_UNVERIFIED",assertThrows(ApiException.class,
                    ()->journal.apply(job,objects,route,writer,writer::renew)).code);
                assertEquals("admin-identical-edit",nativeApi.map(nativeApi.objects.get(path).get("metadata")).get("resourceVersion"));
            }
            assertEquals(6,nativeApi.writes);
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_admission WHERE job_id=?",Integer.class,id));
            assertNull(f.db.queryForMap("SELECT active_revision_id FROM capability WHERE id=?",f.cap).get("active_revision_id"));
        }
    }

    private void verifyStablePromotion(Map<String,Object> job,RestMcpAggregateStage.StablePreparation stable,String iface,
        RestMcpAggregateStage.ProtectedBindings bindings,RestMcpStableEntry.Inputs inputs,boolean loseReply) {
        String id=(String)job.get("id");
        var creation=stable.preparation().resources().stream().filter(r->RestMcpAggregateStage.formatterName(r.name())).findFirst().orElseThrow();
        String path=nativeApi.wasm+creation.name(), key=RestMcpStablePluginJournal.PREFIX+creation.name();
        java.util.function.Supplier<RestMcpAggregateStage.StablePreparation> inspect=()->
            RestMcpAggregateStage.inspectProtected(nativeApi,job,iface,STAGE_ROUTER,bindings,inputs,()->{});
        try (var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(id)) {
            var journal=new RestMcpStablePluginJournal(nativeApi);
            nativeApi.failReadAfterWrite=!loseReply;
            nativeApi.losePutReply=loseReply;
            assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->journal.promote(job,stable,false,writer,writer::renew)).code);
            nativeApi.failReadAfterWrite=false;
            nativeApi.losePutReply=false;
            assertEquals(5,nativeApi.writes);
            assertEquals(stable.projection().formatter(),nativeApi.objects.get(path).get("spec"));
            var record=f.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
            assertEquals(creation.version(),record.get("rest_mcp_stable_base_version"));
            if(loseReply) {
                assertEquals("STABLE_WRITING",record.get("state"));
                assertNull(record.get("rest_mcp_stable_write_version"));
                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,inspect::get).code);
                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,
                    ()->new RestMcpStablePluginJournal(nativeApi).promote(job,stable,false,writer,writer::renew)).code);
                assertEquals(5,nativeApi.writes,"a lost PUT return cannot be adopted or replayed");
            } else {
                assertEquals("APPLIED",record.get("state"));
                assertEquals(stable.preparation(),inspect.get().preparation(),"rechecking the batch keeps its original identity");
                var resumed=new RestMcpStablePluginJournal(nativeApi).promote(job,inspect.get(),false,writer,writer::renew);
                assertEquals(creation.uid(),resumed.uid());
                assertEquals(record.get("rest_mcp_stable_write_version"),resumed.version());
                assertEquals(5,nativeApi.writes,"a failed confirmation read must not repeat the write");
                var router=journal.promote(job,inspect.get(),true,writer,writer::renew);
                assertEquals(stable.projection().disabledRouter(),nativeApi.objects.get(nativeApi.wasm+router.name()).get("spec"));
                assertEquals(stable.preparation(),inspect.get().preparation());
                // Exact spec at a different RV is still an independent operator change.
                nativeApi.map(nativeApi.objects.get(path).get("metadata")).put("resourceVersion","admin-revision");
                var admin=nativeApi.copy(nativeApi.objects.get(path));
                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,inspect::get).code);
                assertEquals("REST_MCP_STABLE_PLUGIN_CONFLICT",assertThrows(ApiException.class,
                    ()->journal.promote(job,stable,false,writer,writer::renew)).code);
                assertEquals(admin,nativeApi.objects.get(path));
                assertEquals(6,nativeApi.writes);
            }
            assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+stable.projection().entry()));
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_deployment_admission WHERE job_id=?",Integer.class,id));
        }
    }

    @Test void restProtectedStagePersistsOnlyReceiverTargetsAndCanRetryInspectAndCompensate() throws Exception {
        var frozen=configuredProtectedAggregate();
        var revision=(String)frozen.job().get("revision_id");
        var iface=frozen.iface();
        var request=RestMcpAggregateStage.deploymentRequest(nativeApi,frozen.job(),iface.interfaceId(),()->{});
        assertEquals(frozen.job().get("id"),request.jobId());
        assertEquals(iface.path(),request.publicPath());
        assertEquals(nativeApi.stable(iface),request.stableEntry());
        var enrollment=request.enrollment();
        var digest=f.db.queryForObject("SELECT config_digest FROM capability_revision WHERE id=?",String.class,revision);
        assertEquals(new RestMcpDeploymentBindings.Release(f.cap,revision,iface.interfaceId(),digest,nativeApi.hidden(frozen.job(),iface)),
            enrollment.release());
        assertNotEquals(request.stableEntry(),enrollment.release().entryIngress());
        assertEquals(List.of(f.up,frozen.secondary()),enrollment.tools().stream().map(RestMcpDeploymentBindings.Tool::sourceId).toList());
        assertEquals(List.of("https://live-a.example:443","https://live-b.example:443"),
            enrollment.tools().stream().map(RestMcpDeploymentBindings.Tool::businessOrigin).toList());
        assertFalse(encode(request).contains("saved.invalid"));
        assertFalse(encode(request).contains("fixture-secret"));
        assertEquals(0,nativeApi.writes);
        assertTrue(stageJournal(frozen.job()).isEmpty());

        var retry=new LinkedHashMap<>(frozen.job());
        String nextToken=KeyVault.id("lease");
        f.db.update("UPDATE capability_job SET lease_token=? WHERE id=?",nextToken,retry.get("id"));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,
            ()->RestMcpAggregateStage.deploymentRequest(nativeApi,frozen.job(),iface.interfaceId(),()->{})).code);
        retry.put("lease_token",nextToken);
        assertEquals(request,RestMcpAggregateStage.deploymentRequest(nativeApi,retry,iface.interfaceId(),()->{}));
        frozen.job().put("lease_token",nextToken);
        var otherJob=job("RELEASE",revision,null);
        f.db.update("UPDATE capability_job SET lease_token=?,lease_until=TIMESTAMPADD(MINUTE,5,CURRENT_TIMESTAMP(6)) WHERE id=?",
            nextToken,otherJob.get("id"));
        otherJob.put("lease_token",nextToken);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,
            ()->RestMcpAggregateStage.deploymentRequest(nativeApi,otherJob,iface.interfaceId(),()->{})).code);
        assertEquals(0,nativeApi.writes);
        assertTrue(stageJournal(otherJob).isEmpty());

        var registration=new RestMcpDeploymentBindings.Document("a".repeat(64),RECEIVER,List.of(enrollment));
        byte[] bytes=encode(registration).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var registrationFile=Files.write(files.resolve("rest-registrations.json"),bytes);
        var bindings=new RestMcpDeploymentBindings(registrationFile,CallContents.sha(bytes));
        f.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",otherJob.get("id"),f.cap);
        var replacement=RestMcpAggregateStage.deploymentRequest(nativeApi,otherJob,iface.interfaceId(),()->{});
        assertEquals(request.stableEntry(),replacement.stableEntry());
        assertNotEquals(enrollment.release().entryIngress(),replacement.enrollment().release().entryIngress());
        assertEquals(enrollment.tools().stream().map(RestMcpDeploymentBindings.Tool::wireName).toList(),
            replacement.enrollment().tools().stream().map(RestMcpDeploymentBindings.Tool::wireName).toList());
        assertEquals("REST_MCP_RECEIVER_BINDING_UNVERIFIED",assertThrows(ApiException.class,
            ()->RestMcpAggregateStage.prepareProtected(nativeApi,otherJob,iface.interfaceId(),STAGE_ROUTER,bindings,()->{})).code);
        assertEquals(0,nativeApi.writes);
        assertTrue(stageJournal(otherJob).isEmpty());
        f.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",frozen.job().get("id"),f.cap);

        var prepared=prepareProtected(frozen,bindings);
        var journal=stageJournal(frozen.job());
        assertEquals(4,journal.size());
        var paths=journal.stream().map(row->(String)row.get("resource_path")).toList();
        for(var row:journal){
            assertTrue(row.get("step_key").toString().startsWith("mcp-rest-stage-protected:"));
            assertEquals("APPLIED",row.get("state"));
            var resource=encode(nativeApi.objects.get(row.get("resource_path")));
            for(var privateValue:List.of("live-a.example","live-b.example","saved.invalid","fixture-secret","/find","/estimate"))
                assertFalse(resource.contains(privateValue));
        }
        var receipt=RestMcpAggregateStage.inspectProtected(nativeApi,frozen.job(),frozen.iface().interfaceId(),STAGE_ROUTER,bindings,()->{});
        assertEquals(prepared.plan().entryIngress(),receipt.entry());
        assertEquals(4,receipt.resources().size());
        assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+receipt.entry()));
        Files.writeString(registrationFile,"{}");
        assertEquals("REST_MCP_RECEIVER_BINDING_UNVERIFIED",assertThrows(ApiException.class,
            ()->prepareProtected(frozen,bindings)).code);
        assertEquals(4,nativeApi.writes);
        assertEquals(journal,stageJournal(frozen.job()));
        Files.write(registrationFile,bytes);
        assertEquals(prepared,prepareProtected(frozen,bindings));
        assertEquals(4,nativeApi.writes);
        assertEquals(journal,stageJournal(frozen.job()));
        nativeApi.rollback(frozen.job(),()->{});
        assertEquals(Set.of(nativeApi.bridge),nativeApi.objects.keySet());
        assertEquals(paths.reversed().stream().map(path->"DELETE "+path).toList(),nativeApi.stageWrites.subList(4,8));
        assertTrue(stageJournal(frozen.job()).stream().allMatch(row->"COMPENSATED".equals(row.get("state"))));
    }

    @Test void restProtectedStageRefusesToPrepareWithoutAConfiguredReceiver() {
        var unconfigured=configuredAggregate();
        assertEquals("REST_MCP_RECEIVER_UNCONFIGURED",assertThrows(ApiException.class,
            ()->prepareProtected(unconfigured,release->m->receiverBinding(m,"b"))).code);
        assertEquals(0,nativeApi.reads);
        assertEquals(0,nativeApi.writes);
        assertTrue(stageJournal(unconfigured.job()).isEmpty());
    }

    @Test void restProtectedStageRefusesMissingWrongAndExpiredBindingsBeforeWriting() {
        var frozen=configuredProtectedAggregate();
        for(RestMcpAggregateStage.ProtectedBindings bindings:List.<RestMcpAggregateStage.ProtectedBindings>of(
                release->m->null,release->m->receiverBinding(m,"b","wrong.test"))) {
            assertEquals("REST_MCP_RECEIVER_BINDING_UNVERIFIED",assertThrows(ApiException.class,
                ()->prepareProtected(frozen,bindings)).code);
        }
        assertEquals(0,nativeApi.writes);
        assertTrue(stageJournal(frozen.job()).isEmpty());
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_stage_intent WHERE job_id=?",Integer.class,frozen.job().get("id")));
        f.db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=?",frozen.job().get("id"));
        int reads=nativeApi.reads;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareProtected(frozen,release->m->receiverBinding(m,"b"))).code);
        assertEquals(reads,nativeApi.reads);
        assertEquals(0,nativeApi.writes);
    }

    @Test void restProtectedStagePinsReceiverGenerationAndDoesNotUndoNativeAdministratorEdit() {
        var frozen=configuredProtectedAggregate();
        var generation=new java.util.concurrent.atomic.AtomicReference<>("b");
        RestMcpAggregateStage.ProtectedBindings bindings=release->m->receiverBinding(m,generation.get());
        nativeApi.afterStageCreate=()->generation.set("c");
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareProtected(frozen,bindings)).code);
        assertEquals(1,nativeApi.writes);
        var row=stageJournal(frozen.job()).getFirst();
        assertEquals("APPLIED",row.get("state"));
        var first=(String)row.get("resource_path");
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareProtected(frozen,bindings)).code);
        assertEquals(1,nativeApi.writes);
        var metadata=nativeApi.map(nativeApi.objects.get(first).get("metadata"));
        metadata.put("resourceVersion","admin-version");
        nativeApi.map(metadata.get("annotations")).put("fixture/test-note","keep this change");
        var edited=nativeApi.copy(nativeApi.objects.get(first));
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(frozen.job(),()->{})).code);
        assertEquals(edited,nativeApi.objects.get(first));
        assertEquals(Set.of(nativeApi.bridge,first),nativeApi.objects.keySet());
        assertEquals(1,nativeApi.writes);
    }

    @Test void restProtectedTransportDoesNotAcceptNonReceiverBackendOrDisabledTls() {
        var frozen=configuredProtectedAggregate();
        prepareProtected(frozen,release->m->receiverBinding(m,"b"));
        var c=nativeApi.connection;
        var journal=stageJournal(frozen.job());
        for (int i : List.of(0,2,3)) {
            var row=journal.get(i);
            var path=(String)row.get("resource_path");
            var key=(String)row.get("step_key");
            var doc=nativeApi.copy(nativeApi.objects.get(path));
            var metadata=nativeApi.map(doc.get("metadata"));
            metadata.remove("resourceVersion");
            metadata.remove("uid");
            String valid=encode(doc);
            assertEquals(path.substring(0,path.lastIndexOf('/')),c.restMcpStagePath(key,path,"POST",valid,f.cap));
            var mutations=switch(i) {
                case 0 -> List.of(valid.replace("proof-fixture","business-fixture"),
                    valid.replace("higress.io/proxy-ssl-verify\":\"on","higress.io/proxy-ssl-verify\":\"off"));
                case 2 -> List.of(valid.replace("https://"+RECEIVER,"https://direct-business.test"));
                default -> List.of(valid.replace("\"enable\":false","\"enable\":true"));
            };
            for(var malformed:mutations){
                assertNotEquals(valid,malformed);
                assertEquals("NATIVE_TARGET_CONFLICT",assertThrows(ApiException.class,
                    ()->c.restMcpStagePath(key,path,"POST",malformed,f.cap)).code);
            }
        }
        assertEquals(4,nativeApi.writes);
    }

    private RestMcpAggregateStage.Preparation inspectFrozen(FrozenAggregate frozen) {
        return RestMcpAggregateStage.inspectFrozen(nativeApi,frozen.job(),frozen.iface().interfaceId(),STAGE_ROUTER,()->{});
    }

    @Test void restStageInspectionUsesReadOnlyFrozenReceiptsAndDoesNotRepairPartialPreparation() {
        var frozen=configuredAggregate();
        var plan=RestMcpAggregateProjection.compile(frozen.iface(),(String)frozen.job().get("revision_id"),nativeApi.hidden(frozen.job(),frozen.iface()));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
        assertEquals(0,nativeApi.writes);
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_stage_intent WHERE job_id=?",Integer.class,frozen.job().get("id")));
        nativeApi.failNextGet=nativeApi.ingress+plan.members().getLast().ingress();
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
        assertEquals(1,nativeApi.writes);
        assertEquals(1,stageJournal(frozen.job()).size());
        var prepared=prepareFrozen(frozen);
        var seen=inspectFrozen(frozen);
        var journal=stageJournal(frozen.job());
        assertEquals(plan.entryIngress(),seen.entry());
        assertEquals(List.of(plan.members().getFirst().ingress(),plan.members().getLast().ingress(),prepared.formatter(),prepared.router()),
            seen.resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name).toList());
        assertEquals(journal.stream().map(r->r.get("applied_uid")).toList(),seen.resources().stream().map(RestMcpAggregateStage.ResourceReceipt::uid).toList());
        assertEquals(journal.stream().map(r->r.get("rest_mcp_stage_create_version")).toList(),seen.resources().stream().map(RestMcpAggregateStage.ResourceReceipt::version).toList());
        assertTrue(seen.identity().matches("[0-9a-f]{64}"));
        assertFalse(seen.toString().contains("fixture-secret"));
        assertEquals(seen,inspectFrozen(frozen));
        assertEquals(4,nativeApi.writes);
        assertEquals(journal,stageJournal(frozen.job()));
    }

    @Test void restStageDeliveryRejectsWrongBatchAndPriorAcknowledgementWithoutWriting() {
        var frozen=configuredAggregate();
        var prepared=prepareFrozen(frozen);
        var journal=stageJournal(frozen.job());
        var batch=inspectFrozen(frozen);
        var prior=new java.util.concurrent.atomic.AtomicReference<RestMcpAggregateStage.DeliveryAcknowledgement>();
        verifyFrozenDelivery(frozen,()->{},challenge->{
            assertEquals(batch,challenge.preparation());
            var ack=new RestMcpAggregateStage.DeliveryAcknowledgement(challenge.nonce(),batch.identity());
            prior.set(ack);
            return ack;
        });
        assertEquals("REST_MCP_STAGE_DELIVERY_PENDING",assertThrows(ApiException.class,()->
            verifyFrozenDelivery(frozen,()->{},challenge->new RestMcpAggregateStage.DeliveryAcknowledgement(
                challenge.nonce(),"0".repeat(64)))).code);
        assertEquals("REST_MCP_STAGE_DELIVERY_PENDING",assertThrows(ApiException.class,()->
            verifyFrozenDelivery(frozen,()->{},challenge->{
                assertEquals(batch,challenge.preparation());
                assertNotEquals(prior.get().nonce(),challenge.nonce());
                return prior.get();
            })).code);
        assertStageUnchanged(frozen,prepared,batch,journal);
    }

    @Test void restStageDeliveryStopsAfterObserverReturnsIfNativeWriterLeaseWasLost() {
        var frozen=configuredAggregate();
        var prepared=prepareFrozen(frozen);
        var journal=stageJournal(frozen.job());
        var batch=inspectFrozen(frozen);
        var guard=new NativeMutationLease(f.db,f.catalog.tx);
        var readsAtObservation=new java.util.concurrent.atomic.AtomicInteger(-1);
        var jobId=(String)frozen.job().get("id");
        try(var writer=guard.acquire(jobId)) {
            assertEquals("NATIVE_WRITER_LEASE_LOST",assertThrows(ApiException.class,()->
                verifyFrozenDelivery(frozen,writer::renew,challenge->{
                    readsAtObservation.set(nativeApi.reads);
                    assertEquals(1,f.db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=1"));
                    try(var successor=guard.acquire(jobId)) {
                        successor.renew();
                    }
                    return new RestMcpAggregateStage.DeliveryAcknowledgement(challenge.nonce(),challenge.preparation().identity());
                })).code);
        }
        assertEquals(readsAtObservation.get(),nativeApi.reads);
        assertStageUnchanged(frozen,prepared,batch,journal);
    }

    private void verifyFrozenDelivery(FrozenAggregate frozen, Runnable lease, RestMcpAggregateStage.DeliveryObserver observer) {
        RestMcpAggregateStage.verifyFrozenDelivery(nativeApi,frozen.job(),frozen.iface().interfaceId(),STAGE_ROUTER,lease,observer);
    }

    private void assertStageUnchanged(FrozenAggregate frozen, RestMcpAggregateStage.Prepared prepared,
            RestMcpAggregateStage.Preparation batch, List<Map<String,Object>> journal) {
        assertEquals(4,nativeApi.writes);
        assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+prepared.plan().entryIngress()));
        assertEquals(journal,stageJournal(frozen.job()));
        assertEquals(batch,inspectFrozen(frozen));
    }

    @Test void restStageInspectionRefusesModifiedReplacedOrDisappearedResources() {
        var frozen=configuredAggregate();
        var prepared=prepareFrozen(frozen);
        var before=inspectFrozen(frozen);
        var router=nativeApi.wasm+prepared.router();
        var original=nativeApi.objects.get(router);
        for(var change:Map.of("resourceVersion","admin-changed","uid","replacement","deletionTimestamp","2026-12-12T00:00:00Z").entrySet()) {
            var updated=nativeApi.copy(original);
            nativeApi.map(updated.get("metadata")).put(change.getKey(),change.getValue());
            nativeApi.objects.put(router,updated);
            assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
            assertEquals(updated,nativeApi.objects.get(router));
        }
        nativeApi.objects.remove(router);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
        assertFalse(nativeApi.objects.containsKey(router));
        nativeApi.objects.put(router,original);
        var entry=nativeApi.ingress+prepared.plan().entryIngress();
        nativeApi.objects.put(entry,target("admin", "created"));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
        assertTrue(nativeApi.objects.containsKey(entry));
        nativeApi.objects.remove(entry);
        assertEquals(before,inspectFrozen(frozen));
        assertEquals(4,nativeApi.writes);
    }

    @Test void restStageDoesNotReportPreparedWhenAdminEditsTheFirstMemberDuringLaterCreates() {
        var frozen=configuredAggregate();
        var plan=RestMcpAggregateProjection.compile(frozen.iface(),(String)frozen.job().get("revision_id"),nativeApi.hidden(frozen.job(),frozen.iface()));
        var first=nativeApi.ingress+plan.members().getFirst().ingress();
        nativeApi.afterStageCreate=()->{
            if(nativeApi.stageWrites.size()!=4)return;
            var metadata=nativeApi.map(nativeApi.objects.get(first).get("metadata"));
            metadata.put("resourceVersion","admin-edited-during-preparation");
            nativeApi.map(metadata.get("annotations")).put("fixture/test-note","keep this change");
        };
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(4,nativeApi.writes);
        var adminEdit=nativeApi.copy(nativeApi.objects.get(first));
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(frozen.job(),()->{})).code);
        assertEquals(adminEdit,nativeApi.objects.get(first));
        assertEquals(Set.of(first,nativeApi.bridge),nativeApi.objects.keySet());
    }

    @Test void restStageInspectionRefusesReconfirmedSourceOrIneligibleJobWithoutWrites() {
        var frozen=configuredAggregate();
        prepareFrozen(frozen);
        inspectFrozen(frozen);
        var updated=aggregateRegistry("native-b","admin-new.example");
        installAggregateRegistry(aggregateRegistry("native-a","live-a.example"),updated);
        bindAggregateSource(frozen.secondary(),updated);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
        f.db.update("UPDATE capability_job SET phase='SWITCH' WHERE id=?",frozen.job().get("id"));
        int reads=nativeApi.reads;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
        assertEquals(reads,nativeApi.reads);
        assertEquals(4,nativeApi.writes);
    }

    @Test void restStagePinsUnattemptedFrozenSourcesBeforeAnyNativeMutation() {
        var frozen=frozenAggregate(true);
        var one=aggregateRegistry("native-a","live-a.example");
        var two=aggregateRegistry("native-b","live-b.example");
        installAggregateRegistry(one,two);
        bindAggregateSource(f.up,one);
        assertEquals("UPSTREAM_SOURCE_UNVERIFIED",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(0,nativeApi.writes);
        bindAggregateSource(frozen.secondary(),two);
        var expected=RestMcpAggregateProjection.compile(frozen.iface(),(String)frozen.job().get("revision_id"),nativeApi.hidden(frozen.job(),frozen.iface()));
        var members=expected.members().stream().map(m->nativeApi.ingress+m.ingress()).toList();
        nativeApi.failNextGet=members.getLast();
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(List.of("POST "+members.getFirst()),nativeApi.stageWrites);
        assertEquals("APPLIED",stageJournal(frozen.job()).getFirst().get("state"));
        var newTwo=aggregateRegistry("native-b","admin-b.example");
        installAggregateRegistry(one,newTwo);
        assertEquals("UPSTREAM_SOURCE_CHANGED",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        bindAggregateSource(frozen.secondary(),newTwo); // A newly verified source still cannot change an in-flight batch.
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(1,nativeApi.writes);
        installAggregateRegistry(one,two);
        bindAggregateSource(frozen.secondary(),two);
        assertEquals(expected,prepareFrozen(frozen).plan());
        assertEquals(4,nativeApi.writes);
        for(int i=0;i<2;i++) {
            var annotations=nativeApi.map(nativeApi.map(nativeApi.objects.get(members.get(i)).get("metadata")).get("annotations"));
            assertEquals(List.of("live-a.example","live-b.example").get(i),annotations.get("higress.io/upstream-vhost"));
            assertEquals(List.of("native-a.dns:443","native-b.dns:443").get(i),annotations.get("higress.io/destination"));
        }
        String pinned=f.db.queryForObject("SELECT intent_digest FROM capability_rest_mcp_stage_intent WHERE job_id=?",String.class,frozen.job().get("id"));
        assertTrue(pinned.matches("[a-f0-9]{64}"));
        assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+expected.entryIngress()));
        nativeApi.rollback(frozen.job(),()->{});
        assertEquals(Set.of(nativeApi.bridge),nativeApi.objects.keySet());
    }

    @Test void restStageRejectsUnsealedRevisionAndPersistedPhaseMismatchWithoutNativeIo() {
        var frozen=frozenAggregate(false);
        int reads=nativeApi.reads;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        String revision=(String)frozen.job().get("revision_id");
        f.db.update("UPDATE capability SET active_operation_id=NULL WHERE id=?",f.cap);
        f.catalog.validateRevision(f.actor,f.cap,revision,1);
        f.db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?",frozen.job().get("id"),f.cap);
        f.db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",revision);
        f.db.update("UPDATE capability_job SET phase='SWITCH' WHERE id=?",frozen.job().get("id"));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(reads,nativeApi.reads);
        assertEquals(0,nativeApi.writes);
    }

    @Test void restStageRejectsAReleasedDraftAndStaleOrSupersededClaimBeforeNativeIo() {
        var frozen=configuredAggregate();
        var job=frozen.job();
        int reads=nativeApi.reads;
        f.db.update("UPDATE capability_revision SET state='READY' WHERE id=?",job.get("revision_id"));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        f.db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",job.get("revision_id"));
        f.db.update("UPDATE capability_job SET lease_token='new-claim' WHERE id=?",job.get("id"));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        f.db.update("UPDATE capability_job SET lease_token=?,lease_until=CURRENT_TIMESTAMP(6) WHERE id=?",job.get("lease_token"),job.get("id"));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        f.db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(MINUTE,1,CURRENT_TIMESTAMP(6)) WHERE id=?",job.get("id"));
        f.db.update("UPDATE capability SET active_operation_id=NULL WHERE id=?",f.cap);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(reads,nativeApi.reads);
        assertEquals(0,nativeApi.writes);
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_rest_mcp_stage_intent WHERE job_id=?",Integer.class,job.get("id")));
    }

    @Test void restStageStopsAfterTheClaimChangesDuringNativePreparation() {
        var frozen=configuredAggregate();
        nativeApi.afterStageCreate=()->{
            if(nativeApi.stageWrites.size()==1)
                f.db.update("UPDATE capability_job SET lease_token='successor-claim' WHERE id=?",frozen.job().get("id"));
        };
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->prepareFrozen(frozen)).code);
        assertEquals(1,nativeApi.writes);
        assertEquals(1,nativeApi.stageWrites.size());
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->inspectFrozen(frozen)).code);
    }

    @Test void restStageDoesNotAdoptForeignOrUnjournaledMarketLabeledObject() {
        for(String cap : List.of("foreign-capability",f.cap)){
            var job=job("RELEASE",frozenRevision,null);
            String path=firstMember(job);
            var occupied=nativeApi.resource("networking.k8s.io/v1","Ingress",path.substring(nativeApi.ingress.length()),cap,Map.of(),Map.of());
            nativeApi.objects.put(path,nativeApi.copy(occupied));
            assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->stage(job)).code);
            assertEquals(occupied,nativeApi.objects.get(path));
            assertTrue(stageJournal(job).isEmpty());
        }
        assertEquals(0,nativeApi.writes);
    }

    @Test void restStageLostCreateAcknowledgementDoesNotAllowRetryOrDeleteEvenAfterAbsence() {
        var job=job("RELEASE",frozenRevision,null); String path=firstMember(job);
        nativeApi.loseCreateReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->stage(job)).code);
        nativeApi.loseCreateReply=false;
        var row=stageJournal(job).getFirst();
        assertEquals("CREATING",row.get("state"));
        assertNull(row.get("applied_uid"));
        assertNull(row.get("rest_mcp_stage_create_version"));
        assertTrue(nativeApi.objects.containsKey(path));
        for(boolean present:List.of(true,false)){
            if(!present)nativeApi.objects.remove(path);
            assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->stage(job)).code);
            assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(job,()->{})).code);
        }
        assertEquals(1,nativeApi.writes);
    }

    @Test void restStageResumesAcknowledgedCreateAfterFailedReadWithoutSecondCreate() {
        var job=job("RELEASE",frozenRevision,null); String path=firstMember(job);
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->stage(job)).code);
        nativeApi.failReadAfterWrite=false;
        var row=stageJournal(job).getFirst();
        assertEquals("CREATING",row.get("state"));
        assertEquals(nativeApi.uid(nativeApi.objects.get(path)),row.get("applied_uid"));
        assertEquals("1",row.get("rest_mcp_stage_create_version"));
        stage(job);
        assertEquals(4,nativeApi.writes);
        assertEquals(1,nativeApi.stageWrites.stream().filter(("POST "+path)::equals).count());
    }

    @Test void restStageCompensationKeepsAnAdministratorRewriteEvenWhenSpecIsIdentical() {
        var job=job("RELEASE",frozenRevision,null); String path=firstMember(job);
        stage(job);
        var live=nativeApi.objects.get(path);
        nativeApi.request(path,"PUT",live); // Superadmin retains spec and UID but advances the version.
        assertEquals(nativeApi.digest(live),nativeApi.digest(nativeApi.objects.get(path)));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->stage(job)).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(job,()->{})).code);
        assertEquals(Set.of(path),nativeApi.objects.keySet());
        assertEquals(8,nativeApi.writes); // Four creates, one admin PUT, and only three confirmed cleanups.
    }

    @Test void restStageTransportRejectsActiveOrForeignWritesAndUnconditionalDeletion() {
        var job=job("RELEASE",frozenRevision,null);
        var prepared=stage(job); String path=nativeApi.wasm+prepared.router();
        var record=stageJournal(job).getLast(); String key=(String)record.get("step_key");
        var activation=nativeApi.copy(nativeApi.objects.get(path));
        var meta=nativeApi.map(activation.get("metadata"));
        meta.remove("uid"); meta.remove("resourceVersion");
        nativeApi.map(activation.get("spec")).put("matchRules",List.of(Map.of("config",Map.of("enable",true))));
        assertThrows(ApiException.class,()->nativeApi.connection.restMcpStagePath(key,path,"POST",encode(activation),f.cap));
        assertThrows(ApiException.class,()->nativeApi.connection.restMcpStagePath(key,path,"PUT",encode(activation),f.cap));
        assertThrows(ApiException.class,()->nativeApi.connection.restMcpStagePath(key,path,"DELETE",encode(Map.of("kind","DeleteOptions")),f.cap));
        assertThrows(ApiException.class,()->nativeApi.connection.restMcpStagePath(key,nativeApi.wasm+"key-auth.internal","GET",null,f.cap));
        assertThrows(ApiException.class,()->nativeApi.connection.scope(path,"DELETE"));
        var member=stageJournal(job).getFirst(); String memberPath=(String)member.get("resource_path");
        var publicRoute=nativeApi.copy(nativeApi.objects.get(memberPath));
        var memberMeta=nativeApi.map(publicRoute.get("metadata"));
        memberMeta.remove("uid"); memberMeta.remove("resourceVersion");
        nativeApi.map(memberMeta.get("annotations")).remove("higress.io/exact-match-header-x-envoy-internal-route");
        assertThrows(ApiException.class,()->nativeApi.connection.restMcpStagePath((String)member.get("step_key"),memberPath,"POST",encode(publicRoute),f.cap));
    }

    @Test void twoReleasesAndGrantRetainNativeOverlayWithoutAdoptingIt() {
        var first = job("RELEASE",null,null);apply(first,"one","baseline");finish(first);
        annotations().put("test/policy","native-only-value");
        var second = job("RELEASE",null,null);apply(second,"two","baseline");finish(second);
        var grant = job("GRANT",null,null);apply(grant,"two","baseline");finish(grant);
        var third = job("RELEASE",null,null);apply(third,"three","baseline");finish(third);
        assertEquals("native-only-value",annotations().get("test/policy"));
        assertEquals("three",annotations().get("test/revision"));
        assertEquals(List.of("其他网关路由设置"),nativeApi.routeIntentDifferences(f.cap,route,nativeApi.objects.get(route)));
        var inventory = new GatewayInventory(nativeApi.connection,f.catalog.access) {
            @Override List<Map<String,Object>> list(String request) {return request.endsWith("/ingresses")?List.of(nativeApi.objects.get(route)):List.of();}
        };
        var report = new GatewayConsistency(inventory,f.catalog,nativeApi).state(f.actor,f.cap);
        assertEquals("DRIFTED",report.get("state"));
        assertTrue(encode(report.get("resources")).contains("NATIVE_OVERRIDE"));
        assertFalse(encode(report.get("resources")).contains("native-only-value"));
        var encrypted = f.db.queryForObject("SELECT encrypted_market_intent FROM capability_native_step WHERE job_id=?",String.class,third.get("id"));
        assertNotNull(encrypted);
        assertFalse(encrypted.contains("test/policy"));
    }

    @Test void gatewayStateIdentifiesPublishedInterfaceOnlyForTheBoundIngressUid() {
        var release=job("RELEASE",frozenRevision,null);
        nativeApi.step(release,step,route,c->nativeApi.resource("networking.k8s.io/v1","Ingress",name,f.cap,
            Map.of("ingressClassName","higress-fixture"),Map.of()),false,()->{});
        finish(release);
        f.completePublication(frozenRevision);
        var inventory = new GatewayInventory(nativeApi.connection,f.catalog.access) {
            @Override List<Map<String,Object>> list(String request) {return request.endsWith("/ingresses")?List.of(nativeApi.objects.get(route)):List.of();}
        };
        var service=new GatewayConsistency(inventory,f.catalog,nativeApi);
        var state=service.state(f.actor,f.cap);
        assertEquals("higress-fixture",state.get("namespace"));
        assertFalse(GatewayInventory.map(state.get("activeRevision")).containsKey("snapshot_json"));
        var actual=GatewayInventory.map(((List<?>)state.get("routes")).getFirst());
        var planned=snapshot.interfaces().getFirst();
        assertEquals(Map.of("id",planned.interfaceId(),"key",planned.key(),"protocol",planned.protocol(),"publishedPath",planned.path()),
            actual.get("publicationInterface"));
        assertEquals("ROUTE_MANAGEMENT",actual.get("consoleLocation"));
        GatewayInventory.map(nativeApi.objects.get(route).get("metadata")).put("uid","replacement-with-copied-labels");
        var replaced=service.state(f.actor,f.cap);
        assertTrue(((List<?>)replaced.get("routes")).isEmpty());
        assertEquals("REPLACED",GatewayInventory.map(((List<?>)replaced.get("resources")).getFirst()).get("state"));
    }

    @Test void cancelPrewriteReleaseDoesNotProbeOrOverwriteAdministratorsChanges() {
        var first=job("RELEASE",frozenRevision,null);
        apply(first,"first","original");finish(first);
        f.completePublication(frozenRevision);
        annotations().put("test/policy","administrator");
        f.db.update("UPDATE capability SET health_state='UNKNOWN' WHERE id=?",f.cap);
        var next=f.catalog.createRevision(f.actor,f.cap,f.version(),"edit",f.inputs("/changed-"+f.cap));
        String nextId=f.revisionId(next);
        f.catalog.validateRevision(f.actor,f.cap,nextId,1);
        var op=f.catalog.release(f.actor,f.cap,nextId,f.version(),"republish",true,false);
        var id=op.get("operationId");
        f.db.update("UPDATE capability_job SET state='BLOCKED',error_code='NATIVE_SCOPE_CONFLICT' WHERE id=?",id);
        f.catalog.cancel(f.actor,id.toString(),f.version(),"cancel");
        int reads=nativeApi.reads,writes=nativeApi.writes;
        var worker=new CapabilityExecution(f.catalog,nativeApi);
        try { assertTrue(worker.runOne()); } finally { worker.close(); }
        assertEquals("CANCELLED",f.catalog.operation(f.actor,id.toString()).get("state"));
        assertEquals(frozenRevision,f.catalog.get(f.actor,f.cap).get("activeRevisionId"));
        assertEquals("UNKNOWN",f.db.queryForObject("SELECT health_state FROM capability WHERE id=?",String.class,f.cap));
        assertEquals("administrator",annotations().get("test/policy"));
        assertEquals(reads,nativeApi.reads);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void exactSharedAuthConflictIsDetectedBeforeAnyPreparationIntent() {
        installNativeAuth();
        var first=job("RELEASE",frozenRevision,null);
        nativeApi.auth(first,snapshot,false,()->{},"final-auth");
        finish(first);
        rules().set(0,rule(name,"administrator"));
        var next=job("RELEASE",frozenRevision,frozenRevision);
        int writes=nativeApi.writes;
        assertEquals("NATIVE_SCOPE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.execute(next,()->{})).code);
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,next.get("id")));
        assertEquals(writes,nativeApi.writes);
    }

    private void linkFixtureSource() {
        installNativeAuth();
        var entry=Map.<String,Object>of("name","native.example","type","dns","domain","old.example","port",443);
        var sources=new NativeServiceSources(nativeApi);
        NativeRegistryLink.observed(sources,"bridge-uid",entry).insert(f.catalog,f.up,"native.example",null,f.actor);
        var live=new LinkedHashMap<>(entry);live.put("domain","administrator.example");
        nativeApi.objects.put(nativeApi.bridge,nativeApi.copy(Map.of(
            "apiVersion","networking.higress.io/v1","kind","McpBridge",
            "metadata",Map.of("name","default","namespace","higress-fixture","uid","bridge-uid","resourceVersion","1"),
            "spec",Map.of("registries",List.of(live)))));
    }

    @Test void changedLinkedSourceBlocksBeforePreparationAndCanBeCancelled() {
        linkFixtureSource();
        var source=nativeApi.copy(nativeApi.objects.get(nativeApi.bridge));
        f.completePublication(frozenRevision);
        String id=job("RELEASE",frozenRevision,frozenRevision).get("id").toString();
        f.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",id,f.cap);
        var worker=new CapabilityExecution(f.catalog,nativeApi);
        try {
            assertTrue(worker.runOne());
            var result=f.catalog.operation(f.actor,id);
            assertEquals("BLOCKED",result.get("state"));
            assertEquals("UPSTREAM_SOURCE_CHANGED",result.get("errorCode"));
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
            f.catalog.cancel(f.actor,id,f.version(),"cancel-source-drift");
            assertTrue(worker.runOne());
            assertEquals("CANCELLED",f.catalog.operation(f.actor,id).get("state"));
            assertEquals(frozenRevision,f.catalog.get(f.actor,f.cap).get("activeRevisionId"));
            assertEquals(source,nativeApi.objects.get(nativeApi.bridge));
            assertEquals(0,nativeApi.writes);
        } finally { worker.close(); }
    }

    @Test void unverifiedExactRuleBlocksBeforeNativeWritesAndIsNotRetried() {
        f.completePublication(frozenRevision);
        var draft=f.catalog.createRevision(f.actor,f.cap,f.version(),"blocked-exact-draft",f.inputs("/exact-"+f.cap));
        String candidate=f.revisionId(draft);
        var value=GatewayInventory.map(ConsoleRouteOptions.decodeObject(f.db.queryForObject(
            "SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,candidate)));
        var entry=GatewayInventory.map(((List<?>)value.get("interfaces")).getFirst());
        entry.put("requestBlocking",Map.of("urlEquals",List.of("/fixture?exact=1"),"statusCode",451,"caseSensitive",true));
        f.db.update("UPDATE capability_revision SET snapshot_json=? WHERE id=?",encode(value),candidate);
        String id=job("RELEASE",candidate,frozenRevision).get("id").toString();
        f.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",id,f.cap);
        var worker=new CapabilityExecution(f.catalog,nativeApi);
        try {
            assertTrue(worker.runOne());
            var result=f.catalog.operation(f.actor,id);
            assertEquals("BLOCKED",result.get("state"));
            assertEquals("PREPARE",result.get("phase"));
            assertEquals(EntryProtectionNative.EXACT_RUNTIME_UNVERIFIED,result.get("errorCode"));
            assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id));
            f.db.update("UPDATE capability_job SET next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",id);
            assertFalse(worker.runOne());
            f.catalog.cancel(f.actor,id,f.version(),"cancel-unverified-exact-rule");
            assertTrue(worker.runOne());
            assertEquals("CANCELLED",f.catalog.operation(f.actor,id).get("state"));
            assertEquals(frozenRevision,f.catalog.get(f.actor,f.cap).get("activeRevisionId"));
            assertEquals(0,nativeApi.writes);
        } finally { worker.close(); }
    }

    @Test void sourceReadFailureRetriesInsteadOfBeingReportedAsDrift() {
        linkFixtureSource();
        nativeApi.sourceUnavailable=true;
        String id=job("RELEASE",frozenRevision,null).get("id").toString();
        var worker=new CapabilityExecution(f.catalog,nativeApi);
        try {
            assertTrue(worker.runOne());
            var result=f.catalog.operation(f.actor,id);
            assertEquals("RETRY_WAIT",result.get("state"));
            assertEquals("NATIVE_PERMISSION_DENIED",result.get("errorCode"));
            assertEquals(0,nativeApi.writes);
        } finally { worker.close(); }
    }

    @Test void cancelAfterNoOpPreparationRetainsAdministratorChangesEvenToJournaledObjects() {
        installNativeAuth();
        var first=job("RELEASE",frozenRevision,null);
        nativeApi.auth(first,snapshot,false,()->{},"final-auth");
        finish(first);
        f.completePublication(frozenRevision);
        var next=job("RELEASE",frozenRevision,frozenRevision);
        String id=next.get("id").toString();
        f.db.update("UPDATE capability SET active_operation_id=?,health_state='HEALTHY' WHERE id=?",id,f.cap);
        nativeApi.step(next,"prepare-boundary:clean",auth,c->c,true,()->{});
        rules().set(0,rule(name,"administrator"));
        assertEquals("NATIVE_SCOPE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.auth(next,snapshot,false,()->{},"probe-auth")).code);
        f.db.update("UPDATE capability_job SET state='BLOCKED',error_code='NATIVE_SCOPE_CONFLICT' WHERE id=?",id);
        f.catalog.cancel(f.actor,id,f.version(),"cancel-after-noop");
        int writes=nativeApi.writes,reads=nativeApi.reads;
        var worker=new CapabilityExecution(f.catalog,nativeApi);
        try { assertTrue(worker.runOne()); } finally { worker.close(); }
        assertEquals("CANCELLED",f.catalog.operation(f.actor,id).get("state"));
        assertEquals(frozenRevision,f.catalog.get(f.actor,f.cap).get("activeRevisionId"));
        assertEquals("UNKNOWN",f.catalog.get(f.actor,f.cap).get("healthState"));
        assertEquals(List.of(rule(name,"administrator")),rules());
        assertEquals("COMPENSATED",f.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,id));
        assertEquals(reads,nativeApi.reads);
        assertEquals(writes,nativeApi.writes);
        assertEquals(0,nativeApi.restoreProbes);
    }

    @Test void cancelAfterActualPreparationWriteCompensatesAndStillVerifiesOldGrants() {
        installNativeAuth();
        var first=job("RELEASE",frozenRevision,null);
        nativeApi.auth(first,snapshot,false,()->{},"final-auth");
        finish(first);
        var original=nativeApi.copy(nativeApi.objects.get(auth));
        var next=job("RELEASE",frozenRevision,frozenRevision);
        nativeApi.step(next,"probe-auth",auth,c->{
            nativeApi.map(c.get("spec")).put("matchRules",List.of(rule(name,"changed-by-market")));
            return c;
        },true,()->{});
        assertFalse(nativeApi.preparationHasNoNativeWrites(next));
        nativeApi.rollback(next,()->{});
        assertEquals(nativeApi.digest(original),nativeApi.digest(nativeApi.objects.get(auth)));
        assertEquals("COMPENSATED",f.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,next.get("id")));
        assertEquals(1,nativeApi.restoreProbes);
    }

    @Test void rollbackUsesTheRecreatedIdentityRatherThanAnInterveningNoOpIdentity() {
        installNativeAuth();
        var original=nativeApi.copy(nativeApi.objects.get(auth));
        var next=new LinkedHashMap<>(job("RELEASE",frozenRevision,frozenRevision));next.put("phase","PREPARE");
        nativeApi.step(next,"prepare-write",auth,c->{
            nativeApi.map(c.get("spec")).put("matchRules",List.of(rule(name,"temporary")));
            return c;
        },true,()->{});
        nativeApi.step(next,"prepare-noop",auth,c->c,true,()->{});
        nativeApi.step(next,"prepare-delete",auth,c->null,true,()->{});
        assertNull(nativeApi.objects.get(auth));
        nativeApi.rollback(next,()->{});
        assertEquals(nativeApi.digest(original),nativeApi.digest(nativeApi.objects.get(auth)));
        assertNotEquals(nativeApi.uid(original),nativeApi.uid(nativeApi.objects.get(auth)));
        assertEquals(3,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,next.get("id")));
        assertEquals(1,nativeApi.restoreProbes);
    }

    private static final String FORMATTER_NAME="platform-mcprest-fixture";
    private String formatterPath(){return nativeApi.wasm+FORMATTER_NAME;}
    private void writeFormatter(Map<String,Object> job,String revision){writeFormatter(job,revision,()->{});}
    private void writeFormatter(Map<String,Object> job,String revision,Runnable lease){
        nativeApi.step(job,"mcp-rest:formal:entry",formatterPath(),c->nativeApi.resource(
                "extensions.higress.io/v1alpha1","WasmPlugin",FORMATTER_NAME,f.cap,
                Map.of("fixtureRevision",revision),Map.of()),false,lease);
    }
    private void removeFormatter(Map<String,Object> job){
        nativeApi.step(job,"mcp-rest-remove:fixture",formatterPath(),c->null,false,()->{});
    }
    private void installFormatter(){var initial=job("RELEASE",null,null);writeFormatter(initial,"old");finish(initial);}

    private Interface cleanupInterface(){return snapshot.interfaces().getFirst();}
    private String cleanupFormatterPath(){return nativeApi.wasm+new McpRestNative(nativeApi).name(cleanupInterface(),"formal",Map.of());}
    private void installSharedFormatter(Map<String,Object> job,String revision){
        var mod=new McpRestNative(nativeApi);var iface=cleanupInterface();String plugin=mod.name(iface,"formal",job);
        nativeApi.step(job,"mcp-rest:formal:"+iface.key(),cleanupFormatterPath(),c->nativeApi.resource(
            "extensions.higress.io/v1alpha1","WasmPlugin",plugin,f.cap,
            Map.of("matchRules",List.of(Map.of("ingress",mod.formalRoutes(job,iface),"config",Map.of("fixtureRevision",revision)))),Map.of()),false,()->{});
    }
    private void cleanupFormatter(Map<String,Object> job){
        nativeApi.phase(job,"CLEANUP",()->{});
        new McpRestNative(nativeApi).dismountFormalPreview(job,cleanupInterface(),()->{});
    }
    private Map<String,Object> cleanupFormatterRule(){
        return nativeApi.map(((List<?>)nativeApi.map(nativeApi.objects.get(cleanupFormatterPath()).get("spec")).get("matchRules")).getFirst());
    }
    @Test void formatterCleanupRemovesOnlyPreviewAndReentryDoesNotWrite(){
        var first=job("RELEASE",null,null);
        installSharedFormatter(first,"initial");
        String uid=nativeApi.uid(nativeApi.objects.get(cleanupFormatterPath()));
        assertEquals(new McpRestNative(nativeApi).formalRoutes(first,cleanupInterface()),cleanupFormatterRule().get("ingress"));
        cleanupFormatter(first);
        assertEquals(nativeApi.formalNames(cleanupInterface()),cleanupFormatterRule().get("ingress"));
        assertEquals(Map.of("fixtureRevision","initial"),cleanupFormatterRule().get("config"));
        assertEquals(uid,nativeApi.uid(nativeApi.objects.get(cleanupFormatterPath())));
        int after=nativeApi.writes;
        cleanupFormatter(first);
        assertEquals(after,nativeApi.writes);
        nativeApi.rollback(first,()->{});
        assertNull(nativeApi.objects.get(cleanupFormatterPath()));
        assertEquals(after+1,nativeApi.writes);
        assertEquals(2,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,first.get("id")));
        nativeApi.rollback(first,()->{});
        assertEquals(after+1,nativeApi.writes);
    }
    @Test void formatterCleanupAndUpdateRestoreOriginalWithoutReinstallingIntermediate(){
        var first=job("RELEASE",null,null);installSharedFormatter(first,"original");cleanupFormatter(first);finish(first);
        var baseline=nativeApi.objects.get(cleanupFormatterPath());
        var update=job("RELEASE",null,null);installSharedFormatter(update,"updated");cleanupFormatter(update);
        int before=nativeApi.writes;
        nativeApi.rollback(update,()->{});
        assertEquals(before+1,nativeApi.writes);
        assertEquals(nativeApi.digest(baseline),nativeApi.digest(nativeApi.objects.get(cleanupFormatterPath())));
        assertEquals(nativeApi.uid(baseline),nativeApi.uid(nativeApi.objects.get(cleanupFormatterPath())));
    }
    @Test void formatterReverseReceiptResumesAfterReadbackFailsWithoutRewritingOrReinstallingPreview(){
        var first=job("RELEASE",null,null);installSharedFormatter(first,"original");cleanupFormatter(first);finish(first);
        var old=nativeApi.copy(nativeApi.objects.get(cleanupFormatterPath()));
        var update=job("RELEASE",null,null);installSharedFormatter(update,"updated");cleanupFormatter(update);
        int before=nativeApi.writes;
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        nativeApi.failReadAfterWrite=false;
        var receipt=formatterReverseReceipt(update);
        assertEquals("RESTORED",receipt.get("state"));
        assertEquals(nativeApi.uid(old),receipt.get("restored_uid"));
        assertEquals(Integer.toString(before+1),receipt.get("rest_formatter_restore_version"));
        assertNotEquals(receipt.get("rest_formatter_put_version"),receipt.get("rest_formatter_restore_version"));
        assertEquals(nativeApi.digest(old),nativeApi.digest(nativeApi.objects.get(cleanupFormatterPath())));
        nativeApi.rollback(update,()->{});
        assertEquals("COMPENSATED",formatterReverseReceipt(update).get("state"));
        assertEquals(2,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='COMPENSATED'",Integer.class,update.get("id")));
        assertEquals(nativeApi.digest(old),f.db.queryForObject("SELECT spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",String.class,f.cap,cleanupFormatterPath()));
        assertEquals(before+1,nativeApi.writes);
    }

    @Test void formatterReverseReceiptDoesNotAdoptAnAdministratorVersionAfterReply(){
        var first=job("RELEASE",null,null);installSharedFormatter(first,"original");cleanupFormatter(first);finish(first);
        var update=job("RELEASE",null,null);installSharedFormatter(update,"updated");cleanupFormatter(update);
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        nativeApi.failReadAfterWrite=false;
        nativeApi.map(nativeApi.objects.get(cleanupFormatterPath()).get("metadata")).put("resourceVersion","admin-after-reverse");
        int writes=nativeApi.writes;
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals("RESTORED",formatterReverseReceipt(update).get("state"));
        assertEquals("admin-after-reverse",nativeApi.map(nativeApi.objects.get(cleanupFormatterPath()).get("metadata")).get("resourceVersion"));
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterReverseReceiptLostResponseBlocksRetryEvenWhenBaselineIsLive(){
        installFormatter();
        var old=nativeApi.copy(nativeApi.objects.get(formatterPath()));
        var update=job("RELEASE",null,null);writeFormatter(update,"updated");
        nativeApi.losePutReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        nativeApi.losePutReply=false;
        int writes=nativeApi.writes;
        assertEquals("RESTORING",formatterStep(update).get("state"));
        assertNull(formatterStep(update).get("rest_formatter_restore_version"));
        assertEquals(nativeApi.digest(old),nativeApi.digest(nativeApi.objects.get(formatterPath())));
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterReverseReceiptWithoutCleanupAlsoSurvivesReadbackFailure(){
        installFormatter();
        var old=nativeApi.copy(nativeApi.objects.get(formatterPath()));
        var update=job("RELEASE",null,null);writeFormatter(update,"updated");
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        nativeApi.failReadAfterWrite=false;
        int writes=nativeApi.writes;
        assertEquals("RESTORED",formatterStep(update).get("state"));
        nativeApi.rollback(update,()->{});
        assertEquals("COMPENSATED",formatterStep(update).get("state"));
        assertEquals(Integer.toString(writes),formatterStep(update).get("rest_formatter_restore_version"));
        assertEquals(nativeApi.digest(old),nativeApi.digest(nativeApi.objects.get(formatterPath())));
        assertEquals(writes,nativeApi.writes);
    }

    private Map<String,Object> formatterReverseReceipt(Map<String,Object> job){
        return f.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND resource_path=? AND step_key LIKE 'mcp-rest:formal:%'",
            job.get("id"),cleanupFormatterPath());
    }

    @Test void formatterCleanupRejectsIdenticalPredecessorRewriteWithNewVersion(){
        var first=job("RELEASE",null,null);installSharedFormatter(first,"initial");
        nativeApi.map(nativeApi.objects.get(cleanupFormatterPath()).get("metadata")).put("resourceVersion","administrator-same-content");
        int before=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->cleanupFormatter(first)).code);
        assertEquals(before,nativeApi.writes);
    }
    @Test void formatterCleanupLostPutCannotBeAdoptedOrCompensated(){
        var first=job("RELEASE",null,null);installSharedFormatter(first,"initial");
        nativeApi.losePutReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->cleanupFormatter(first)).code);
        nativeApi.losePutReply=false;
        int before=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->cleanupFormatter(first)).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(first,()->{})).code);
        assertEquals(nativeApi.formalNames(cleanupInterface()),cleanupFormatterRule().get("ingress"));
        assertEquals(before,nativeApi.writes);
    }
    @Test void formatterCleanupCompensationRejectsAnAdministratorVersionAfterFinalWrite(){
        var first=job("RELEASE",null,null);installSharedFormatter(first,"initial");cleanupFormatter(first);
        nativeApi.map(nativeApi.objects.get(cleanupFormatterPath()).get("metadata")).put("resourceVersion","administrator-after-cleanup");
        int before=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->cleanupFormatter(first)).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(first,()->{})).code);
        assertEquals(before,nativeApi.writes);
    }

    @Test void formatterRollbackDoesNotRecreateAnAdministratorDeletion() {
        installFormatter();
        var update=job("RELEASE",null,null);writeFormatter(update,"new");
        nativeApi.objects.remove(formatterPath());
        int writes=nativeApi.writes;
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertNull(nativeApi.objects.get(formatterPath()));
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterRetryDoesNotAcceptAnAdministratorEditOrReplacement() {
        installFormatter();
        var update=job("RELEASE",null,null);writeFormatter(update,"new");
        var live=nativeApi.objects.get(formatterPath());
        int writes=nativeApi.writes;
        nativeApi.map(live.get("spec")).put("fixtureRevision","administrator");
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        nativeApi.map(live.get("spec")).put("fixtureRevision","new");
        nativeApi.map(live.get("metadata")).put("uid","administrator-created");
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals("administrator-created",nativeApi.uid(nativeApi.objects.get(formatterPath())));
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterLostPutReplyCannotBeAdoptedOrUndone() {
        installFormatter();
        var update=job("RELEASE",null,null);
        nativeApi.losePutReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        nativeApi.losePutReply=false;
        int writes=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals("new",nativeApi.map(nativeApi.objects.get(formatterPath()).get("spec")).get("fixtureRevision"));
        assertEquals(writes,nativeApi.writes);
        assertEquals("UPDATING",formatterStep(update).get("state"));
        assertNull(formatterStep(update).get("rest_formatter_put_version"));
    }

    @Test void formatterAdministratorChangeToExactTargetDoesNotBecomeOurWrite() {
        installFormatter();
        var update=job("RELEASE",null,null);
        nativeApi.beforePut=()->{
            var live=nativeApi.objects.get(formatterPath());
            nativeApi.map(live.get("spec")).put("fixtureRevision","new");
            nativeApi.map(live.get("metadata")).put("resourceVersion","admin-version");
        };
        int writes=nativeApi.writes;
        assertEquals("CAS",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        nativeApi.beforePut=()->{};
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterConfirmedPutCanResumeAfterReadbackFailureWithoutRewriting() {
        installFormatter();
        var baseline=nativeApi.copy(nativeApi.objects.get(formatterPath()));
        var update=job("RELEASE",null,null);
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        nativeApi.failReadAfterWrite=false;
        var receipt=formatterStep(update);
        assertEquals("UPDATED",receipt.get("state"));
        assertEquals(nativeApi.uid(baseline),receipt.get("applied_uid"));
        assertEquals(nativeApi.map(nativeApi.objects.get(formatterPath()).get("metadata")).get("resourceVersion"),
            receipt.get("rest_formatter_put_version"));
        int writes=nativeApi.writes;
        writeFormatter(update,"new");
        writeFormatter(update,"new");
        assertEquals("APPLIED",formatterStep(update).get("state"));
        assertEquals(writes,nativeApi.writes);
        nativeApi.rollback(update,()->{});
        assertEquals(nativeApi.digest(baseline),nativeApi.digest(nativeApi.objects.get(formatterPath())));
        assertEquals(nativeApi.uid(baseline),nativeApi.uid(nativeApi.objects.get(formatterPath())));
        assertEquals(writes+1,nativeApi.writes);
    }

    @Test void formatterMatchingUnboundOccupantIsNotAdopted() {
        installFormatter();
        f.db.update("DELETE FROM capability_native_binding WHERE capability_id=? AND resource_path=?",f.cap,formatterPath());
        var update=job("RELEASE",null,null);
        int writes=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"old")).code);
        assertEquals(writes,nativeApi.writes);
        assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,update.get("id")));
    }

    @Test void formatterSuccessfulHttpReplyWithWrongUidIsNotAReceipt() {
        installFormatter();
        var update=job("RELEASE",null,null);
        nativeApi.alterPutReply=reply->nativeApi.map(reply.get("metadata")).put("uid",42);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        int writes=nativeApi.writes;
        assertEquals("UPDATING",formatterStep(update).get("state"));
        assertNull(formatterStep(update).get("rest_formatter_put_version"));
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterLeaseLostAfterPutCannotPersistReceiptOrBinding() {
        installFormatter();
        var update=job("RELEASE",null,null);
        var baseline=nativeApi.digest(nativeApi.objects.get(formatterPath()));
        var writer=new NativeMutationLease(f.db,f.catalog.tx).acquire(update.get("id").toString());
        try {
            nativeApi.alterPutReply=reply->f.db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE id=1");
            assertEquals("NATIVE_WRITER_LEASE_LOST",assertThrows(ApiException.class,()->writeFormatter(update,"new",writer::renew)).code);
        } finally { writer.close(); }
        int writes=nativeApi.writes;
        assertEquals("UPDATING",formatterStep(update).get("state"));
        assertNull(formatterStep(update).get("rest_formatter_put_version"));
        assertEquals(baseline,f.db.queryForObject("SELECT spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",String.class,f.cap,formatterPath()));
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterConfirmedPutDoesNotClaimAnAdministratorReplacementOrIdenticalRewrite() {
        installFormatter();
        var update=job("RELEASE",null,null);
        writeFormatter(update,"new");
        int writes=nativeApi.writes;
        var live=nativeApi.objects.remove(formatterPath());
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        var metadata=nativeApi.map(live.get("metadata"));
        var uid=metadata.get("uid");
        metadata.put("uid","administrator-recreated");nativeApi.objects.put(formatterPath(),live);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        metadata.put("uid",uid);metadata.put("resourceVersion","administrator-rewrite");
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterMissingLegacyPutReceiptIsNotInferredFromReadback() {
        installFormatter();
        var update=job("RELEASE",null,null);
        writeFormatter(update,"new");
        f.db.update("UPDATE capability_native_step SET rest_formatter_put_version=NULL WHERE job_id=?",update.get("id"));
        int writes=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterLostCreateReplyDoesNotAdoptOrRecreateAnUnknownResource() {
        var update=job("RELEASE",null,null);
        nativeApi.loseCreateReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        nativeApi.loseCreateReply=false;
        int writes=nativeApi.writes;
        assertEquals("CREATING",formatterStep(update).get("state"));
        assertNull(formatterStep(update).get("applied_uid"));
        nativeApi.objects.remove(formatterPath());
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->writeFormatter(update,"new")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(update,()->{})).code);
        assertEquals(writes,nativeApi.writes);
    }

    private Map<String,Object> formatterStep(Map<String,Object> job){
        return f.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job.get("id"),"mcp-rest:formal:entry");
    }

    @Test void formatterLostDeleteReplyDoesNotTreatAbsenceAsPermissionToRecreate() {
        installFormatter();
        var removal=job("UNPUBLISH",null,null);
        nativeApi.loseDeleteReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->removeFormatter(removal)).code);
        nativeApi.loseDeleteReply=false;
        int writes=nativeApi.writes;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->removeFormatter(removal)).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(removal,()->{})).code);
        assertNull(nativeApi.objects.get(formatterPath()));
        assertEquals(writes,nativeApi.writes);
    }

    @Test void formatterConfirmedMarketDeleteCanResumeAndRestore() {
        installFormatter();
        var baseline=nativeApi.copy(nativeApi.objects.get(formatterPath()));
        var removal=job("UNPUBLISH",null,null);
        nativeApi.failReadAfterDelete=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->removeFormatter(removal)).code);
        nativeApi.failReadAfterDelete=false;
        int writes=nativeApi.writes;
        removeFormatter(removal);
        removeFormatter(removal);
        assertNull(nativeApi.objects.get(formatterPath()));
        assertEquals(writes,nativeApi.writes);
        nativeApi.rollback(removal,()->{});
        var restored=nativeApi.objects.get(formatterPath());
        assertEquals(nativeApi.digest(baseline),nativeApi.digest(restored));
        assertNotEquals(nativeApi.uid(baseline),nativeApi.uid(restored));
        assertEquals(writes+1,nativeApi.writes);
    }

    private void installNativeAuth(){
        nativeApi.objects.put(auth,nativeApi.copy(Map.of("metadata",Map.of("name","key-auth.internal","namespace","higress-fixture","uid","auth-uid","resourceVersion","0"),
                "spec",Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_CLOSE","defaultConfig",Map.of("consumers",List.of()),"matchRules",List.of()))));
    }

    @Test void expiredRollbackLeaseResumesRollbackBeforeDoingNativeWork() {
        String id=job("RELEASE",frozenRevision,frozenRevision).get("id").toString();
        f.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",id,f.cap);
        f.db.update("UPDATE capability_job SET state='ROLLING_BACK',lease_until=TIMESTAMPADD(SECOND,-5,CURRENT_TIMESTAMP(6)),phase='VERIFY' WHERE id=?",id);
        var adapter=new Native(nativeApi.connection) {
            @Override void rollback(Map<String,Object> row,Runnable lease) {
                assertEquals("ROLLING_BACK",f.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,id));
                lease.run();
            }
            @Override public void execute(Map<String,Object> row,Runnable lease) { fail("Cancellation must not resume publication"); }
        };
        var worker=new CapabilityExecution(f.catalog,adapter);
        try { assertTrue(worker.runOne()); } finally { worker.close(); }
        assertEquals("CANCELLED",f.catalog.operation(f.actor,id).get("state"));
    }

    @Test void sameFieldConflictAndRecreatedRouteDoNotWrite() {
        var first=job("RELEASE",null,null);apply(first,"one","baseline");finish(first);
        annotations().put("test/policy","operator");
        var second=job("RELEASE",null,null);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->apply(second,"two","market")).code);
        var removed = nativeApi.objects.remove(route);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->apply(second,"two","baseline")).code);
        nativeApi.map(removed.get("metadata")).put("uid","externally-recreated");nativeApi.objects.put(route,removed);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->apply(second,"two","baseline")).code);
        assertEquals(1,nativeApi.writes);
    }

    @Test void failedReleaseCompensatesWithoutUndoingIndependentNativeFields() {
        var first=job("RELEASE",null,null);apply(first,"one","baseline");finish(first);
        var second=job("RELEASE",null,null);apply(second,"two","next");
        annotations().put("test/native","keep");
        nativeApi.rollback(second,()->{});
        assertEquals(Map.of("test/revision","one","test/policy","baseline","test/native","keep"),annotations());
        assertEquals("COMPENSATED",f.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=?",String.class,second.get("id")));
    }

    @Test void compensationDoesNotRecreateARouteDeletedByTheGatewayAdministrator() {
        var first=job("RELEASE",null,null);apply(first,"one","baseline");finish(first);
        var second=job("RELEASE",null,null);apply(second,"two","next");
        nativeApi.objects.remove(route);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(second,()->{})).code);
        assertEquals(2,nativeApi.writes);
        assertNull(nativeApi.objects.get(route));
    }

    @Test void concurrentNativeEditBetweenReadAndWriteCannotBeLost() {
        var first=job("RELEASE",null,null);apply(first,"one","baseline");finish(first);
        var second=job("RELEASE",null,null);
        nativeApi.beforePut=()->{
            annotations().put("test/native", "raced");
            nativeApi.map(nativeApi.objects.get(route).get("metadata")).put("resourceVersion","raced-version");
        };
        assertEquals("CAS",assertThrows(ApiException.class,()->apply(second,"two","baseline")).code);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->apply(second,"two","baseline")).code);
        assertEquals("one",annotations().get("test/revision"));
        assertEquals("raced",annotations().get("test/native"));
        assertEquals(1,nativeApi.writes);
    }

    @Test void lostCreateAcknowledgementCannotClaimOrDeleteAnUnconfirmedRoute() {
        var first=job("RELEASE",null,null);nativeApi.loseCreateReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->apply(first,"one","baseline")).code);
        assertEquals("NATIVE_CREATE_UNCONFIRMED",assertThrows(ApiException.class,()->apply(first,"one","baseline")).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(first,()->{})).code);
        assertEquals(1,nativeApi.writes);
        assertNotNull(nativeApi.objects.get(route));
    }

    @Test void lostExactPluginCreateAcknowledgementCannotClaimOrDeleteThePlugin() {
        var first=job("RELEASE",null,null); nativeApi.loseCreateReply=true;
        String name="platform-request-target-block-fixture",path=nativeApi.wasm+name;
        Runnable apply=()->nativeApi.step(first,"request-target-block:fixture",path,c->nativeApi.resource(
            "extensions.higress.io/v1alpha1","WasmPlugin",name,(String)first.get("capability_id"),
            Map.of("defaultConfigDisable",true),Map.of()),false,()->{});
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,apply::run).code);
        assertEquals("NATIVE_CREATE_UNCONFIRMED",assertThrows(ApiException.class,apply::run).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(first,()->{})).code);
        assertEquals(1,nativeApi.writes);
        assertNotNull(nativeApi.objects.get(path));
    }

    private LegacyMcpIngress.Route legacy(String revision) {return legacyRoutes(revision).formal();}

    private LegacyMcpIngress.Routes legacyRoutes(String revision) {
        var mount=LegacyMcpRoute.forPublication("legacy-journey","/events/sse","/sse");
        var plan=new LegacyMcpPublication.Plan(mount,new LegacyMcpPublication.NativeSuffix("fixture-config", "/sse"));
        return new LegacyMcpIngress(nativeApi.connection).routes(plan,
            new LegacyMcpIngress.Target("fixture.dns:8080","fixture.invalid",false),f.cap,revision,
            "platform-probe-legacy-journey");
    }

    private Set<GatewayInventory.VerifiedIngress> legacyList(LegacyMcpIngress.Route route) {
        return legacyList(route,nativeApi.objects.values());
    }

    private Set<GatewayInventory.VerifiedIngress> legacyList(LegacyMcpIngress.Route route,Collection<Map<String,Object>> fixture) {
        var bindings=new HashMap<String,LegacyMcpIngress.Binding>();
        for(var row:f.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",
                f.cap,nativeApi.ingress+route.name())) {
            bindings.put(route.name(),new LegacyMcpIngress.Binding((String)row.get("resource_uid"),(String)row.get("spec_digest")));
        }
        return legacyInventory(fixture).ensureLegacyPathsAvailable(f.cap,new Snapshot(List.of()),List.of(route),bindings,nativeApi::digest);
    }

    private GatewayInventory legacyInventory(Collection<Map<String,Object>> fixture) {
        return new GatewayInventory(nativeApi.connection,f.catalog.access) {
            @Override Map<String,Object> get(String path,boolean allowMissing) {
                assertEquals(nativeApi.ingress.replaceFirst("/$",""),path);
                assertFalse(allowMissing);
                return Map.of("apiVersion","networking.k8s.io/v1","kind","IngressList","metadata",Map.of(),
                    "items",fixture.stream().map(nativeApi::copy).toList());
            }
        };
    }

    @Test void legacyWriteUsesTheWholeListObservationAndCasWithoutMergingNativeEdits() {
        var first=job("RELEASE",null,null);var one=legacy("one");
        nativeApi.legacyIngressStep(first,"publish",one,false,legacyList(one),()->{});finish(first);
        String path=nativeApi.ingress+one.name();
        var two=legacy("two");var second=job("RELEASE",null,null);
        var observed=legacyList(two);assertEquals(1,observed.size());
        var live=nativeApi.objects.get(path);var metadata=nativeApi.map(live.get("metadata"));
        metadata.put("resourceVersion","changed-after-list");
        assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            second,"publish",two,false,observed,()->{})).code);
        assertEquals(1,nativeApi.writes);
        var fresh=legacyList(two);
        nativeApi.beforePut=()->metadata.put("resourceVersion","changed-after-get");
        assertEquals("CAS",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            second,"publish",two,false,fresh,()->{})).code);
        assertEquals(1,nativeApi.writes);
        nativeApi.beforePut=()->{};
        nativeApi.legacyIngressStep(second,"publish",two,false,legacyList(two),()->{});
        assertEquals(2,nativeApi.writes);
        assertEquals(nativeApi.uid(live),nativeApi.uid(nativeApi.objects.get(path)));
        nativeApi.rollback(second,()->{});
        assertEquals(nativeApi.digest(one.resource()),nativeApi.digest(nativeApi.objects.get(path)));
        assertEquals(3,nativeApi.writes);
    }

    @Test void legacyUnknownCreateCannotBeAdoptedOrCompensated() {
        var job=job("RELEASE",null,null);var route=legacy("one");
        String path=nativeApi.ingress+route.name();
        nativeApi.loseCreateReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",route,false,legacyList(route),()->{})).code);
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->legacyList(route)).code);
        assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",route,false,Set.of(),()->{})).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(job,()->{})).code);
        assertEquals(1,nativeApi.writes);
        assertNotNull(nativeApi.objects.get(path));
    }

    @Test void legacyAmbiguousCreateCannotBeRepeatedEvenIfAdministratorRemovedTheRoute() {
        var job=job("RELEASE",null,null);var route=legacy("one");
        String path=nativeApi.ingress+route.name();
        nativeApi.loseCreateReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",route,false,legacyList(route),()->{})).code);
        nativeApi.objects.remove(path);nativeApi.loseCreateReply=false;
        assertEquals("LEGACY_MCP_CREATE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",route,false,legacyList(route),()->{})).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(job,()->{})).code);
        assertEquals(1,nativeApi.writes);assertFalse(nativeApi.objects.containsKey(path));
    }

    @Test void legacyConfirmedCreateMissingBeforeReadbackCannotBeRecreated() {
        var job=job("RELEASE",null,null);var route=legacy("one");
        nativeApi.removeAfterCreate=true;
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",route,false,legacyList(route),()->{})).code);
        nativeApi.removeAfterCreate=false;
        assertEquals("LEGACY_MCP_CREATE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",route,false,legacyList(route),()->{})).code);
        assertEquals(1,nativeApi.writes);
        assertFalse(nativeApi.objects.containsKey(nativeApi.ingress+route.name()));
    }

    @Test void knownCreateAndSameUidPutReadbacksCanResumeOnlyAfterTheFullPrefixInventory() {
        var first=job("RELEASE",frozenRevision,null);var one=legacy("one");
        var pending=new CapabilityNativeAdapter.LegacyStageMount("publish",one,false);
        var inventory=legacyInventory(nativeApi.objects.values());
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            first,"publish",one,false,legacyList(one),()->{})).code);
        var child=nativeApi.copy(Map.of("metadata",Map.of("name","administrator-child"),"spec",Map.of("rules",List.of(
            Map.of("http",Map.of("paths",List.of(Map.of("path",one.mount().publicPrefix()+"/messages","pathType","Exact"))))))));
        nativeApi.objects.put(nativeApi.ingress+"administrator-child",child);
        assertEquals("EXISTING_GATEWAY_ROUTE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.observeLegacyMutationStage(
            inventory,first,pending,List.of(),()->{})).code);
        nativeApi.objects.remove(nativeApi.ingress+"administrator-child");nativeApi.failReadAfterWrite=false;
        nativeApi.legacyIngressStep(first,"publish",one,false,nativeApi.observeLegacyMutationStage(inventory,first,pending,List.of(),()->{}),()->{});
        finish(first);assertEquals(1,nativeApi.writes);
        var next=job("RELEASE",frozenRevision,null);var two=legacy("two");
        var update=new CapabilityNativeAdapter.LegacyStageMount("publish",two,false);
        nativeApi.failReadAfterWrite=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            next,"publish",two,false,legacyList(two),()->{})).code);
        nativeApi.failReadAfterWrite=false;
        nativeApi.legacyIngressStep(next,"publish",two,false,nativeApi.observeLegacyMutationStage(inventory,next,update,List.of(),()->{}),()->{});
        assertEquals(2,nativeApi.writes);
    }

    @Test void legacyRetirementNeedsConfirmedConditionalDeleteBeforeAbsenceCanResume() {
        var job=job("RELEASE",frozenRevision,null);var route=legacy("one");String path=nativeApi.ingress+route.name();
        nativeApi.legacyIngressStep(job,"publish",route,false,legacyList(route),()->{});
        nativeApi.failReadAfterDelete=true;
        var observed=legacyList(route);
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"retire",route,true,observed,()->{})).code);
        assertEquals("DELETED",f.db.queryForObject("SELECT state FROM capability_native_step WHERE job_id=? AND step_key=?",
            String.class,job.get("id"),LegacyMcpIngress.JOURNAL_PREFIX+"retire:"+route.name()));
        // The original persisted binding is still live until the success readback. The receipt admits only absence.
        var inventory=legacyInventory(nativeApi.objects.values());
        var pending=new CapabilityNativeAdapter.LegacyStageMount("retire",route,true);
        var fresh=nativeApi.observeLegacyMutationStage(inventory,job,pending,List.of(),()->{});
        assertTrue(fresh.isEmpty());
        nativeApi.legacyIngressStep(job,"retire",route,true,fresh,()->{});
        nativeApi.verifyLegacyPublicationStage(legacyInventory(nativeApi.objects.values()),job,
            List.of(new CapabilityNativeAdapter.LegacyStageMount("retire",route,true)),()->{});
        assertEquals(2,nativeApi.writes);assertFalse(nativeApi.objects.containsKey(path));
    }

    @Test void legacyRetirementDoesNotTreatLostDeleteResponseAsProofOfMarketDeletion() {
        var job=job("RELEASE",frozenRevision,null);var route=legacy("one");
        nativeApi.legacyIngressStep(job,"publish",route,false,legacyList(route),()->{});
        nativeApi.loseDeleteReply=true;
        assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"retire",route,true,legacyList(route),()->{})).code);
        assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"retire",route,true,Set.of(),()->{})).code);
        assertEquals(2,nativeApi.writes);
    }

    @Test void legacyCompensationNeverRecreatesMissingOrReplacesARebuiltMount() {
        var first=job("RELEASE",null,null);var one=legacy("one");
        nativeApi.legacyIngressStep(first,"publish",one,false,legacyList(one),()->{});finish(first);
        var two=legacy("two");var second=job("RELEASE",null,null);
        nativeApi.legacyIngressStep(second,"publish",two,false,legacyList(two),()->{});
        String path=nativeApi.ingress+two.name();
        var vanished=nativeApi.objects.remove(path);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(second,()->{})).code);
        assertNull(nativeApi.objects.get(path));
        nativeApi.map(vanished.get("metadata")).put("uid","replacement-uid");
        nativeApi.objects.put(path,vanished);
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->legacyList(two)).code);
        assertEquals("ROLLBACK_NATIVE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.rollback(second,()->{})).code);
        assertEquals("replacement-uid",nativeApi.uid(nativeApi.objects.get(path)));
        assertEquals(2,nativeApi.writes);
    }

    @Test void legacyAppliedRetryRereadsAndRejectsNewIntentOrAChangedObservation() {
        var job=job("RELEASE",frozenRevision,null);var one=legacy("one");
        nativeApi.legacyIngressStep(job,"publish",one,false,legacyList(one),()->{});
        var observed=legacyList(one);
        nativeApi.legacyIngressStep(job,"publish",one,false,observed,()->{});
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",legacy("different-revision"),false,observed,()->{})).code);
        var live=nativeApi.objects.get(nativeApi.ingress+one.name());
        nativeApi.map(live.get("metadata")).put("resourceVersion","later");
        assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",one,false,observed,()->{})).code);
        var fresh=legacyList(one);
        nativeApi.map(nativeApi.map(live.get("metadata")).get("annotations")).put("test/admin","changed");
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->nativeApi.legacyIngressStep(
            job,"publish",one,false,fresh,()->{})).code);
        assertEquals(1,nativeApi.writes);
    }

    @Test void legacyStageChecksBothMountsTogetherIncludingTheRetiredMount() {
        var job=job("RELEASE",frozenRevision,null);var routes=legacyRoutes("one");
        var formal=routes.formal();var preview=routes.preview();
        nativeApi.legacyIngressStep(job,"prepare",preview,false,legacyList(preview),()->{});
        nativeApi.legacyIngressStep(job,"publish",formal,false,legacyList(formal),()->{});
        var completed=List.of(new CapabilityNativeAdapter.LegacyStageMount("publish",formal,false),
            new CapabilityNativeAdapter.LegacyStageMount("retire",preview,true));
        var inventory=legacyInventory(nativeApi.objects.values());
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->nativeApi.verifyLegacyPublicationStage(
            inventory,job,completed,()->{})).code);
        nativeApi.legacyIngressStep(job,"retire",preview,true,legacyList(preview),()->{});
        nativeApi.verifyLegacyPublicationStage(inventory,job,completed,()->{});
        var child=nativeApi.copy(Map.of("metadata",Map.of("name","administrator-child"),"spec",Map.of("rules",List.of(
            Map.of("http",Map.of("paths",List.of(Map.of("path",preview.mount().publicPrefix()+"/messages","pathType","Exact"))))))));
        nativeApi.objects.put(nativeApi.ingress+"administrator-child",child);
        assertEquals("EXISTING_GATEWAY_ROUTE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.verifyLegacyPublicationStage(
            inventory,job,completed,()->{})).code);
        assertEquals(3,nativeApi.writes);
    }

    @Test void committedLegacyNameCanOnlyBeReadWithTheCorrespondingSucceededJournalIdentity() {
        var job=job("RELEASE",frozenRevision,null);var formal=legacy("one");
        nativeApi.legacyIngressStep(job,"publish",formal,false,legacyList(formal),()->{});
        String path=nativeApi.ingress+formal.name();
        var next=job("UNPUBLISH",frozenRevision,null);
        int reads=nativeApi.reads;
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->nativeApi.verifyCommittedBindings(next)).code);
        assertEquals(reads,nativeApi.reads);
        finish(job);
        nativeApi.verifyCommittedBindings(next);
        assertEquals(reads+1,nativeApi.reads);
        nativeApi.map(nativeApi.objects.get(path).get("metadata")).put("uid","rebuilt-uid");
        assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->nativeApi.verifyCommittedBindings(next)).code);
        assertEquals(1,nativeApi.writes);
    }

    @Test void authUsesCommittedScopeAcrossGuideGrantRevokeUnpublishAndFailedJob() {
        nativeApi.objects.put(auth,nativeApi.copy(Map.of("metadata",Map.of("name","key-auth.internal","namespace","higress-fixture","uid","auth-uid","resourceVersion","0"),
                "spec",Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_CLOSE","defaultConfig",Map.of("consumers",List.of()),"matchRules",List.of(rule("external","original"))))));
        var first=job("RELEASE","r1",null);nativeApi.auth(first,snapshot,false,()->{},"final-auth");finish(first);
        var guide=job("RELEASE","r2","r1");finish(guide); // This fast path intentionally has no key-auth journal entry.
        rules().set(0,rule("external","changed"));
        var grant=job("GRANT","r2","r2");nativeApi.auth(grant,snapshot,false,()->{},"final-auth");finish(grant);
        var revoke=job("REVOKE","r2","r2");nativeApi.auth(revoke,snapshot,false,()->{},"final-auth");finish(revoke);
        assertEquals(rule("external","changed"),rules().getFirst());
        var failed=job("UNPUBLISH","r2",null);nativeApi.auth(failed,snapshot,false,()->{},"offline-auth");nativeApi.rollback(failed,()->{});
        var offline=job("UNPUBLISH","r2","r2");nativeApi.auth(offline,snapshot,false,()->{},"offline-auth");finish(offline);
        assertEquals(List.of(rule("external","changed")),rules());
        var reRelease=job("RELEASE","r3",null);nativeApi.auth(reRelease,snapshot,false,()->{},"final-auth");finish(reRelease);
        rules().set(1,rule(name,"operator"));
        int writes=nativeApi.writes;
        var conflicting=job("RELEASE","r4","r3");
        assertEquals("NATIVE_SCOPE_CONFLICT",assertThrows(ApiException.class,()->nativeApi.auth(conflicting,snapshot,false,()->{},"final-auth")).code);
        assertEquals(writes,nativeApi.writes);
    }

    @Test void sharedLookupRequiresCommittedRouteAndRuleIdentityAndDoesNotExposeRules() {
        var previous=f.db.queryForList("SELECT target_digest FROM capability_native_target WHERE id=1");
        f.db.update("INSERT INTO capability_native_target(id,target_digest) VALUES(1,?) ON DUPLICATE KEY UPDATE target_digest=VALUES(target_digest)",nativeApi.connection.targetDigest());
        try {
            String rev=frozenRevision;
            var controller=new GatewayPublicationLookup(new GatewayInventory(nativeApi.connection,f.catalog.access),nativeApi,f.catalog);
            var admin=new org.springframework.security.authentication.TestingAuthenticationToken(f.actor, "");
            var user=new org.springframework.security.authentication.TestingAuthenticationToken("market-only-user", "");
            assertEquals(403, assertThrows(ApiException.class,()->controller.lookup(user,"WasmPlugin","key-auth.internal",name)).status);
            var first=job("RELEASE",rev,null);
            apply(first,"one","baseline");
            var metadata=Map.of("name","key-auth.internal","namespace",nativeApi.connection.namespace,"uid","auth-uid","resourceVersion","0");
            nativeApi.objects.put(auth,nativeApi.copy(Map.of("metadata",metadata,"spec",Map.of("phase","AUTHN","priority",310,
                    "failStrategy","FAIL_CLOSE","defaultConfig",Map.of("consumers",List.of()),"matchRules",List.of(rule("external","outside-secret"))))));
            nativeApi.auth(first,snapshot,false,()->{},"final-auth");
            f.completePublication(rev);
            assertEquals("UNLINKED",sharedLookup(controller,admin,name).get("state")); // In-flight journal is not provenance.
            finish(first);
            assertEquals("SCOPE_REQUIRED",sharedLookup(controller,admin,null).get("state"));
            assertEquals("UNLINKED",sharedLookup(controller,admin,"external").get("state"));
            rules().set(0,rule("external","updated-outside-secret"));
            var linked=sharedLookup(controller,admin,name);
            assertEquals("IN_SYNC",linked.get("state"));
            assertEquals(f.cap,linked.get("capabilityId"));
            assertEquals("entry",linked.get("interfaceKey"));
            assertFalse(encode(linked).contains("secret"));
            assertFalse(encode(linked).contains("platform-deny-ungranted"));
            rules().set(1,rule(name,"native-change-secret"));
            assertEquals("CHANGED",sharedLookup(controller,admin,name).get("state"));
            rules().set(1,Map.of("ingress",List.of(name,"external"),"config",Map.of()));
            assertEquals("SCOPE_AMBIGUOUS",sharedLookup(controller,admin,name).get("state"));
            nativeApi.map(nativeApi.objects.get(auth).get("metadata")).put("uid","next-plugin-uid");
            assertEquals("REPLACED",sharedLookup(controller,admin,name).get("state"));
            nativeApi.map(nativeApi.objects.get(route).get("metadata")).put("uid","next-route-uid");
            var replaced=sharedLookup(controller,admin,name);
            assertEquals("SCOPE_ROUTE_REPLACED",replaced.get("state"));
            assertFalse(replaced.containsKey("capabilityId"));
        } finally {
            if(previous.isEmpty())f.db.update("DELETE FROM capability_native_target WHERE id=1");
            else f.db.update("UPDATE capability_native_target SET target_digest=? WHERE id=1",previous.getFirst().get("target_digest"));
        }
    }

    @Test void exclusiveLookupNeedsVerifiedTargetAndUidEvenForExistingName() {
        var previous=f.db.queryForList("SELECT target_digest FROM capability_native_target WHERE id=1");
        var controller=new GatewayPublicationLookup(new GatewayInventory(nativeApi.connection,f.catalog.access),nativeApi,f.catalog);
        var admin=new org.springframework.security.authentication.TestingAuthenticationToken(f.actor, "");
        java.util.function.Supplier<Map<String,Object>> lookup=()->nativeApi.map(nativeApi.map(
            controller.lookup(admin,"Ingress",name,null).getBody()).get("data"));
        try {
            var first=job("RELEASE",frozenRevision,null);apply(first,"one","baseline");finish(first);
            f.completePublication(frozenRevision);
            f.db.update("DELETE FROM capability_native_target WHERE id=1");
            int reads=nativeApi.reads;
            var unverified=lookup.get();
            assertEquals("UNLINKED",unverified.get("state"));
            assertFalse(unverified.containsKey("capabilityId"));
            f.db.update("INSERT INTO capability_native_target(id,target_digest) VALUES(1,?)","0".repeat(64));
            assertEquals("NATIVE_TARGET_CONFLICT",assertThrows(ApiException.class,lookup::get).code);
            assertEquals(reads,nativeApi.reads);
            f.db.update("UPDATE capability_native_target SET target_digest=? WHERE id=1",nativeApi.connection.targetDigest());
            assertEquals("IN_SYNC",lookup.get().get("state"));
            assertEquals(f.cap,lookup.get().get("capabilityId"));
            // The reserved task and the committed resource describe different things.
            var pending=job("RELEASE",frozenRevision,frozenRevision);String pendingId=(String)pending.get("id");
            f.db.update("UPDATE capability SET active_operation_id=? WHERE id=?",pendingId,f.cap);
            assertEquals("PUBLISHING",lookup.get().get("state"));
            f.db.update("UPDATE capability_job SET state='BLOCKED',error_code=? WHERE id=?",EntryProtectionNative.EXACT_RUNTIME_UNVERIFIED,pendingId);
            var blocked=lookup.get();
            assertEquals("IN_SYNC",blocked.get("state"));
            assertEquals(frozenRevision,blocked.get("activeRevisionId"));
            assertEquals(Map.of("state","BLOCKED","phase","PREPARE","errorCode",EntryProtectionNative.EXACT_RUNTIME_UNVERIFIED),blocked.get("pendingPublication"));
            annotations().put("test/native","super-admin-edit");
            assertEquals("CHANGED",lookup.get().get("state"));
            var original=nativeApi.objects.remove(route);
            assertEquals("MISSING",lookup.get().get("state"));
            assertEquals(frozenRevision,lookup.get().get("activeRevisionId"));
            nativeApi.map(original.get("metadata")).put("uid","same-name-but-new-uid");
            nativeApi.objects.put(route,original);
            var replacement=lookup.get();
            assertEquals("REPLACED",replacement.get("state"));
            assertFalse(replacement.containsKey("capabilityId"));
            assertFalse(replacement.containsKey("activeRevisionId"));
            assertFalse(replacement.containsKey("pendingPublication"));
        } finally {
            f.db.update("DELETE FROM capability_native_target WHERE id=1");
            if(!previous.isEmpty())f.db.update("INSERT INTO capability_native_target(id,target_digest) VALUES(1,?)",previous.getFirst().get("target_digest"));
        }
    }

    @Test void globalEditorUsesOnlyTheNamedMachineResourceAndRejectsConcurrentNativeEdit() {
        var connection=nativeApi.connection;
        var inventory=new GatewayInventory(connection,f.catalog.access);
        var ops=new GatewayConsoleOperations(null,inventory,f.catalog,nativeApi.hashing,nativeApi);
        var editor=new ConsoleSystemConfiguration(ops);
        String target=connection.systemConfig();
        var metadata=Map.of("name","higress-config","namespace",connection.namespace,"uid","config-uid","resourceVersion","1",
            "annotations",Map.of("kubectl.kubernetes.io/last-applied-configuration","embedded-fixture-value"));
        var yaml=Map.of("higress","downstream: {connectionBufferLimits: 32768}\nprovider: {apiKey: fixture-raw-value}\n",
            "meshNetworks","# preserve administrator's formatting\nnetworks: {}\n");
        var raw=nativeApi.copy(Map.of("apiVersion","v1","kind","ConfigMap","metadata",metadata,"data",yaml));
        nativeApi.objects.put(target,raw);
        var view=editor.read(f.actor);
        assertFalse(encode(view).contains("fixture-raw-value"));
        assertFalse(encode(view).contains("embedded-fixture-value"));
        var edit=nativeApi.map(view.get("editableConfiguration"));
        var downstream=nativeApi.map(nativeApi.map(nativeApi.map(edit.get("data")).get("higress")).get("downstream"));
        downstream.put("connectionBufferLimits",65536);
        var expected=view.get("configurationVersion").toString();
        nativeApi.beforePut=()->nativeApi.map(raw.get("metadata")).put("resourceVersion","2");
        assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->editor.write(f.actor,expected,"raced",edit)).code);
        assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->editor.write(f.actor,expected,"raced",edit)).code);
        assertEquals(0,nativeApi.writes);
        nativeApi.beforePut=()->{};
        var fresh=editor.read(f.actor).get("configurationVersion").toString();
        assertEquals("SUCCEEDED",editor.write(f.actor,fresh,"fresh",edit).get("state"));
        var finalData=nativeApi.map(nativeApi.objects.get(target).get("data"));
        assertEquals(yaml.get("meshNetworks"),finalData.get("meshNetworks"));
        assertTrue(finalData.get("higress").toString().contains("fixture-raw-value"));
        assertEquals(1,nativeApi.writes);
        connection.scope(target,"GET");connection.scope(target,"PUT");
        assertThrows(ApiException.class,()->connection.scope(target,"DELETE"));
        assertThrows(ApiException.class,()->connection.scope(target+"-other","PUT"));
        assertThrows(ApiException.class,()->connection.validateWrite(target,"PUT",encode(Map.of("apiVersion","v1","kind","ConfigMap",
            "metadata",Map.of("namespace",connection.namespace,"name","higress-config")))));
    }

    private Map<String,Object> sharedLookup(GatewayPublicationLookup controller,org.springframework.security.core.Authentication actor,String route){
        return nativeApi.map(nativeApi.map(controller.lookup(actor,"WasmPlugin","key-auth.internal",route).getBody()).get("data"));
    }

    @SuppressWarnings("unchecked") private List<Object> rules(){return (List<Object>)nativeApi.map(nativeApi.objects.get(auth).get("spec")).get("matchRules");}
    private static Map<String,Object> rule(String name,String allow){return Map.of("ingress",List.of(name),"config",Map.of("allow",List.of(allow)));}

    class Native extends CapabilityNativeAdapter {
        java.util.function.Function<String,java.net.http.HttpResponse<Void>> retirementProbe=url->{throw new AssertionError("Unexpected withdrawal probe");};
        final Map<String,Map<String,Object>> objects = new HashMap<>();
        final List<String> stageWrites = new ArrayList<>();
        int writes, reads, restoreProbes;
        boolean loseCreateReply,sourceUnavailable,removeAfterCreate,failReadAfterDelete,loseDeleteReply,failReadAfterWrite,losePutReply;
        boolean omitEmptyWasmAnnotations;
        String failNextGet;
        Runnable beforePut=()->{},afterStageCreate=()->{};
        java.util.function.Consumer<Map<String,Object>> alterPutReply=reply->{};
        Native(NativeGatewayConnection connection){super(f.catalog,new NativeCaptureConfiguration(false,""),connection);}
        @Override void verifyRestoredGrants(Map<String,Object> job,List<String> replicas,Runnable lease){restoreProbes++;super.verifyRestoredGrants(job,replicas,lease);}
        @Override void bindTarget() {} // No network or real cluster for any test.
        @Override Map<String,Object> journalRequest(boolean legacy,String path,String method,Object body,String cap){
            return request(legacy?connection.legacyIngressPath(path,method,body==null?null:encode(body),cap):path,method,body);
        }
        java.util.function.Consumer<String> afterStageDelete=path->{};
        @Override Map<String,Object> restMcpStageRequest(String key,String path,String method,Object body,String cap){
            var validated=connection.restMcpStagePath(key,path,method,body==null?null:encode(body),cap);
            if(!"GET".equals(method))stageWrites.add(method+" "+path);
            var reply=request(validated,method,body);
            if("POST".equals(method))afterStageCreate.run();
            if("DELETE".equals(method))afterStageDelete.accept(path);
            return reply;
        }
        @Override Map<String,Object> restMcpStablePluginPut(String path,Map<String,Object> body,String cap){
            return request(connection.restMcpStablePluginPath(path,encode(body),cap),"PUT",body);
        }
        @Override Map<String,Object> restMcpStableRouterEnable(String path,Map<String,Object> body,String cap){
            return request(connection.restMcpStableRouterEnablePath(path,encode(body),cap),"PUT",body);
        }
        final List<String> stableFilterWrites=new ArrayList<>();
        @Override Map<String,Object> readRestMcpStableFilter(RestMcpStableFilter filter){
            assertTrue(filter.uses(connection));
            return request(filter.path,"GET",null);
        }
        java.util.function.Consumer<String> afterPrivateFilterDelete=path->{};
        @Override void deleteRestMcpStableFilter(RestMcpStableFilter filter,RestMcpStableNativeObjects.Identity existing){
            assertTrue(filter.uses(connection));
            request(filter.path,"DELETE",RestMcpPrivateCleanup.deleteOptions(existing));
            afterPrivateFilterDelete.accept(filter.path);
        }
        @Override Map<String,Object> writeRestMcpStableFilter(RestMcpStableFilter filter,boolean retiring,RestMcpStableNativeObjects.Identity existing){
            assertTrue(filter.uses(connection));
            stableFilterWrites.add(filter.name);
            return request(filter.path,"PUT",filter.write(retiring,existing));
        }
        @Override Map<String,Object> readRestMcpStable(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource r){
            assertTrue(objects.uses(connection));
            return request(objects.path(r),"GET",null);
        }
        @Override Map<String,Object> writeRestMcpStable(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource r,RestMcpStableNativeObjects.Identity existing){
            assertTrue(objects.uses(connection));
            var write=objects.write(r,existing);
            return request(write.path(),write.method(),write.body());
        }
        @Override Map<String,Object> restoreRestMcpStableEntry(RestMcpStableNativeObjects objects,String previousJob,Map<String,Object> saved,
            RestMcpStableNativeObjects.Identity existing) {
            assertTrue(objects.uses(connection));
            var write=objects.restoreEntry(previousJob,saved,existing);
            return request(write.path(),write.method(),write.body());
        }
        @Override void withdrawRestMcpStableEntry(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Identity existing){
            assertTrue(objects.uses(connection));
            var write=objects.withdrawEntry(existing);
            request(write.path(),write.method(),write.body());
        }
        @Override Map<String,Object> request(String path,String method,Object body){
            if(method.equals("PUT"))beforePut.run();
            var current=objects.get(path);
            if(method.equals("GET")){
                reads++;
                if(path.equals(failNextGet)){failNextGet=null;throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture unavailable after write");}
                if(sourceUnavailable&&path.equals(bridge))throw new ApiException(503,"NATIVE_PERMISSION_DENIED","fixture unavailable");
                return current==null?null:copy(current);
            }
            var doc=copy(map(body));var metadata=map(doc.get("metadata"));
            if(method.equals("POST")) {
                path += "/"+metadata.get("name");
                if(objects.containsKey(path))throw new ApiException(409,"CAS","fixture create conflict");
                metadata.put("uid","uid-"+(writes+1));
            } else {
                var expected=method.equals("DELETE")?map(doc.get("preconditions")):metadata;
                if(current==null||!Objects.equals(expected.get("uid"),uid(current))||!Objects.equals(expected.get("resourceVersion"),map(current.get("metadata")).get("resourceVersion")))
                    throw new ApiException(409,path.equals(connection.systemConfig())?"NATIVE_VERSION_CONFLICT":"CAS","fixture write conflict");
            }
            writes++;
            if(method.equals("DELETE")){
                objects.remove(path);
                if(loseDeleteReply)throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost delete acknowledgement");
                if(failReadAfterDelete)failNextGet=path;
                return Map.of();
            }
            if(omitEmptyWasmAnnotations && "WasmPlugin".equals(doc.get("kind")) && Map.of().equals(metadata.get("annotations")))
                metadata.remove("annotations"); // ObjectMeta omitempty on the native API, for both receipts and subsequent reads.
            metadata.put("resourceVersion",Integer.toString(writes));objects.put(path,doc);
            if(loseCreateReply&&method.equals("POST"))throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost acknowledgement");
            if(removeAfterCreate&&method.equals("POST"))objects.remove(path);
            if(losePutReply&&method.equals("PUT"))throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost update acknowledgement");
            if(failReadAfterWrite)failNextGet=path;
            var reply=copy(doc);
            if(method.equals("PUT"))alterPutReply.accept(reply);
            return reply;
        }
    }
}
