package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LegacyMcpSessionsTest {
    private final AtomicLong nanos = new AtomicLong();
    private final LegacyMcpSessions sessions = new LegacyMcpSessions(nanos::get, Duration.ofMinutes(2), 2);
    private final LegacyMcpCommittedAccess.Mount mount = new LegacyMcpCommittedAccess.Mount(
        KeyVault.id("cap"), KeyVault.id("revision"), KeyVault.id("interface"), "/mcp-servers/published-tools");
    private final LegacyMcpRoute route = new LegacyMcpRoute(mount.path(), "/toolbox", "/sse");
    private final LegacyMcpCommittedAccess.Decision applicationA = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"), route);
    private final LegacyMcpCommittedAccess.Decision applicationB = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"), route);
    private final URI origin = URI.create("https://isolated-target.invalid:8443");
    private final String target = "/toolbox/messages?session_id=private-upstream-id";

    @Test void servesOnlyTheSameApplicationAndRevisionWhileTheOriginalStreamIsLive() {
        String publicPath;
        try (var stream = sessions.register(mount, applicationA, origin, target)) {
            publicPath = stream.publicMessagePath();
            assertTrue(publicPath.matches(mount.path() + "/messages\\?session_id=[0-9a-f]{64}"));
            assertFalse(publicPath.contains("private-upstream-id"));
            assertEquals(origin.resolve(target), sessions.target(mount, applicationA, publicPath).orElseThrow());
            var sameApplicationNewKeyDecision = new LegacyMcpCommittedAccess.Decision(applicationA.applicationId(), route);
            assertTrue(sessions.target(mount, sameApplicationNewKeyDecision, publicPath).isPresent());
            assertTrue(sessions.target(mount, applicationB, publicPath).isEmpty());
            assertTrue(sessions.target(mount, null, publicPath).isEmpty());
            var otherRevision = new LegacyMcpCommittedAccess.Mount(mount.capabilityId(), KeyVault.id("revision"),
                mount.interfaceId(), mount.path());
            assertTrue(sessions.target(otherRevision, applicationA, publicPath).isEmpty());
            assertTrue(sessions.target(mount, applicationA, publicPath + "&more=1").isEmpty());
            assertTrue(sessions.target(mount, applicationA, publicPath.replace("messages?", "messages/?")).isEmpty());
            assertTrue(new LegacyMcpSessions(nanos::get, Duration.ofMinutes(2), 2).target(mount, applicationA, publicPath).isEmpty());
        }
        assertTrue(sessions.target(mount, applicationA, publicPath).isEmpty());
    }

    @Test void neverUsesAnUntrustedOrAmbiguousAddressAnnouncedByTheUpstream() {
        for (String endpoint : List.of("https://unrelated.invalid/toolbox/messages", "//unrelated.invalid/toolbox/messages",
            "https://isolated-target.invalid/toolbox/messages", "http://isolated-target.invalid:8443/toolbox/messages",
            "/toolbox/../messages", "/toolbox/%2e%2e/messages", "/toolbox/sse?session_id=x", "/toolbox2/messages",
            "/toolbox/messages?session_id=x%0a", "/toolbox/messages?", "/toolbox/messages#fragment", "toolbox/messages")) {
            assertThrows(IllegalArgumentException.class, () -> sessions.register(mount, applicationA, origin, endpoint));
        }
        try(var s = sessions.register(mount, applicationA, origin, origin + target)) {
            assertEquals(origin.resolve(target), sessions.target(mount, applicationA, s.publicMessagePath()).orElseThrow());
        }
        var rootRoute = new LegacyMcpRoute(mount.path(), "/", "/sse");
        var rootApplication = new LegacyMcpCommittedAccess.Decision(applicationA.applicationId(), rootRoute);
        try(var s = sessions.register(mount, rootApplication, origin, "/messages?session_id=fixture")) {
            assertEquals(origin.resolve("/messages?session_id=fixture"), sessions.target(mount, rootApplication, s.publicMessagePath()).orElseThrow());
        }
    }

    @Test void capacityDoesNotDiscardLiveSessionsButExpiredOnesCannotResume() {
        try(var a = sessions.register(mount, applicationA, origin, target);
            var b = sessions.register(mount, applicationB, origin, "/toolbox/messages?session_id=another")) {
            assertNotEquals(a.publicMessagePath(), b.publicMessagePath());
            assertThrows(IllegalStateException.class, () -> sessions.register(mount, applicationA, origin, target));
            assertTrue(sessions.target(mount, applicationA, a.publicMessagePath()).isPresent());
            nanos.addAndGet(Duration.ofMinutes(2).toNanos());
            assertTrue(sessions.target(mount, applicationA, a.publicMessagePath()).isEmpty());
            try(var next = sessions.register(mount, applicationA, origin, target)) {
                assertNotEquals(a.publicMessagePath(), next.publicMessagePath());
                assertTrue(sessions.target(mount, applicationB, b.publicMessagePath()).isEmpty());
            }
        }
    }

}
