package com.ciic.platform;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
@Service
public class ApplicationService {
 private final JdbcTemplate db;private final KeyVault vault;
 ApplicationService(JdbcTemplate db,KeyVault vault){this.db=db;this.vault=vault;}
 @Transactional public Map<String,Object> create(String user,String name){String id=KeyVault.id("app");db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,?)",id,user,name);audit(user,"application.create",id);return get(user,id);}
 public Map<String,Object> get(String user,String id){var rows=db.queryForList("SELECT a.id,a.owner_id,a.name,a.status,a.version,a.current_credential_id,a.created_at,CASE WHEN EXISTS (SELECT 1 FROM credential c WHERE c.id=a.current_credential_id AND c.app_id=a.id AND c.state='ACTIVE') THEN 1 ELSE 0 END AS active_credential FROM application a WHERE id=? AND "+ResourceAccess.VISIBLE+"",id,user);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","应用不存在");return view(rows.getFirst());}
 public List<Map<String,Object>> list(String user){return db.queryForList("SELECT a.id,a.owner_id,a.name,a.status,a.version,a.current_credential_id,a.created_at,CASE WHEN EXISTS (SELECT 1 FROM credential c WHERE c.id=a.current_credential_id AND c.app_id=a.id AND c.state='ACTIVE') THEN 1 ELSE 0 END AS active_credential FROM application a WHERE "+ResourceAccess.VISIBLE+" ORDER BY created_at DESC,id DESC LIMIT 100",user).stream().map(this::view).toList();}
 private Map<String,Object> view(Map<String,Object> r){var v=new LinkedHashMap<String,Object>();v.put("applicationId",r.get("id"));v.put("ownerId",r.get("owner_id"));v.put("name",r.get("name"));v.put("status",r.get("status"));v.put("version",r.get("version"));v.put("hasActiveCredential",((Number)r.get("active_credential")).intValue()!=0);return v;}
 public Map<String,Object> operation(String user,String op){var rows=db.queryForList("SELECT o.id,o.app_id,o.kind,o.state,o.error_code,o.execution_phase,o.retire_at,o.handover_seconds,o.version FROM operation o JOIN application a ON a.id=o.app_id WHERE o.id=? AND "+ResourceAccess.VISIBLE+"",op,user);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","操作不存在");var r=rows.getFirst();var d=new LinkedHashMap<String,Object>();d.put("operationId",r.get("id"));d.put("applicationId",r.get("app_id"));d.put("kind",r.get("kind"));d.put("state",r.get("state"));d.put("errorCode",r.get("error_code"));d.put("executionPhase",r.get("execution_phase"));d.put("retireAt",r.get("retire_at"));d.put("handoverSeconds",r.get("handover_seconds"));return d;}
 @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> reserveCredential(String user,String app,long expectedVersion,String idem,String supplied,Integer requestedHandover){
  int handover=requestedHandover==null?60:requestedHandover;
  if(handover<1||handover>604800)throw new ApiException(422,"INVALID_HANDOVER","交接时间须为1秒至7天");
  if(db.queryForObject("SELECT COUNT(*) FROM application a JOIN platform_user u ON u.id=? AND u.status='ACTIVE' WHERE a.id=? AND a.owner_id=u.id",Integer.class,user,app)==0)throw new ApiException(403,"FORBIDDEN","只有应用负责人可修改Key");
  if(idem==null||idem.isBlank()||idem.length()>128)throw new ApiException(422,"INVALID_IDEMPOTENCY_KEY","必须提供有效幂等标识");
  if(supplied!=null&&(supplied.length()<16||supplied.length()>256||supplied.chars().anyMatch(Character::isWhitespace)))throw new ApiException(422,"INVALID_KEY","Key长度或格式不符合约束");
  String digest=vault.fingerprint((supplied==null?"generated":"custom:"+supplied)+";handover:"+handover);
  var locked=db.queryForMap("SELECT version,status,current_credential_id FROM application WHERE id=? AND owner_id=? FOR UPDATE",app,user);
  var existing=db.queryForList("SELECT id,request_digest FROM operation WHERE actor_id=? AND app_id=? AND kind='KEY_CHANGE' AND idempotency_key=? FOR UPDATE",user,app,idem);
  if(!existing.isEmpty()){if(!digest.equals(existing.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","相同幂等标识对应不同请求");return operation(user,(String)existing.getFirst().get("id"));}
  if(((Number)locked.get("version")).longValue()!=expectedVersion)throw new ApiException(409,"VERSION_CONFLICT","应用版本已变化");
  if(!"ACTIVE".equals(locked.get("status")))throw new ApiException(409,"OPERATION_IN_PROGRESS","应用已有操作未完成");
  String raw=supplied==null?vault.generate():supplied;String credential=KeyVault.id("credential"),op=KeyVault.id("op");
  db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'CANDIDATE',?)",credential,app,vault.fingerprint(raw),vault.encrypt(raw,credential),expectedVersion);
  db.update("INSERT INTO operation(id,app_id,actor_id,kind,credential_id,previous_credential_id,idempotency_key,request_digest,handover_seconds,execution_phase) VALUES(?,?,?,'KEY_CHANGE',?,?,?,?,?,'INSTALL')",op,app,user,credential,locked.get("current_credential_id"),idem,digest,handover);
  db.update("UPDATE application SET status='ROTATING_KEY',version=version+1 WHERE id=?",app);audit(user,"credential.reserve",app);return operation(user,op);
 }
 private void audit(String user,String action,String id){db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,?,?)",KeyVault.id("audit"),user,action,id);}
}
