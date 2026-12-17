package com.ciic.platform;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class CredentialReads {
    private final JdbcTemplate db;
    private final ResourceAccess access;
    private final KeyVault vault;
    CredentialReads(JdbcTemplate db,ResourceAccess access,KeyVault vault){this.db=db;this.access=access;this.vault=vault;}
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> issue(String actor,String app){
        access.requireView(actor,app);
        var rows=db.queryForList("SELECT c.id FROM application a JOIN credential c ON c.id=a.current_credential_id AND c.app_id=a.id WHERE a.id=? AND a.status IN ('ACTIVE','ROTATING_KEY') AND c.state='ACTIVE'",app);
        if(rows.isEmpty())throw new ApiException(409,"NO_ACTIVE_CREDENTIAL","没有已验证生效的Key");
        String receipt=KeyVault.id("receipt");
        db.update("INSERT INTO credential_receipt(id,app_id,credential_id,recipient_id,expires_at) VALUES(?,?,?,?,TIMESTAMPADD(MINUTE,5,CURRENT_TIMESTAMP(6)))",receipt,app,rows.getFirst().get("id"),actor);
        audit(actor,"credential.receipt.issue",app);
        return Map.of("receiptId",receipt,"expiresInSeconds",300);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> consume(String actor,String receipt){
        var rows=db.queryForList("SELECT * FROM credential_receipt WHERE id=? AND recipient_id=? FOR UPDATE",receipt,actor);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","取回票据不存在");
        var r=rows.getFirst();String app=(String)r.get("app_id");
        access.requireView(actor,app);
        if(r.get("consumed_at")!=null)throw new ApiException(409,"RECEIPT_CONSUMED","票据已经使用");
        if(!((Timestamp)r.get("expires_at")).toInstant().isAfter(Instant.now()))throw new ApiException(410,"RECEIPT_EXPIRED","票据已过期");
        var credentials=db.queryForList("SELECT c.encrypted_value FROM application a JOIN credential c ON c.id=a.current_credential_id AND c.app_id=a.id WHERE a.id=? AND a.status IN ('ACTIVE','ROTATING_KEY') AND c.state='ACTIVE' AND c.id=?",app,r.get("credential_id"));
        if(credentials.isEmpty())throw new ApiException(409,"CREDENTIAL_CHANGED","Key已变更或撤销");
        String raw=vault.decrypt((String)credentials.getFirst().get("encrypted_value"),(String)r.get("credential_id"));
        db.update("UPDATE credential_receipt SET consumed_at=CURRENT_TIMESTAMP(6) WHERE id=?",receipt);
        audit(actor,"credential.read",app);
        return Map.of("applicationId",app,"key",raw);
    }
    private void audit(String actor,String action,String app){db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,?,?)",KeyVault.id("audit"),actor,action,app);}
}
