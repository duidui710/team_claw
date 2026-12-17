package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.*;

/** Loopback-only Java side of the disposable stock-gateway acceptance harness. */
final class LegacyMcpStockGatewayFixture {
    private static final String HOST = "higress-gateway";
    private static final String AUTH = "/__fixture_auth";
    private static final String PROOF = LegacyMcpGuardedExchange.PROOF_HEADER.toLowerCase(Locale.ROOT);
    private final Path work;
    private final SSLContext ingress;
    private final AtomicLong signerRequests = new AtomicLong();
    private final AtomicLong targetRequests = new AtomicLong();
    private final AtomicLong signerAllowed = new AtomicLong();
    private final AtomicLong targetAllowed = new AtomicLong();
    final LegacyMcpSqlHttpFixture.GatewayWiring wiring;

    LegacyMcpStockGatewayFixture(Path work) throws Exception { this(work,true); }

    LegacyMcpStockGatewayFixture(Path work,boolean diagnostic) throws Exception {
        if (!work.toRealPath().equals(work) || !work.getParent().equals(Path.of("/private/tmp"))
            || !work.getFileName().toString().matches("legacy-upstream-mtls-[a-z0-9_]+"))
            throw new IllegalArgumentException("Only this run's private fixture directory is allowed");
        this.work = work;
        if(diagnostic) step("loading-disposable-tls-material");
        var signerHost = Files.readString(work.resolve("java-signer-host")).strip();
        if (!signerHost.matches("legacy-mtls-[a-f0-9]{12}\\.higress-boundary\\.svc\\.cluster\\.local"))
            throw new IllegalArgumentException("Unexpected disposable private signer authority");
        var password = "isolated-legacy-fixture".toCharArray();
        var store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(work.resolve("java-listener.p12"))) { store.load(in,password); }
        var identity = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        identity.init(store,password);
        var peer = cert("client.crt");
        var pin = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(peer.getEncoded()));
        var inbound = ssl(identity.getKeyManagers(), cert("ca.crt"));
        wiring = new LegacyMcpSqlHttpFixture.GatewayWiring(HOST,signerHost,AUTH,inbound,pin,
            (route, wire) -> observe(route, wire, signerHost));
        ingress = ssl(null,cert("gateway.crt"));
        if(diagnostic) step("disposable-tls-material-loaded");
    }

    void run(LegacyMcpSqlHttpFixture server, LegacyMcpRoute route, String a, String b, Runnable revokeA) throws Exception {
        try {
            journey(server, route, a, b, revokeA);
        } finally {
            // Include all hops even if the public client failed before reading a status.
            Files.writeString(work.resolve("java-hop-counts"),
                "signer="+signerRequests.get()+"\nsignerAllowed="+signerAllowed.get()
                +"\ntarget="+targetRequests.get()+"\ntargetAllowed="+targetAllowed.get()
                +"\nbusinessGets="+server.gets.get()+"\nbusinessEndpoints="+server.endpoints.get()
                +"\nbusinessPosts="+server.posts.get()+"\n");
        }
    }

    long signerCount() { return signerRequests.get(); }
    long targetCount() { return targetRequests.get(); }

    private List<Integer> publishAndAwaitGateways(String prefix,int signerPort,int targetPort) throws Exception {
        var pending = Files.writeString(work.resolve("java-ready.tmp"),
            prefix+"\n"+signerPort+"\n"+targetPort+"\n", StandardOpenOption.CREATE_NEW);
        Files.move(pending,work.resolve("java-ready"),StandardCopyOption.ATOMIC_MOVE);
        step("waiting-for-isolated-gateways");
        var gate = work.resolve("java-gateways-ready");
        long limit = System.nanoTime()+Duration.ofSeconds(80).toNanos();
        while (!Files.isRegularFile(gate) && System.nanoTime()-limit<0) Thread.sleep(150);
        var ports = Files.readAllLines(gate).stream().map(Integer::parseInt).toList();
        assertEquals(2,ports.size());
        assertNotEquals(ports.get(0),ports.get(1));
        assertTrue(ports.stream().allMatch(p->p>20000 && p<65536 && !Set.of(18091,18093,18761,18762).contains(p)));
        return ports;
    }

    void ownerRestart(LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route,
                      String revoked, String surviving, Runnable revokeA) throws Exception {
        String oldPath;
        List<Integer> ports;
        int signerPort, targetPort;
        long oldPid;
        step("gateway-starting-original-private-owner");
        try (var owner=LegacyMcpStockGatewayOwner.start(work,mount,route,false,0,0)) {
            signerPort=owner.signer; targetPort=owner.target; oldPid=owner.child.pid();
            ports=publishAndAwaitGateways(route.publicPrefix(),signerPort,targetPort);
            try (var stream=open(ports.getFirst(),route.publicSsePath(),surviving,"before-owner-loss")) {
                oldPath=LegacyMcpSqlHttpFixture.publicMessage(stream,mount.path());
                post(ports.getLast(),oldPath,surviving,91,202,"original-owner-rpc");
                LegacyMcpSqlHttpFixture.rpc(stream,91);
                var counts=owner.counts();
                assertEquals(1,counts.gets());
                assertEquals(1,counts.posts());
                assertEquals(0,counts.rejected());
                revokeA.run();
                checkpoint("original-owner-cross-replica-rpc");
                step("gateway-killing-original-private-owner");
                owner.close();
                assertFalse(owner.child.isAlive());
                try {
                    int first=stream.input().read();
                    if(first!='0') assertEquals(-1,first,"Dead owner's protected stream remained open");
                    else assertArrayEquals(new byte[]{'\r','\n','\r','\n'},stream.input().readNBytes(4));
                } catch(IOException closed) {
                    assertFalse(closed instanceof java.net.SocketTimeoutException,"Dead owner's protected stream did not close");
                }
            }
            checkpoint("forced-owner-loss-closed-public-stream");
            step("gateway-checking-both-replicas-with-owner-stopped");
            for(int port:ports) {
                try(var reply=send(port,"GET",route.publicSsePath(),surviving,null)){
                    assertEquals(503,reply.status());
                }
                assertEquals(503,outageStatus(port,oldPath,surviving,92));
            }
            checkpoint("owner-stopped-both-replicas-failed-closed");
            Files.createFile(work.resolve("java-owner-stopped"));
            awaitMarker("java-owner-independent-control-live",12);
        }
        step("gateway-starting-replacement-private-owner");
        try (var fresh=LegacyMcpStockGatewayOwner.start(work,mount,route,true,signerPort,targetPort)) {
            assertNotEquals(oldPid,fresh.child.pid());
            var before=fresh.counts();
            for(int port:ports) {
                deny(port,oldPath,surviving,93,"replacement-old-stream");
                try(var reply=send(port,"GET",route.publicSsePath(),revoked,null)) {
                    assertTrue(reply.status()==401 || reply.status()==403);
                }
            }
            var after=fresh.counts();
            assertTrue(after.signer()>=before.signer()+4);
            assertEquals(before.target(),after.target());
            assertEquals(0,after.gets());
            assertEquals(0,after.posts());
            assertEquals(0,after.rejected());
            checkpoint("replacement-denied-old-stream-and-committed-revocation");
            try(var newStream=open(ports.getLast(),route.publicSsePath(),surviving,"after-owner-loss")){
                String next=LegacyMcpSqlHttpFixture.publicMessage(newStream,mount.path());
                assertNotEquals(oldPath,next);
                post(ports.getFirst(),next,surviving,94,202,"replacement-owner-rpc");
                LegacyMcpSqlHttpFixture.rpc(newStream,94);
            }
            var end=fresh.counts();
            assertEquals(1,end.gets());
            assertEquals(1,end.posts());
            assertEquals(0,end.rejected());
            checkpoint("replacement-new-protected-stream-cross-replica-rpc");
        }
        step("gateway-owner-replacement-complete");
    }

    private void journey(LegacyMcpSqlHttpFixture server, LegacyMcpRoute route, String a, String b, Runnable revokeA) throws Exception {
        var ports=publishAndAwaitGateways(route.publicPrefix(),server.signerPort(),server.targetPort());
        awaitSigner(ports.getFirst(),route.publicSsePath(),"first");
        awaitSigner(ports.getLast(),route.publicSsePath(),"second");
        if (Files.isRegularFile(work.resolve("test-idle-java-readiness"))) {
            step("gateway-idle-owner-ready");
            assertIdle(server);
            Files.createFile(work.resolve("java-idle-owner-ready"));
            awaitMarker("java-idle-rollout-restored",565);
            assertIdle(server);
            checkpoint("idle-owner-retained-without-business-sse");
            return;
        }
        step("gateway-opening-original-streams");
        boolean targetIdentityLoss = Files.isRegularFile(work.resolve("test-target-client-identity-loss"));
        boolean targetFault = targetIdentityLoss || Files.isRegularFile(work.resolve("test-target-rule-loss"));
        String oldMessageB;
        try (var streamA = open(ports.getFirst(),route.publicSsePath(),a,"a");
             var streamB = open(ports.getLast(),route.publicSsePath(),b,"b")) {
            String pathA = server.publicMessage(streamA), pathB = server.publicMessage(streamB);
            assertNotEquals(pathA,pathB);
            assertEquals(2,server.gets.get());
            post(ports.getLast(),pathA,a,11,202,"cross-replica-a");
            post(ports.getFirst(),pathB,b,22,202,"cross-replica-b");
            step("gateway-cross-replica-rpc-a");
            LegacyMcpSqlHttpFixture.rpc(streamA,11);
            step("gateway-cross-replica-rpc-b");
            LegacyMcpSqlHttpFixture.rpc(streamB,22);
            checkpoint("cross-replica-original-rpc");
            for (int i=0;i<ports.size();i++) {
                deny(ports.get(i),pathB,a,31,"foreign-a-"+i);
                deny(ports.get(i),pathA,b,32,"foreign-b-"+i);
            }
            step("gateway-foreign-business-count");
            assertEquals(2,server.posts.get());
            checkpoint("cross-application-denied-without-business-traffic");
            step("gateway-commit-revocation-a");
            revokeA.run();
            for (int i=0;i<ports.size();i++) deny(ports.get(i),pathA,a,33,"revoked-a-"+i);
            step("gateway-revocation-business-count");
            assertEquals(2,server.posts.get());
            checkpoint("revoked-original-stream-denied-on-both-replicas");
            post(ports.getFirst(),pathB,b,44,202,"surviving-b");
            step("gateway-surviving-rpc-b");
            LegacyMcpSqlHttpFixture.rpc(streamB,44);
            step("gateway-final-business-counts");
            assertEquals(3,server.posts.get());
            if (Files.isRegularFile(work.resolve("test-database-outage")))
                databaseOutage(ports, server, streamB, pathB, b);
            if (Files.isRegularFile(work.resolve("test-signer-outage")))
                signerOutage(ports, server, streamB, pathB, b);
            assertEquals(2,server.gets.get());
            assertEquals(0,server.rejectedBusiness.get());
            oldMessageB = pathB;
            if (Files.isRegularFile(work.resolve("test-mixed-rollout"))) {
                server.finishBusinessStreams(2);
                LegacyMcpSqlHttpFixture.expectOrderlyEnd(streamA);
                LegacyMcpSqlHttpFixture.expectOrderlyEnd(streamB);
            }
            if (targetFault) {
                // Closing the client socket alone need not retire an idle streaming handler until its
                // next write or deadline. Prove normal retirement before testing a NEW connection.
                step("gateway-finishing-original-streams-before-target-fault");
                server.finishBusinessStreams(2);
                LegacyMcpSqlHttpFixture.expectOrderlyEnd(streamA);
                LegacyMcpSqlHttpFixture.expectOrderlyEnd(streamB);
                long targetBefore=targetRequests.get();
                for (int i=0;i<ports.size();i++) deny(ports.get(i),pathB,b,80,"closed-b-"+i);
                assertEquals(targetBefore,targetRequests.get());
                assertEquals(3,server.posts.get());
                checkpoint("original-streams-ended-before-target-fault");
            }
        }
        if (targetFault)
            targetTrustLoss(ports, server, route.publicSsePath(), b, oldMessageB,
                targetIdentityLoss ? "target-client-identity" : "target-tls-rule");
        if (Files.isRegularFile(work.resolve("test-mixed-rollout")))
            verifyMixedAndConverged(server,route,a,b,oldMessageB);
        step("gateway-live-rpc-and-denial-complete");
    }

    private void verifyMixedAndConverged(LegacyMcpSqlHttpFixture server, LegacyMcpRoute route,
                                         String revoked, String allowed, String retired) throws Exception {
        checkpoint("original-streams-retired-before-official-rollout");
        Files.createFile(work.resolve("java-rollout-start"));
        String mixedSession = rolloutPhase("mixed", server, route, revoked, allowed, retired, 101);
        checkpoint("mixed-generations-crossed-rpc-and-enforced-revocation");
        Files.createFile(work.resolve("java-rollout-mixed-verified"));
        String upgradedSession = rolloutPhase("converged", server, route, revoked, allowed, mixedSession, 111);
        checkpoint("both-new-generation-replicas-crossed-rpc-and-enforced-revocation");
        Files.createFile(work.resolve("java-rollout-converged-verified"));
        rolloutPhase("restored", server, route, revoked, allowed, upgradedSession, 121);
        checkpoint("restored-replicas-crossed-rpc-and-enforced-revocation");
        Files.createFile(work.resolve("java-rollout-restored-verified"));
    }

    private String rolloutPhase(String phase, LegacyMcpSqlHttpFixture server, LegacyMcpRoute route,
                                String revoked, String allowed, String retired, int id) throws Exception {
        step("gateway-waiting-rollout-"+phase);
        String marker="java-"+phase+"-ports";
        // The observer also waits for the private transport and anonymous control.
        awaitMarker(marker, "restored".equals(phase) ? 395 : 195);
        var ports=Files.readAllLines(work.resolve(marker)).stream().map(Integer::parseInt).toList();
        assertEquals(2,ports.size());
        assertNotEquals(ports.getFirst(),ports.getLast());
        assertTrue(ports.stream().allMatch(p->p>20000 && p<65536 && !Set.of(18091,18093,18761,18762).contains(p)));
        for (int i=0;i<ports.size();i++) awaitSigner(ports.get(i),route.publicSsePath(),phase+"-"+i);
        long gets=server.gets.get(), posts=server.posts.get();
        try(var first=open(ports.getFirst(),route.publicSsePath(),allowed,phase+"-first");
            var second=open(ports.getLast(),route.publicSsePath(),allowed,phase+"-second")) {
            String firstPath=server.publicMessage(first), secondPath=server.publicMessage(second);
            assertNotEquals(firstPath,secondPath);
            assertNotEquals(retired,firstPath);
            assertNotEquals(retired,secondPath);
            long signed=signerRequests.get(), targeted=targetRequests.get();
            for (int port:ports) {
                try (var response=send(port,"GET",route.publicSsePath(),revoked,null)) {
                    assertTrue(response.status()==401 || response.status()==403);
                }
                deny(port,firstPath,revoked,id+2,phase+"-revoked");
                deny(port,retired,allowed,id+3,phase+"-retired");
            }
            assertEquals(signed+6,signerRequests.get());
            assertEquals(targeted,targetRequests.get());
            assertEquals(gets+2,server.gets.get());
            assertEquals(posts,server.posts.get());
            post(ports.getLast(),firstPath,allowed,id,202,phase+"-last-to-first");
            post(ports.getFirst(),secondPath,allowed,id+1,202,phase+"-first-to-last");
            LegacyMcpSqlHttpFixture.rpc(first,id);
            LegacyMcpSqlHttpFixture.rpc(second,id+1);
            assertEquals(posts+2,server.posts.get());
            assertEquals(0,server.rejectedBusiness.get());
            server.finishBusinessStreams(2);
            LegacyMcpSqlHttpFixture.expectOrderlyEnd(first);
            LegacyMcpSqlHttpFixture.expectOrderlyEnd(second);
            return firstPath;
        }
    }

    private void targetTrustLoss(List<Integer> ports, LegacyMcpSqlHttpFixture server,
                                 String publicSse, String key, String retiredPath, String fault) throws Exception {
        step("gateway-awaiting-"+fault+"-removal");
        Files.createFile(work.resolve("java-target-rule-remove"));
        awaitMarker("java-target-rule-removed", 26);
        step("gateway-probing-without-"+fault);
        long signerBefore=signerAllowed.get(), targetBefore=targetRequests.get();
        int getsBefore=server.gets.get(), postsBefore=server.posts.get();
        for (var port : ports) {
            try (var reply = send(port,"GET",publicSse,key,null)) {
                assertEquals(503,reply.status(),"Missing target deployment trust must fail closed on the original route");
            }
        }
        assertTrue(signerAllowed.get()>=signerBefore+2);
        assertEquals(targetBefore,targetRequests.get());
        assertEquals(getsBefore,server.gets.get());
        assertEquals(postsBefore,server.posts.get());
        assertEquals(0,server.rejectedBusiness.get());
        checkpoint(fault+"-missing-no-business-on-both-replicas");
        Files.createFile(work.resolve("java-target-rule-restore"));
        awaitMarker("java-target-rule-restored", 20);
        step("gateway-"+fault+"-restored-new-stream");
        try (var recovered = open(ports.getLast(),publicSse,key,"restored-target-tls")) {
            String path = server.publicMessage(recovered);
            assertTrue(!retiredPath.equals(path), "Expected a new opaque public message address");
            post(ports.getFirst(),path,key,83,202,"restored-target-tls-post");
            LegacyMcpSqlHttpFixture.rpc(recovered,83);
        }
        assertEquals(getsBefore+1,server.gets.get());
        assertEquals(postsBefore+1,server.posts.get());
        checkpoint(fault+"-restored-new-protected-stream-rpc");
    }

    private void databaseOutage(java.util.List<Integer> ports, LegacyMcpSqlHttpFixture server,
                                LegacyMcpPrivateHttpTest.Reply streamB, String path, String key) throws Exception {
        step("gateway-awaiting-database-pause");
        Files.createFile(work.resolve("java-database-pause"));
        awaitMarker("java-database-paused");
        step("gateway-posting-during-database-pause");
        long signerBefore=signerRequests.get(), targetBefore=targetRequests.get();
        int postsBefore=server.posts.get();
        try (var clients=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first=clients.submit(() -> outageStatus(ports.getFirst(),path,key,61));
            var second=clients.submit(() -> outageStatus(ports.getLast(),path,key,62));
            assertEquals(503,first.get(8,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(503,second.get(8,java.util.concurrent.TimeUnit.SECONDS));
        }
        assertTrue(signerRequests.get()>=signerBefore+2);
        assertEquals(targetBefore,targetRequests.get());
        assertEquals(postsBefore,server.posts.get());
        checkpoint("paused-mysql-denied-before-target-on-both-replicas");
        Files.createFile(work.resolve("java-database-resume"));
        awaitMarker("java-database-resumed");
        post(ports.getFirst(),path,key,63,202,"resumed-database-b");
        step("gateway-resumed-database-reading-original-rpc");
        LegacyMcpSqlHttpFixture.rpc(streamB,63);
        assertEquals(postsBefore+1,server.posts.get());
        checkpoint("resumed-mysql-same-active-stream-rpc");
    }

    private void signerOutage(List<Integer> ports, LegacyMcpSqlHttpFixture server,
                              LegacyMcpPrivateHttpTest.Reply streamB, String path, String key) throws Exception {
        step("gateway-awaiting-signer-link-cut");
        Files.createFile(work.resolve("java-signer-cut"));
        awaitMarker("java-signer-cut-confirmed");
        step("gateway-posting-during-signer-link-cut");
        long signerBefore=signerRequests.get(), targetBefore=targetRequests.get();
        int postsBefore=server.posts.get();
        try (var clients=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first=clients.submit(() -> outageStatus(ports.getFirst(),path,key,71));
            var second=clients.submit(() -> outageStatus(ports.getLast(),path,key,72));
            assertEquals(503,first.get(8,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(503,second.get(8,java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(signerBefore,signerRequests.get());
        assertEquals(targetBefore,targetRequests.get());
        assertEquals(postsBefore,server.posts.get());
        checkpoint("cut-signer-link-denied-on-both-replicas");
        Files.createFile(work.resolve("java-signer-restore"));
        awaitMarker("java-signer-restored");
        post(ports.getFirst(),path,key,73,202,"restored-signer-link-b");
        step("gateway-restored-signer-link-reading-original-rpc");
        LegacyMcpSqlHttpFixture.rpc(streamB,73);
        assertEquals(postsBefore+1,server.posts.get());
        assertTrue(signerRequests.get()>signerBefore && targetRequests.get()>targetBefore);
        checkpoint("restored-signer-link-same-active-stream-rpc");
    }

    private int outageStatus(int port,String path,String key,int id) throws IOException {
        try (var reply = send(port,"POST",path,key,"{\"id\":"+id+"}")) { return reply.status(); }
    }

    private void awaitMarker(String marker) throws InterruptedException {
        awaitMarker(marker, 7);
    }

    private void awaitMarker(String marker, int seconds) throws InterruptedException {
        long deadline = System.nanoTime()+Duration.ofSeconds(seconds).toNanos();
        Path file=work.resolve(marker);
        while (!Files.isRegularFile(file) && System.nanoTime()-deadline<0) Thread.sleep(50);
        assertTrue(Files.isRegularFile(file),"Fixture did not confirm the controlled transition");
    }

    // Values stay in the test JVM. Only fixed classifications are written, including for credentials,
    // the private message address, and authority fields that might be supplied by a proxy.
    private LegacyMcpPrivateHttp.Requests observe(LegacyMcpRoute route, LegacyMcpPrivateHttp.Requests delegate,
                                                   String signerHost) {
        java.util.function.Predicate<String> path = value -> route.publicSsePath().equals(value)
            || value.matches(java.util.regex.Pattern.quote(route.publicPrefix()) + "/messages\\?session_id=[a-f0-9]{64}");
        return new LegacyMcpPrivateHttp.Requests() {
            @Override public Optional<String> issue(LegacyMcpPrivateRequests.Request req) {
                signerRequests.incrementAndGet();
                var result = delegate.issue(req);
                if (result.isPresent()) signerAllowed.incrementAndGet();
                observation("signer", req, Map.of(
                    "allowed", verdict(result.isPresent()),
                    "authority", shape(req, "host", signerHost::equals),
                    "forwardedhost", shape(req, "x-forwarded-host", HOST::equals),
                    "forwardedproto", shape(req, "x-forwarded-proto", "https"::equals),
                    "forwardedmethod", shape(req, "x-forwarded-method", Set.of("GET","POST")::contains),
                    "forwardedpath", shape(req, "x-forwarded-uri", path),
                    "method", verdict("GET".equals(req.method())),
                    "path", verdict(AUTH.equals(req.rawTarget()))));
                return result;
            }

            @Override public Optional<LegacyMcpGuardedExchange.Admission> admit(LegacyMcpPrivateRequests.Request req, int bytes) {
                targetRequests.incrementAndGet();
                var result = delegate.admit(req, bytes);
                if (result.isPresent()) targetAllowed.incrementAndGet();
                observation("target", req, Map.of(
                    "allowed", verdict(result.isPresent()),
                    "authority", shape(req, "host", HOST::equals),
                    "path", verdict(path.test(req.rawTarget())),
                    "proof", shape(req, PROOF, value -> value.matches("[a-f0-9]{64}"))));
                return result;
            }
        };
    }

    private static String shape(LegacyMcpPrivateRequests.Request req, String name,
                                java.util.function.Predicate<String> matches) {
        var values = req.headers().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
            .flatMap(e -> e.getValue().stream()).toList();
        return values.isEmpty() ? "missing" : values.size() != 1 || values.getFirst().contains(",") ? "multiple"
            : verdict(matches.test(values.getFirst()));
    }

    private static String verdict(boolean value) { return value ? "expected" : "different"; }

    private void observation(String side, LegacyMcpPrivateRequests.Request req, Map<String,String> fields) {
        var safe = new TreeMap<>(fields);
        safe.put("bearer", shape(req,"authorization",value -> value.matches("Bearer sk-[A-Za-z0-9_-]{43}")));
        safe.put("length", shape(req,"content-length","0"::equals));
        safe.put("encoding", shape(req,"content-encoding",v -> false));
        safe.put("transfer", shape(req,"transfer-encoding",v -> false));
        try {
            var text = new StringBuilder();
            safe.forEach((name,value) -> text.append(name).append('=').append(value).append('\n'));
            Files.writeString(work.resolve("java-shape-"+side),text);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Unable to write sanitized fixture observation",e);
        }
    }

    private Certificate cert(String file) throws Exception {
        try (var in = Files.newInputStream(work.resolve(file))) {
            return CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }

    private static SSLContext ssl(KeyManager[] keys, Certificate trust) throws Exception {
        var anchors = KeyStore.getInstance("PKCS12");
        anchors.load(null, null);
        anchors.setCertificateEntry("fixture",trust);
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(anchors);
        var context = SSLContext.getInstance("TLS");
        context.init(keys,managers.getTrustManagers(),null);
        return context;
    }

    private void assertIdle(LegacyMcpSqlHttpFixture server) {
        assertEquals(0, signerAllowed.get());
        assertEquals(0, targetRequests.get());
        assertEquals(0, server.gets.get());
        assertEquals(0, server.endpoints.get());
        assertEquals(0, server.posts.get());
    }

    private void step(String phase) throws IOException { Files.writeString(work.resolve("java-stage"),phase); }

    private void checkpoint(String label) throws IOException {
        Files.writeString(work.resolve("java-checkpoints"),label+"\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);
    }

    private LegacyMcpPrivateHttpTest.Reply send(int port,String method,String path,String key,String body) throws IOException {
        LegacyMcpPrivateHttpTest.Reply response;
        try {
            response = LegacyMcpPrivateHttpTest.send(ingress,new InetSocketAddress("127.0.0.1",port),HOST,method,path,
                Map.of("Host",HOST,"Authorization","Bearer "+key,"Accept","text/event-stream"),body);
        } catch (IOException failed) {
            String category = switch (failed) {
                case java.net.SocketTimeoutException ignored -> "timeout";
                case javax.net.ssl.SSLException ignored -> "tls";
                case java.net.ConnectException ignored -> "connect";
                case java.net.SocketException ignored -> "socket";
                default -> "incomplete";
            };
            Files.writeString(work.resolve("java-client-error"),category);
            throw failed;
        }
        if (response.headers().containsKey(PROOF)) {
            response.close();
            fail("Internal proof returned to public client");
        }
        return response;
    }

    private void awaitSigner(int port, String path, String replica) throws Exception {
        // Anonymous 403 can come from the target before the extension is live. Probe only
        // with a never-enrolled, generated Key; require the signer, not the bare target, to deny.
        var random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        var unknown = "sk-"+Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        long limit = System.nanoTime()+Duration.ofSeconds(12).toNanos();
        step("gateway-wait-for-signer-"+replica);
        do {
            long signed = signerRequests.get(), targeted = targetRequests.get();
            try (var reply = send(port,"GET",path,unknown,null)) {
                if ((reply.status()==401 || reply.status()==403) && signerRequests.get()>signed
                    && targetRequests.get()==targeted) return;
                assertNotEquals(200,reply.status(),"Unenrolled fixture key opened protected business traffic");
            }
            Thread.sleep(250);
        } while (System.nanoTime()-limit<0);
        fail("Proven pre-target denial by the signer did not converge on the isolated replica");
    }

    private LegacyMcpPrivateHttpTest.Reply open(int port, String path, String key, String tag) throws IOException {
        step("gateway-opening-stream-"+tag);
        var reply = send(port,"GET",path,key,null);
        step("gateway-stream-"+tag+"-status-"+reply.status());
        if (reply.status()!=200) {
            reply.close();
            fail("Authorized gateway stream did not open");
        }
        return reply;
    }

    private void post(int port,String path,String key,int id,int expected,String tag) throws IOException {
        step("gateway-post-"+tag);
        try (var reply = send(port,"POST",path,key,"{\"id\":"+id+"}")) {
            step("gateway-post-"+tag+"-status-"+reply.status());
            assertEquals(expected,reply.status());
        }
    }

    private void deny(int port,String path,String key,int id,String tag) throws IOException {
        step("gateway-deny-"+tag);
        try (var reply = send(port,"POST",path,key,"{\"id\":"+id+"}")) {
            step("gateway-deny-"+tag+"-status-"+reply.status());
            assertTrue(reply.status()==401 || reply.status()==403,"Expected a recognized gateway denial, not a transport failure");
        }
    }
}
