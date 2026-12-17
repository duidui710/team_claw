package com.ciic.platform.storage;

import com.aliyun.oss.*;
import com.aliyun.oss.common.auth.CredentialsProvider;
import com.aliyun.oss.model.*;
import java.io.*;
import java.net.URI;

/** OSS candidate, deliberately not a Spring bean until group product is confirmed. */
public final class AliyunOssTransport implements ObjectTransport {
 private final OSS client;
 private final String bucket, prefix;
 public AliyunOssTransport(URI endpoint, String bucket, String prefix,
                          CredentialsProvider credentials, boolean localTest) {
  boolean loopback = endpoint != null && "http".equals(endpoint.getScheme()) &&
    "127.0.0.1".equals(endpoint.getHost()) && localTest;
  if (endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null ||
      endpoint.getQuery() != null || endpoint.getFragment() != null ||
      !("https".equals(endpoint.getScheme()) || loopback) ||
      !(endpoint.getPath().isEmpty() || "/".equals(endpoint.getPath())))
   throw new IllegalArgumentException("HTTPS OSS endpoint required; loopback HTTP is test-only");
  if (bucket == null || !bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]") ||
      prefix == null || !prefix.matches("[a-zA-Z0-9_-]{1,64}/"))
   throw new IllegalArgumentException("Bucket and dedicated prefix required");
  this.bucket = bucket; this.prefix = prefix;
  var config = new ClientBuilderConfiguration();
  config.setConnectionTimeout(2000); config.setSocketTimeout(3000);
  config.setConnectionRequestTimeout(2000);
  config.setRequestTimeoutEnabled(true); config.setRequestTimeout(8000);
  config.setMaxErrorRetry(1); config.setMaxConnections(8);
  config.setSLDEnabled(loopback);
  client = new OSSClientBuilder().build(endpoint.toString(), credentials, config);
 }
 private void check(String key) {
  if (key == null || !key.matches(java.util.regex.Pattern.quote(prefix) + "[a-f0-9]{64}"))
   throw new IllegalArgumentException("Object outside owned prefix");
 }
 public void put(String key, byte[] ciphertext) {
  check(key);
  if (ciphertext == null || ciphertext.length > 128 * 1024) throw new IllegalArgumentException("Object too large");
  var metadata = new ObjectMetadata();
  metadata.setContentLength(ciphertext.length); metadata.setContentType("application/octet-stream");
  try { client.putObject(bucket, key, new ByteArrayInputStream(ciphertext), metadata); }
  catch (OSSException | ClientException e) { throw failure(); }
 }
 public byte[] get(String key, int maximumBytes) {
  check(key);
  if (maximumBytes < 1 || maximumBytes > 128 * 1024) throw new IllegalArgumentException("Invalid read bound");
  try (OSSObject object = client.getObject(bucket, key)) {
   try (InputStream input = object.getObjectContent()) {
    byte[] bytes = input.readNBytes(maximumBytes + 1);
    if (bytes.length > maximumBytes) throw new IllegalStateException("Object exceeds read bound");
    return bytes;
   }
  } catch (OSSException | ClientException | IOException e) { throw failure(); }
 }
 public void delete(String key) {
  check(key);
  try { client.deleteObject(bucket, key); }
  catch (OSSException | ClientException e) { throw failure(); }
 }
 private IllegalStateException failure() {
  // SDK exceptions can include endpoint, signature or request detail: never propagate them to APIs.
  return new IllegalStateException("Object storage operation failed");
 }
 public void close() { client.shutdown(); }
}
