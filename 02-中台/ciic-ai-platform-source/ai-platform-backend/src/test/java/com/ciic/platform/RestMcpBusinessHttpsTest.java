package com.ciic.platform;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RestMcpBusinessHttpsTest {
    @TempDir static Path certificates;
    private static SSLContext serverTls, clientTls, noClientCertificate;
    private static InetAddress loopback;
    private static final String HOST = "rest-mcp-business.fixture.invalid";
    private static final String PEER = "rest-mcp-owner.fixture.invalid";
    private static final byte[] ARGS = "{\"room\":3}".getBytes(UTF_8);
    private static final byte[] RESULT = "{\"ok\":true}".getBytes(UTF_8);

    @BeforeAll static void tls() throws Exception {
        loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        for (var name : List.of(HOST, PEER)) LegacyMcpPrivateHttpTest.keyStore(certificates, name);
        var server = LegacyMcpPrivateHttpTest.readKeyStore(certificates.resolve(HOST + ".p12"));
        var peer = LegacyMcpPrivateHttpTest.readKeyStore(certificates.resolve(PEER + ".p12"));
        serverTls = LegacyMcpPrivateHttpTest.tls(server, peer);
        clientTls = LegacyMcpPrivateHttpTest.tls(peer, server);
        noClientCertificate = LegacyMcpPrivateHttpTest.tls(null, server);
    }

    @Test void sendsOnlyTheApprovedPostToEachPinnedBusinessTarget() throws Exception {
        try (var first = new Business(); var second = new Business()) {
            var a = first.destination(HOST, "/find", "a");
            var b = second.destination(HOST, "/estimate", "b");
            try (var dispatch = transport(a, b)) {
                var found = dispatch.post(a.binding(), a.uri(), ARGS);
                assertEquals(200, found.status());
                assertArrayEquals(RESULT, found.json());
                assertEquals(200, dispatch.post(b.binding(), b.uri(), "{}".getBytes(UTF_8)).status());
                assertEquals(new Arrival("POST", "/find", a.uri().getRawAuthority(), "{\"room\":3}", false), first.last.get());
                assertEquals(new Arrival("POST", "/estimate", b.uri().getRawAuthority(), "{}", false), second.last.get());
                assertEquals(1, first.calls.get());
                assertEquals(1, second.calls.get());
            }
        }
    }

    @Test void rejectsChangedBindingPathOrPayloadBeforeNetworkAndRejectsPlaintextRegistration() throws Exception {
        try (var business = new Business()) {
            var target = business.destination(HOST, "/find", "a");
            var changed = business.destination(HOST, "/find", "b");
            var plain = new RestMcpGuardedCall.Binding("e".repeat(64), "a".repeat(64), "source",
                "platform-mcpmember-" + "a".repeat(24), "target.fixture", "/redeem", URI.create("http://" + HOST));
            assertThrows(IllegalArgumentException.class, () -> new RestMcpBusinessHttps.Destination(plain, "/find", loopback));
            try (var dispatch = transport(target)) {
                assertThrows(IOException.class, () -> dispatch.post(changed.binding(), target.uri(), ARGS));
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri().resolve("/unexpected"), ARGS));
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), URI.create(target.uri()+"?altered=1"), ARGS));
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), "[]".getBytes(UTF_8)));
                assertEquals(0, business.calls.get());
            }
        }
    }

    @Test void sendsOnlyTheExactLocallyMountedAuthorizationForThatTool() throws Exception {
        try (var business = new Business()) {
            var target = business.destination(HOST, "/find", "a");
            var credential = "Basic fixture-only";
            var fixed = new RestMcpBusinessHttps.Destination(target.binding(),target.toolPath(),target.address(),credential);
            assertFalse(fixed.toString().contains(credential));
            assertThrows(IllegalArgumentException.class, () -> new RestMcpBusinessHttps.Destination(
                target.binding(),target.toolPath(),target.address(),"foo\r\nX-Other: injected"));
            try (var dispatch = transport(fixed)) {
                assertEquals(200,dispatch.post(fixed.binding(),fixed.uri(),ARGS).status());
                assertEquals(credential,business.authorization.get());
                assertEquals(1,business.calls.get());
            }
        }
    }

    @Test void requiresMatchingServerNameAndBusinessClientCertificate() throws Exception {
        try (var business = new Business()) {
            var correct = business.destination(HOST, "/find", "a");
            var wrongName = business.destination("different.fixture.invalid", "/find", "b");
            try (var dispatch = transport(wrongName);
                 var withoutCertificate = new RestMcpBusinessHttps(List.of(correct), noClientCertificate, Duration.ofSeconds(3))) {
                assertThrows(IOException.class, () -> dispatch.post(wrongName.binding(), wrongName.uri(), ARGS));
                assertThrows(IOException.class, () -> withoutCertificate.post(correct.binding(), correct.uri(), ARGS));
                assertEquals(0, business.calls.get());
            }
        }
    }

    @Test void neverFollowsRedirectsOrRetriesAfterAnAmbiguousBusinessPost() throws Exception {
        try (var business = new Business(); var elsewhere = new Business()) {
            var target = business.destination(HOST, "/find", "a");
            business.location = elsewhere.destination(HOST, "/unexpected", "b").uri();
            try (var dispatch = transport(target)) {
                business.mode.set("redirect");
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), ARGS));
                assertEquals(1, business.calls.get());
                assertEquals(0, elsewhere.calls.get());
                business.mode.set("no-reply");
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), ARGS));
                assertEquals(2, business.calls.get());
                business.mode.set("busy");
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), ARGS));
                assertEquals(3, business.calls.get());
            }
        }
    }

    @Test void boundsChunkedResponsesAndRejectsNonJsonWithoutReplay() throws Exception {
        try (var business = new Business()) {
            var target = business.destination(HOST, "/find", "a");
            try (var dispatch = transport(target)) {
                business.mode.set("large");
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), ARGS));
                business.mode.set("invalid-json");
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), ARGS));
                assertEquals(2, business.calls.get());
            }
        }
    }

    @Test void enforcesWholeRequestDeadlineEvenWhenBusinessKeepsSendingData() throws Exception {
        try (var business = new Business()) {
            var target = business.destination(HOST, "/find", "a");
            try (var dispatch = new RestMcpBusinessHttps(List.of(target), clientTls, Duration.ofMillis(1600))) {
                assertEquals(200, dispatch.post(target.binding(), target.uri(), ARGS).status());
                business.mode.set("slow");
                long start = System.nanoTime();
                assertThrows(IOException.class, () -> dispatch.post(target.binding(), target.uri(), ARGS));
                assertTrue(System.nanoTime() - start < Duration.ofSeconds(4).toNanos(), "deadline must abort continuous streaming");
                assertEquals(2, business.calls.get());
            }
        }
    }

    private static RestMcpBusinessHttps transport(RestMcpBusinessHttps.Destination... targets) {
        return new RestMcpBusinessHttps(List.of(targets), clientTls, Duration.ofSeconds(3));
    }

    private record Arrival(String method, String path, String host, String body, boolean privateHeader) {}

    private static final class Business implements AutoCloseable {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<Arrival> last = new AtomicReference<>();
        final AtomicReference<String> authorization = new AtomicReference<>();
        final AtomicReference<String> mode = new AtomicReference<>("ok");
        final HttpsServer server;
        final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        volatile URI location;

        Business() throws IOException {
            server = HttpsServer.create(new InetSocketAddress(loopback, 0), 8);
            server.setExecutor(executor);
            server.setHttpsConfigurator(new HttpsConfigurator(serverTls) {
                @Override public void configure(HttpsParameters parameters) {
                    var ssl = serverTls.getDefaultSSLParameters();
                    ssl.setNeedClientAuth(true);
                    parameters.setSSLParameters(ssl);
                }
            });
            server.createContext("/", x -> {
                try (x) {
                    var h = x.getRequestHeaders();
                    authorization.set(h.getFirst("Authorization"));
                    var leaked = h.containsKey("Authorization") || h.containsKey(RestMcpGuardedCall.PROOF_HEADER)
                        || h.keySet().stream().anyMatch(k -> k.regionMatches(true, 0, "X-Forwarded-", 0, 12));
                    last.set(new Arrival(x.getRequestMethod(), x.getRequestURI().toString(), h.getFirst("Host"),
                        new String(x.getRequestBody().readAllBytes(), UTF_8), leaked));
                    calls.incrementAndGet();
                    x.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                    switch (mode.get()) {
                        case "redirect" -> {
                            x.getResponseHeaders().set("Location", location.toString());
                            x.sendResponseHeaders(307, -1);
                        }
                        case "busy" -> {
                            x.getResponseHeaders().set("Retry-After", "0");
                            x.sendResponseHeaders(503, -1);
                        }
                        case "no-reply" -> { }
                        case "large" -> {
                            x.sendResponseHeaders(200, 0);
                            // Still valid JSON beyond the size limit; failure cannot be due to invalid JSON.
                            var chunk = new byte[8192];
                            java.util.Arrays.fill(chunk, (byte) ' ');
                            x.getResponseBody().write('{');
                            for (int i = 0; i < 129; i++) x.getResponseBody().write(chunk);
                            x.getResponseBody().write('}');
                        }
                        case "slow" -> {
                            x.sendResponseHeaders(200, 0);
                            for (int i = 0; i < 100; i++) {
                                x.getResponseBody().write(' ');
                                x.getResponseBody().flush();
                                try { Thread.sleep(75); }
                                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
                            }
                        }
                        case "invalid-json" -> {
                            x.sendResponseHeaders(200, 4);
                            x.getResponseBody().write("{}{}".getBytes(UTF_8));
                        }
                        default -> {
                            x.sendResponseHeaders(200, RESULT.length);
                            x.getResponseBody().write(RESULT);
                        }
                    }
                }
            });
            server.start();
        }

        RestMcpBusinessHttps.Destination destination(String host, String path, String version) {
            var origin = URI.create("https://" + host + ":" + server.getAddress().getPort());
            var binding = new RestMcpGuardedCall.Binding("e".repeat(64), version.repeat(64), "source",
                "platform-mcpmember-" + version.repeat(24), "target.fixture", "/redeem", origin);
            return new RestMcpBusinessHttps.Destination(binding, path, loopback);
        }

        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
