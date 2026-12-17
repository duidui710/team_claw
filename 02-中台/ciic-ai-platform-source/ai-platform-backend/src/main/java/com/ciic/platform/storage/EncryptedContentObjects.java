package com.ciic.platform.storage;

import com.ciic.platform.KeyVault;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;

/** Candidate storage seam. Activation requires durable upload intents and SQL references. */
public final class EncryptedContentObjects {
 public static final int MAX_CHUNK_BYTES = 64 * 1024;
 private final ObjectTransport transport;
 private final KeyVault vault;
 private final String prefix;
 public EncryptedContentObjects(ObjectTransport transport, KeyVault vault, String prefix) {
  if (prefix == null || !prefix.matches("[a-zA-Z0-9_-]{1,64}/"))
   throw new IllegalArgumentException("Dedicated object prefix required");
  this.transport = transport; this.vault = vault; this.prefix = prefix;
 }
 public String key(String call, String content, int sequence) {
  if (call == null || !call.matches("[a-zA-Z0-9_-]{1,64}") || content == null ||
      !content.matches("[a-zA-Z0-9_-]{1,64}") || sequence < 0 || sequence >= 1024)
   throw new IllegalArgumentException("Invalid content identity");
  return prefix + sha256((call + ":" + content + ":" + sequence).getBytes(StandardCharsets.UTF_8));
 }
 public void put(String call, String content, int sequence, byte[] bytes, String digest) {
  if (bytes == null || bytes.length > MAX_CHUNK_BYTES || !sha256(bytes).equals(digest))
   throw new IllegalArgumentException("Chunk size or digest mismatch");
  String key = key(call, content, sequence);
  byte[] ciphertext = vault.encrypt(Base64.getEncoder().encodeToString(bytes), key).getBytes(StandardCharsets.US_ASCII);
  transport.put(key, ciphertext);
 }
 public byte[] get(String call, String content, int sequence, String digest) {
  String key = key(call, content, sequence);
  byte[] cipher = transport.get(key, 128 * 1024);
  byte[] bytes;
  try {
   bytes = Base64.getDecoder().decode(vault.decrypt(new String(cipher, StandardCharsets.US_ASCII), key));
  } catch (IllegalStateException | IllegalArgumentException | IndexOutOfBoundsException e) {
   throw new IllegalStateException("Object integrity check failed");
  }
  if (bytes.length > MAX_CHUNK_BYTES || !sha256(bytes).equals(digest))
   throw new IllegalStateException("Object integrity check failed");
  return bytes;
 }
 public void delete(String call, String content, int sequence) { transport.delete(key(call, content, sequence)); }
 public static String sha256(byte[] bytes) {
  try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
  catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable"); }
 }
}
