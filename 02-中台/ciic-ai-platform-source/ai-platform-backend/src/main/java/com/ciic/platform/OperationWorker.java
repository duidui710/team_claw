package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Persistent handover orchestration. Native I/O stays outside database transactions. */
@Component
public class OperationWorker {
 private final JdbcTemplate db;private final NativeCredentialGateway gateway;private final KeyVault vault;private final TransactionTemplate tx;
 OperationWorker(JdbcTemplate db,NativeCredentialGateway gateway,KeyVault vault,PlatformTransactionManager manager){this.db=db;this.gateway=gateway;this.vault=vault;tx=new TransactionTemplate(manager);}
 @Scheduled(fixedDelay=5000) public void tick(){
  db.update("UPDATE operation SET state='RETRY_WAIT',error_code='LEASE_EXPIRED',lease_token=NULL,lease_until=NULL,next_run_at=CURRENT_TIMESTAMP(6),version=version+1 WHERE state='PLANNING' AND lease_until<CURRENT_TIMESTAMP(6)");
  if(!gateway.enabled()){
   db.update("UPDATE operation SET state='RETRY_WAIT',error_code='GATEWAY_VERIFICATION_UNAVAILABLE',next_run_at=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)),version=version+1 WHERE kind='KEY_CHANGE' AND state IN ('ACCEPTED','RETRY_WAIT') AND next_run_at<=CURRENT_TIMESTAMP(6)");return;
  }
  Set<String> scope=gateway.applications();String placeholders=String.join(",",Collections.nCopies(scope.size(),"?"));
  if(!gateway.automaticApplications()&&scope.isEmpty())return;
  var jobs=gateway.automaticApplications()?db.queryForList("SELECT o.id FROM operation o JOIN application a ON a.id=o.app_id WHERE o.kind='KEY_CHANGE' AND o.state IN ('ACCEPTED','RETRY_WAIT') AND o.next_run_at<=CURRENT_TIMESTAMP(6) AND a.status IN ('ACTIVE','ROTATING_KEY') ORDER BY o.created_at,o.id LIMIT 10"):db.queryForList("SELECT id FROM operation WHERE kind='KEY_CHANGE' AND state IN ('ACCEPTED','RETRY_WAIT') AND next_run_at<=CURRENT_TIMESTAMP(6) AND app_id IN ("+placeholders+") ORDER BY created_at LIMIT 10",scope.toArray());
  for(var job:jobs){String id=(String)job.get("id"),token=KeyVault.id("lease");
   int claimed=db.update("UPDATE operation SET state='PLANNING',lease_token=?,lease_until=TIMESTAMPADD(SECOND,60,CURRENT_TIMESTAMP(6)),version=version+1 WHERE id=? AND state IN ('ACCEPTED','RETRY_WAIT') AND next_run_at<=CURRENT_TIMESTAMP(6)",token,id);if(claimed==0)continue;
   try(var writer=new NativeMutationLease(db,tx).acquire(id)){execute(id,token);writer.renew();}catch(ApiException e){retry(id,token,e.code);}catch(Exception e){retry(id,token,"CREDENTIAL_EXECUTION_UNAVAILABLE");}
  }
 }
 private void execute(String id,String token){
  var row=db.queryForMap("SELECT o.app_id,o.credential_id,o.previous_credential_id,o.execution_phase,o.retire_at,c.encrypted_value,c.state AS credential_state,p.encrypted_value AS previous_value,p.state AS previous_state FROM operation o JOIN credential c ON c.id=o.credential_id AND c.app_id=o.app_id LEFT JOIN credential p ON p.id=o.previous_credential_id AND p.app_id=o.app_id WHERE o.id=? AND o.lease_token=?",id,token);
  String app=(String)row.get("app_id"),credential=(String)row.get("credential_id"),previous=(String)row.get("previous_credential_id"),phase=(String)row.get("execution_phase");
  if("HANDOVER".equals(phase)){
   int changed=db.update("UPDATE operation SET execution_phase='RETIRE',version=version+1 WHERE id=? AND lease_token=? AND retire_at<=CURRENT_TIMESTAMP(6)",id,token);if(changed==0){retry(id,token,"HANDOVER_NOT_EXPIRED");return;}phase="RETIRE";
  }
  boolean installing="INSTALL".equals(phase);
  if(!installing&&!"RETIRE".equals(phase))throw new ApiException(503,"INVALID_EXECUTION_PHASE","凭据操作阶段不正确");
  if(!Objects.equals(row.get("credential_state"),installing?"CANDIDATE":"ACTIVE"))throw new ApiException(503,"CREDENTIAL_STATE_CONFLICT","凭据操作状态不一致");
  var before=db.queryForMap("SELECT status,current_credential_id FROM application WHERE id=?",app);
  if(!"ROTATING_KEY".equals(before.get("status"))||!Objects.equals(before.get("current_credential_id"),installing?previous:credential))throw new ApiException(503,"APPLICATION_STATE_CONFLICT","应用操作状态不一致");
  if(previous!=null&&!Objects.equals(row.get("previous_state"),installing?"ACTIVE":"RETIRING"))throw new ApiException(503,"PREVIOUS_CREDENTIAL_STATE_CONFLICT","旧凭据状态不一致");
  String raw=vault.decrypt((String)row.get("encrypted_value"),credential);
  String old=row.get("previous_value")==null?null:vault.decrypt((String)row.get("previous_value"),previous);
  if(!gateway.reconcileAndVerify(app,raw,old,installing&&previous!=null)){retry(id,token,"WAITING_FOR_NATIVE_CONVERGENCE");return;}
  tx.executeWithoutResult(status->{
   var leases=db.queryForList("SELECT id FROM operation WHERE id=? AND state='PLANNING' AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6) FOR UPDATE",id,token);if(leases.isEmpty())return;
   var application=db.queryForMap("SELECT status,current_credential_id FROM application WHERE id=? FOR UPDATE",app);
   if(!"ROTATING_KEY".equals(application.get("status"))||!Objects.equals(application.get("current_credential_id"),installing?previous:credential))throw new ApiException(503,"APPLICATION_STATE_CONFLICT","应用操作状态不一致");
   if(installing){
    if(db.update("UPDATE credential SET state='ACTIVE' WHERE id=? AND app_id=? AND state='CANDIDATE'",credential,app)!=1)throw new ApiException(503,"CANDIDATE_STATE_CONFLICT","候选凭据已变化");
    db.update("UPDATE application SET current_credential_id=?,version=version+1 WHERE id=?",credential,app);
    db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) SELECT ?,actor_id,'credential.activated',app_id FROM operation WHERE id=?",KeyVault.id("audit"),id);
    if(previous!=null){
     db.update("UPDATE credential SET state='RETIRING' WHERE id=? AND app_id=?",previous,app);
     db.update("UPDATE operation SET execution_phase='HANDOVER',retire_at=TIMESTAMPADD(SECOND,handover_seconds,CURRENT_TIMESTAMP(6)),next_run_at=TIMESTAMPADD(SECOND,handover_seconds,CURRENT_TIMESTAMP(6)),state='RETRY_WAIT',error_code=NULL,lease_token=NULL,lease_until=NULL,version=version+1 WHERE id=? AND lease_token=?",id,token);return;
    }
   }else{
    db.update("UPDATE credential SET state='REVOKED' WHERE id=? AND app_id=?",previous,app);
    db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) SELECT ?,actor_id,'credential.retired',app_id FROM operation WHERE id=?",KeyVault.id("audit"),id);
   }
   db.update("UPDATE application SET status='ACTIVE',version=version+1 WHERE id=?",app);
   db.update("UPDATE operation SET execution_phase='DONE',state='SUCCEEDED',error_code=NULL,lease_token=NULL,lease_until=NULL,version=version+1 WHERE id=? AND lease_token=?",id,token);
  });
 }
 private void retry(String id,String token,String code){db.update("UPDATE operation SET state='RETRY_WAIT',error_code=?,next_run_at=TIMESTAMPADD(SECOND,5,CURRENT_TIMESTAMP(6)),lease_token=NULL,lease_until=NULL,version=version+1 WHERE id=? AND state='PLANNING' AND lease_token=?",code,id,token);}
}
