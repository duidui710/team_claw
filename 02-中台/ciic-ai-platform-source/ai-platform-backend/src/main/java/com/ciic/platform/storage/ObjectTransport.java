package com.ciic.platform.storage;
/** Internal ciphertext transport; never exposed as a public download URL. */
public interface ObjectTransport extends AutoCloseable {
 void put(String key, byte[] ciphertext);
 byte[] get(String key, int maximumBytes);
 void delete(String key);
 @Override void close();
}
