package com.ciic.platform;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Two private mTLS sockets sharing one mount owner. Never register these handlers on the market
 * listener. The caller must provide a deployment-scoped server key/trust and active gateway pins. */
final class LegacyMcpPrivateHttp implements AutoCloseable {
    static final String WITNESS_ROOT = "/__market/legacy-mcp/preview-target/";
    static final String GENERATION_HEADER = "X-Market-Legacy-Mcp-Target-Generation";
    private static final java.util.regex.Pattern DRAIN = java.util.regex.Pattern.compile(
        WITNESS_ROOT+"drain/(release-[0-9a-f]{32})/(probe-[0-9a-f]{32})/(target-[0-9a-f]{32})");
    private static final int MAX_PROBE_STREAMS = 4;
    private static final long PROBE_LIFETIME_NANOS = Duration.ofSeconds(45).toNanos();
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    record Listener(InetSocketAddress bind, SSLContext tls, Set<String> gatewayPins) {
        Listener {
            Objects.requireNonNull(bind);
            if (bind.isUnresolved() || bind.getAddress().isAnyLocalAddress() || tls == null || gatewayPins == null
                    || gatewayPins.isEmpty() || gatewayPins.stream().anyMatch(p -> p == null || !p.matches("[a-f0-9]{64}"))) {
                throw new IllegalArgumentException("Legacy MCP listener requires scoped TLS and gateway certificate pins");
            }
            gatewayPins = Set.copyOf(gatewayPins);
        }
    }

    interface Requests {
        Optional<String> issue(LegacyMcpPrivateRequests.Request request);
        Optional<LegacyMcpGuardedExchange.Admission> admit(LegacyMcpPrivateRequests.Request request, int boundedBodyLength);
        default boolean isProbe(LegacyMcpPrivateRequests.Request request) { return false; }
        default Optional<LegacyMcpPrivateRequests.ProbeStream> admitProbeGet(LegacyMcpPrivateRequests.Request request) {
            return Optional.empty();
        }
        default Optional<LegacyMcpReleaseProbeSessions.Post> admitProbePost(LegacyMcpPrivateRequests.Request request,byte[] body) {
            return Optional.empty();
        }
        default boolean recoveryPermitClosed(String jobId,String attempt) { return false; }
        default boolean probeSessionsEmpty() { return false; }
    }

    private final Requests wire;
    private final LegacyMcpBusinessTransport business;
    private final LegacyMcpSessions sessions;
    private final LegacyMcpGuardedExchange.Deployment mount;
    private final ThreadPoolExecutor authPool;
    private final ThreadPoolExecutor targetPool;
    private final ScheduledThreadPoolExecutor timers;
    private final ScheduledThreadPoolExecutor probeWatch;
    private final Semaphore probeStreams = new Semaphore(MAX_PROBE_STREAMS);
    private final HttpsServer auth;
    private final HttpsServer target;
    private final Semaphore streams;
    private final AtomicBoolean accepting = new AtomicBoolean();
    private final String targetGeneration;
    private final String witnessPin;
    private final Object probeActivity = new Object();
    private int probesInFlight;
    private final long firstNanos;
    private final long totalNanos;

    LegacyMcpPrivateHttp(Listener authorizer, Listener protectedTarget, Requests wire,
                         LegacyMcpBusinessTransport business, LegacyMcpSessions sessions,
                         LegacyMcpGuardedExchange.Deployment mount, int maxStreams,
                         Duration firstEndpoint, Duration totalStream) throws IOException {
        this(authorizer,protectedTarget,wire,business,sessions,mount,maxStreams,firstEndpoint,totalStream,null,KeyVault.id("target"));
    }

