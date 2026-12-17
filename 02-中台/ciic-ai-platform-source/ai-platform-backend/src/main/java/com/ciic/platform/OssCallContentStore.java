package com.ciic.platform;

import com.ciic.platform.storage.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Persist ciphertext before ACK. Each chunk row is its own recoverable upload intent. */
public final class OssCallContentStore implements CallContentStore {
 private final JdbcTemplate db;
 private final KeyVault vault;
 private final ObjectTransport transport;
 private final TransactionTemplate tx;
 private final EncryptedContentObjects keys;
 private final long stagingLimit;
 private final AtomicLong failures = new AtomicLong();
 private final AtomicLong lastWarning = new AtomicLong();
 private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(OssCallContentStore.class);
 public OssCallContentStore(JdbcTemplate db, KeyVault vault, ObjectTransport transport,
                           TransactionTemplate tx, String prefix, long stagingLimit) {
  if (stagingLimit < 65536) throw new IllegalArgumentException("Staging limit too small");
  this.db=db; this.vault=vault; this.transport=transport; this.tx=tx;
  this.keys=new EncryptedContentObjects(transport,vault,prefix); this.stagingLimit=stagingLimit;
 }
 private String context(String call,String content,int sequence){return call+":"+content+":"+sequence;}
 public void put(String call,String content,int sequence,byte[] bytes,String digest) {
  // Caller owns event transaction, including the parent call lock and duplicate validation.
  if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
   throw new IllegalStateException("Content write requires transaction");
  if(bytes.length>65536 || !EncryptedContentObjects.sha256(bytes).equals(digest))throw new IllegalArgumentException("Invalid chunk");
  long pending=db.queryForObject("SELECT pending_bytes FROM content_storage_budget WHERE id=1 FOR UPDATE",Long.class);
  if(pending+bytes.length>stagingLimit)throw new ApiException(503,"CONTENT_STAGING_FULL","内容暂存容量已满，请稍后重试");
  db.update("UPDATE content_storage_budget SET pending_bytes=pending_bytes+? WHERE id=1",bytes.length);
  String key=keys.key(call,content,sequence);
  String cipher=vault.encrypt(Base64.getEncoder().encodeToString(bytes),key);
  db.update("INSERT INTO call_content_chunk(call_id,content_id,sequence_no,byte_count,sha256,encrypted_value,storage_backend,object_key,upload_state) VALUES(?,?,?,?,?,?,'OSS',?,'PENDING')",call,content,sequence,bytes.length,digest,cipher,key);
 }
 public byte[] get(String call,String content,int sequence) {
  var rows=db.queryForList("SELECT encrypted_value,storage_backend,object_key,sha256 FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=?",call,content,sequence);
  if(rows.isEmpty())throw new ApiException(404,"CHUNK_MISSING","内容分块未采集到");
  var r=rows.getFirst();boolean local="SQL".equals(r.get("storage_backend"));
  String cipher=(String)r.get("encrypted_value");
  if(cipher==null)cipher=new String(transport.get((String)r.get("object_key"),128*1024),StandardCharsets.US_ASCII);
  byte[] bytes;
  try{bytes=Base64.getDecoder().decode(vault.decrypt(cipher,local?context(call,content,sequence):(String)r.get("object_key")));}
  catch(RuntimeException e){throw new IllegalStateException("Content integrity check failed");}
  if(bytes.length>65536||!EncryptedContentObjects.sha256(bytes).equals(r.get("sha256")))throw new IllegalStateException("Content integrity check failed");
  return bytes;
 }
 /** One lock/one upload per transaction; no in-memory queue or untracked pre-commit uploads. */
 public int uploadPending(int limit) {
  int uploaded=0;
  for(int i=0;i<Math.min(Math.max(limit,0),32);i++) {
   try {
    Boolean done=tx.execute(status->{
     var rows=db.queryForList("SELECT p.* FROM call_content_chunk p JOIN call_content c ON c.call_id=p.call_id AND c.content_id=p.content_id WHERE p.storage_backend='OSS' AND p.upload_state='PENDING' AND p.next_upload_at<=CURRENT_TIMESTAMP(6) AND c.expires_at>CURRENT_TIMESTAMP(6) ORDER BY p.next_upload_at LIMIT 1 FOR UPDATE SKIP LOCKED");
     if(rows.isEmpty())return false;var r=rows.getFirst();
     try{
      transport.put((String)r.get("object_key"),((String)r.get("encrypted_value")).getBytes(StandardCharsets.US_ASCII));
     }catch(RuntimeException e){
      failed();
      db.update("UPDATE call_content_chunk SET upload_attempts=upload_attempts+1,next_upload_at=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)) WHERE call_id=? AND content_id=? AND sequence_no=?",r.get("call_id"),r.get("content_id"),r.get("sequence_no"));
      return false;
     }
     db.update("UPDATE content_storage_budget SET pending_bytes=pending_bytes-? WHERE id=1",r.get("byte_count"));
     db.update("UPDATE call_content_chunk SET encrypted_value=NULL,upload_state='UPLOADED',upload_attempts=upload_attempts+1 WHERE call_id=? AND content_id=? AND sequence_no=?",r.get("call_id"),r.get("content_id"),r.get("sequence_no"));return true;
    });
    if(!Boolean.TRUE.equals(done))break;uploaded++;
   }catch(RuntimeException e){failed();break;} // SQL rollback keeps durable intent.
  }
  return uploaded;
 }
 public int purgeExpired(int limit) {
  int deleted=0;
  for(int i=0;i<Math.min(Math.max(limit,0),500);i++) {
   try{
    Boolean done=tx.execute(status->{
     var rows=db.queryForList("SELECT p.* FROM call_content_chunk p JOIN call_content c ON c.call_id=p.call_id AND c.content_id=p.content_id WHERE c.expires_at<=CURRENT_TIMESTAMP(6) AND p.next_upload_at<=CURRENT_TIMESTAMP(6) LIMIT 1 FOR UPDATE SKIP LOCKED");
     if(rows.isEmpty())return false;var r=rows.getFirst();
     if("OSS".equals(r.get("storage_backend"))) {
      try{transport.delete((String)r.get("object_key"));}
      catch(RuntimeException e){failed();db.update("UPDATE call_content_chunk SET next_upload_at=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)) WHERE call_id=? AND content_id=? AND sequence_no=?",r.get("call_id"),r.get("content_id"),r.get("sequence_no"));return false;}
     }
     if("OSS".equals(r.get("storage_backend")) && r.get("encrypted_value")!=null)db.update("UPDATE content_storage_budget SET pending_bytes=pending_bytes-? WHERE id=1",r.get("byte_count"));
     db.update("DELETE FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=?",r.get("call_id"),r.get("content_id"),r.get("sequence_no"));return true;
    });
    if(!Boolean.TRUE.equals(done))break;deleted++;
   }catch(RuntimeException e){failed();break;}
  }
  return deleted;
 }
 private void failed(){
  long count=failures.incrementAndGet(),now=System.nanoTime(),last=lastWarning.get();
  if((last==0||now-last>30_000_000_000L)&&lastWarning.compareAndSet(last,now))LOG.warn("Content archive operation failed; durable intent retained for retry. failures={}",count);
 }
 public long failureCount(){return failures.get();}
}
