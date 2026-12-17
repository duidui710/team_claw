package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ciic.platform.CapabilityModels.*;

/** Transfers management ownership, preserving capability and upstream identities. */
@Service
public final class CapabilityTransfer {
 private final JdbcTemplate db;private final CapabilityCatalog catalog;private final TransactionTemplate tx;
 CapabilityTransfer(JdbcTemplate db,CapabilityCatalog catalog,PlatformTransactionManager manager){
  this.db=db;this.catalog=catalog;tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
 }
 public Map<String,Object> transfer(String actor,String cap,String target,long version,String idem,Boolean acknowledged){
  if(target==null||!target.matches("[A-Za-z][A-Za-z0-9_-]{0,63}")||!Boolean.TRUE.equals(acknowledged))throw new ApiException(422,"INVALID_TRANSFER","必须指定新负责人并确认影响");
  if(idem==null||!idem.matches("[A-Za-z0-9._:-]{1,128}"))throw new ApiException(422,"INVALID_IDEMPOTENCY_KEY","必须提供有效幂等标识");
  String digest=catalog.vault.fingerprint("capability-transfer-v1:"+target+":"+version);
  return tx.execute(s->{
   catalog.active(actor);
   var rows=db.queryForList("SELECT * FROM capability WHERE id=? FOR UPDATE",cap);
   if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","能力不存在");
   var previous=db.queryForList("SELECT * FROM capability_transfer WHERE capability_id=? AND actor_id=? AND idempotency_key=?",cap,actor,idem);
   if(!previous.isEmpty()){
    if(!digest.equals(previous.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","相同幂等标识对应不同移交请求");
    return receipt(previous.getFirst());
   }
   var current=catalog.owned(actor,cap,false);catalog.requireRevisionManaged(cap);catalog.expected(current,version);catalog.idle(current);
   if(target.equals(current.get("owner_id")))throw new ApiException(422,"SAME_OWNER","目标已经是当前负责人");
   var users=db.queryForList("SELECT id,status FROM platform_user WHERE id=? FOR UPDATE",target);
   if(users.isEmpty()||!"ACTIVE".equals(users.getFirst().get("status")))throw new ApiException(422,"UNKNOWN_USER","目标用户不存在或已停用");
   var upstreams=new TreeSet<String>();
   for(var r:db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",cap))for(var i:decode((String)r.get("snapshot_json")).interfaces())upstreams.addAll(upstreamIds(i));
   for(String upstream:upstreams){
    if(db.queryForObject("SELECT COUNT(*) FROM upstream WHERE id=?",Integer.class,upstream)!=1)throw new ApiException(409,"UPSTREAM_MISSING","已有修订引用的上游不存在");
    db.update("INSERT INTO capability_upstream_permission(capability_id,upstream_id) VALUES(?,?) ON DUPLICATE KEY UPDATE upstream_id=VALUES(upstream_id)",cap,upstream);
   }
   String transfer=KeyVault.id("transfer");long next=version+1;
   db.update("INSERT INTO capability_transfer(id,capability_id,actor_id,idempotency_key,request_digest,previous_owner_id,new_owner_id,result_version) VALUES(?,?,?,?,?,?,?,?)",transfer,cap,actor,idem,digest,current.get("owner_id"),target,next);
   db.update("UPDATE capability SET owner_id=?,version=? WHERE id=?",target,next,cap);
   catalog.audit(actor,"capability.transfer",cap);
   return receipt(db.queryForMap("SELECT * FROM capability_transfer WHERE id=?",transfer));
  });
 }
 private Map<String,Object> receipt(Map<String,Object> r){return Map.of("transferId",r.get("id"),"capabilityId",r.get("capability_id"),"previousOwnerId",r.get("previous_owner_id"),"newOwnerId",r.get("new_owner_id"),"version",r.get("result_version"),"status","APPLIED");}
}
