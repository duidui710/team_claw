package com.ciic.platform;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpReleaseProbeSessionsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final URI ORIGIN = URI.create("https://isolated.invalid:8443");
    private static final String ENDPOINT = "/business/messages?session_id=private-upstream-session";
    private final String job = KeyVault.id("release");
    private final String path = "/mcp-servers/"+LegacyMcpRevision.previewName(job);
    private final LegacyMcpRoute route = new LegacyMcpRoute(path,"/business","/sse");
    private final LegacyMcpReleaseProbePermit.Decision permit = new LegacyMcpReleaseProbePermit.Decision(job,"a".repeat(64),route);
    private final AtomicLong clock = new AtomicLong();
    private final LegacyMcpReleaseProbeSessions sessions = new LegacyMcpReleaseProbeSessions(ORIGIN,clock::get);
    private final byte[] list = JSON.writeValueAsBytes(LegacyMcpProbeMessages.list(UUID.randomUUID().toString()));

    @Test void onlyTheSameLiveProbePermitCanPostAndTheRawEndpointIsNeverAnAlias() {
        String alias;
        try(var live=sessions.register(permit,ENDPOINT)) {
            alias=live.publicMessagePath();
            assertTrue(alias.matches(path+"/messages\\?session_id=[0-9a-f]{64}"));
            assertFalse(alias.contains("private-upstream-session"));
            var post=sessions.authorizePost(permit,alias,list).orElseThrow();
            assertEquals(ORIGIN.resolve(ENDPOINT),post.target());
            assertEquals(JSON.readTree(list),JSON.readTree(post.body()));
            assertFalse(post.toString().contains("private-upstream-session"));
            var newPermit=new LegacyMcpReleaseProbePermit.Decision(job,"b".repeat(64),route);
            assertTrue(sessions.authorizePost(newPermit,alias,list).isEmpty());
            assertTrue(sessions.authorizePost(null,alias,list).isEmpty());
            assertTrue(sessions.authorizePost(permit,ENDPOINT,list).isEmpty());
            assertTrue(sessions.authorizePost(permit,alias+"&other=yes",list).isEmpty());
            assertTrue(new LegacyMcpReleaseProbeSessions(ORIGIN,clock::get).authorizePost(permit,alias,list).isEmpty());
        }
        assertTrue(sessions.authorizePost(permit,alias,list).isEmpty());
    }

    @Test void wrongOriginFormalRouteAndToolExecutionNeverBecomeAProbePost() {
        assertThrows(IllegalArgumentException.class,()->sessions.register(permit,"https://another.invalid/business/messages"));
        var formal=new LegacyMcpReleaseProbePermit.Decision(job,"a".repeat(64),new LegacyMcpRoute("/mcp-servers/formal","/business","/sse"));
        assertThrows(IllegalArgumentException.class,()->sessions.register(formal,ENDPOINT));
        try(var live=sessions.register(permit,ENDPOINT)) {
            var alias=live.publicMessagePath();
            for (var message:List.of("{}","[]","{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"id\":\""+UUID.randomUUID()+"\"}"))
                assertTrue(sessions.authorizePost(permit,alias,message.getBytes(StandardCharsets.UTF_8)).isEmpty());
            assertTrue(sessions.authorizePost(permit,alias,list).isPresent());
        }
    }

    @Test void expiredStreamsDoNotResumeEvenWithAnOtherwiseAcceptedDecision() {
        try(var live=sessions.register(permit,ENDPOINT)) {
            clock.addAndGet(Duration.ofSeconds(90).toNanos());
            assertTrue(sessions.authorizePost(permit,live.publicMessagePath(),list).isEmpty());
            try(var next=sessions.register(permit,ENDPOINT)) {
                assertNotEquals(live.publicMessagePath(),next.publicMessagePath());
                assertTrue(sessions.authorizePost(permit,next.publicMessagePath(),list).isPresent());
            }
        }
    }
}
