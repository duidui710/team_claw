package com.ciic.platform;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
/** Only management writers coordinate here; gateway requests never read this table. */
final class NativeMutationLease {
 final JdbcTemplate db;final TransactionTemplate tx;
 NativeMutationLease(JdbcTemplate db,TransactionTemplate tx){this.db=db;this.tx=tx;}
 ApiException busy(){return new ApiException(503,"NATIVE_WRITER_BUSY","共享网关配置正在更新，后台将重试");}
 Handle acquire(String owner){String token=KeyVault.id("writer");tx.executeWithoutResult(s->{
  db.queryForMap("SELECT id FROM native_mutation_lease WHERE id=1 FOR UPDATE");
  var pending=db.queryForList("SELECT j.id FROM capability_job j WHERE j.state IN ('ACCEPTED','RETRY_WAIT','EXECUTING','ROLLBACK_REQUESTED','ROLLING_BACK','BLOCKED') AND EXISTS(SELECT 1 FROM capability_native_step n WHERE n.job_id=j.id AND n.state<>'COMPENSATED') ORDER BY j.created_at,j.id LIMIT 1");
  if(!pending.isEmpty()&&!owner.equals(pending.getFirst().get("id")))throw busy();
  if(db.update("UPDATE native_mutation_lease SET owner_id=?,lease_token=?,lease_until=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)) WHERE id=1 AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP(6))",owner,token)!=1)throw busy();
 });return new Handle(owner,token);}
 final class Handle implements AutoCloseable {final String owner,token;Handle(String owner,String token){this.owner=owner;this.token=token;}
  boolean uses(JdbcTemplate other){return db.getDataSource()==other.getDataSource();}
  void renew(){if(db.update("UPDATE native_mutation_lease SET lease_until=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)) WHERE id=1 AND owner_id=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)",owner,token)!=1)throw new ApiException(503,"NATIVE_WRITER_LEASE_LOST","共享配置执行权已变化");}
  void requireCurrent(String expectedOwner,boolean lock){
   if(!owner.equals(expectedOwner)||db.queryForList("""
     SELECT id FROM native_mutation_lease WHERE id=1 AND BINARY owner_id=BINARY ? AND BINARY lease_token=BINARY ?
        AND lease_until>CURRENT_TIMESTAMP(6)
     """+(lock?" FOR UPDATE":""),Integer.class,owner,token).size()!=1)
    throw new ApiException(503,"NATIVE_WRITER_LEASE_LOST","共享配置执行权已变化");
  }
  public void close(){db.update("UPDATE native_mutation_lease SET owner_id=NULL,lease_token=NULL,lease_until=NULL WHERE id=1 AND owner_id=? AND lease_token=?",owner,token);}
 }
}
