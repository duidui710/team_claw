package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Changes management ownership without changing application or gateway identity. */
@Service
public final class ApplicationTransfer {
 private final JdbcTemplate db;private final ResourceAccess access;private final KeyVault vault;private final TransactionTemplate tx;
 ApplicationTransfer(JdbcTemplate db,ResourceAccess access,KeyVault vault,PlatformTransactionManager manager){
  this.db=db;this.access=access;this.vault=vault;tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
 }
 public Map<String,Object> transfer(String actor,String app,String target,long version,String idem,Boolean acknowledged){
  if(target==null||!target.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")||!Boolean.TRUE.equals(acknowledged))throw new ApiException(422,"INVALID_TRANSFER","必须指定新负责人并确认影响");
  if(idem==null||idem.isBlank()||idem.length()>128)throw new ApiException(422,"INVALID_IDEMPOTENCY_KEY","必须提供有效幂等标识");
  String digest=vault.fingerprint("application-transfer-v1:"+target+":"+version);
  return tx.execute(s->{
   var rows=db.queryForList("SELECT owner_id,status,version FROM application WHERE id=? FOR UPDATE",app);
   if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","应用不存在");
   if(db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE'",Integer.class,actor)==0)throw new ApiException(403,"FORBIDDEN","用户已停用");
   var previous=db.queryForList("SELECT * FROM application_transfer WHERE app_id=? AND actor_id=? AND idempotency_key=?",app,actor,idem);
   if(!previous.isEmpty()){
    if(!digest.equals(previous.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","相同幂等标识对应不同移交请求");
    // Only the original actor gets the immutable acknowledgement; this grants no current resource access.
    return receipt(previous.getFirst());
   }
   access.requireMemberManagement(actor,app);var current=rows.getFirst();
   if(((Number)current.get("version")).longValue()!=version)throw new ApiException(409,"VERSION_CONFLICT","应用版本已变化");
   if(!"ACTIVE".equals(current.get("status")))throw new ApiException(409,"OPERATION_IN_PROGRESS","应用已有操作未完成");
   if(target.equals(current.get("owner_id")))throw new ApiException(422,"SAME_OWNER","目标已经是当前负责人");
   var users=db.queryForList("SELECT id,status FROM platform_user WHERE id=? FOR UPDATE",target);
   if(users.isEmpty()||!"ACTIVE".equals(users.getFirst().get("status")))throw new ApiException(422,"UNKNOWN_USER","目标用户不存在或已停用");
   String transfer=KeyVault.id("transfer");long next=version+1;
   db.update("INSERT INTO application_transfer(id,app_id,actor_id,idempotency_key,request_digest,previous_owner_id,new_owner_id,result_version) VALUES(?,?,?,?,?,?,?,?)",transfer,app,actor,idem,digest,current.get("owner_id"),target,next);
   db.update("DELETE FROM application_member WHERE app_id=? AND user_id IN (?,?)",app,target,current.get("owner_id"));
   db.update("UPDATE application SET owner_id=?,version=? WHERE id=?",target,next,app);
   db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,'application.transfer',?)",KeyVault.id("audit"),actor,app);
   return receipt(db.queryForMap("SELECT * FROM application_transfer WHERE id=?",transfer));
  });
 }
 private Map<String,Object> receipt(Map<String,Object> r){return Map.of("transferId",r.get("id"),"applicationId",r.get("app_id"),"previousOwnerId",r.get("previous_owner_id"),"newOwnerId",r.get("new_owner_id"),"version",r.get("result_version"),"status","APPLIED");}
}
