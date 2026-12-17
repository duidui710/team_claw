package com.ciic.platform.storage;

import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import com.ciic.platform.KeyVault;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class OssTransportTest {
 private HttpServer server;
 private AliyunOssTransport transport;
 private EncryptedContentObjects objects;
 private final Map<String, byte[]> data = new java.util.concurrent.ConcurrentHashMap<>();
 private final AtomicInteger puts = new AtomicInteger();
 private volatile int failures;
 private volatile boolean signed;
 private volatile boolean stallReads;
 private volatile String securityToken;
 private java.util.concurrent.ExecutorService executor;
 private DefaultCredentialProvider credentials;
 private final KeyVault vault = new KeyVault("11".repeat(32), "22".repeat(32));
 @BeforeEach void open() throws Exception {
  server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
  executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
  server.setExecutor(executor);
  server.createContext("/", exchange -> {
   try {
    signed = exchange.getRequestHeaders().getFirst("Authorization") != null;
    securityToken = exchange.getRequestHeaders().getFirst("x-oss-security-token");
    if (stallReads && "GET".equals(exchange.getRequestMethod())) {
     try { Thread.sleep(4000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
    }
    String path = exchange.getRequestURI().getPath();
    byte[] body = exchange.getRequestBody().readAllBytes();
    int status = 200;
    byte[] reply = new byte[0];
    switch (exchange.getRequestMethod()) {
     case "PUT" -> {
      puts.incrementAndGet();
      if (failures > 0) { failures--; status = 500; }
      else { data.put(path, body); exchange.getResponseHeaders().add("ETag", "\"test-etag\""); }
     }
     case "GET" -> { if (data.containsKey(path)) reply = data.get(path); else status = 404; }
     case "DELETE" -> { data.remove(path); status = 204; }
     default -> status = 405;
    }
    if (status >= 400) {
     exchange.getResponseHeaders().set("Content-Type", "application/xml");
     reply = ("<Error><Code>" + (status == 404 ? "NoSuchKey" : "InternalError") +
       "</Code><Message>fixture failure</Message><RequestId>fixture</RequestId></Error>").getBytes(StandardCharsets.UTF_8);
    }
    exchange.sendResponseHeaders(status, reply.length == 0 ? -1 : reply.length);
    exchange.getResponseBody().write(reply);
   } finally { exchange.close(); }
  });
  server.start();
  credentials = new DefaultCredentialProvider("fixture-access", "fixture-secret", "fixture-token");
  transport = new AliyunOssTransport(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
    "fixture-bucket", "platform-test/", credentials, true);
  objects = new EncryptedContentObjects(transport, vault, "platform-test/");
 }
 @AfterEach void close() { if (transport != null) transport.close(); if (server != null) server.stop(0); if (executor != null) executor.shutdownNow(); }
 @Test void encryptedRoundTripAndDeleteThroughActualSdk() {
  byte[] raw = "private-content".getBytes(StandardCharsets.UTF_8);
  String digest = EncryptedContentObjects.sha256(raw);
  objects.put("call-1", "body-1", 0, raw, digest);
  assertTrue(signed); assertEquals("fixture-token", securityToken);
  assertEquals(1, data.size());
  assertFalse(new String(data.values().iterator().next(), StandardCharsets.UTF_8).contains("private-content"));
  assertArrayEquals(raw, objects.get("call-1", "body-1", 0, digest));
  objects.delete("call-1", "body-1", 0);
  objects.delete("call-1", "body-1", 0); // missing object deletion is idempotent
  assertTrue(data.isEmpty());
  var error = assertThrows(IllegalStateException.class, () -> objects.get("call-1", "body-1", 0, digest));
  assertEquals("Object storage operation failed", error.getMessage()); assertNull(error.getCause());
 }
 @Test void transientFailureRetriesOnceAndPermanentFailureIsBounded() {
  byte[] raw = new byte[]{1, 2, 3}; String digest = EncryptedContentObjects.sha256(raw);
  failures = 1; objects.put("call-2", "body-2", 0, raw, digest);
  assertEquals(2, puts.get());
  failures = 10; puts.set(0);
  assertThrows(IllegalStateException.class, () -> objects.put("call-2", "body-2", 1, raw, digest));
  assertEquals(2, puts.get());
  assertEquals(1, data.size());
 }
 @Test void ciphertextReplayTamperAndDigestMismatchRejected() {
  byte[] raw = new byte[]{4, 5, 6}; String digest = EncryptedContentObjects.sha256(raw);
  objects.put("call-3", "body-3", 0, raw, digest);
  String path = "/fixture-bucket/" + objects.key("call-3", "body-3", 0);
  byte[] cipher = data.get(path); assertNotNull(cipher);
  data.put("/fixture-bucket/" + objects.key("call-3", "body-3", 1), cipher);
  assertThrows(IllegalStateException.class, () -> objects.get("call-3", "body-3", 1, digest));
  assertThrows(IllegalStateException.class, () -> objects.get("call-3", "body-3", 0, "00".repeat(32)));
  data.put(path, "corrupted".getBytes(StandardCharsets.UTF_8));
  assertThrows(IllegalStateException.class, () -> objects.get("call-3", "body-3", 0, digest));
  data.put(path, Base64.getEncoder().encode(new byte[12]));
  assertThrows(IllegalStateException.class, () -> objects.get("call-3", "body-3", 0, digest));
 }
 @Test void chunkAndReadBoundsAvoidUnboundedData() {
  byte[] maximum = new byte[EncryptedContentObjects.MAX_CHUNK_BYTES]; new Random(7).nextBytes(maximum);
  String digest = EncryptedContentObjects.sha256(maximum);
  objects.put("call-4", "body-4", 0, maximum, digest);
  assertArrayEquals(maximum, objects.get("call-4", "body-4", 0, digest));
  byte[] tooBig = new byte[maximum.length + 1];
  assertThrows(IllegalArgumentException.class, () -> objects.put("call-4", "body-4", 1, tooBig, EncryptedContentObjects.sha256(tooBig)));
  data.put("/fixture-bucket/" + objects.key("call-4", "body-4", 0), new byte[128 * 1024 + 1]);
  assertThrows(IllegalStateException.class, () -> objects.get("call-4", "body-4", 0, digest));
 }
 @Test void injectedCredentialsCanRotateWithoutRebuildingClient() {
  byte[] raw = new byte[]{9}; String digest = EncryptedContentObjects.sha256(raw);
  objects.put("call-5", "body-5", 0, raw, digest);
  credentials.setCredentials(new com.aliyun.oss.common.auth.DefaultCredentials("fixture-new-access", "fixture-new-secret", "fixture-new-token"));
  objects.put("call-5", "body-5", 1, raw, digest);
  assertEquals("fixture-new-token", securityToken);
 }
 @Test void stalledReadsFailWithinConfiguredTimeout() {
  byte[] raw = new byte[]{7}; String digest = EncryptedContentObjects.sha256(raw);
  objects.put("call-6", "body-6", 0, raw, digest); stallReads = true;
  assertTimeout(java.time.Duration.ofSeconds(20), () ->
   assertThrows(IllegalStateException.class, () -> objects.get("call-6", "body-6", 0, digest)));
 }
 @Test void ownedNamespaceAndHttpsAreEnforcedBeforeNetwork() {
  assertThrows(IllegalArgumentException.class, () -> transport.delete("other/" + "a".repeat(64)));
  assertThrows(IllegalArgumentException.class, () -> objects.key("../call", "body", 0));
  assertThrows(IllegalArgumentException.class, () -> objects.key("call", "body", 1024));
  assertThrows(IllegalArgumentException.class, () -> new AliyunOssTransport(URI.create("http://127.0.0.1:1"),
   "fixture-bucket", "platform-test/", new DefaultCredentialProvider("fixture", "fixture"), false));
  assertThrows(IllegalArgumentException.class, () -> new AliyunOssTransport(URI.create("http://example.com"),
   "fixture-bucket", "platform-test/", new DefaultCredentialProvider("fixture", "fixture"), true));
  assertEquals(0, puts.get());
 }
}
