package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LegacyMcpGuardedExchangeTest {
    private static final String PUBLIC = "market-fixture.invalid";
    private static final String GUARDED = "protected-fixture.invalid:8443";
    private static final String TARGET = "/guarded";
    private static final URI BUSINESS = URI.create("https://upstream-fixture.invalid");
    private static final String A = "sk-"+"a".repeat(43), B = "sk-"+"b".repeat(43);
    private final AtomicLong clock = new AtomicLong();
    private final LegacyMcpSessions sessions = new LegacyMcpSessions(clock::get, Duration.ofMinutes(1), 4);
    private final LegacyMcpCommittedAccess.Mount mount = new LegacyMcpCommittedAccess.Mount(
        KeyVault.id("cap"), KeyVault.id("revision"), KeyVault.id("interface"), "/mcp-servers/fixture");
    private final LegacyMcpRoute route = new LegacyMcpRoute(mount.path(), "/upstream", "/sse");
    private final LegacyMcpCommittedAccess.Decision a = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"),route);
    private final LegacyMcpCommittedAccess.Decision b = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"),route);
    private final Map<String,LegacyMcpCommittedAccess.Decision> current = new ConcurrentHashMap<>(Map.of(A,a,B,b));
    private final LegacyMcpGuardedExchange.Deployment deployment = new LegacyMcpGuardedExchange.Deployment(
        mount, route, PUBLIC, GUARDED, TARGET, BUSINESS);
    private final LegacyMcpGuardedExchange guard = exchange(4);

    @Test void requiresExactVerifiedHostMethodAndTargetAndOneTimeProof() {
        assertTrue(guard.issue(PUBLIC,"http","GET",route.publicSsePath(),header(A)).isEmpty());
        assertTrue(guard.issue(GUARDED,"https","GET",route.publicSsePath(),header(A)).isEmpty());
        assertTrue(issue("GET",route.publicSsePath()+"?ignored=1",A).isEmpty());
        assertTrue(issue("POST",route.publicSsePath(),A).isEmpty());
        assertTrue(guard.consume(GUARDED,"GET",TARGET+"/sse",header(A),null).isEmpty());
        assertTrue(guard.consume(GUARDED,"GET",TARGET+"/sse",header(A),"0".repeat(64)).isEmpty());
        var wrongTarget = issue("GET",route.publicSsePath(),A).orElseThrow();
        assertTrue(guard.consume(GUARDED,"GET",TARGET+"/sse?changed=1",header(A),wrongTarget).isEmpty());
        assertTrue(consume("GET",TARGET+"/sse",A,wrongTarget).isEmpty());
        var proof = issue("GET",route.publicSsePath(),A).orElseThrow();
        assertTrue(guard.consume(PUBLIC,"GET",TARGET+"/sse",header(A),proof).isEmpty());
        assertTrue(exchange(4).consume(GUARDED,"GET",TARGET+"/sse",header(A),proof).isEmpty());
        assertEquals(BUSINESS.resolve("/upstream/sse"),consume("GET",TARGET+"/sse",A,proof).orElseThrow().businessTarget());
        assertTrue(consume("GET",TARGET+"/sse",A,proof).isEmpty());
    }

    @Test void authorizesEachMessageAndOnlyForTheSameApplicationOnAnActiveStream() {
        try (var streamA = sessions.register(mount,a,BUSINESS,"/upstream/inbox?session_id=private-a");
             var streamB = sessions.register(mount,b,BUSINESS,"/upstream/inbox?session_id=private-b")) {
            String pathA = streamA.publicMessagePath(), pathB = streamB.publicMessagePath();
            assertTrue(issue("POST",pathA,B).isEmpty());
            assertTrue(issue("POST",pathB,A).isEmpty());
            var firstA = issue("POST",pathA,A).orElseThrow();
            assertTrue(consume("POST",physical(pathA),B,firstA).isEmpty());
            var secondA = issue("POST",pathA,A).orElseThrow();
            current.remove(A);
            assertTrue(consume("POST",physical(pathA),A,secondA).isEmpty());
            var proofB = issue("POST",pathB,B).orElseThrow();
            assertEquals(BUSINESS.resolve("/upstream/inbox?session_id=private-b"),
                consume("POST",physical(pathB),B,proofB).orElseThrow().businessTarget());
            var nextB = issue("POST",pathB,B).orElseThrow();
            streamB.close();
            assertTrue(consume("POST",physical(pathB),B,nextB).isEmpty());
        }
    }

    @Test void boundedProofsExpireAndStateSourceFailureCannotReplay() {
        var fail = new java.util.concurrent.atomic.AtomicBoolean();
        var one = new LegacyMcpGuardedExchange((bound,key) -> {
            if (fail.get()) throw new LegacyMcpCommittedAccess.Unavailable();
            return Optional.ofNullable(current.get(key));
        }, sessions,deployment,clock::get,Duration.ofSeconds(1),1);
        var get = route.publicSsePath();
        var proof = one.issue(PUBLIC,"https","GET",get,header(A)).orElseThrow();
        assertTrue(one.issue(PUBLIC,"https","GET",get,header(A)).isEmpty());
        clock.addAndGet(Duration.ofSeconds(1).toNanos());
        assertTrue(one.consume(GUARDED,"GET",TARGET+"/sse",header(A),proof).isEmpty());
        var recheck = one.issue(PUBLIC,"https","GET",get,header(A)).orElseThrow();
        fail.set(true);
        assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->one.consume(GUARDED,"GET",TARGET+"/sse",header(A),recheck));
        fail.set(false);
        assertTrue(one.consume(GUARDED,"GET",TARGET+"/sse",header(A),recheck).isEmpty());
    }

    @Test void concurrentArrivalCanConsumeTheSameTokenOnlyOnce() throws Exception {
        var proof = issue("GET",route.publicSsePath(),A).orElseThrow();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = java.util.stream.IntStream.range(0,12).mapToObj(i->workers.submit(()->{
                start.await();
                return consume("GET",TARGET+"/sse",A,proof).isPresent();
            })).toList();
            start.countDown();
            int admitted=0;
            for (var result : results) if (result.get()) admitted++;
            assertEquals(1, admitted);
        }
    }

    private LegacyMcpGuardedExchange exchange(int capacity) {
        return new LegacyMcpGuardedExchange((m,key)->{
            assertEquals(mount,m);
            return Optional.ofNullable(current.get(key));
        },sessions,deployment,clock::get,Duration.ofSeconds(1),capacity);
    }
    private String physical(String path) { return TARGET + path.substring(mount.path().length()); }
    private Optional<String> issue(String method,String path,String key) { return guard.issue(PUBLIC,"https",method,path,header(key)); }
    private Optional<LegacyMcpGuardedExchange.Admission> consume(String method,String path,String key,String proof) {
        return guard.consume(GUARDED,method,path,header(key),proof);
    }
    private static String header(String key) { return "Bearer " + key; }
}
