package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyMcpProtectedOwnerTest {
    static final String MOUNT = "/mcp-servers/owner";
    static final String PUBLIC = "gateway.example.test";
    static final String SIGNER = "signer.example.test";
    static final String SIGNER_PATH = "/internal/authorize";
    static final KeyVault VAULT = new KeyVault("10".repeat(32), "20".repeat(32));
    static final String SERVICE_KEY = "fixture-service-bearer-1234";
    @TempDir static Path work;
    static LegacyMcpPrivateHttpTest.FixtureTls signer, target, upstream;

    @BeforeAll static void trust() throws Exception {
        signer = LegacyMcpPrivateHttpTest.fixtureTls(Files.createDirectory(work.resolve("signer")));
        target = LegacyMcpPrivateHttpTest.fixtureTls(Files.createDirectory(work.resolve("target")));
        upstream = LegacyMcpPrivateHttpTest.fixtureTls(Files.createDirectory(work.resolve("business")));
    }

    private static LegacyMcpGuardedExchange.Deployment deployment(String origin) {
        var mount = new LegacyMcpCommittedAccess.Mount("cap-"+"1".repeat(32), "revision-"+"2".repeat(32),
            "interface-"+"3".repeat(32), MOUNT);
        var route = LegacyMcpRoute.read(MOUNT, "/business", "/business/sse").orElseThrow();
        return new LegacyMcpGuardedExchange.Deployment(mount, route, PUBLIC, PUBLIC, "/protected", URI.create(origin));
    }

    @Test void rejectsSharedTrustAndAmbiguousExposureBeforeOpeningSockets() {
        var a = listener(21245,signer);
        var b = listener(21246,target);
        var plan = deployment("https://business.example.test");
        var overlappingPin = new LegacyMcpPrivateHttp.Listener(b.bind(),b.tls(),a.gatewayPins());
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            plan,a,overlappingPin,SIGNER,SIGNER_PATH,upstream.noPeer()));
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            plan,a,new LegacyMcpPrivateHttp.Listener(b.bind(),a.tls(),b.gatewayPins()),SIGNER,SIGNER_PATH,upstream.noPeer()));
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            plan,a,b,SIGNER,SIGNER_PATH,a.tls()));
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            plan,a,b,PUBLIC,SIGNER_PATH,upstream.noPeer()));
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            plan,a,new LegacyMcpPrivateHttp.Listener(a.bind(),b.tls(),b.gatewayPins()),SIGNER,SIGNER_PATH,upstream.noPeer()));
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            plan,listener(0,signer),b,SIGNER,SIGNER_PATH,upstream.noPeer()));
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedOwner.Settings(
            deployment("http://business.example.test"),a,b,SIGNER,SIGNER_PATH,upstream.noPeer()));
    }

    @Test void bothRealSocketsRejectUnprovenRequestsWithoutReadingCredentials() throws Exception {
        var a = listener(freePort(),signer);
        var b = listener(freePortOtherThan(a.bind().getPort()),target);
        var source = mock(DataSource.class);
        var settings = settings(a,b);
        try (var owner = LegacyMcpProtectedOwner.start(settings,source,VAULT,SERVICE_KEY)) {
            assertDenied(signer,a,SIGNER,SIGNER_PATH);
            assertDenied(target,b,PUBLIC,"/protected/sse");
            assertThrows(IOException.class, () -> assertDenied(target,a,SIGNER,SIGNER_PATH));
            assertThrows(IOException.class, () -> assertDenied(signer,b,PUBLIC,"/protected/sse"));
            verifyNoInteractions(source);
        }
        try (var reused = LegacyMcpProtectedOwner.start(settings,source,VAULT,SERVICE_KEY)) {
            assertDenied(target,b,PUBLIC,"/protected/sse");
        }
    }

    @Test void deploymentTrustIsLoadedFromIndependentMaterialAndRealHandshakes() throws Exception {
        var signerCerts = work.resolve("signer");
        var targetCerts = work.resolve("target");
        var businessCerts = work.resolve("business");
        var one = material("signer",signerCerts,signer,freePort());
        var two = material("target",targetCerts,target,freePortOtherThan(one.bind().getPort()));
        var business = trustStore("business",businessCerts.resolve("localhost.p12"));
        var mount = deployment("https://business.example.test");
        var config = LegacyMcpOwnerTls.prepare(mount,one,two,SIGNER,SIGNER_PATH,business);
        var source = mock(DataSource.class);
        try (var owner = LegacyMcpProtectedOwner.start(config,source,VAULT,SERVICE_KEY)) {
            assertDenied(signer,config.signer(),SIGNER,SIGNER_PATH);
            assertDenied(target,config.target(),PUBLIC,"/protected/sse");
            assertThrows(IOException.class, () -> assertDenied(target,config.signer(),SIGNER,SIGNER_PATH));
            assertThrows(IOException.class, () -> assertDenied(signer,config.target(),PUBLIC,"/protected/sse"));
            verifyNoInteractions(source);
        }

        var reencoded = trustStore("same-key-different-file",signerCerts.resolve("fixture-gateway.p12"));
        var sharedTrust = new LegacyMcpOwnerTls.Inbound(two.bind(),two.identity(),reencoded,two.gatewayPins());
        var sharedIdentity = new LegacyMcpOwnerTls.Inbound(two.bind(),one.identity(),two.clientTrust(),two.gatewayPins());
        assertTrustRejected(mount,one,sharedTrust,business);
        assertTrustRejected(mount,one,sharedIdentity,business);
        assertTrustRejected(mount,one,two,one.clientTrust());
        assertTrustRejected(mount,one,two,one.identity()); // A key store is not a certificate-only trust store.
        assertTrustRejected(mount,one,two,store(work.resolve("missing.p12")));
        assertTrustRejected(mount,one,two,new LegacyMcpOwnerTls.Store(business.path(),"wrong".toCharArray()));
    }

    private static void assertTrustRejected(LegacyMcpGuardedExchange.Deployment deployment,
            LegacyMcpOwnerTls.Inbound signer, LegacyMcpOwnerTls.Inbound target, LegacyMcpOwnerTls.Store business) {
        var failure = assertThrows(IOException.class, () -> LegacyMcpOwnerTls.prepare(
            deployment,signer,target,SIGNER,SIGNER_PATH,business));
        assertEquals("Legacy MCP deployment trust is missing or invalid",failure.getMessage());
        assertNull(failure.getCause());
    }

    private static LegacyMcpOwnerTls.Inbound material(String label,Path fixture,
            LegacyMcpPrivateHttpTest.FixtureTls tls,int port) throws Exception {
        return new LegacyMcpOwnerTls.Inbound(bind(port),store(fixture.resolve("localhost.p12")),
            trustStore(label,fixture.resolve("fixture-gateway.p12")),Set.of(tls.peerPin()));
    }

    private static LegacyMcpOwnerTls.Store store(Path path) {
        return new LegacyMcpOwnerTls.Store(path,"fixture-pass".toCharArray());
    }

    private static LegacyMcpOwnerTls.Store trustStore(String label,Path identity) throws Exception {
        var key = store(identity);
        var keys = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(key.path())) { keys.load(stream,key.password()); }
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null,null);
        trust.setCertificateEntry("fixture-"+label,keys.getCertificate("fixture"));
        var out = store(work.resolve("trust-"+label+".p12"));
        try (var stream = Files.newOutputStream(out.path())) { trust.store(stream,out.password()); }
        return out;
    }

    @Test void failedTargetBindDoesNotLeaveSignerRunning() throws Exception {
        try (var occupied = new ServerSocket()) {
            occupied.bind(bind(0));
            var a = listener(freePort(),signer);
            var b = listener(occupied.getLocalPort(),target);
            assertThrows(IOException.class, () -> LegacyMcpProtectedOwner.start(settings(a,b),mock(DataSource.class),VAULT,SERVICE_KEY));
            try (var rebound = new ServerSocket()) { rebound.bind(a.bind()); }
        }
    }

    private static LegacyMcpProtectedOwner.Settings settings(LegacyMcpPrivateHttp.Listener a,LegacyMcpPrivateHttp.Listener b) {
        return new LegacyMcpProtectedOwner.Settings(deployment("https://business.example.test"),a,b,SIGNER,SIGNER_PATH,upstream.noPeer());
    }
    private static void assertDenied(LegacyMcpPrivateHttpTest.FixtureTls peer, LegacyMcpPrivateHttp.Listener listener,
                                     String authority,String path) throws Exception {
        try (var response = LegacyMcpPrivateHttpTest.send(peer.gateway(),listener.bind(),"GET",path,Map.of("Host",authority),null)) {
            assertEquals(403,response.status());
            assertFalse(response.headers().containsKey("x-platform-legacy-mcp-proof"));
        }
    }
    private static LegacyMcpPrivateHttp.Listener listener(int port,LegacyMcpPrivateHttpTest.FixtureTls fixture) {
        return new LegacyMcpPrivateHttp.Listener(bind(port),fixture.inbound(),Set.of(fixture.peerPin()));
    }
    private static InetSocketAddress bind(int port) { return new InetSocketAddress("127.0.0.1",port); }
    private static int freePort() throws IOException {
        try (var socket = new ServerSocket()) { socket.bind(bind(0)); return socket.getLocalPort(); }
    }
    private static int freePortOtherThan(int excluded) throws IOException {
        int port;
        do { port = freePort(); } while (port == excluded);
        return port;
    }
}
