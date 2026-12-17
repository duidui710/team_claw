package com.ciic.platform;

import static com.ciic.platform.LegacyMcpPrivateHttpTest.send;
import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;

/** Real private HTTP and synthetic business TLS with a real committed-state reader. No gateway. */
final class LegacyMcpSqlHttpFixture implements AutoCloseable {
    private static final String PROOF = LegacyMcpGuardedExchange.PROOF_HEADER;
    private static final String BUSINESS_TOKEN = "isolated-synthetic-workload";
    private static final String AUTH_PATH = "/authorize";
    private static final String TARGET = "/target";
    private static final String AUTH_HOST = "auth.fixture.invalid";
    private static final String PUBLIC_HOST = "public.fixture.invalid";
    private static final String TARGET_HOST = "target.fixture.invalid";
    private static final String END_FIXTURE_STREAM = "finish-synthetic-stream";
    private static final InetSocketAddress LOOPBACK = new InetSocketAddress("127.0.0.1", 0);

    private final LegacyMcpPrivateHttpTest.FixtureTls tls;
    private final LegacyMcpCommittedAccess.Mount mount;
    private final String sse;
    private final HttpsServer upstream;
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final LegacyMcpPrivateHttp listener;
    private final LegacyMcpBusinessTransport business;
    private final Map<String, ArrayBlockingQueue<String>> messages = new ConcurrentHashMap<>();
    final AtomicInteger gets = new AtomicInteger(), endpoints = new AtomicInteger(),
        posts = new AtomicInteger(), rejectedBusiness = new AtomicInteger();

    record GatewayWiring(String authority, String signerHost, String signerPath,
                         SSLContext inbound, String peerPin,
                         java.util.function.BiFunction<LegacyMcpRoute,LegacyMcpPrivateHttp.Requests,
                             LegacyMcpPrivateHttp.Requests> observations) { }

    LegacyMcpSqlHttpFixture(Path directory, LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route,
                            LegacyMcpCommittedAccess access) throws Exception {
        this(directory, mount, route, access, null);
    }

    LegacyMcpSqlHttpFixture(Path directory, LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route,
                            LegacyMcpCommittedAccess access, GatewayWiring wiring) throws Exception {
        this(directory,mount,route,access,wiring,0,0);
    }

