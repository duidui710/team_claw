package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyMcpBusinessTransportTest {
    @TempDir static Path temp;
    private static final String WORKLOAD_BEARER = "local-only-workload-fixture";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static SSLContext serverTls, clientTls;
    private final LegacyMcpCommittedAccess.Mount mount = new LegacyMcpCommittedAccess.Mount(
        KeyVault.id("cap"),KeyVault.id("revision"),KeyVault.id("interface"),"/mcp-servers/fixture");
    private final LegacyMcpRoute route = new LegacyMcpRoute(mount.path(),"/business","/sse");
    private final LegacyMcpCommittedAccess.Decision app = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"),route);
    private record Request(String method, String path, List<String> headers, String authorization, String body) {}
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpsServer server;
    private URI origin;
    private volatile String serverMode = "normal";

    @BeforeAll static void tls() throws Exception {
        Path file = temp.resolve("fixture.p12");
        char[] password = "fixture-pass".toCharArray();
        var keytool = new ProcessBuilder(System.getProperty("java.home")+"/bin/keytool", "-genkeypair",
            "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
            "-ext", "SAN=dns:localhost", "-storetype", "PKCS12", "-keystore", file.toString(),
            "-storepass", String.valueOf(password), "-noprompt").redirectErrorStream(true)
            .redirectOutput(temp.resolve("keytool.log").toFile()).start();
        if (!keytool.waitFor(15,TimeUnit.SECONDS)) { keytool.destroyForcibly(); fail("Fixture certificate timed out"); }
        assertEquals(0,keytool.exitValue());
        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(file)) { keys.load(input,password); }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys,password);
        serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keyManagers.getKeyManagers(),null,null);
        var roots = KeyStore.getInstance("PKCS12");
        roots.load(null,null);
        roots.setCertificateEntry("local-only",keys.getCertificate("fixture"));
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(roots);
        clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null,trust.getTrustManagers(),null);
    }

    @BeforeEach void start() throws IOException {
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
        origin = URI.create("https://localhost:"+server.getAddress().getPort());
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        server.createContext("/",exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRequestMethod(),exchange.getRequestURI().toASCIIString(),
                    exchange.getRequestHeaders().keySet().stream().map(k -> k.toLowerCase(java.util.Locale.ROOT)).toList(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
                if (serverMode.equals("redirect")) {
                    exchange.getResponseHeaders().set("Location",origin.resolve("/wrong-target").toString());
                    exchange.sendResponseHeaders(307,-1);
                    return;
                }
                if (exchange.getRequestMethod().equals("POST")) {
                    exchange.getResponseHeaders().set("X-Fixture-Private", "not forwarded");
                    exchange.sendResponseHeaders(202,-1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=\"UTF-8\"");
                if (serverMode.equals("duplicate-type")) exchange.getResponseHeaders().add("Content-Type","application/json");
                if (serverMode.equals("encoded")) exchange.getResponseHeaders().set("Content-Encoding","gzip");
                var bytes = "event: endpoint\ndata: /business/messages?session_id=upstream-fixture\n\n".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void fixedRealTlsBusinessReceivesOnlyWorkloadIdentityAndProtocol() throws Exception {
        try (var transport = transport(origin,clientTls);
             var stream = transport.open(admit("/business/sse"))) {
            assertTrue(new String(stream.readAllBytes(),StandardCharsets.UTF_8).startsWith("event: endpoint\n"));
            transport.post(admit("/business/messages?session_id=upstream-fixture"),"{}".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(List.of("GET","POST"),requests.stream().map(Request::method).toList());
        assertEquals(List.of("/business/sse","/business/messages?session_id=upstream-fixture"),requests.stream().map(Request::path).toList());
        assertEquals(List.of("","{}"),requests.stream().map(Request::body).toList());
        for (var request : requests) {
            assertEquals("Bearer "+WORKLOAD_BEARER,request.authorization());
            assertTrue(request.headers().stream().noneMatch(h -> h.startsWith("x-") || h.equals("cookie")));
        }
    }

    @Test void tamperedAdmissionCannotSelectAnAlternateBusinessEndpoint() throws Exception {
        try (var transport = transport(origin,clientTls)) {
            assertThrows(IOException.class,() -> transport.open(admit("/business/sse?different=1")));
            assertThrows(IOException.class,() -> transport.post(admit("/business/sse"),new byte[]{1}));
            assertThrows(IOException.class,() -> transport.post(admit("/another-service/messages"),new byte[]{1}));
            assertThrows(IOException.class,() -> transport.post(admit("https://alternate.invalid/business/messages"),new byte[]{1}));
            assertThrows(IOException.class,() -> transport.post(admit("/business/messages"),new byte[LegacyMcpBusinessTransport.MAX_JSON_BYTES+1]));
        }
        assertTrue(requests.isEmpty());
    }

    @Test void failsClosedOnMissingTrustHostnameMismatchRedirectOrAmbiguousMedia() throws Exception {
        try (var transport = transport(origin,SSLContext.getDefault())) {
            assertThrows(IOException.class,() -> transport.open(admit("/business/sse")));
        }
        var alias = URI.create(origin.toString().replace("localhost","127.0.0.1"));
        try (var transport = transport(alias,clientTls)) {
            assertThrows(IOException.class,() -> transport.open(new LegacyMcpGuardedExchange.Admission(alias.resolve("/business/sse"),app)));
        }
        assertTrue(requests.isEmpty());
        try (var transport = transport(origin,clientTls)) {
            serverMode = "redirect";
            assertThrows(IOException.class,() -> transport.open(admit("/business/sse")));
            assertThrows(IOException.class,() -> transport.post(admit("/business/messages"),new byte[]{1}));
            serverMode = "duplicate-type";
            assertThrows(IOException.class,() -> transport.open(admit("/business/sse")));
            serverMode = "encoded";
            assertThrows(IOException.class,() -> transport.open(admit("/business/sse")));
        }
        assertEquals(List.of("/business/sse","/business/messages","/business/sse","/business/sse"),
            requests.stream().map(Request::path).toList());
        assertThrows(IllegalArgumentException.class,() -> transport(URI.create("http://localhost"),clientTls));
    }

    private LegacyMcpGuardedExchange.Admission admit(String target) {
        return new LegacyMcpGuardedExchange.Admission(origin.resolve(target),app);
    }
    private LegacyMcpBusinessTransport transport(URI uri, SSLContext trust) {
        return new LegacyMcpBusinessTransport(new LegacyMcpGuardedExchange.Deployment(mount,route,"market.invalid",
            "guarded.invalid","/guarded",uri),trust,WORKLOAD_BEARER,TIMEOUT);
    }
}
