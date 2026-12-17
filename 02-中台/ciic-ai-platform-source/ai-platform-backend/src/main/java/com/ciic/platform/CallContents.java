package com.ciic.platform;
import java.sql.Timestamp;
import java.time.Instant;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Content manifests own integrity, bounds, retention and permissions; bytes live behind ContentStore. */
@Service
public class CallContents {
 static final long MAX_CALL_BYTES=64L*1024*1024;
 static final int READ_BATCH_CHUNKS=64, READ_BATCH_BYTES=1024*1024;
 private final JdbcTemplate db;private final CallContentStore store;
 CallContents(JdbcTemplate db,CallContentStore store){this.db=db;this.store=store;}
 public record Part(String contentId,String kind,String location,String mediaType,Integer sequence,String dataBase64,String sha256,Boolean privacyApplied){}
 public record Manifest(String contentId,String kind,String location,String mediaType,Integer chunkCount,Long byteCount,String sha256){}
 private ApiException invalid(String code,String text){return new ApiException(422,code,text);}
 private void descriptor(String id,String kind,String location,String media){
  if(id==null||!id.matches("[A-Za-z0-9_-]{1,64}")||!Set.of("BODY","ATTACHMENT").contains(kind==null?"":kind)||!Set.of("REQUEST_CLIENT","REQUEST_UPSTREAM","RESPONSE_UPSTREAM","RESPONSE_CLIENT").contains(location==null?"":location)||media==null||!media.matches("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")||media.length()>128)throw invalid("INVALID_CONTENT_DESCRIPTOR","内容描述无效");
 }
 private void digest(String hash){if(hash==null||!hash.matches("[a-f0-9]{64}"))throw invalid("INVALID_CONTENT_DIGEST","内容摘要无效");}
 static String sha(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException("Digest unavailable");}}
 private void ensure(String call,String id,String kind,String location,String media,Timestamp expires){
  descriptor(id,kind,location,media);
  if(!expires.toInstant().isAfter(Instant.now()))throw new ApiException(410,"BODY_EXPIRED","内容已过期");
  var rows=db.queryForList("SELECT kind,location,media_type FROM call_content WHERE call_id=? AND content_id=?",call,id);
  if(rows.isEmpty()){
   if(db.queryForObject("SELECT COUNT(*) FROM call_content WHERE call_id=?",Integer.class,call)>=32)throw new ApiException(413,"CONTENT_LIMIT","单次调用内容数量超限");
   db.update("INSERT INTO call_content(call_id,content_id,kind,location,media_type,expires_at) VALUES(?,?,?,?,?,?)",call,id,kind,location,media,expires);
  }else{var r=rows.getFirst();if(!kind.equals(r.get("kind"))||!location.equals(r.get("location"))||!media.equals(r.get("media_type")))throw new ApiException(409,"CONTENT_CONFLICT","内容标识与描述冲突");}
 }
 public void part(String call,Part part,Timestamp expires,boolean finalized){part(call,part,expires,finalized,false);}
 public void part(String call,Part part,Timestamp expires,boolean finalized,boolean original){
  if(part==null||(!original&&!Boolean.TRUE.equals(part.privacyApplied()))||part.sequence()==null||part.sequence()<0||part.sequence()>=1024||part.dataBase64()==null||part.dataBase64().length()>87384)throw invalid("INVALID_CONTENT_PART","分块参数无效或未完成隐私处理");
  digest(part.sha256());descriptor(part.contentId(),part.kind(),part.location(),part.mediaType());
  if(finalized&&db.queryForObject("SELECT COUNT(*) FROM call_content WHERE call_id=? AND content_id=? AND expected_chunks IS NOT NULL",Integer.class,call,part.contentId())==0)throw new ApiException(409,"UNDECLARED_CONTENT","终结后不能添加未声明内容");
  ensure(call,part.contentId(),part.kind(),part.location(),part.mediaType(),expires);
  byte[] bytes;try{bytes=Base64.getDecoder().decode(part.dataBase64());}catch(Exception e){throw invalid("INVALID_BASE64","分块编码无效");}
  if(bytes.length>65536||!sha(bytes).equals(part.sha256()))throw invalid("CHUNK_CHECKSUM_MISMATCH","分块长度或摘要不一致");
  var existing=db.queryForList("SELECT sha256,byte_count FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=?",call,part.contentId(),part.sequence());
  if(!existing.isEmpty()){
   var r=existing.getFirst();if(!part.sha256().equals(r.get("sha256"))||bytes.length!=((Number)r.get("byte_count")).intValue())throw new ApiException(409,"CHUNK_CONFLICT","相同序号分块内容冲突");return;
  }
  var desc=db.queryForMap("SELECT expected_chunks,expected_bytes FROM call_content WHERE call_id=? AND content_id=?",call,part.contentId());
  if(desc.get("expected_chunks")!=null&&part.sequence()>=((Number)desc.get("expected_chunks")).intValue())throw new ApiException(409,"CHUNK_OUTSIDE_MANIFEST","分块序号超过声明范围");
  long total=db.queryForObject("SELECT COALESCE(SUM(byte_count),0) FROM call_content_chunk WHERE call_id=?",Long.class,call);
  if(total+bytes.length>MAX_CALL_BYTES)throw new ApiException(413,"CALL_CONTENT_TOO_LARGE","调用累计内容超过本地验证上限");
  store.put(call,part.contentId(),part.sequence(),bytes,part.sha256());verify(call,part.contentId());
 }
 public void manifests(String call,List<Manifest> manifests,Timestamp expires){
  if(manifests==null||manifests.isEmpty()||manifests.size()>32)throw invalid("INVALID_PART_MANIFEST","内容清单无效");
  Set<String> ids=new HashSet<>();long total=0;
  for(var m:manifests){
   if(m==null||m.chunkCount()==null||m.chunkCount()<1||m.chunkCount()>1024||m.byteCount()==null||m.byteCount()<0||m.byteCount()>MAX_CALL_BYTES||m.byteCount()>(long)m.chunkCount()*65536)throw invalid("INVALID_PART_MANIFEST","内容清单范围无效");
   digest(m.sha256());ensure(call,m.contentId(),m.kind(),m.location(),m.mediaType(),expires);
   if(!ids.add(m.contentId()))throw invalid("DUPLICATE_CONTENT_MANIFEST","内容清单标识重复");total+=m.byteCount();
   if(total>MAX_CALL_BYTES)throw new ApiException(413,"CALL_CONTENT_TOO_LARGE","调用累计内容超过本地验证上限");
   db.update("UPDATE call_content SET expected_chunks=?,expected_bytes=?,expected_sha256=? WHERE call_id=? AND content_id=?",m.chunkCount(),m.byteCount(),m.sha256(),call,m.contentId());verify(call,m.contentId());
  }
  if(db.queryForObject("SELECT COUNT(*) FROM call_content WHERE call_id=?",Integer.class,call)!=ids.size())throw new ApiException(409,"PART_MANIFEST_REQUIRED","内容清单未覆盖已采集内容");
 }
 private void verify(String call,String content){
  var d=db.queryForMap("SELECT expected_chunks,expected_bytes,expected_sha256,state FROM call_content WHERE call_id=? AND content_id=?",call,content);if(d.get("expected_chunks")==null)return;
  int expected=((Number)d.get("expected_chunks")).intValue();long size=((Number)d.get("expected_bytes")).longValue();
  var actual=db.queryForMap("SELECT COUNT(*) AS n,COALESCE(SUM(byte_count),0) AS bytes,COALESCE(MAX(sequence_no),-1) AS last FROM call_content_chunk WHERE call_id=? AND content_id=?",call,content);
  int count=((Number)actual.get("n")).intValue();long bytes=((Number)actual.get("bytes")).longValue();
  if(count>expected||bytes>size||((Number)actual.get("last")).intValue()>=expected)throw new ApiException(409,"MANIFEST_CONFLICT","实际分块超过清单声明");
  if(count<expected){db.update("UPDATE call_content SET state='PARTIAL' WHERE call_id=? AND content_id=?",call,content);return;}
  if(bytes!=size)throw new ApiException(409,"CONTENT_SIZE_MISMATCH","内容长度不一致");
  try{MessageDigest digest=MessageDigest.getInstance("SHA-256");for(int i=0;i<expected;i++)digest.update(store.get(call,content,i));
   if(!HexFormat.of().formatHex(digest.digest()).equals(d.get("expected_sha256")))throw new ApiException(409,"CONTENT_CHECKSUM_MISMATCH","完整内容摘要不一致");
  }catch(ApiException e){throw e;}catch(Exception e){throw new IllegalStateException("Content verification unavailable");}
  db.update("UPDATE call_content SET state='COMPLETE' WHERE call_id=? AND content_id=?",call,content);
 }
 public String capture(String call,String declared){
  int total=db.queryForObject("SELECT COUNT(*) FROM call_content WHERE call_id=?",Integer.class,call);if(total==0)return declared;
  int incomplete=db.queryForObject("SELECT COUNT(*) FROM call_content WHERE call_id=? AND state<>'COMPLETE'",Integer.class,call);
  return "COMPLETE".equals(declared)&&incomplete>0?"PARTIAL":declared;
 }
 public List<Map<String,Object>> catalog(String call){return db.queryForList("""
     SELECT p.content_id AS contentId,p.kind,p.location,p.media_type AS mediaType,
       COALESCE(p.expected_chunks,(SELECT COUNT(*) FROM call_content_chunk c WHERE c.call_id=p.call_id AND c.content_id=p.content_id)) AS chunkCount,
       COALESCE(p.expected_bytes,(SELECT SUM(c.byte_count) FROM call_content_chunk c WHERE c.call_id=p.call_id AND c.content_id=p.content_id)) AS byteCount,
       p.expected_sha256 AS sha256,p.state,p.expires_at AS expiresAt
     FROM call_content p WHERE p.call_id=? ORDER BY p.content_id
     """,call);}
 private Map<String,Object> authorized(String user,String call,String content){
  var rows=db.queryForList("SELECT p.* FROM call_content p JOIN call_record c ON c.call_id=p.call_id LEFT JOIN application a ON a.id=c.app_id WHERE "+CallAccess.VISIBLE+" AND p.call_id=? AND p.content_id=?",user,call,content);
  if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","内容不存在");var r=rows.getFirst();if(!((Timestamp)r.get("expires_at")).toInstant().isAfter(Instant.now()))throw new ApiException(410,"BODY_EXPIRED","内容已过期");return r;
 }
 private void audit(String user,String call){db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,'call.content.read',?)",KeyVault.id("audit"),user,call);}
 @Transactional public Map<String,Object> describe(String user,String call,String content){authorized(user,call,content);audit(user,call);return catalog(call).stream().filter(r->content.equals(r.get("contentId"))).findFirst().orElseThrow();}
 @Transactional public Map<String,Object> chunk(String user,String call,String content,int sequence){
  if(sequence<0||sequence>=1024)throw invalid("INVALID_SEQUENCE","分块序号无效");authorized(user,call,content);
  var value=chunkValue(call,content,sequence);audit(user,call);return value;
 }
 @Transactional public List<Map<String,Object>> chunks(String user,String call,String content,int start,int limit){
  if(start<0||start>=1024||limit<1||limit>READ_BATCH_CHUNKS)throw invalid("INVALID_SEQUENCE","分块范围无效");
  authorized(user,call,content);
  var rows=db.queryForList("""
      SELECT sequence_no,byte_count FROM call_content_chunk
      WHERE call_id=? AND content_id=? AND sequence_no>=? AND sequence_no<? ORDER BY sequence_no
      """,call,content,start,Math.min(1024,start+limit));
  var result=new ArrayList<Map<String,Object>>();
  int bytes=0;
  for(var row:rows){
   int sequence=((Number)row.get("sequence_no")).intValue();
   int length=((Number)row.get("byte_count")).intValue();
   if(sequence!=start+result.size()||bytes+length>READ_BATCH_BYTES)break;
   result.add(chunkValue(call,content,sequence));
   bytes+=length;
  }
  if(result.isEmpty())throw new ApiException(404,"CHUNK_MISSING","分块尚未到达或已清理");
  audit(user,call);
  return List.copyOf(result);
 }
 private Map<String,Object> chunkValue(String call,String content,int sequence){
  byte[] bytes=store.get(call,content,sequence);
  return Map.of("contentId",content,"sequence",sequence,"dataBase64",Base64.getEncoder().encodeToString(bytes),"sha256",sha(bytes));
 }
}
