package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Probe the real TLS listener with JVM startup limits, never setting globals in the Market JVM. */
class LegacyMcpPrivateHttpLimitsTest {
    @TempDir Path root;

    @Test void limitedStandaloneJvmClosesSlowRequestsAndRejectsExcessHeadersAndConnections() throws Exception {
        var log = root.resolve("limits.log").toFile();
        var child = new ProcessBuilder(System.getProperty("java.home") + "/bin/java",
            "-XX:ActiveProcessorCount=2", "-Djdk.httpserver.maxConnections=2",
            "-Dsun.net.httpserver.maxReqHeaders=12", "-Dsun.net.httpserver.maxReqHeaderSize=4096",
            "-Dsun.net.httpserver.maxReqTime=3", "-Dsun.net.httpserver.timerMillis=125",
            "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
            LegacyMcpPrivateHttpLimitsTest.class.getName(), root.toString())
            .redirectErrorStream(true).redirectOutput(log).start();
        try {
            assertTrue(child.waitFor(35, TimeUnit.SECONDS), "Private HTTP limits probe timed out");
            assertEquals(0, child.exitValue(), () -> {
                try { return java.nio.file.Files.readString(log.toPath()); }
                catch (IOException ignored) { return "Private HTTP limits probe failed"; }
            });
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                assertTrue(child.waitFor(5, TimeUnit.SECONDS), "Probe JVM is still alive");
            }
        }
    }

    // Only a child JVM launched by the test above; real mTLS sockets with disposable identities.
    public static void main(String[] args) throws Exception {
        LegacyMcpPrivateHttpTest.temp = Path.of(args[0]);
        LegacyMcpPrivateHttpTest.tls();
        var tls = LegacyMcpPrivateHttpTest.fixtureGateway();
        try (var f = new LegacyMcpPrivateHttpTest.Fixture("flow", Duration.ofSeconds(2), Duration.ofSeconds(16))) {
            limits(tls, f);
            slowMessage(tls, f);
        }
    }

    private static void limits(SSLContext tls, LegacyMcpPrivateHttpTest.Fixture f) throws Exception {
        assertNotNull(f.proof("GET", f.route.publicSsePath()));
        int before = f.accessReads.get();
        var excessHeaders = new HashMap<>(Map.of("Host", "auth.fixture"));
        for (int i=0; i<12; i++) excessHeaders.put("X-Fixture-"+i, "x");
        rejectedByTransport(tls, f.server.authAddress(), excessHeaders);
        rejectedByTransport(tls, f.server.authAddress(), Map.of("Host", "auth.fixture", "X-Fixture-Fill", "x".repeat(4096)));
        assertEquals(before, f.accessReads.get(), "Over-limit headers must not reach authorization");

        try (var first = connect(tls, f.server.authAddress()); var second = connect(tls, f.server.authAddress())) {
            write(first, "GET /authorize HTTP/1.1\r\n");
            write(second, "GET /authorize HTTP/1.1\r\n");
            IOException error = assertThrows(IOException.class, () -> {
                try (var third = connect(tls, f.server.authAddress())) { /* expected to be refused */ }
            });
            assertFalse(error instanceof SocketTimeoutException, "The third TCP connection must be actively closed");
            // Target and signer are separate listeners with independent connection capacity.
            try (var target = f.request("GET", "/target/sse", null, null)) {
                assertEquals(403, target.status());
            }
        }
        // An incomplete request may still occupy a worker while the server notices EOF.
        // The cap is useful only if the listener admits normal traffic again within the bound.
        long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
        while (true) {
            try { assertNotNull(f.proof("GET", f.route.publicSsePath())); break; }
            catch (IOException unavailable) {
                assertTrue(System.nanoTime()-deadline < 0, "Closed connections still occupy signer capacity");
                Thread.sleep(100);
            }
        }
    }

    private static void slowMessage(SSLContext tls, LegacyMcpPrivateHttpTest.Fixture f) throws Exception {
        try (var active = f.request("GET", "/target/sse", f.proof("GET", f.route.publicSsePath()), null)) {
            assertEquals(200, active.status());
            var path = active.chunk().split("\n")[1].substring("data: ".length());
            var internal = "/target" + path.substring(f.mount.path().length());
            var proof = f.proof("POST", path);
            try (var slow = connect(tls, f.server.targetAddress())) {
                int reads = f.accessReads.get();
                long begin = System.nanoTime();
                write(slow, "POST "+internal+" HTTP/1.1\r\nHost: target.fixture\r\n"
                    +"Connection: close\r\nAuthorization: Bearer "+LegacyMcpPrivateHttpTest.KEY+"\r\n"
                    + LegacyMcpGuardedExchange.PROOF_HEADER+": "+proof+"\r\n"
                    +"Content-Type: application/json\r\nContent-Length: 8\r\n\r\n{");
                try { assertEquals(-1, slow.getInputStream().read(), "Partial body must not get a success status"); }
                catch (IOException closed) { assertFalse(closed instanceof SocketTimeoutException, "Deadline must close the socket"); }
                long elapsed = Duration.ofNanos(System.nanoTime()-begin).toMillis();
                assertTrue(elapsed >= 1600 && elapsed <= 5000, "Expected the deadline on the order of seconds: " + elapsed);
                assertEquals(reads, f.accessReads.get());
                assertEquals(0, f.posts.get());
            }
            try (var post = f.request("POST", internal, f.proof("POST",path), "{\"id\":7}")) {
                assertEquals(202, post.status());
            }
            assertEquals(1, f.posts.get());
            assertEquals(0, f.badBusinessRequests.get());
        }
    }

    private static SSLSocket connect(SSLContext tls, InetSocketAddress address) throws IOException {
        var socket = (SSLSocket) tls.getSocketFactory().createSocket();
        try {
            var parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.setSoTimeout(5500);
            socket.connect(new InetSocketAddress("localhost", address.getPort()), 2000);
            socket.startHandshake();
            return socket;
        } catch (IOException e) { socket.close(); throw e; }
    }

    private static void write(SSLSocket socket, String wire) throws IOException {
        socket.getOutputStream().write(wire.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    private static void rejectedByTransport(SSLContext tls, InetSocketAddress addr, Map<String,String> headers) {
        IOException error = assertThrows(IOException.class, () -> {
            try (var ignored = LegacyMcpPrivateHttpTest.send(tls, addr, "GET", "/authorize", headers, null)) { }
        });
        assertFalse(error instanceof SocketTimeoutException);
    }
}
