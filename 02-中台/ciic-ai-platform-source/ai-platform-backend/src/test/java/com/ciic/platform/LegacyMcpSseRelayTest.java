package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class LegacyMcpSseRelayTest {
    private static final URI ORIGIN = URI.create("https://isolated-target.invalid");
    private static final String PRIVATE = "/fixture/private?session_id=upstream-only";
    private static final String ENDPOINT = "event: endpoint\ndata: " + PRIVATE + "\n\n";
    private final LegacyMcpSessions sessions = new LegacyMcpSessions(System::nanoTime, Duration.ofMinutes(1), 1);
    private final LegacyMcpCommittedAccess.Mount mount = new LegacyMcpCommittedAccess.Mount(
        KeyVault.id("cap"), KeyVault.id("revision"), KeyVault.id("interface"), "/mcp-servers/relay");
    private final LegacyMcpCommittedAccess.Decision owner = new LegacyMcpCommittedAccess.Decision(
        KeyVault.id("app"), new LegacyMcpRoute(mount.path(), "/fixture", "/sse"));

    @Test void announcesOnlyTheRelayEndpointAndRetainsItUntilOriginalStreamEnds() throws Exception {
        var publicPath = new AtomicReference<String>();
        var output = new ByteArrayOutputStream() {
            @Override public void flush() {
                if (publicPath.get() != null) return;
                String path = toString(StandardCharsets.UTF_8).split("\n")[1].substring("data: ".length());
                assertEquals(ORIGIN.resolve(PRIVATE), sessions.target(mount, owner, path).orElseThrow());
                publicPath.set(path);
            }
        };
        relay("\uFEFF: startup\r\n\r\nevent: endpoint\r\ndata: " + PRIVATE + "\r\r"
            + "event: message\nid: upstream-only\nretry: 8\ndata: {\n"
            + "data:   \"result\": \"中文\"}\n\n: upstream-only\n\ndata: not-dispatched\n", output);
        assertEquals("event: endpoint\ndata: " + publicPath.get() + "\n\nevent: message\ndata: {\n"
            + "data:   \"result\": \"中文\"}\n\n:\n\n", output.toString(StandardCharsets.UTF_8));
        assertTrue(sessions.target(mount, owner, publicPath.get()).isEmpty());
    }

    @Test void neverAnnouncesAMalformedOrUntrustedTarget() {
        for (String value : List.of(": heartbeat\n\n", "data: not-yet-admitted\n\n",
                "event: endpoint\ndata: https://unrelated.invalid/fixture/messages\n\n",
                "event: endpoint\ndata: /fixture/messages\ndata: extra\n\n",
                "event: message\nevent: endpoint\ndata: /fixture/messages\n\n",
                "event: endpoint\ndata: /fixture/messages\n")) {
            var output = new ByteArrayOutputStream();
            assertThrows(IOException.class, () -> relay(value, output));
            assertEquals(0, output.size());
        }
    }

    @Test void terminatesWithoutLeakingANewEndpointAndCleansUpAfterSendFailure() {
        var output = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> relay(ENDPOINT + "event: endpoint\ndata: /fixture/unexpected\n\n", output));
        String path = output.toString(StandardCharsets.UTF_8).split("\n")[1].substring("data: ".length());
        assertFalse(output.toString(StandardCharsets.UTF_8).contains("/fixture/"));
        assertTrue(sessions.target(mount, owner, path).isEmpty());
        assertThrows(IOException.class, () -> relay(ENDPOINT, new OutputStream() {
            @Override public void write(int b) throws IOException { throw new IOException("closed"); }
        }));
        assertDoesNotThrow(() -> relay(ENDPOINT, new ByteArrayOutputStream()));
    }

    @Test void boundsFramesAndRejectsInvalidUtf8WithoutAnEndpoint() {
        var output = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> relay(":" + "x".repeat(1024 * 1024) + "\n\n" + ENDPOINT, output));
        assertThrows(IOException.class, () -> relay(":\n".repeat(4097) + "\n" + ENDPOINT, output));
        byte[] invalid = {':', (byte)0xc3, '(','\n','\n'};
        assertThrows(IOException.class, () -> LegacyMcpSseRelay.relay(new ByteArrayInputStream(invalid),
            output, sessions, mount, owner, ORIGIN));
        assertEquals(0, output.size());
    }

    private void relay(String upstream, OutputStream output) throws IOException {
        LegacyMcpSseRelay.relay(new ByteArrayInputStream(upstream.getBytes(StandardCharsets.UTF_8)), output, sessions, mount, owner, ORIGIN);
    }
}
