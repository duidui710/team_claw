package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyMcpPrivateHttpTest {
    @TempDir static Path temp;
    private static final String PROOF = LegacyMcpGuardedExchange.PROOF_HEADER;
    private static final String WORKLOAD = "loopback-only-workload-credential";
    static final String KEY = "sk-"+"a".repeat(43);
    private static final String PRIVATE = "/service/messages?session_id=fixture-private";
    private static final InetSocketAddress LOCAL = new InetSocketAddress("127.0.0.1",0);
    private static SSLContext inbound, gateway, noPeer;
    private static String pin, otherPin;

    @BeforeAll static void tls() throws Exception {
        useTls(fixtureTls(temp));
    }

    static void useTls(FixtureTls pair) {
        pin = pair.peerPin(); otherPin = pair.listenerPin();
        inbound = pair.inbound(); gateway = pair.gateway(); noPeer = pair.noPeer();
    }

    static SSLContext fixtureGateway() { return gateway; }

    record FixtureTls(SSLContext inbound, SSLContext gateway, SSLContext noPeer, String peerPin, String listenerPin) { }

    static FixtureTls fixtureTls(Path directory) throws Exception {
        return fixtureTls(directory,"localhost");
    }

    static FixtureTls fixtureTls(Path directory,String serverName) throws Exception {
        keyStore(directory,serverName);
        keyStore(directory,"fixture-gateway");
        return loadFixtureTls(directory,serverName);
    }

    static FixtureTls loadFixtureTls(Path directory) throws Exception { return loadFixtureTls(directory,"localhost"); }

    private static FixtureTls loadFixtureTls(Path directory,String serverName) throws Exception {
        KeyStore listener = readKeyStore(directory.resolve(serverName+".p12")), peer = readKeyStore(directory.resolve("fixture-gateway.p12"));
        return new FixtureTls(tls(listener,peer), tls(peer,listener), tls(null,listener), digest(peer), digest(listener));
    }

    @Test void optedInProbeUsesTheTrustedListenersAndOnlyCanonicalMessagesReachBusiness() throws Exception {
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var list=LegacyMcpProbeMessages.list(UUID.randomUUID().toString());
        try (var f=new Fixture("probe",pin,Duration.ofSeconds(4),Duration.ofSeconds(20))) {
            assertThrows(IOException.class,()->{
                try (var ignored=f.probeAuthorize(noPeer,"GET",f.probePath+"/sse",Fixture.PROBE_AUTH)) { }
            });
            assertEquals(0,f.probeReads.get());
            try (var denied=f.probeAuthorize(gateway,"GET",f.probePath+"/sse","Bearer "+KEY)) {
                assertEquals(403,denied.status());
            }
            String proof=f.probeProof("GET",f.probePath+"/sse");
            try (var denied=f.probeRequest("GET","/target/sse",proof,null)) { assertEquals(403,denied.status()); }
            try (var denied=f.probeRequest("GET",f.probeTarget+"/wrong",proof,null)) { assertEquals(403,denied.status()); }
            try (var denied=f.probeRequest("GET",f.probeTarget+"/sse",proof,null)) { assertEquals(403,denied.status()); }
            assertEquals(0,f.gets.get());
            assertEquals(0,f.accessReads.get());

            try (var stream=f.probeRequest("GET",f.probeTarget+"/sse",f.probeProof("GET",f.probePath+"/sse"),null)) {
                assertEquals(200,stream.status());
                var endpoint=stream.chunk();
                var path=endpoint.split("\n")[1].substring("data: ".length());
                assertTrue(path.startsWith(f.probePath+"/messages?session_id="));
                assertFalse(endpoint.contains(PRIVATE));
                var target=f.probeTarget+path.substring(f.probePath.length());
                var deniedBody=json.writeValueAsString(Map.of("jsonrpc","2.0","id",UUID.randomUUID().toString(),"method","tools/call"));
                try (var denied=f.probeRequest("POST",target,f.probeProof("POST",path),deniedBody)) {
                    assertEquals(403,denied.status());
                }
                assertEquals(0,f.posts.get());
                try (var allowed=f.probeRequest("POST",target,f.probeProof("POST",path),"  "+json.writeValueAsString(list)+" ")) {
                    assertEquals(202,allowed.status());
                }
                var upstream=f.probeBody.get();
                assertNotNull(upstream);
                assertEquals(json.valueToTree(list),json.readTree(upstream));
                assertEquals(upstream.strip(),upstream);
                assertEquals(1,f.posts.get());
                assertEquals(0,f.badBusinessRequests.get());
                String outstanding=f.probeProof("POST",path);
                f.failedState.set(true);
                try (var denied=f.probeRequest("POST",target,outstanding,json.writeValueAsString(list))) {
                    assertEquals(503,denied.status());
                }
                // Silent upstream; closure must be driven by the permit watcher, not an event.
                assertEquals("0",line(stream.input()));
                f.failedState.set(false);
                try (var denied=f.probeAuthorize(gateway,"POST",path,Fixture.PROBE_AUTH)) { assertEquals(403,denied.status()); }
                assertEquals(1,f.posts.get());
            }
            try (var stream=f.probeRequest("GET",f.probeTarget+"/sse",f.probeProof("GET",f.probePath+"/sse"),null)) {
                assertEquals(200,stream.status());
                String path=stream.chunk().split("\n")[1].substring("data: ".length());
                f.withdrawn.set(true);
                f.permit.set(false);
                var marker=stream.chunk();
                assertTrue(marker.equals("event: "+LegacyMcpProbeStreamEnd.EVENT+"\ndata: "+
                    LegacyMcpProbeStreamEnd.data(Fixture.PROBE_AUTH,path)+"\n\n"));
                assertEquals("0",line(stream.input()));
            }
            assertEquals(2,f.gets.get());
            assertEquals(1,f.posts.get());
            assertEquals(0,f.accessReads.get());
        }
    }

    @Test void recoveryCannotMissAProbeBetweenPermitReadAndBusinessEntry() throws Exception {
        try (var f = new Fixture("probe",pin,Duration.ofSeconds(3),Duration.ofSeconds(12));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var generation=f.server.targetGeneration();
            var proof=f.probeProof("GET",f.probePath+"/sse");
            f.pauseTargetAdmission.set(true);
            var pending=workers.submit(()->{
                try (var r=f.probeRequest("GET",f.probeTarget+"/sse",proof,null)) { return r.status(); }
            });
            try {
                assertTrue(f.admissionEntered.await(3,TimeUnit.SECONDS));
                f.permit.set(false);
                f.recovering.set(true);
                assertFalse(f.server.recoveryDrained(f.job,f.attempt,generation));
            } finally { f.allowAdmission.countDown(); }
            assertEquals(503,pending.get(5,TimeUnit.SECONDS));
            assertEquals(0,f.gets.get());
            awaitDrain(f,generation);
        }
    }

    @Test void recoveryWaitsForBothOriginalSseAndAdmittedPostAndRejectsStaleGenerationOrSqlFailure() throws Exception {
        try (var f = new Fixture("probe",pin,Duration.ofSeconds(3),Duration.ofSeconds(12));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var generation=f.server.targetGeneration();
            try (var stream=f.probeRequest("GET",f.probeTarget+"/sse",f.probeProof("GET",f.probePath+"/sse"),null)) {
                assertEquals(200,stream.status());
                String path=stream.chunk().split("\n")[1].substring("data: ".length());
                var target=f.probeTarget+path.substring(f.probePath.length());
                f.pauseBusinessPost.set(true);
                String postProof=f.probeProof("POST",path);
                var pending=workers.submit(()->{
                    try (var r=f.probeRequest("POST",target,postProof,
                            "{\"jsonrpc\":\"2.0\",\"id\":\""+UUID.randomUUID()+"\",\"method\":\"tools/list\"}")) { return r.status(); }
                });
                try {
                    assertTrue(f.postEntered.await(3,TimeUnit.SECONDS));
                    f.permit.set(false);
                    f.recovering.set(true);
                    assertFalse(f.server.recoveryDrained(f.job,f.attempt,generation));
                    assertEquals("0",line(stream.input()),"Cancellation must not emit a successful withdrawal marker");
                    assertFalse(f.server.recoveryDrained(f.job,f.attempt,generation),"The POST still has no upstream response");
                } finally { f.allowPost.countDown(); }
                assertEquals(202,pending.get(5,TimeUnit.SECONDS));
            }
            awaitDrain(f,generation);
            assertFalse(f.server.recoveryDrained(f.job,KeyVault.id("probe"),generation));
            try (var newer=new Fixture("probe",pin,Duration.ofSeconds(3),Duration.ofSeconds(12))) {
                newer.recovering.set(true);
                assertFalse(newer.server.recoveryDrained(newer.job,newer.attempt,generation));
                assertTrue(newer.server.recoveryDrained(newer.job,newer.attempt,newer.server.targetGeneration()));
            }
            f.failedState.set(true);
            assertFalse(f.server.recoveryDrained(f.job,f.attempt,generation));
            assertEquals(1,f.gets.get());
            assertEquals(1,f.posts.get());
        }
    }

    @Test void privateWitnessIsReadOnlyAndChecksTheOriginalListener() throws Exception {
        try (var f=new Fixture("probe",pin,Duration.ofSeconds(3),Duration.ofSeconds(12),0,0,true)) {
            var endpoint=LegacyMcpPrivateHttp.WITNESS_ROOT;
            var generation=f.server.targetGeneration();
            var host=Map.of("Host","target.fixture");
            var witness=tls(readKeyStore(temp.resolve("localhost.p12")),readKeyStore(temp.resolve("localhost.p12")));
            var generationHeader=LegacyMcpPrivateHttp.GENERATION_HEADER.toLowerCase(Locale.ROOT);
            try (var denied=send(gateway,f.server.targetAddress(),"GET",endpoint+"generation",host,null)) {
                assertEquals(403,denied.status());assertNull(denied.headers.get(generationHeader));
            }
            try (var allowed=send(witness,f.server.targetAddress(),"GET",endpoint+"generation",host,null)) {
                assertEquals(200,allowed.status());assertEquals(generation,allowed.headers.get(generationHeader));
                assertEquals("0",allowed.headers.get("content-length"));
            }
            var authorized=Map.of("Host","target.fixture","Authorization",Fixture.PROBE_AUTH,PROOF,f.probeProof("GET",f.probePath+"/sse"));
            try (var denied=send(witness,f.server.targetAddress(),"GET",f.probeTarget+"/sse",authorized,null)) {
                assertEquals(403,denied.status());assertEquals(0,f.gets.get());
            }
            var attempt=endpoint+"drain/"+f.job+"/"+f.attempt+"/";
            try (var open=send(witness,f.server.targetAddress(),"GET",attempt+generation,host,null)) {
                assertEquals(409,open.status());assertNull(open.headers.get(generationHeader));
            }
            f.permit.set(false);f.recovering.set(true);
            try (var stale=send(witness,f.server.targetAddress(),"GET",attempt+KeyVault.id("target"),host,null);
                 var drained=send(witness,f.server.targetAddress(),"GET",attempt+generation,host,null)) {
                assertEquals(409,stale.status());assertEquals(200,drained.status());
                assertEquals(generation,drained.headers.get(generationHeader));
            }
        }
    }

    private static void awaitDrain(Fixture f,String generation) throws InterruptedException {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        do {
            if (f.server.recoveryDrained(f.job,f.attempt,generation)) return;
            Thread.sleep(10);
        } while (System.nanoTime()<deadline);
        fail("The original target still reports preview activity");
    }

    @Test void twoSocketsRequireMtlsThenCheckProofAndCurrentAccessBeforeBusiness() throws Exception {
        try (var f = new Fixture("flow", pin, Duration.ofSeconds(3), Duration.ofSeconds(8))) {
            assertThrows(IOException.class, () -> {
                try (var ignored = f.authorize(noPeer,"GET", f.route.publicSsePath())) { }
            });
            assertEquals(0, f.accessReads.get());
            String good = f.proof("GET",f.route.publicSsePath());
            try (var missing = f.request("GET","/target/sse",null,null)) {
                assertEquals(403,missing.status);
            }
            assertEquals(0,f.gets.get());
            try (var open = f.request("GET","/target/sse",good,null)) {
                assertEquals(200,open.status);
                assertNull(open.headers.get(PROOF.toLowerCase(Locale.ROOT)));
                assertEquals("text/event-stream; charset=UTF-8",open.headers.get("content-type"));
                String event = open.chunk();
                assertTrue(event.startsWith("event: endpoint\ndata: "+f.mount.path()+"/messages?session_id="));
                assertFalse(event.contains(PRIVATE));
                String path = event.split("\n")[1].substring("data: ".length());
                String actual = "/target" + path.substring(f.mount.path().length());
                String post = f.proof("POST",path);
                try (var invalid = f.request("POST",actual,post,"{\"x\":1} {\"x\":2}")) {
                    assertEquals(400,invalid.status);
                }
                try (var accepted = f.request("POST",actual,post,"{\"id\":7}")) {
                    assertEquals(202,accepted.status);
                    assertNull(accepted.headers.get("x-fixture-private"));
                }
                try (var replay = f.request("POST",actual,post,"{\"id\":7}")) {
                    assertEquals(403,replay.status);
                }
                String beforeRevoke = f.proof("POST",path);
                f.permit.set(false);
                try (var refused = f.request("POST",actual,beforeRevoke,"{\"id\":8}")) {
                    assertEquals(403,refused.status);
                }
                assertEquals(1,f.posts.get());
                assertEquals(0,f.badBusinessRequests.get());
            }
        }
    }

    @Test void stateFailureReturnsUnavailableSpendsTheProofAndNeverReachesBusiness() throws Exception {
        try (var f = new Fixture("flow", pin, Duration.ofSeconds(3), Duration.ofSeconds(8))) {
            String proof = f.proof("GET",f.route.publicSsePath());
            f.failedState.set(true);
            try (var denied = f.request("GET","/target/sse",proof,null);
                 var auth = f.authorize(gateway,"GET",f.route.publicSsePath())) {
                assertEquals(503,denied.status);
                assertEquals(503,auth.status);
                assertNull(auth.headers.get(PROOF.toLowerCase(Locale.ROOT)));
            }
            f.failedState.set(false);
            try (var replay = f.request("GET","/target/sse",proof,null)) {
                assertEquals(403,replay.status);
            }
            assertEquals(0,f.gets.get());
        }
    }

    @Test void refusedCertificatePinDoesNotReachAuthorization() throws Exception {
        try (var f = new Fixture("flow",otherPin, Duration.ofSeconds(2), Duration.ofSeconds(5));
             var denied = f.authorize(gateway,"GET",f.route.publicSsePath())) {
            assertEquals(403,denied.status);
            assertNull(denied.headers.get(PROOF.toLowerCase(Locale.ROOT)));
            assertEquals(0,f.accessReads.get());
        }
    }

    @Test void malformedOrStalledFirstEndpointIsNeverCommittedAsPublicSse() throws Exception {
        for (var condition : Map.of("invalid",502,"stall",504).entrySet()) {
            try (var f = new Fixture(condition.getKey(),pin,Duration.ofSeconds(2),Duration.ofSeconds(6));
                 var denied = f.request("GET","/target/sse",f.proof("GET",f.route.publicSsePath()),null)) {
                assertEquals(condition.getValue(),denied.status);
                assertNull(denied.headers.get("content-type"));
                assertEquals(1,f.gets.get());
            }
        }
    }

    @Test void totalDeadlineUnregistersAnOtherwiseOpenStream() throws Exception {
        try (var f = new Fixture("flow",pin,Duration.ofSeconds(2),Duration.ofSeconds(3));
             var open = f.request("GET","/target/sse",f.proof("GET",f.route.publicSsePath()),null)) {
            assertEquals(200,open.status);
            String path = open.chunk().split("\n")[1].substring("data: ".length());
            assertNotNull(f.proof("POST",path));
            assertEquals("0",line(open.input)); // terminated chunked response, original business has not ended
            try (var denied = f.authorize(gateway,"POST",path)) {
                assertEquals(403,denied.status);
            }
            assertEquals(0,f.posts.get());
        }
    }

    @Test void backpressuredAndDisconnectedClientsReleaseTheirOriginalSessionAndStreamSlot() throws Exception {
        for (boolean drop : new boolean[]{true, false}) {
            var budget = Duration.ofSeconds(drop ? 12 : 5);
            try (var f = new Fixture("burst", Duration.ofSeconds(2), budget)) {
                var started = System.nanoTime();
                String proof = f.proof("GET",f.route.publicSsePath());
                try (var slow = send(gateway,f.server.targetAddress(),"localhost","GET","/target/sse",
                        Map.of("Host","target.fixture","Authorization","Bearer "+KEY,PROOF,proof),null,4096)) {
                    assertEquals(200,slow.status());
                    var path = slow.chunk().split("\n")[1].substring("data: ".length());
                    assertNotNull(f.proof("POST",path));
                    f.burstStart.countDown();
                    assertTrue(f.burstWriting.await(2,TimeUnit.SECONDS));
                    // Neither branch reads further from this socket. In the disconnect branch,
                    // reset it explicitly so the fixture does not wait on a graceful half-close.
                    if (drop) {
                        slow.socket().setSoLinger(true,0);
                        slow.close();
                    } else {
                        try (var occupied = f.request("GET","/target/sse",f.proof("GET",f.route.publicSsePath()),null)) {
                            assertEquals(503,occupied.status());
                        }
                    }
                    var deadline = started + (drop ? Duration.ofSeconds(7) : budget.plusSeconds(3)).toNanos();
                    // Wait without making unused authorizations that could fill the bounded proof
                    // store and make a 403 ambiguous even though the old stream was still live.
                    while (f.sessions.target(f.mount,f.owner,path).isPresent()) {
                        assertTrue(System.nanoTime()-deadline < 0, "Original backpressured session remained addressable");
                        Thread.sleep(120);
                    }
                    try (var authorization = f.authorize(gateway,"POST",path)) {
                        assertEquals(403,authorization.status());
                    }
                    assertEquals(0,f.posts.get());
                    try (var resumed = f.request("GET","/target/sse",f.proof("GET",f.route.publicSsePath()),null)) {
                        assertEquals(200,resumed.status());
                        assertNotEquals(path,resumed.chunk().split("\n")[1].substring("data: ".length()));
                    }
                }
            }
        }
    }

    static final class Fixture implements AutoCloseable {
        private static final String PROBE_AUTH="Bearer mp-"+"a".repeat(43);
        final String job=KeyVault.id("release");
        final String attempt=KeyVault.id("probe");
        final AtomicBoolean recovering=new AtomicBoolean(), pauseTargetAdmission=new AtomicBoolean(), pauseBusinessPost=new AtomicBoolean();
        final CountDownLatch admissionEntered=new CountDownLatch(1), allowAdmission=new CountDownLatch(1);
        final CountDownLatch postEntered=new CountDownLatch(1), allowPost=new CountDownLatch(1);
        final String probePath="/mcp-servers/"+LegacyMcpRevision.previewName(job);
        final String probeTarget="/target/"+LegacyMcpRevision.previewName(job);
        final AtomicInteger probeReads=new AtomicInteger();
        final AtomicReference<String> probeBody=new AtomicReference<>();
        final AtomicInteger accessReads = new AtomicInteger();
        final AtomicInteger gets = new AtomicInteger(), posts = new AtomicInteger(), badBusinessRequests = new AtomicInteger();
        final AtomicBoolean permit = new AtomicBoolean(true), failedState = new AtomicBoolean(), withdrawn = new AtomicBoolean();
        final CountDownLatch upstreamDone = new CountDownLatch(1);
        final CountDownLatch burstStart = new CountDownLatch(1), burstWriting = new CountDownLatch(1);
        final LegacyMcpCommittedAccess.Mount mount = new LegacyMcpCommittedAccess.Mount(
            KeyVault.id("cap"),KeyVault.id("revision"),KeyVault.id("interface"),"/mcp-servers/listener");
        final LegacyMcpRoute route = new LegacyMcpRoute(mount.path(),"/service","/sse");
        final LegacyMcpCommittedAccess.Decision owner = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"),route);
        final HttpsServer upstream;
        final LegacyMcpSessions sessions = new LegacyMcpSessions(System::nanoTime,Duration.ofMinutes(1),4);
        final java.util.concurrent.ExecutorService upstreamThreads = Executors.newVirtualThreadPerTaskExecutor();
        final LegacyMcpBusinessTransport business;
        final LegacyMcpPrivateHttp server;

        Fixture(String behavior, Duration first, Duration total) throws Exception {
            this(behavior, pin, first, total);
        }

        Fixture(String behavior, String authPin, Duration first, Duration total) throws Exception {
            this(behavior, authPin, first, total, 0, 0);
        }

        Fixture(String behavior, String authPin, Duration first, Duration total, int signerPort, int targetPort) throws Exception {
            this(behavior,authPin,first,total,signerPort,targetPort,false);
        }

        Fixture(String behavior,String authPin,Duration first,Duration total,int signerPort,int targetPort,
                boolean witness) throws Exception {
            upstream = HttpsServer.create(LOCAL,0);
            upstream.setExecutor(upstreamThreads);
            upstream.setHttpsConfigurator(new HttpsConfigurator(inbound));
            upstream.createContext("/", exchange -> {
                try (exchange) {
                    if (!("Bearer "+WORKLOAD).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                            || exchange.getRequestHeaders().containsKey(PROOF)) badBusinessRequests.incrementAndGet();
                    if ("POST".equals(exchange.getRequestMethod())) {
                        posts.incrementAndGet();
                        String payload=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
                        if ("probe".equals(behavior)) probeBody.set(payload);
                        if (!PRIVATE.equals(exchange.getRequestURI().toString())
                                || !"probe".equals(behavior) && !"{\"id\":7}".equals(payload)) {
                            badBusinessRequests.incrementAndGet();
                        }
                        if (pauseBusinessPost.get()) {
                            postEntered.countDown();
                            try { if (!allowPost.await(3,TimeUnit.SECONDS)) return; }
                            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
                        }
                        exchange.getResponseHeaders().set("X-Fixture-Private","never pass through");
                        exchange.sendResponseHeaders(202,-1);
                    } else {
                        gets.incrementAndGet();
                        if (!"/service/sse".equals(exchange.getRequestURI().toString())) badBusinessRequests.incrementAndGet();
                        exchange.getResponseHeaders().set("Content-Type","text/event-stream");
                        exchange.sendResponseHeaders(200,0);
                        if ("invalid".equals(behavior)) {
                            exchange.getResponseBody().write("event: endpoint\ndata: /outside/invalid\n\n".getBytes(StandardCharsets.UTF_8));
                        } else {
                            String event = "stall".equals(behavior) ? ": waiting\n\n" : "event: endpoint\ndata: "+PRIVATE+"\n\n";
                            exchange.getResponseBody().write(event.getBytes(StandardCharsets.UTF_8));
                            exchange.getResponseBody().flush();
                            try {
                                if ("burst".equals(behavior) && gets.get() == 1 && burstStart.await(8,TimeUnit.SECONDS)) {
                                    var bytes = ("data: " + "x".repeat(64 * 1024) + "\n\n").getBytes(StandardCharsets.UTF_8);
                                    for (int n=0; n<512; n++) {
                                        if (n == 2) burstWriting.countDown();
                                        exchange.getResponseBody().write(bytes);
                                        exchange.getResponseBody().flush();
                                    }
                                }
                                upstreamDone.await(10,TimeUnit.SECONDS);
                            }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        }
                    }
                }
            });
            upstream.start();
            var origin = URI.create("https://localhost:"+upstream.getAddress().getPort());
            var deployment = new LegacyMcpGuardedExchange.Deployment(mount, route,"public.fixture", "target.fixture", "/target",origin);
            var guard = new LegacyMcpGuardedExchange((mount,key)-> {
                accessReads.incrementAndGet();
                if (failedState.get()) throw new LegacyMcpCommittedAccess.Unavailable();
                return permit.get() && this.mount.equals(mount) && KEY.equals(key) ? Optional.of(owner) : Optional.empty();
            },sessions,deployment,System::nanoTime,Duration.ofSeconds(8),16);
            LegacyMcpReleaseProbeExchange probe=null;
            if ("probe".equals(behavior)) {
                var enrolled=new LegacyMcpProtectedReleaseBinding.Owner(UUID.randomUUID().toString(),"a".repeat(64),
                    new LegacyMcpProtectedReleaseBinding.Mount(mount.capabilityId(),mount.revisionId(),mount.interfaceId(),
                        mount.path(),deployment.publicAuthority(),"/service","/service/sse",origin),
                    new LegacyMcpProtectedReleaseBinding.Peer("signer","fixture",UUID.randomUUID().toString(),8443),
                    new LegacyMcpProtectedReleaseBinding.Peer("target","fixture",UUID.randomUUID().toString(),8444),
                    "/authorize","/target");
                var permits=org.mockito.Mockito.mock(LegacyMcpReleaseProbePermit.class);
                var decision=new LegacyMcpReleaseProbePermit.Decision(job,"b".repeat(64),new LegacyMcpRoute(probePath,"/service","/sse"));
                org.mockito.Mockito.doAnswer(call->{
                    probeReads.incrementAndGet();
                    if (!PROBE_AUTH.equals(call.getArgument(3))) return Optional.empty();
                    if (failedState.get()) throw new LegacyMcpCommittedAccess.Unavailable();
                    boolean current=permit.get();
                    if (Thread.currentThread().getName().startsWith("legacy-mcp-target") && pauseTargetAdmission.compareAndSet(true,false)) {
                        admissionEntered.countDown();
                        assertTrue(allowAdmission.await(3,TimeUnit.SECONDS));
                    }
                    return current?Optional.of(decision):Optional.empty();
                }).when(permits).authorize(org.mockito.ArgumentMatchers.eq(enrolled),
                    org.mockito.ArgumentMatchers.eq(deployment.publicAuthority()),org.mockito.ArgumentMatchers.eq(probePath),
                    org.mockito.ArgumentMatchers.nullable(String.class));
                org.mockito.Mockito.doAnswer(call->{
                    if (failedState.get()) throw new LegacyMcpCommittedAccess.Unavailable();
                    return recovering.get();
                }).when(permits).recoveryClosed(enrolled,job,attempt);
                org.mockito.Mockito.doAnswer(call->withdrawn.get() && !permit.get()).when(permits).wasWithdrawn(enrolled,decision);
                probe=new LegacyMcpReleaseProbeExchange(enrolled,permits,System::nanoTime);
            }
            var requests = new LegacyMcpPrivateRequests(guard,"auth.fixture","/authorize",probe);
            business = new LegacyMcpBusinessTransport(deployment,noPeer,WORKLOAD,Duration.ofSeconds(4));
            server = new LegacyMcpPrivateHttp(new LegacyMcpPrivateHttp.Listener(loopback(signerPort),inbound,Set.of(authPin)),
                new LegacyMcpPrivateHttp.Listener(loopback(targetPort),witness
                    ? tls(readKeyStore(temp.resolve("localhost.p12")),readKeyStore(temp.resolve("fixture-gateway.p12")),
                        readKeyStore(temp.resolve("localhost.p12"))) : inbound,witness ? Set.of(pin,otherPin) : Set.of(pin)),
                requests,business,sessions,deployment,1,first,total,witness?otherPin:null,KeyVault.id("target"));
        }

        private static InetSocketAddress loopback(int port) { return new InetSocketAddress(LOCAL.getAddress(),port); }

        Reply authorize(SSLContext tls, String method, String path) throws IOException {
            return send(tls,server.authAddress(),"GET","/authorize",Map.of("Host","auth.fixture","X-Forwarded-Host","public.fixture",
                "X-Forwarded-Method",method,"X-Forwarded-Uri",path,"X-Forwarded-Proto","https","Authorization","Bearer "+KEY),null);
        }
        Reply probeAuthorize(SSLContext tls,String method,String path,String auth) throws IOException {
            return send(tls,server.authAddress(),"GET","/authorize",Map.of("Host","auth.fixture","X-Forwarded-Host","public.fixture",
                "X-Forwarded-Method",method,"X-Forwarded-Uri",path,"X-Forwarded-Proto","https","Authorization",auth),null);
        }
        String probeProof(String method,String path) throws IOException {
            try (var reply=probeAuthorize(gateway,method,path,PROBE_AUTH)) {
                assertEquals(200,reply.status);
                var proof=reply.headers.get(PROOF.toLowerCase(Locale.ROOT));
                assertNotNull(proof);
                return proof;
            }
        }
        Reply probeRequest(String method,String path,String proof,String body) throws IOException {
            return send(gateway,server.targetAddress(),method,path,Map.of("Host","target.fixture.svc.cluster.local",
                "Authorization",PROBE_AUTH,PROOF,proof),body);
        }
        String proof(String method,String path) throws IOException {
            try (var reply = authorize(gateway,method,path)) {
                assertEquals(200,reply.status);
                var proof = reply.headers.get(PROOF.toLowerCase(Locale.ROOT));
                assertNotNull(proof);
                return proof;
            }
        }
        Reply request(String method,String path,String proof,String body) throws IOException {
            var headers = new HashMap<>(Map.of("Host","target.fixture","Authorization","Bearer "+KEY));
            if (proof != null) headers.put(PROOF,proof);
            return send(gateway,server.targetAddress(),method,path,headers,body);
        }
        @Override public void close() {
            upstreamDone.countDown();
            server.close();
            business.close();
            upstream.stop(0);
            upstreamThreads.shutdownNow();
        }
    }

    record Reply(SSLSocket socket, InputStream input, int status, Map<String,String> headers) implements AutoCloseable {
        String chunk() throws IOException {
            int length = Integer.parseInt(line(input),16);
            assertTrue(length > 0 && length <= 8192);
            String result = new String(input.readNBytes(length),StandardCharsets.UTF_8);
            assertEquals("",line(input));
            return result;
        }
        @Override public void close() throws IOException { socket.close(); }
    }

    static Reply send(SSLContext tls, InetSocketAddress address, String method, String path, Map<String,String> headers, String body) throws IOException {
        return send(tls, address, "localhost", method, path, headers, body);
    }

    static Reply send(SSLContext tls, InetSocketAddress address, String certificateHost, String method,
                      String path, Map<String,String> headers, String body) throws IOException {
        return send(tls,address,certificateHost,method,path,headers,body,0);
    }

    private static Reply send(SSLContext tls, InetSocketAddress address, String certificateHost, String method,
                              String path, Map<String,String> headers, String body, int receiveCapacity) throws IOException {
        var tcp = new java.net.Socket();
        if (receiveCapacity > 0) tcp.setReceiveBufferSize(receiveCapacity);
        SSLSocket socket;
        try {
            tcp.connect(address,3000);
            socket = (SSLSocket)tls.getSocketFactory().createSocket(tcp,certificateHost,address.getPort(),true);
        } catch (IOException | RuntimeException e) {
            tcp.close();
            throw e;
        }
        try {
            socket.setSoTimeout(7000);
            var parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            var req = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.1\r\nConnection: close\r\n");
            headers.forEach((name,value) -> req.append(name).append(": ").append(value).append("\r\n"));
            if (body != null) req.append("Content-Type: application/json\r\nContent-Length: ")
                .append(body.getBytes(StandardCharsets.UTF_8).length).append("\r\n");
            req.append("\r\n");
            if (body != null) req.append(body);
            socket.getOutputStream().write(req.toString().getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            var in = new BufferedInputStream(socket.getInputStream());
            int code = Integer.parseInt(line(in).split(" ")[1]);
            var response = new HashMap<String,String>();
            for (String h = line(in); !h.isEmpty(); h = line(in)) {
                int colon = h.indexOf(':');
                response.put(h.substring(0,colon).toLowerCase(Locale.ROOT),h.substring(colon+1).strip());
            }
            return new Reply(socket,in,code,response);
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    private static String line(InputStream in) throws IOException {
        var data = new ByteArrayOutputStream();
        for (int c = in.read(); c != -1 && data.size() < 8192; c = in.read()) {
            if (c == '\n') return data.toString(StandardCharsets.US_ASCII).stripTrailing();
            data.write(c);
        }
        throw new IOException("Incomplete fixture response");
    }

    private static final char[] PASSWORD = "fixture-pass".toCharArray();
    static void keyStore(Path temp, String name) throws Exception {
        Path file = temp.resolve(name+".p12");
        var process = new ProcessBuilder(System.getProperty("java.home")+"/bin/keytool", "-genkeypair", "-alias","fixture",
            "-keyalg","EC","-validity","2","-dname","CN="+name,"-ext","SAN=dns:"+name,"-storetype","PKCS12",
            "-keystore",file.toString(),"-storepass",String.valueOf(PASSWORD),"-noprompt")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(15,TimeUnit.SECONDS)) { process.destroyForcibly(); fail("Loopback fixture certificate timed out"); }
        assertEquals(0,process.exitValue());
    }

    static KeyStore readKeyStore(Path file) throws Exception {
        var keys = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(file)) { keys.load(stream,PASSWORD); }
        return keys;
    }

    static SSLContext tls(KeyStore keys, KeyStore... trust) throws Exception {
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        if (keys != null) managers.init(keys,PASSWORD);
        var roots = KeyStore.getInstance("PKCS12");
        roots.load(null,null);
        for (int i=0; i<trust.length; i++) roots.setCertificateEntry("peer"+i,trust[i].getCertificate("fixture"));
        var trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusted.init(roots);
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(keys == null ? null : managers.getKeyManagers(),trusted.getTrustManagers(),null);
        return ssl;
    }

    static String digest(KeyStore keys) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("fixture").getEncoded()));
    }
}
