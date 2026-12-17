package com.ciic.platform;
/** Storage seam: production replaces the local implementation with group OSS, keeping record APIs stable. */
public interface CallContentStore {
 void put(String call,String content,int sequence,byte[] bytes,String digest);
 byte[] get(String call,String content,int sequence);
 int purgeExpired(int limit);
}
