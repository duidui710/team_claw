package com.ciic.platform;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
/** Bounded local verification storage. Not a production replacement for group OSS. */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="platform.content-storage.backend",havingValue="sql",matchIfMissing=true)
public final class SqlCallContentStore implements CallContentStore {
 private final JdbcTemplate db;private final KeyVault vault;
 SqlCallContentStore(JdbcTemplate db,KeyVault vault){this.db=db;this.vault=vault;}
 private String context(String call,String content,int sequence){return call+":"+content+":"+sequence;}
 public void put(String call,String content,int sequence,byte[] bytes,String digest){
  db.update("INSERT INTO call_content_chunk(call_id,content_id,sequence_no,byte_count,sha256,encrypted_value) VALUES(?,?,?,?,?,?)",call,content,sequence,bytes.length,digest,vault.encrypt(Base64.getEncoder().encodeToString(bytes),context(call,content,sequence)));
 }
 public byte[] get(String call,String content,int sequence){
  var rows=db.queryForList("SELECT encrypted_value,storage_backend FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=?",call,content,sequence);
  if(rows.isEmpty())throw new ApiException(404,"CHUNK_MISSING","内容分块未采集到");
  if(!"SQL".equals(rows.getFirst().get("storage_backend")))throw new ApiException(503,"OBJECT_READER_REQUIRED","该内容需要配置对象存储读取器");
  return Base64.getDecoder().decode(vault.decrypt((String)rows.getFirst().get("encrypted_value"),context(call,content,sequence)));
 }
 public int purgeExpired(int limit){
  var rows=db.queryForList("SELECT p.call_id,p.content_id,p.sequence_no FROM call_content_chunk p JOIN call_content c ON c.call_id=p.call_id AND c.content_id=p.content_id WHERE p.storage_backend='SQL' AND c.expires_at<=CURRENT_TIMESTAMP(6) LIMIT ?",limit);
  for(var r:rows)db.update("DELETE FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=?",r.get("call_id"),r.get("content_id"),r.get("sequence_no"));return rows.size();
 }
}
