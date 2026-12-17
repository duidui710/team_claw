package com.ciic.platform;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

/** Test driver for a disposable SQL database and real, isolated Higress control plane. */
@EnabledIfEnvironmentVariable(named="RUN_REST_MCP_STOCK_STAGE_TEST",matches="true")
class RestMcpStockStageTest {
    private static final String NS = "higress-boundary";
    private static final String MANAGED = "market-rest-stage-fixture";
    private static final String ADMIN_MARK = "fixture.ciic.com/admin-note";

    @Test void nativeReceiptsAndConditionalCompensation() throws Exception {
        var work = Path.of(System.getenv("REST_MCP_STOCK_STAGE_DIR"));
        assertEquals(work, work.toRealPath());
        assertEquals(Path.of("/private/tmp"), work.getParent());
        assertTrue(work.getFileName().toString().matches("rest-multi-[a-z0-9_]+"));
        var config = Files.readAllLines(work.resolve("market-stage-config"));
        assertEquals(5, config.size());
        assertTrue(config.getFirst().matches("https://127\\.0\\.0\\.1:[1-9][0-9]{0,4}"));
        var primary = config.get(1);
        var secondary = config.get(2);
        assertTrue(primary.matches("rest-multi-[a-f0-9]{12}"));
        assertEquals(primary + "-alt", secondary);
        var assets = "http://" + primary + "." + NS + ".svc.cluster.local:";
        assertTrue(config.get(3).matches(java.util.regex.Pattern.quote(assets) + "[1-9][0-9]{0,4}/" + McpRestNative.SHA + "\\.wasm"));
        assertEquals(config.get(3).replace(McpRestNative.SHA, RestMcpAggregateProjection.ROUTER_SHA), config.get(4));
        for (var credential : List.of("market-stage-token", "market-stage-ca.pem")) {
            var file = work.resolve(credential);
            assertTrue(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS));
        }
        var f = new CapabilityDatabaseTest();
        f.setup();
        var connection = new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
            "kind-ai-platform-native-boundary", config.getFirst(), "https://fixture.invalid", NS, "higress", MANAGED,
            "key-auth.internal", "platform-call-recorder", "default", work.resolve("market-stage-token").toString(),
            work.resolve("market-stage-ca.pem").toString(), ""));
        var adapter = new CapabilityNativeAdapter(f.catalog, new NativeCaptureConfiguration(false,""), connection);
        adapter.mcpRestPluginUrl = config.get(3);
        adapter.bindTarget();
        var sources = new NativeServiceSources(adapter);
        var bridge = sources.read();
        String first = addSource(f, sources, bridge, primary);
        String second = addSource(f, sources, bridge, secondary);
        f.db.update("UPDATE capability SET type='MCP' WHERE id=?", f.cap);
        var input = new InterfaceInput("tools", "/aggregate-" + f.cap, CapturePlans.Protocol.MCP_STREAMABLE_HTTP,
            first, null, null).withRestMcp(new RestMcp(null, null, null, List.of(
            new RestMcpTool("lookup", "Lookup", "/lookup", List.of()),
            new RestMcpTool("estimate", "Estimate", "/estimate", List.of(), second))));
        var draft = f.catalog.createRevision(f.actor, f.cap, f.version(), "stock-stage-draft", List.of(input));
        String revision = f.revisionId(draft);
        f.catalog.validateRevision(f.actor, f.cap, revision, 1);
        var iface = ((Snapshot)draft.get("configuration")).interfaces().getFirst();
        String id = KeyVault.id("release");
        // The rollout gate still refuses public multi-source release. Model the worker's persisted
        // claim only in this disposable SQL fixture; this is not acceptance of a real publish command.
        f.db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?", id, f.cap);
        f.db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?", revision);
        f.db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,state,phase,revision_id,lease_token,lease_until)
            VALUES(?,?,?,'RELEASE','EXECUTING','PREPARE',?,?,TIMESTAMPADD(MINUTE,5,CURRENT_TIMESTAMP(6)))
            """, id, f.cap, f.actor, revision, KeyVault.id("lease"));
        var job = f.db.queryForMap("SELECT * FROM capability_job WHERE id=?", id);
        var plan = RestMcpAggregateProjection.compile(iface, revision, adapter.hidden(job, iface));
        String suffix = adapter.hashing.digest(List.of(f.cap, revision, plan.entryIngress())).substring(0, 24);
        String formatter = "platform-mcpstage-format-" + suffix;
        String router = "platform-mcpstage-router-" + suffix;
        var paths = new ArrayList<String>();
        plan.members().forEach(m -> paths.add(adapter.ingress + m.ingress()));
        paths.add(adapter.wasm + formatter);
        paths.add(adapter.wasm + router);
        assertNull(adapter.request(adapter.ingress + plan.entryIngress(), "GET", null));
        for (var path : paths) assertNull(readStage(adapter, path, f.cap));
        // Publish exact cleanup candidates before any native write; only the observer patches/deletes fixtures.
        write(work, "market-stage-intent", Map.of("capability", f.cap, "entry", plan.entryIngress(),
            "members", plan.members().stream().map(m -> Map.of("name", m.ingress(), "server", m.server(), "path", m.path())).toList(),
            "formatter", formatter, "router", router));
        RestMcpAggregateStage.Prepared staged;
        try {
            staged = RestMcpAggregateStage.prepareFrozen(adapter, job, iface.interfaceId(), config.get(4), () -> {});
        } catch (ApiException failure) {
            write(work, "market-stage-failure", Map.of("code", failure.code, "journal", f.db.queryForList("""
                SELECT step_key,state,(applied_uid IS NOT NULL) AS has_uid,(rest_mcp_stage_create_version IS NOT NULL) AS has_version
                  FROM capability_native_step WHERE job_id=? ORDER BY sequence_id
                """, id)));
            throw failure;
        }
        assertEquals(plan, staged.plan());
        assertEquals(formatter, staged.formatter());
        assertEquals(router, staged.router());
        var receipts = f.db.queryForList("""
            SELECT resource_path, state, applied_uid, rest_mcp_stage_create_version FROM capability_native_step WHERE job_id=? ORDER BY sequence_id
            """, id);
        assertEquals(paths, receipts.stream().map(r -> r.get("resource_path")).toList());
        for (var receipt : receipts) {
            var nativeObject = readStage(adapter, (String)receipt.get("resource_path"), f.cap);
            assertNotNull(nativeObject);
            var meta = GatewayInventory.map(nativeObject.get("metadata"));
            assertEquals("APPLIED", receipt.get("state"));
            assertNotNull(receipt.get("applied_uid"));
            assertEquals(receipt.get("applied_uid"), meta.get("uid"));
            assertNotNull(receipt.get("rest_mcp_stage_create_version"));
            assertEquals(receipt.get("rest_mcp_stage_create_version"), meta.get("resourceVersion"));
        }
        var frozen = RestMcpAggregateStage.inspectFrozen(adapter, job, iface.interfaceId(), config.get(4), () -> {});
        assertEquals(paths.stream().map(path -> path.substring(path.lastIndexOf('/') + 1)).toList(),
            frozen.resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name).toList());
        verifyThroughObserver(adapter, job, iface.interfaceId(), config.get(4), work, "first", frozen.identity());
        write(work, "market-stage-attested", Map.of("sameFrozenPreparation", true));

        // Independent delivery evidence may be correct when read, but stale by the time it returns.
        assertEquals("NATIVE_DRIFT", assertThrows(ApiException.class,
            () -> verifyThroughObserver(adapter, job, iface.interfaceId(), config.get(4), work, "drift", frozen.identity())).code);
        assertNull(adapter.request(adapter.ingress + plan.entryIngress(), "GET", null));
        String touchedPath = paths.getFirst();
        var touched = readStage(adapter, touchedPath, f.cap);
        assertEquals("isolated-super-admin-edit", GatewayInventory.map(GatewayInventory.map(touched.get("metadata")).get("annotations")).get(ADMIN_MARK));
        assertEquals("ROLLBACK_NATIVE_CONFLICT", assertThrows(ApiException.class, () -> adapter.rollback(job, () -> {})).code);
        assertEquals(touched, readStage(adapter, touchedPath, f.cap));
        for (var path : paths.subList(1, paths.size())) assertNull(readStage(adapter, path, f.cap));
        assertNull(adapter.request(adapter.ingress + plan.entryIngress(), "GET", null));
        write(work, "market-stage-compensated", Map.of("preservedAdminEdit", true, "removedUnchanged", paths.size() - 1, "rejectedInFlightDrift", true));
    }

    private static void verifyThroughObserver(CapabilityNativeAdapter adapter, Map<String,Object> job,
            String iface, String routerUrl, Path work, String round, String identity) {
        RestMcpAggregateStage.verifyFrozenDelivery(adapter, job, iface, routerUrl, () -> {}, challenge -> {
            assertEquals(identity, challenge.preparation().identity());
            try {
                write(work, "market-stage-challenge-" + round, challenge);
                var ack = work.resolve("market-stage-observed-" + round);
                var deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
                while (!Files.isRegularFile(ack, LinkOption.NOFOLLOW_LINKS) && System.nanoTime() - deadline < 0)
                    Thread.sleep(100);
                assertTrue(Files.isRegularFile(ack, LinkOption.NOFOLLOW_LINKS), "Independent acknowledgement absent");
                return JsonMapper.builder().build().readValue(Files.readString(ack), RestMcpAggregateStage.DeliveryAcknowledgement.class);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Independent observation interrupted", failure);
            } catch (Exception failure) { throw new AssertionError("Independent observation unavailable", failure); }
        });
    }

    private static Map<String,Object> readStage(CapabilityNativeAdapter adapter, String path, String capability) {
        return adapter.restMcpStageRequest("mcp-rest-stage:" + path.substring(path.lastIndexOf('/') + 1),
            path, "GET", null, capability);
    }

    private static String addSource(CapabilityDatabaseTest f, NativeServiceSources sources, NativeServiceSources.Snapshot bridge, String name) {
        var entry = bridge.row(name);
        assertEquals(name + "." + NS + ".svc.cluster.local", entry.get("domain"));
        assertEquals("dns", entry.get("type"));
        assertEquals("http", entry.get("protocol"));
        assertEquals(80, entry.get("port"));
        // Intentionally do not match the native target; the adapter must use the attested registry snapshot.
        String id = (String)f.catalog.upstream(f.actor, new UpstreamInput("source " + name, "saved.invalid", 8080, "HTTP",
            AuthMode.GATEWAY_ONLY, null), "stock-" + name).get("upstreamId");
        NativeRegistryLink.observed(sources, bridge.uid(), entry).insert(f.catalog, id, name, null, f.actor);
        return id;
    }

    private static void write(Path work, String name, Object content) throws Exception {
        var pending = Files.writeString(work.resolve(name + ".tmp"), encode(content), StandardOpenOption.CREATE_NEW);
        Files.move(pending, work.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    }
}