    LegacyMcpPrivateHttp(Listener authorizer, Listener protectedTarget, Requests wire,
                         LegacyMcpBusinessTransport business, LegacyMcpSessions sessions,
                         LegacyMcpGuardedExchange.Deployment mount, int maxStreams,
                         Duration firstEndpoint, Duration totalStream,String witnessPin,String generation) throws IOException {
        if (!validGeneration(generation) || witnessPin!=null && (!protectedTarget.gatewayPins().contains(witnessPin)
                || protectedTarget.gatewayPins().size()<2 || authorizer.gatewayPins().contains(witnessPin)))
            throw new IllegalArgumentException("Invalid legacy MCP witness identity");
        this.witnessPin=witnessPin;
        this.targetGeneration=generation;
        if (maxStreams < 1 || maxStreams > 128 || firstEndpoint.isZero() || firstEndpoint.isNegative()
                || firstEndpoint.compareTo(Duration.ofSeconds(30)) > 0 || totalStream.compareTo(firstEndpoint) <= 0
                || totalStream.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("Invalid legacy MCP listener limits");
        }
        this.wire = Objects.requireNonNull(wire);
        this.business = Objects.requireNonNull(business);
        this.sessions = Objects.requireNonNull(sessions);
        this.mount = Objects.requireNonNull(mount);
        this.firstNanos = firstEndpoint.toNanos();
        this.totalNanos = totalStream.toNanos();
        this.streams = new Semaphore(maxStreams);
        authPool = pool("legacy-mcp-auth", 8);
        // SSE capacity is capped separately; leave worker slots for messages and denials.
        targetPool = pool("legacy-mcp-target", maxStreams + 8);
        timers = new ScheduledThreadPoolExecutor(2, Thread.ofPlatform().daemon().name("legacy-mcp-deadline-", 0).factory());
        timers.setRemoveOnCancelPolicy(true);
        // DB waits cannot delay the transport deadlines or another probe's permit checks.
        probeWatch = new ScheduledThreadPoolExecutor(MAX_PROBE_STREAMS,
            Thread.ofPlatform().daemon().name("legacy-mcp-probe-watch-",0).factory());
        probeWatch.setRemoveOnCancelPolicy(true);
        HttpsServer first = null;
        HttpsServer second = null;
        try {
            first = listener(authorizer, authPool, true);
            second = listener(protectedTarget, targetPool, false);
            // A bound, never-started JDK HTTP server may keep its port after stop(0).
            // Start each socket after binding, but admit nothing until both are running.
            first.bind(authorizer.bind(), 16);
            first.start();
            second.bind(protectedTarget.bind(), 16);
            second.start();
        } catch (IOException | RuntimeException failed) {
            if (first != null) first.stop(0);
            if (second != null) second.stop(0);
            authPool.shutdownNow();
            targetPool.shutdownNow();
            timers.shutdownNow();
            probeWatch.shutdownNow();
            throw new IOException("Legacy MCP private listeners could not start");
        }
        auth = first;
        target = second;
        accepting.set(true);
    }

    InetSocketAddress authAddress() { return auth.getAddress(); }
    InetSocketAddress targetAddress() { return target.getAddress(); }

    String targetGeneration() { return targetGeneration; }

    static boolean validGeneration(String value) { return value!=null && value.matches("target-[0-9a-f]{32}"); }

    /** Local witness primitive only. A caller must independently bind this generation before
     * the preview opens; a new target's zero count says nothing about the old target. */
    boolean recoveryDrained(String jobId,String attempt,String expectedGeneration) {
        if (!accepting.get() || !targetGeneration.equals(expectedGeneration)) return false;
        // Read the committed, non-reversible cancellation state first, without the local lock.
        // An earlier admission read is already counted, and later reads cannot admit this attempt.
        try {
            if (!wire.recoveryPermitClosed(jobId,attempt)) return false;
        } catch (LegacyMcpCommittedAccess.Unavailable denied) { return false; }
        synchronized (probeActivity) {
            return accepting.get() && probesInFlight == 0 && wire.probeSessionsEmpty();
        }
    }

    private HttpsServer listener(Listener config, ThreadPoolExecutor pool, boolean authorization) throws IOException {
        HttpsServer server = HttpsServer.create();
        server.setHttpsConfigurator(new HttpsConfigurator(config.tls()) {
            @Override public void configure(HttpsParameters target) {
                var parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                parameters.setNeedClientAuth(true);
                target.setSSLParameters(parameters);
            }
        });
        server.setExecutor(pool);
        server.createContext("/", exchange -> handle(exchange, config.gatewayPins(), authorization));
        return server;
    }

