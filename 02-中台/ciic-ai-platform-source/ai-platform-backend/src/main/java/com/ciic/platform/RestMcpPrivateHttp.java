package com.ciic.platform;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Private ext-auth and translated-target wire adapter. Keep it off the Market HTTP server.
 * The TLS leaf pin selects the same guard instance at both sockets. Never enroll the stock
 * route-level shared client certificate as if it identified an individual running receiver. */
final class RestMcpPrivateHttp implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String AUTH = "Bearer sk-[A-Za-z0-9_-]{43}";
    private static final Set<String> DISCOVERY = Set.of("initialize", "ping", "tools/list", "notifications/initialized");
    // A non-ticket value overwrites a caller-supplied proof even on an authorized discovery request.
    private static final String NO_PROOF = "none";

    record Listener(InetSocketAddress bind, SSLContext tls) {
        Listener {
            if (bind == null || bind.isUnresolved() || bind.getAddress().isAnyLocalAddress() || tls == null)
                throw new IllegalArgumentException("Private REST MCP listener requires a specific interface and TLS");
        }
    }
    record Registration(String publicAuthority, String publicPath, String discoveryTool, RestMcpGuardedCall guard) {
        Registration {
            if (!LegacyMcpGuardedExchange.authority(publicAuthority) || !LegacyMcpRoute.safePath(publicPath)
                || discoveryTool == null || !discoveryTool.matches("rest-[0-9a-f]{24}___[A-Za-z][A-Za-z0-9_.-]{0,63}")
                || guard == null || !publicPath.equals(guard.publicPath())) throw new IllegalArgumentException("Invalid private REST MCP registration");
        }
    }
    record Response(int status, byte[] json) {
        Response {
            if (status < 200 || status >= 600 || status >= 300 && status < 400 || json == null
                || json.length > 1024 * 1024 || (status == 204 || status == 205) && json.length != 0)
                throw new IllegalArgumentException("Invalid REST MCP business response");
            json = json.clone();
        }
        @Override public byte[] json() { return json.clone(); }
    }

    enum Disposition {
        STOPPED, PEER_NOT_ENROLLED, WRONG_METHOD, WRONG_LISTENER_AUTHORITY, WRONG_LISTENER_PATH,
        INVALID_BODY, INVALID_HEADER, FORWARDED_HOST, FORWARDED_PATH, FORWARDED_SCHEME, FORWARDED_METHOD,
        MISSING_OR_INVALID_KEY, INVALID_RPC, UNSUPPORTED_RPC, COMMITTED_ACCESS_DENIED,
        DISCOVERY_ALLOWED, TICKET_ISSUED, TARGET_PROOF_DENIED, TARGET_DISPATCHED, TARGET_IO_FAILED, UNAVAILABLE
    }
    record Decision(boolean issuer, int status, Disposition disposition) {}

    static final String READINESS_PREFIX = "/_platform/rest-mcp/attest/";
    record Readiness(String observerPin, String targetAuthority, Receipt receipt) {
        Readiness {
            if (observerPin == null || !observerPin.matches("[0-9a-f]{64}") || receipt == null
                || !LegacyMcpGuardedExchange.authority(targetAuthority)) throw new IllegalArgumentException("Invalid private observer");
        }
    }
    @FunctionalInterface interface Receipt {
        byte[] respond(boolean issuer, String nonce) throws IOException;
    }

    private final Readiness readiness;
    private final Consumer<Decision> diagnostics;
    private final HttpsServer issuer;
    private final HttpsServer target;
    private final ThreadPoolExecutor issuePool;
    private final ThreadPoolExecutor targetPool;
    private final AtomicBoolean accepting = new AtomicBoolean();
    private final String issuerAuthority;
    private final String issuerPath;
    private final Map<String, Registration> peers;
    private final RestMcpGuardedCall.Business<Response> business;

    RestMcpPrivateHttp(Listener issue, Listener receive, String issuerAuthority, String issuerPath,
                       Map<String, Registration> peers, RestMcpGuardedCall.Business<Response> business) throws IOException {
        this(issue,receive,issuerAuthority,issuerPath,peers,business,null);
    }

    /** Optional observer receives only fixed decisions, never wire data or credentials. */
    RestMcpPrivateHttp(Listener issue, Listener receive, String issuerAuthority, String issuerPath,
                       Map<String, Registration> peers, RestMcpGuardedCall.Business<Response> business,
                       Consumer<Decision> diagnostics) throws IOException {
        this(issue,receive,issuerAuthority,issuerPath,peers,business,diagnostics,null);
    }

    RestMcpPrivateHttp(Listener issue, Listener receive, String issuerAuthority, String issuerPath,
                       Map<String, Registration> peers, RestMcpGuardedCall.Business<Response> business,
                       Consumer<Decision> diagnostics, Readiness readiness) throws IOException {
        this.diagnostics = diagnostics;
        this.readiness = readiness;
        if (readiness != null && (issuerPath == null || issuerPath.startsWith(READINESS_PREFIX)
            || peers != null && peers.containsKey(readiness.observerPin()))) throw new IllegalArgumentException("Invalid private observer boundary");
        if (!LegacyMcpGuardedExchange.authority(issuerAuthority) || !LegacyMcpRoute.safePath(issuerPath)
            || "/".equals(issuerPath) || peers == null || peers.isEmpty() || peers.size() > 32)
            throw new IllegalArgumentException("Invalid private REST MCP listener registration");
        this.peers = Map.copyOf(peers);
        this.peers.forEach((pin, registration) -> {
            if (!pin.equals(registration.guard().receiver()))
                throw new IllegalArgumentException("REST MCP receiver identity does not match its TLS pin");
        });
        this.issuerAuthority = issuerAuthority;
        this.issuerPath = issuerPath;
        this.business = Objects.requireNonNull(business);
        issuePool = pool("rest-mcp-issue");
        targetPool = pool("rest-mcp-receive");
        HttpsServer first = null;
        HttpsServer second = null;
        try {
            first = listener(issue, issuePool, true);
            second = listener(receive, targetPool, false);
            first.bind(issue.bind(), 16);
            first.start();
            second.bind(receive.bind(), 16);
            second.start();
        } catch (IOException | RuntimeException failed) {
            if (first != null) first.stop(0);
            if (second != null) second.stop(0);
            issuePool.shutdownNow();
            targetPool.shutdownNow();
            throw new IOException("REST MCP private listeners failed to start");
        }
        issuer = first;
        target = second;
        accepting.set(true);
    }

    InetSocketAddress issuerAddress() { return issuer.getAddress(); }
    InetSocketAddress targetAddress() { return target.getAddress(); }

    private HttpsServer listener(Listener config, ThreadPoolExecutor executor, boolean issue) throws IOException {
        var server = HttpsServer.create();
        server.setHttpsConfigurator(new HttpsConfigurator(config.tls()) {
            @Override public void configure(HttpsParameters parameters) {
                var options = getSSLContext().getDefaultSSLParameters();
                options.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                options.setNeedClientAuth(true);
                parameters.setSSLParameters(options);
            }
        });
        server.setExecutor(executor);
        server.createContext("/", exchange -> serve(exchange, issue));
        return server;
    }

    private void record(boolean issuer, int status, Disposition disposition) {
        if (diagnostics == null) return;
        try { diagnostics.accept(new Decision(issuer,status,disposition)); }
        catch (RuntimeException ignored) { /* Diagnostics never change the access decision. */ }
    }

    private void finish(HttpExchange exchange, boolean issuer, int status, Disposition disposition) throws IOException {
        record(issuer,status,disposition);
        reply(exchange,status);
    }

    private void serve(HttpExchange exchange, boolean issue) throws IOException {
        try (exchange) {
            if (!accepting.get()) { finish(exchange,issue,503,Disposition.STOPPED); return; }
            String pin = peer(exchange);
            var path = exchange.getRequestURI().toString();
            if (readiness != null && path.startsWith(READINESS_PREFIX)) {
                attest(exchange, issue, pin, path.substring(READINESS_PREFIX.length()));
                return;
            }
            var registration = pin != null ? peers.get(pin) : null;
            if (registration == null) { finish(exchange,issue,403,Disposition.PEER_NOT_ENROLLED); return; }
            try {
                if (!"POST".equals(exchange.getRequestMethod())) { finish(exchange,issue,405,Disposition.WRONG_METHOD); return; }
                String host = header(exchange, "Host");
                if (issue ? !issuerAuthority.equals(host) : !LegacyMcpGuardedExchange.authority(host)) {
                    finish(exchange,issue,403,Disposition.WRONG_LISTENER_AUTHORITY); return;
                }
                if (issue ? !issuerPath.equals(path) : !LegacyMcpRoute.safePath(path)) {
                    finish(exchange,issue,403,Disposition.WRONG_LISTENER_PATH); return;
                }
                byte[] body = body(exchange);
                if (body == null) { finish(exchange,issue,400,Disposition.INVALID_BODY); return; }
                if (issue) { authorize(exchange, registration, body); return; }
                java.util.Optional<Response> result;
                try {
                    result = registration.guard().execute(host, path, "POST", header(exchange, RestMcpGuardedCall.PROOF_HEADER),
                        body, business);
                } catch (IOException unavailable) { finish(exchange,false,502,Disposition.TARGET_IO_FAILED); return; }
                if (result.isEmpty()) { finish(exchange,false,403,Disposition.TARGET_PROOF_DENIED); return; }
                var response = result.get();
                byte[] json = response.json();
                record(false,response.status(),Disposition.TARGET_DISPATCHED);
                if (json.length == 0) { reply(exchange, response.status()); return; }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.sendResponseHeaders(response.status(), json.length);
                exchange.getResponseBody().write(json);
            } catch (BadHeader rejected) { finish(exchange,issue,400,Disposition.INVALID_HEADER); }
            catch (RestMcpCommittedAccess.Unavailable unavailable) { finish(exchange,issue,503,Disposition.UNAVAILABLE); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); finish(exchange,issue,503,Disposition.UNAVAILABLE); }
        }
    }

    private void attest(HttpExchange exchange, boolean issuer, String pin, String nonce) throws IOException {
        if (!readiness.observerPin().equals(pin) || !"GET".equals(exchange.getRequestMethod())
            || !nonce.matches("[0-9a-f]{64}")) { reply(exchange,403); return; }
        try {
            if (!(issuer ? issuerAuthority : readiness.targetAuthority()).equals(header(exchange,"Host"))
                || header(exchange,"Transfer-Encoding") != null
                || header(exchange,"Content-Length") != null && !"0".equals(header(exchange,"Content-Length"))) {
                reply(exchange,403); return;
            }
            byte[] bytes;
            try { bytes = readiness.receipt().respond(issuer,nonce); }
            catch (IOException unavailable) { reply(exchange,503); return; }
            if (bytes == null) { reply(exchange,409); return; }
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("Connection", "close");
            exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (BadHeader malformed) { reply(exchange,400); }
    }

    private void authorize(HttpExchange exchange, Registration registration, byte[] body) throws IOException {
        if (!registration.publicAuthority().equals(header(exchange, "X-Forwarded-Host"))) {
            finish(exchange,true,403,Disposition.FORWARDED_HOST); return;
        }
        if (!registration.publicPath().equals(header(exchange, "X-Forwarded-Uri"))) {
            finish(exchange,true,403,Disposition.FORWARDED_PATH); return;
        }
        if (!"https".equals(header(exchange, "X-Forwarded-Proto"))) {
            finish(exchange,true,403,Disposition.FORWARDED_SCHEME); return;
        }
        if (!"POST".equals(header(exchange, "X-Forwarded-Method"))) {
            finish(exchange,true,403,Disposition.FORWARDED_METHOD); return;
        }
        var auth = header(exchange, "Authorization");
        if (auth == null || !auth.matches(AUTH)) { finish(exchange,true,403,Disposition.MISSING_OR_INVALID_KEY); return; }
        String key = auth.substring(7);
        var request = RestMcpGuardedCall.object(body);
        if (request == null || !"2.0".equals(text(request.get("jsonrpc")))) {
            finish(exchange,true,400,Disposition.INVALID_RPC); return;
        }
        var method = text(request.get("method"));
        var id = request.get("id");
        String proof;
        Disposition success;
        if ("tools/call".equals(method)) {
            var params = request.get("params");
            if (!validId(id) || params == null || !params.isObject()) { finish(exchange,true,400,Disposition.INVALID_RPC); return; }
            var name = text(params.get("name"));
            var args = params.get("arguments");
            if (name == null || args != null && !args.isObject()) { finish(exchange,true,400,Disposition.INVALID_RPC); return; }
            proof = registration.guard().issue(key, name, args == null ? new byte[]{'{', '}'} : JSON.writeValueAsBytes(args)).orElse(null);
            success = Disposition.TICKET_ISSUED;
        } else if (method != null && DISCOVERY.contains(method)) {
            if (("notifications/initialized".equals(method) ? id != null : !validId(id))) { finish(exchange,true,400,Disposition.INVALID_RPC); return; }
            proof = registration.guard().permitsDiscovery(key, registration.discoveryTool()) ? NO_PROOF : null;
            success = Disposition.DISCOVERY_ALLOWED;
        } else { finish(exchange,true,403,Disposition.UNSUPPORTED_RPC); return; }
        if (proof == null) { finish(exchange,true,403,Disposition.COMMITTED_ACCESS_DENIED); return; }
        exchange.getResponseHeaders().set(RestMcpGuardedCall.PROOF_HEADER, proof);
        finish(exchange,true,200,success);
    }

    private static String text(JsonNode value) { return value != null && value.isTextual() ? value.asString() : null; }
    private static boolean validId(JsonNode id) { return id != null && (id.isTextual() || id.isIntegralNumber()); }

    private static byte[] body(HttpExchange exchange) throws IOException {
        if (header(exchange,"Content-Encoding") != null) return null;
        var length = header(exchange,"Content-Length");
        var transfer = header(exchange,"Transfer-Encoding");
        if (transfer != null && (length != null || !"chunked".equalsIgnoreCase(transfer))) return null;
        if (length != null && (!length.matches("[1-9][0-9]{0,4}") || Integer.parseInt(length) > RestMcpGuardedCall.MAX_BODY)) return null;
        var data = exchange.getRequestBody().readNBytes(RestMcpGuardedCall.MAX_BODY + 1);
        return data.length == 0 || data.length > RestMcpGuardedCall.MAX_BODY
            || length != null && data.length != Integer.parseInt(length) ? null : data;
    }

    private static String header(HttpExchange exchange, String name) {
        var values = exchange.getRequestHeaders().get(name);
        if (values == null) return null;
        if (values.size() != 1) throw new BadHeader();
        var value = values.getFirst();
        if (value.isEmpty() || value.length() > 2048 || value.chars().anyMatch(c -> c < 32 || c > 126 || c == ','))
            throw new BadHeader();
        return value;
    }

    private static String peer(HttpExchange exchange) {
        if (!(exchange instanceof HttpsExchange tls)) return null;
        try {
            var cert = tls.getSSLSession().getPeerCertificates()[0];
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
        } catch (GeneralSecurityException | SSLPeerUnverifiedException | IndexOutOfBoundsException e) { return null; }
    }

    private static void reply(HttpExchange exchange, int status) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Connection", "close");
        exchange.sendResponseHeaders(status, -1);
    }

    private static ThreadPoolExecutor pool(String purpose) {
        return new ThreadPoolExecutor(8, 8, 0L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16),
            Thread.ofPlatform().daemon().name(purpose + "-", 0).factory());
    }

    @Override public void close() {
        if (!accepting.getAndSet(false)) return;
        issuer.stop(0);
        target.stop(0);
        issuePool.shutdownNow();
        targetPool.shutdownNow();
    }

    private static final class BadHeader extends RuntimeException { }
}
