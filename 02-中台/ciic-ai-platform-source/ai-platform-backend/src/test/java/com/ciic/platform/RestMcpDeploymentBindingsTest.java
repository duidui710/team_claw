package com.ciic.platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.RestMcpDeploymentBindings.*;
import static org.junit.jupiter.api.Assertions.*;

class RestMcpDeploymentBindingsTest {
    @TempDir Path folder;
    private final String cap = "cap-" + "a".repeat(32), revision = "revision-" + "b".repeat(32);
    private final String iface = "interface-" + "c".repeat(32), digest = "d".repeat(64), receiver = "f".repeat(64);
    private final String entry = "platform-probe-aggregate", authority = "proof.internal.test:8443";
    private final Release scope = new Release(cap, revision, iface, digest, entry);
    private final RestMcpCommittedAccess.Mount mount = new RestMcpCommittedAccess.Mount(cap, revision, iface, "/mcp/aggregate", entry);
    private final Tool find = new Tool("platform-mcpmember-" + "1".repeat(24), "rest-" + "3".repeat(24) + "___find",
        "source-a", "https://a.internal.test:443", "/find");
    private final Tool estimate = new Tool("platform-mcpmember-" + "2".repeat(24), "rest-" + "4".repeat(24) + "___estimate",
        "source-b", "https://b.internal.test:443", "/estimate");

    @Test void publicationAndRuntimeReadSamePinAndExactToolWithoutSwappingSources() throws Exception {
        var store = create(doc(scope, find, estimate));
        for (var tool : List.of(find, estimate)) {
            var member = member(tool);
            var planned = store.forRelease(scope).apply(member);
            assertNotNull(planned);
            assertEquals(receiver, planned.receiver());
            assertEquals(authority, planned.protectedAuthority());
            assertEquals("/redeem" + member.path(), planned.protectedPath());
            assertEquals(tool.businessOrigin(), planned.businessOrigin().toASCIIString());
            assertEquals(planned, store.read(new RestMcpCommittedAccess.Decision("app", mount, digest, member)).orElseThrow());
        }
        var original = member(find);
        assertNull(store.forRelease(scope).apply(new RestMcpAggregateProjection.Member(original.ingress(), original.path(),
            original.server(), estimate.sourceId(), original.tool())));
        assertNull(store.forRelease(scope).apply(new RestMcpAggregateProjection.Member(original.ingress(), original.path(),
            original.server(), original.sourceId(), new RestMcpTool("find", "Find", "/other", List.of()))));
        assertNull(store.forRelease(scope).apply(new RestMcpAggregateProjection.Member(original.ingress(), original.path(),
            member(estimate).server(), original.sourceId(), original.tool())));
        assertTrue(store.read(new RestMcpCommittedAccess.Decision("app", mount, "e".repeat(64), original)).isEmpty());
        assertNull(store.forRelease(new Release(cap, revision, iface, digest, "platform-probe-other")).apply(original));
        assertNull(store.forRelease(new Release(cap, "revision-" + "e".repeat(32), iface, digest, entry)).apply(original));
    }

    @Test void oneStageReadPinsABatchButNextReadRefusesChangedOrMissingBytes() throws Exception {
        var store = create(doc(scope, find, estimate));
        var first = store.forRelease(scope);
        var firstVersion = first.apply(member(find)).targetVersion();
        var newStore = create(doc(scope, find, new Tool(estimate.ingress(), estimate.wireName(), estimate.sourceId(),
            "https://other.internal.test:443", estimate.businessPath())));
        assertNotNull(first.apply(member(estimate)));
        assertNull(store.forRelease(scope).apply(member(estimate)));
        assertTrue(store.read(new RestMcpCommittedAccess.Decision("app", mount, digest, member(find))).isEmpty());
        assertNotEquals(firstVersion, newStore.forRelease(scope).apply(member(find)).targetVersion());
        Files.delete(folder.resolve("rest-deployment.json"));
        assertNull(newStore.forRelease(scope).apply(member(estimate)));
    }

    @Test void evenPinnedMalformedOrAmbiguousDocumentsNeverReturnPartialBindings() throws Exception {
        var valid = encode(doc(scope, find, estimate));
        var unknown = valid.replace("\"receiver\":", "\"unknown\":false,\"receiver\":");
        var duplicate = valid.replace("\"receiver\":", "\"receiver\":\"" + receiver + "\",\"receiver\":");
        var invalid = java.util.Map.of("unknown field", unknown, "duplicate field", duplicate,
            "trailing root", valid + "{}", "oversized", valid + " ".repeat(512 * 1024),
            "duplicate tool", encode(doc(scope, find, find)), "user information in origin",
            encode(doc(scope, find, new Tool(estimate.ingress(), estimate.wireName(), estimate.sourceId(),
                "https://user:password@b.internal.test:443", estimate.businessPath()))));
        for (var item : invalid.entrySet()) {
            assertNull(create(item.getValue()).forRelease(scope).apply(member(find)), item.getKey());
        }
    }

    private Document doc(Release release, Tool... tools) {
        return new Document(receiver, authority, List.of(new Enrollment(release, List.of(tools))));
    }

    private RestMcpDeploymentBindings create(Document document) throws IOException { return create(encode(document)); }

    private RestMcpDeploymentBindings create(String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new RestMcpDeploymentBindings(Files.write(folder.resolve("rest-deployment.json"), bytes), CallContents.sha(bytes));
    }

    private static RestMcpAggregateProjection.Member member(Tool tool) {
        var wire = tool.wireName().split("___", 2);
        return new RestMcpAggregateProjection.Member(tool.ingress(), "/" + tool.ingress(), wire[0], tool.sourceId(),
            new RestMcpTool(wire[1], "Test", tool.businessPath(), List.of()));
    }
}