    private void handle(HttpExchange exchange, Set<String> peers, boolean authorization) throws IOException {
        boolean trackedProbe = false;
        try (exchange) {
            String peer = peerPin(exchange);
            if (peer==null || !peers.contains(peer)) { empty(exchange, 403); return; }
            if (!accepting.get()) { empty(exchange, 503); return; }
            var request = new LegacyMcpPrivateRequests.Request(true, exchange.getRequestMethod(),
                exchange.getRequestURI().toString(), exchange.getRequestHeaders());
            var witness=!authorization && peer.equals(witnessPin);
            if (request.rawTarget().startsWith(WITNESS_ROOT)) {
                if (witness) witness(exchange,request);
                else empty(exchange,403);
                return;
            }
            // The independent identity may only use the private witness paths.
            if (witness) { empty(exchange,403); return; }
            try {
                if (authorization) {
                    var proof = wire.issue(request);
                    proof.ifPresent(value -> exchange.getResponseHeaders().set(LegacyMcpGuardedExchange.PROOF_HEADER, value));
                    // Official ext-auth forward_auth accepts precisely 200, not just any 2xx.
                    empty(exchange, proof.isPresent() ? 200 : 403);
                } else if (wire.isProbe(request)) {
                    // Register before any body intake or permit decision, and release only after
                    // business transport, session registration and the target exchange close.
                    synchronized (probeActivity) { probesInFlight++; }
                    trackedProbe = true;
                    probe(exchange,request);
                } else if ("POST".equals(request.method())) {
                    post(exchange, request);
                } else if ("GET".equals(request.method())) {
                    var admitted = wire.admit(request, 0);
                    if (admitted.isEmpty()) { empty(exchange, 403); return; }
                    if (!streams.tryAcquire()) { empty(exchange, 503); return; }
                    try { stream(exchange, admitted.get()); }
                    finally { streams.release(); }
                } else empty(exchange, 403);
            } catch (LegacyMcpCommittedAccess.Unavailable denied) {
                empty(exchange, 503);
            }
        } finally {
            if (trackedProbe) synchronized (probeActivity) { probesInFlight--; }
        }
    }