    LegacyMcpSqlHttpFixture(Path directory, LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route,
                            LegacyMcpCommittedAccess access, GatewayWiring wiring, int signerPort, int targetPort) throws Exception {
        this.mount = mount;
        this.sse = route.publicSsePath();
        tls = LegacyMcpPrivateHttpTest.fixtureTls(directory);
        upstream = HttpsServer.create(LOOPBACK, 0);
        upstream.setExecutor(workers);
        upstream.setHttpsConfigurator(new HttpsConfigurator(tls.inbound()));
        upstream.createContext("/", exchange -> {
            try (exchange) {
                if (!("Bearer " + BUSINESS_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        || exchange.getRequestHeaders().containsKey(PROOF)) {
                    rejectedBusiness.incrementAndGet();
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                String path = exchange.getRequestURI().toString();
                if ("GET".equals(exchange.getRequestMethod()) && path.equals(route.upstreamPrefix() + route.sseSuffix())) {
                    var target = "/upstream/messages?session_id=synthetic-" + gets.incrementAndGet();
                    var inbox = new ArrayBlockingQueue<String>(8);
                    messages.put(target, inbox);
                    try {
                        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                        exchange.sendResponseHeaders(200, 0);
                        var out = exchange.getResponseBody();
                        out.write(("event: endpoint\ndata: " + target + "\n\n").getBytes(StandardCharsets.UTF_8));
                        endpoints.incrementAndGet();
                        out.flush();
                        for (String id; (id = inbox.poll(25, TimeUnit.SECONDS)) != null;) {
                            if (END_FIXTURE_STREAM.equals(id)) break;
                            out.write(("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}\n\n")
                                .getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                    } catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                    } finally {
                        messages.remove(target, inbox);
                    }
                } else if ("POST".equals(exchange.getRequestMethod())) {
                    posts.incrementAndGet();
                    var inbox = messages.get(path);
                    var body = new String(exchange.getRequestBody().readNBytes(100), StandardCharsets.UTF_8);
                    var match = java.util.regex.Pattern.compile("\\{\"id\":([0-9]{1,3})}").matcher(body);
                    boolean accepted = inbox != null && match.matches() && inbox.offer(match.group(1));
                    if (!accepted) rejectedBusiness.incrementAndGet();
                    exchange.sendResponseHeaders(accepted ? 202 : 400, -1);
                } else {
                    rejectedBusiness.incrementAndGet();
                    exchange.sendResponseHeaders(404, -1);
                }
            }
        });
        var origin = URI.create("https://localhost:" + upstream.getAddress().getPort());
        var deployment = new LegacyMcpGuardedExchange.Deployment(mount, route,
            wiring == null ? PUBLIC_HOST : wiring.authority(), wiring == null ? TARGET_HOST : wiring.authority(),
            wiring == null ? TARGET : route.publicPrefix(), origin);
        var sessions = new LegacyMcpSessions(System::nanoTime, Duration.ofMinutes(1), 4);
        var exchange = new LegacyMcpGuardedExchange(access::authorize, sessions, deployment, System::nanoTime,
            Duration.ofSeconds(8), 16);
        business = new LegacyMcpBusinessTransport(deployment, tls.noPeer(), BUSINESS_TOKEN, Duration.ofSeconds(4));
        var inbound = wiring == null ? tls.inbound() : wiring.inbound();
        var pins = Set.of(wiring == null ? tls.peerPin() : wiring.peerPin());
        var signer = new LegacyMcpPrivateHttp.Listener(new InetSocketAddress("127.0.0.1",signerPort),inbound,pins);
        var target = new LegacyMcpPrivateHttp.Listener(new InetSocketAddress("127.0.0.1",targetPort),inbound,pins);
        try {
            upstream.start();
            var wire = new LegacyMcpPrivateRequests(exchange,
                wiring == null ? AUTH_HOST : wiring.signerHost(), wiring == null ? AUTH_PATH : wiring.signerPath());
            listener = new LegacyMcpPrivateHttp(signer, target,
                wiring == null ? wire : wiring.observations().apply(route, wire),
                business, sessions, deployment, 2, Duration.ofSeconds(4), Duration.ofSeconds(20));
        } catch (Exception failed) {
            business.close(); upstream.stop(0); workers.shutdownNow();
            throw failed;
        }
    }

    URI businessOrigin() { return URI.create("https://localhost:" + upstream.getAddress().getPort()); }
    static String businessToken() { return BUSINESS_TOKEN; }

    int signerPort() { return listener.authAddress().getPort(); }
    int targetPort() { return listener.targetAddress().getPort(); }

    private LegacyMcpPrivateHttpTest.Reply auth(String key, String method, String publicPath) throws IOException {
        return send(tls.gateway(), listener.authAddress(), "GET", AUTH_PATH, Map.of("Host", AUTH_HOST,
            "X-Forwarded-Host", PUBLIC_HOST, "X-Forwarded-Method", method, "X-Forwarded-Uri", publicPath,
            "X-Forwarded-Proto", "https", "Authorization", "Bearer " + key), null);
    }

    String proof(String key, String method, String publicPath) throws IOException {
        try (var reply = auth(key, method, publicPath)) {
            assertEquals(200, reply.status());
            var value = reply.headers().get(PROOF.toLowerCase(Locale.ROOT));
            assertNotNull(value);
            return value;
        }
    }

    int authStatus(String key, String publicPath) throws IOException {
        try (var reply = auth(key, "POST", publicPath)) {
            assertFalse(reply.headers().containsKey(PROOF.toLowerCase(Locale.ROOT)));
            return reply.status();
        }
    }

    LegacyMcpPrivateHttpTest.Reply open(String key) throws IOException {
        return target(key, "GET", sse, proof(key,"GET",sse), null);
    }

    int post(String key, String publicPath, String proof, int id) throws IOException {
        try (var reply = target(key, "POST", publicPath, proof, "{\"id\":" + id + "}")) {
            return reply.status();
        }
    }

    private LegacyMcpPrivateHttpTest.Reply target(String key, String method, String publicPath, String proof, String body)
            throws IOException {
        assertTrue(publicPath.startsWith(mount.path() + "/"));
        var headers = new HashMap<>(Map.of("Host", TARGET_HOST, "Authorization", "Bearer " + key));
        if (proof != null) headers.put(PROOF, proof);
        return send(tls.gateway(), listener.targetAddress(), method, TARGET + publicPath.substring(mount.path().length()),
            headers, body);
    }

    String publicMessage(LegacyMcpPrivateHttpTest.Reply stream) throws IOException {
        return publicMessage(stream,mount.path());
    }

    static String publicMessage(LegacyMcpPrivateHttpTest.Reply stream, String mount) throws IOException {
        assertEquals(200, stream.status());
        String prefix = "event: endpoint\ndata: ";
        String event = event(stream);
        assertTrue(event.startsWith(prefix + mount + "/messages?session_id="));
        assertFalse(event.contains("synthetic-"));
        return event.substring(prefix.length()).strip();
    }

    void finishBusinessStreams(int expected) {
        var active = java.util.List.copyOf(messages.values());
        assertEquals(expected, active.size(), "Expected the original synthetic streams to remain active");
        for (var stream : active) assertTrue(stream.offer(END_FIXTURE_STREAM));
    }

    static void expectOrderlyEnd(LegacyMcpPrivateHttpTest.Reply stream) throws IOException {
        assertEquals("chunked",stream.headers().get("transfer-encoding"));
        assertTrue(java.util.Arrays.equals("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII),
            stream.input().readNBytes(5)), "Expected the original public stream to end normally");
    }

    static void rpc(LegacyMcpPrivateHttpTest.Reply stream, int id) throws IOException {
        assertEquals("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{}}\n\n", event(stream));
    }

    private static String event(LegacyMcpPrivateHttpTest.Reply stream) throws IOException {
        var buffer = new StringBuilder();
        for (int n = 0; n < 8 && !buffer.toString().endsWith("\n\n"); n++) buffer.append(stream.chunk());
        return buffer.toString();
    }

    @Override public void close() {
        listener.close();
        business.close();
        workers.shutdownNow();
        upstream.stop(0);
    }
}
