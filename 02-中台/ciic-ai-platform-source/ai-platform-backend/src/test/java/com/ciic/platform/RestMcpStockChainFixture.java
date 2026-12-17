package com.ciic.platform;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Disposable host loopback owner and business witnesses for the stock gateway acceptance driver. */
final class RestMcpStockChainFixture {
    private static final InetAddress LOCAL = InetAddress.getLoopbackAddress();
    static final String CERT_HOST = "rest-chain.fixture.invalid";
    private static final String BUSINESS_HOST = "rest-chain-business.fixture.invalid";

    static void run(Path work, RestMcpCommittedAccess access, RestMcpCommittedAccess.Mount mount,
                    RestMcpAggregateProjection.Plan plan, String key, Runnable revoke) throws Exception {
        if (!work.equals(work.toRealPath()) || !LOCAL.getHostAddress().equals("127.0.0.1"))
            throw new IllegalArgumentException("Expected an owned work directory and IPv4 loopback");
        var cert = LegacyMcpPrivateHttpTest.readKeyStore(work.resolve("listener.p12"));
        var peer = LegacyMcpPrivateHttpTest.readKeyStore(work.resolve("gateway.p12"));
        var pin = LegacyMcpPrivateHttpTest.digest(peer);
        LegacyMcpPrivateHttpTest.keyStore(work, BUSINESS_HOST);
        LegacyMcpPrivateHttpTest.keyStore(work, "rest-chain-owner.fixture.invalid");
        var biz = LegacyMcpPrivateHttpTest.readKeyStore(work.resolve(BUSINESS_HOST + ".p12"));
        var owner = LegacyMcpPrivateHttpTest.readKeyStore(work.resolve("rest-chain-owner.fixture.invalid.p12"));
        var businessTls = LegacyMcpPrivateHttpTest.tls(biz, owner);
        var first = plan.members().getFirst();
        var second = plan.members().getLast();
        try (var a = new Target(work, first, businessTls, "{\"room\":3}");
             var b = new Target(work, second, businessTls, "{}")) {
            var boundA = a.destination(pin, "a".repeat(64));
            var boundB = b.destination(pin, "b".repeat(64));
            var byMember = Map.of(first, boundA.binding(), second, boundB.binding());
            var guard = new RestMcpGuardedCall(access, mount,
                decision -> Optional.ofNullable(byMember.get(decision.member())), pin);
            var registration = new RestMcpPrivateHttp.Registration("higress-gateway", mount.path(), first.wireToolName(), guard);
            var listener = new RestMcpPrivateHttp.Listener(new InetSocketAddress(LOCAL, 0), LegacyMcpPrivateHttpTest.tls(cert, peer));
            var decisions = new Decisions(work.resolve("private-decisions"));
            try (var dispatch = new RestMcpBusinessHttps(List.of(boundA, boundB),
                     LegacyMcpPrivateHttpTest.tls(owner, biz), Duration.ofSeconds(3));
                 var privateHttp = new RestMcpPrivateHttp(listener, listener, CERT_HOST, "/issue", Map.of(pin, registration), dispatch, decisions::append)) {
                // Keep the synthetic credential only in the temporary directory owned by the driver.
                publish(work, "ready", CapabilityModels.encode(Map.of("entry", mount.entryIngress(), "path", mount.path(),
                    "issuerPort", privateHttp.issuerAddress().getPort(), "targetPort", privateHttp.targetAddress().getPort(),
                    "members", List.of(metadata(first), metadata(second)), "key", key)));
                long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
                boolean revoked = false;
                while (!Files.exists(work.resolve("finish"))) {
                    if (System.nanoTime() - deadline >= 0) throw new IOException("Stock REST chain fixture timed out");
                    if (!revoked && Files.exists(work.resolve("revoke"))) {
                        revoke.run();
                        revoked = true;
                        publish(work, "revoked", "committed\n");
                    }
                    Thread.sleep(50);
                }
            }
        }
    }

    private record Decisions(Path path) {
        synchronized void append(RestMcpPrivateHttp.Decision decision) {
            try {
                Files.writeString(path, (decision.issuer()?"issuer":"target")+" "+decision.status()+" "+decision.disposition()+"\n",
                    StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            } catch (IOException unavailable) { throw new UncheckedIOException(unavailable); }
        }
    }

    private static Map<String,String> metadata(RestMcpAggregateProjection.Member member) {
        return Map.of("ingress", member.ingress(), "path", member.path(), "server", member.server(),
            "tool", member.tool().name(), "wireName", member.wireToolName(), "targetPath", "/redeem" + member.path());
    }

    private static void publish(Path work, String name, String value) throws IOException {
        var next = work.resolve(name + ".new");
        Files.writeString(next, value);
        Files.move(next, work.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static final class Target implements AutoCloseable {
        private final HttpsServer server;
        private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final RestMcpAggregateProjection.Member member;
        private int accepted;
        private int total;

        Target(Path work, RestMcpAggregateProjection.Member member, SSLContext tls, String expectedBody) throws IOException {
            this.member = member;
            server = HttpsServer.create(new InetSocketAddress(LOCAL, 0), 8);
            server.setExecutor(executor);
            server.setHttpsConfigurator(new HttpsConfigurator(tls) {
                @Override public void configure(HttpsParameters parameters) {
                    var settings = tls.getDefaultSSLParameters();
                    settings.setNeedClientAuth(true);
                    parameters.setSSLParameters(settings);
                }
            });
            var evidence = "arrivals-" + member.tool().name();
            publish(work, evidence, "0 0\n");
            server.createContext("/", request -> {
                try (request) {
                    var headers = request.getRequestHeaders();
                    var body = new String(request.getRequestBody().readNBytes(RestMcpGuardedCall.MAX_BODY + 1), UTF_8);
                    boolean matched = request.getRequestURI().toString().equals(member.tool().path())
                        && request.getRequestMethod().equals("POST") && expectedBody.equals(body)
                        && !headers.containsKey("Authorization") && !headers.containsKey(RestMcpGuardedCall.PROOF_HEADER)
                        && headers.keySet().stream().noneMatch(h -> h.regionMatches(true, 0, "X-Forwarded-", 0, 12));
                    synchronized (this) {
                        total++;
                        if (matched) accepted++;
                        publish(work, evidence, total + " " + accepted + "\n");
                    }
                    if (!matched) { request.sendResponseHeaders(422, -1); return; }
                    byte[] result = CapabilityModels.encode(Map.of("fixture", member.tool().name())).getBytes(UTF_8);
                    request.getResponseHeaders().set("Content-Type", "application/json");
                    request.sendResponseHeaders(200, result.length);
                    request.getResponseBody().write(result);
                }
            });
            server.start();
        }

        RestMcpBusinessHttps.Destination destination(String pin, String version) {
            var origin = URI.create("https://" + BUSINESS_HOST + ":" + server.getAddress().getPort());
            var binding = new RestMcpGuardedCall.Binding(pin, version, member.sourceId(), member.ingress(),
                CERT_HOST, "/redeem" + member.path(), origin);
            return new RestMcpBusinessHttps.Destination(binding, member.tool().path(), LOCAL);
        }

        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