    private void post(HttpExchange exchange, LegacyMcpPrivateRequests.Request request) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(LegacyMcpBusinessTransport.MAX_JSON_BYTES + 1);
        if (body.length > LegacyMcpBusinessTransport.MAX_JSON_BYTES) { empty(exchange, 413); return; }
        // Syntax validation and the final permission lookup both follow bounded intake; no partial
        // or ambiguous JSON reaches the business endpoint. Do not surface parser diagnostics.
        if (!json(body)) { empty(exchange, 400); return; }
        var admitted = wire.admit(request, body.length);
        if (admitted.isEmpty()) { empty(exchange, 403); return; }
        try { business.post(admitted.get(), body); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); empty(exchange, 503); return; }
        catch (IOException e) { empty(exchange, 502); return; }
        empty(exchange, 202);
    }

    private void probe(HttpExchange exchange, LegacyMcpPrivateRequests.Request request) throws IOException {
        if ("POST".equals(request.method())) {
            byte[] body=exchange.getRequestBody().readNBytes(LegacyMcpProbeMessages.MAX_BYTES+1);
            if (body.length>LegacyMcpProbeMessages.MAX_BYTES) { empty(exchange,413); return; }
            var admitted=wire.admitProbePost(request,body);
            if (admitted.isEmpty()) { empty(exchange,403); return; }
            try { business.postProbe(admitted.get()); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); empty(exchange,503); return; }
            catch (IOException e) { empty(exchange,502); return; }
            empty(exchange,202);
        } else if ("GET".equals(request.method())) {
            var admitted=wire.admitProbeGet(request);
            if (admitted.isEmpty()) { empty(exchange,403); return; }
            if (!probeStreams.tryAcquire()) { empty(exchange,503); return; }
            try {
                // Keep the combined number bounded without letting the probe use all available slots.
                if (!streams.tryAcquire()) { empty(exchange,503); return; }
                try { probeStream(exchange,admitted.get()); }
                finally { streams.release(); }
            } finally { probeStreams.release(); }
        } else empty(exchange,403);
    }

    private void probeStream(HttpExchange exchange, LegacyMcpPrivateRequests.ProbeStream admitted) throws IOException {
        var window=new StreamWindow(Math.min(PROBE_LIFETIME_NANOS,totalNanos));
        var endpoint=new java.util.concurrent.atomic.AtomicReference<String>();
        try (window) {
            if (!admitted.current() || window.expired()) { empty(exchange,503); return; }
            try (var input=business.openProbe(admitted.admission())) {
                window.attach(input);
                var monitor=probeWatch.scheduleWithFixedDelay(()->{
                    try {
                        if (admitted.current()) return;
                        if (admitted.wasWithdrawn()) { window.expire(false,true); return; }
                    } catch (LegacyMcpCommittedAccess.Unavailable inactive) { /* fail closed without a marker */ }
                    window.expire(false);
                },1,1,TimeUnit.SECONDS);
                try {
                    LegacyMcpSseRelay.relay(input,()->{
                        // Check committed state again before delivering the rewritten endpoint.
                        if (!admitted.current()) throw new IOException("Inactive legacy MCP release probe");
                        return startStream(exchange,window);
                    },event->{
                        var registration=admitted.register(event);
                        endpoint.set(registration.publicMessagePath());
                        return registration;
                    },()->{
                        if (window.expired()) throw new IOException("Inactive legacy MCP release probe");
                    });
                } finally { monitor.cancel(true); }
            }
        } catch (IOException | InterruptedException failed) {
            if (failed instanceof InterruptedException && !window.expired()) Thread.currentThread().interrupt();
            if (exchange.getResponseCode()<0) empty(exchange,window.expired()?504:502);
        }
        // Only this worker writes frames. The watcher has stopped the upstream reader and the relay
        // has removed the session registration. Transport and storage failures do not emit this event.
        if (window.withdrawn() && exchange.getResponseCode()==200 && endpoint.get()!=null) {
            var data=LegacyMcpProbeStreamEnd.data(admitted.authorization(),endpoint.get());
            var body=exchange.getResponseBody();
            body.write(("event: "+LegacyMcpProbeStreamEnd.EVENT+"\ndata: "+data+"\n\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            body.flush();
        }
    }

    private static boolean json(byte[] body) {
        // Require UTF-8 explicitly instead of using Jackson's UTF-16/UTF-32 autodetection.
        try {
            var utf8 = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body));
            var node = JSON.readTree(utf8.toString());
            return node != null && (node.isObject() || node.isArray());
        } catch (java.nio.charset.CharacterCodingException | tools.jackson.core.JacksonException rejected) { return false; }
    }

    private void stream(HttpExchange exchange, LegacyMcpGuardedExchange.Admission admission) throws IOException {
        var window = new StreamWindow(totalNanos);
        try (window; var input = business.open(admission)) {
            window.attach(input);
            LegacyMcpSseRelay.relay(input, () -> startStream(exchange,window),
                sessions, mount.mount(), admission.decision(), mount.businessOrigin());
        } catch (IOException | InterruptedException failed) {
            if (failed instanceof InterruptedException && !window.expired()) Thread.currentThread().interrupt();
            if (exchange.getResponseCode() < 0) {
                exchange.getResponseHeaders().remove("Content-Type");
                empty(exchange, window.expired() ? 504 : 502);
            }
        }
    }

    private static java.io.OutputStream startStream(HttpExchange exchange, StreamWindow window) throws IOException {
        window.endpoint();
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, 0);
        return exchange.getResponseBody();
    }

    private final class StreamWindow implements AutoCloseable {
        private final long start = System.nanoTime();
        private final Thread worker = Thread.currentThread();
        private final ScheduledFuture<?> first = timers.schedule(() -> expire(true), firstNanos, TimeUnit.NANOSECONDS);
        private final ScheduledFuture<?> total;

        StreamWindow(long lifetime) {
            total = timers.schedule(() -> expire(false),lifetime,TimeUnit.NANOSECONDS);
        }
        private InputStream input;
        private boolean opened;
        private boolean expired;
        private boolean withdrawn;
        private boolean closed;
        private boolean ownInterrupt;

        synchronized void attach(InputStream input) throws IOException {
            this.input = input;
            if (expired || System.nanoTime() - start >= firstNanos) { expired = true; throw new IOException("SSE deadline"); }
        }

        synchronized void endpoint() throws IOException {
            if (expired || System.nanoTime() - start >= firstNanos) { expired = true; throw new IOException("SSE deadline"); }
            opened = true;
            first.cancel(false);
        }

        private void expire(boolean beforeEndpoint) { expire(beforeEndpoint,false); }

        private void expire(boolean beforeEndpoint,boolean withdrawn) {
            InputStream upstream;
            synchronized (this) {
                if (closed || expired || (beforeEndpoint && opened)) return;
                expired = true;
                this.withdrawn = opened && withdrawn;
                upstream = input;
                ownInterrupt = !worker.isInterrupted();
                worker.interrupt();
            }
            if (upstream != null) try { upstream.close(); } catch (IOException ignored) { }
        }

        synchronized boolean expired() { return expired; }
        synchronized boolean withdrawn() { return withdrawn; }

        @Override public synchronized void close() {
            closed = true;
            first.cancel(false);
            total.cancel(false);
            // A timer belonging to this request must not interrupt the pool's next request.
            if (ownInterrupt) Thread.interrupted();
        }
    }

    private void witness(HttpExchange exchange,LegacyMcpPrivateRequests.Request request) throws IOException {
        if (!witnessGet(exchange) || !mount.targetAuthority().equals(exchange.getRequestHeaders().getFirst("Host"))
                || exchange.getRequestHeaders().get("Host").size()!=1) { empty(exchange,403); return; }
        if (!request.rawTarget().equals(WITNESS_ROOT+"generation")) {
            var scope=DRAIN.matcher(request.rawTarget());
            if (!scope.matches()) { empty(exchange,403); return; }
            if (!recoveryDrained(scope.group(1),scope.group(2),scope.group(3))) { empty(exchange,409); return; }
        }
        exchange.getResponseHeaders().set(GENERATION_HEADER,targetGeneration);
        empty(exchange,200);
    }

    private static boolean witnessGet(HttpExchange exchange) {
        var headers=exchange.getRequestHeaders();
        var length=headers.get("Content-Length");
        return "GET".equals(exchange.getRequestMethod()) && (length==null || length.equals(java.util.List.of("0")))
            && !headers.containsKey("Transfer-Encoding") && !headers.containsKey("Authorization")
            && !headers.containsKey(LegacyMcpGuardedExchange.PROOF_HEADER);
    }

    private static String peerPin(HttpExchange exchange) {
        if (!(exchange instanceof HttpsExchange tls)) return null;
        try {
            var cert = tls.getSSLSession().getPeerCertificates()[0];
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
        } catch (GeneralSecurityException | javax.net.ssl.SSLPeerUnverifiedException | IndexOutOfBoundsException rejected) { return null; }
    }

    private static void empty(HttpExchange exchange, int status) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Connection", "close");
        exchange.sendResponseHeaders(status, -1);
    }

    private static ThreadPoolExecutor pool(String name, int size) {
        return new ThreadPoolExecutor(size, size, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofPlatform().daemon().name(name+"-", 0).factory());
    }

    @Override public void close() {
        if (!accepting.getAndSet(false)) return;
        auth.stop(0);
        target.stop(0);
        authPool.shutdownNow();
        targetPool.shutdownNow();
        timers.shutdownNow();
        probeWatch.shutdownNow();
    }
}
