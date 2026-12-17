package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.LegacyMcpPrivateHttpTest.KEY;
import static com.ciic.platform.LegacyMcpPrivateHttpTest.send;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Loopback-only process replacement; independent from the stock gateway and committed SQL probes. */
class LegacyMcpPrivateHttpRestartTest {
    private static final String PROOF = LegacyMcpGuardedExchange.PROOF_HEADER;
    private static final String PREFIX = "/mcp-servers/listener";
    @TempDir Path work;

    @Test void killedMountOwnerDoesNotRestoreAnOriginalStreamOrItsProofAfterRestart() throws Exception {
        var tls = LegacyMcpPrivateHttpTest.fixtureTls(work).gateway();
        try (var original = launch("first", 0, 0);
             var stream = target(tls, original.target, "GET", "/target/sse", proof(tls,original.signer,"GET",PREFIX+"/sse"), null)) {
            var oldPath = endpoint(stream);
            var stale = proof(tls, original.signer, "POST", oldPath);
            assertEquals(202, post(tls, original.target, oldPath, proof(tls, original.signer, "POST", oldPath)));
            original.close();
            try { assertEquals(-1, stream.input().read()); }
            catch (IOException lost) { assertFalse(lost instanceof SocketTimeoutException, "Killed owner's stream did not close"); }

            try (var fresh = launch("second", original.signer.getPort(), original.target.getPort())) {
                assertNotEquals(original.child.pid(), fresh.child.pid());
                assertEquals(original.signer, fresh.signer);
                assertEquals(original.target, fresh.target);
                try (var old = authorize(tls, fresh.signer, "POST", oldPath)) {
                    assertEquals(403, old.status());
                    assertFalse(old.headers().containsKey(PROOF.toLowerCase(Locale.ROOT)));
                }
                assertEquals(403, post(tls, fresh.target, oldPath, stale));
                try (var opened = target(tls, fresh.target, "GET", "/target/sse", proof(tls,fresh.signer,"GET",PREFIX+"/sse"), null)) {
                    var next = endpoint(opened);
                    assertNotEquals(oldPath, next);
                    assertEquals(202, post(tls, fresh.target, next, proof(tls,fresh.signer,"POST",next)));
                }
            }
        }
    }

    private Owner launch(String generation, int signer, int target) throws Exception {
        var ready = work.resolve(generation+".ready");
        var child = new ProcessBuilder(System.getProperty("java.home")+"/bin/java", "-XX:ActiveProcessorCount=2", "-cp",
            System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
            LegacyMcpPrivateHttpRestartTest.class.getName(), ready.toString(), Integer.toString(signer), Integer.toString(target))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        boolean returned = false;
        try {
            var until = System.nanoTime()+Duration.ofSeconds(10).toNanos();
            while (child.isAlive() && !Files.isRegularFile(ready) && System.nanoTime()-until<0) Thread.sleep(40);
            assertTrue(child.isAlive() && Files.isRegularFile(ready), "Private listeners did not start for " + generation);
            var ports = Files.readAllLines(ready).stream().map(Integer::parseInt).toList();
            assertEquals(2, ports.size());
            assertTrue(ports.stream().allMatch(p -> p >= 1024 && p <= 65535));
            assertNotEquals(ports.getFirst(), ports.getLast());
            var owner = new Owner(child, new InetSocketAddress("127.0.0.1",ports.getFirst()), new InetSocketAddress("127.0.0.1",ports.getLast()));
            returned = true;
            return owner;
        } finally { if (!returned) stop(child); }
    }

    public static void main(String[] args) throws Exception {
        var ready = Path.of(args[0]);
        var tls = LegacyMcpPrivateHttpTest.loadFixtureTls(ready.getParent());
        LegacyMcpPrivateHttpTest.useTls(tls);
        try (var f = new LegacyMcpPrivateHttpTest.Fixture("flow", tls.peerPin(), Duration.ofSeconds(3),
                Duration.ofSeconds(30), Integer.parseInt(args[1]), Integer.parseInt(args[2]))) {
            var tmp = Files.writeString(ready.resolveSibling(ready.getFileName()+".tmp"),
                f.server.authAddress().getPort()+"\n"+f.server.targetAddress().getPort()+"\n");
            Files.move(tmp, ready, StandardCopyOption.ATOMIC_MOVE);
            new java.util.concurrent.CountDownLatch(1).await(75, TimeUnit.SECONDS);
        }
    }

    private static LegacyMcpPrivateHttpTest.Reply authorize(SSLContext tls, InetSocketAddress server, String method, String path) throws IOException {
        return send(tls, server, "GET", "/authorize", Map.of("Host", "auth.fixture", "Authorization", "Bearer "+KEY,
            "X-Forwarded-Host","public.fixture", "X-Forwarded-Method",method, "X-Forwarded-Uri",path, "X-Forwarded-Proto","https"), null);
    }

    private static String proof(SSLContext tls, InetSocketAddress signer, String method, String path) throws IOException {
        try (var reply = authorize(tls, signer, method, path)) {
            assertEquals(200, reply.status());
            var proof = reply.headers().get(PROOF.toLowerCase(Locale.ROOT));
            assertNotNull(proof);
            return proof;
        }
    }

    private static LegacyMcpPrivateHttpTest.Reply target(SSLContext tls, InetSocketAddress server, String method, String path, String proof, String body) throws IOException {
        return send(tls, server, method, path, Map.of("Host","target.fixture", "Authorization","Bearer "+KEY, PROOF,proof), body);
    }

    private static int post(SSLContext tls, InetSocketAddress server, String path, String proof) throws IOException {
        try (var reply = target(tls,server,"POST","/target"+path.substring(PREFIX.length()),proof,"{\"id\":7}")) {
            return reply.status();
        }
    }

    private static String endpoint(LegacyMcpPrivateHttpTest.Reply stream) throws IOException {
        assertEquals(200, stream.status());
        String value = stream.chunk();
        assertTrue(value.startsWith("event: endpoint\ndata: "+PREFIX+"/messages?session_id="));
        return value.split("\n")[1].substring("data: ".length());
    }

    private static void stop(Process child) throws InterruptedException {
        if (child.isAlive()) child.destroyForcibly();
        assertTrue(child.waitFor(5,TimeUnit.SECONDS), "Isolated listener process survived shutdown");
    }

    private record Owner(Process child, InetSocketAddress signer, InetSocketAddress target) implements AutoCloseable {
        @Override public void close() throws InterruptedException { stop(child); }
    }
}
