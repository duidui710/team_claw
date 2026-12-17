package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Single-resource candidate application; never advances a capability's published pointer. */
@Service
public final class CapturePlanExecution {
    private final CapturePlanStore store;private final NativeCaptureConfiguration nativeConfig;
    private final JdbcTemplate db;private final TransactionTemplate tx;
    private final JsonMapper json=JsonMapper.builder().build();
    CapturePlanExecution(CapturePlanStore store,NativeCaptureConfiguration nativeConfig,JdbcTemplate db,PlatformTransactionManager manager){this.store=store;this.nativeConfig=nativeConfig;this.db=db;tx=new TransactionTemplate(manager);}
    public Map<String,Object> preflight(String revision,long version) {
        var observation=nativeConfig.read();store.observe(revision,version,observation.digest());return store.get(revision);
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> apply(String actor,String revision,long version) {
        if(!nativeConfig.enabled())throw new ApiException(503,"CAPTURE_ADAPTER_UNAVAILABLE","原生采集适配器未启用");
        var frozen=store.get(revision);var observed=nativeConfig.read();
        var row=db.queryForMap("SELECT state,version,baseline_digest,desired_spec_digest,desired_spec_json,native_uid FROM capture_plan_operation WHERE revision_id=?",revision);
        if(((Number)row.get("version")).longValue()!=version)throw new ApiException(409,"VERSION_CONFLICT","操作版本已变化");
        if("NATIVE_APPLIED".equals(row.get("state"))) {
            if(nativeConfig.matches(observed,(String)row.get("native_uid"),(String)row.get("desired_spec_digest")))return frozen;
            drift(revision,version);throw new ApiException(409,"NATIVE_CONFIGURATION_DRIFT","已应用配置被修改");
        }
        boolean recovering="APPLYING".equals(row.get("state"));
        if(!recovering&&!"BASELINE_VERIFIED".equals(row.get("state")))throw new ApiException(409,"PREFLIGHT_REQUIRED","需先通过受信基线预检查");
        Map<String,Object> desired=recovering?json.readValue((String)row.get("desired_spec_json"),Map.class):nativeConfig.desired(observed,(CapturePlans.Plan)frozen.get("plan"),revision);
        String digest=nativeConfig.digest(desired);
        if(recovering&&!observed.uid().equals(row.get("native_uid"))) {
            drift(revision,version);throw new ApiException(409,"NATIVE_CONFIGURATION_DRIFT","原生资源已被重建");
        }
        // If the previous process exited after native commit, recognize its frozen intent first.
        if(!recovering || !digest.equals(nativeConfig.digest(observed.spec()))) {
            if(!observed.digest().equals(row.get("baseline_digest"))) {
                drift(revision,version);throw new ApiException(409,"NATIVE_CONFIGURATION_DRIFT","基线已变化，禁止覆盖");
            }
            if(!recovering){
                int claimed=db.update("UPDATE capture_plan_operation SET state='APPLYING',desired_spec_json=?,desired_spec_digest=?,native_uid=?,version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE revision_id=? AND version=? AND state='BASELINE_VERIFIED'",json.writeValueAsString(desired),digest,observed.uid(),revision,version);
                if(claimed!=1)throw new ApiException(409,"VERSION_CONFLICT","操作已由其他执行者推进");version++;
            }
            nativeConfig.replace(observed,desired);
        }
        var after=nativeConfig.read();
        if(!after.uid().equals(observed.uid())){drift(revision,version);throw new ApiException(409,"NATIVE_CONFIGURATION_DRIFT","原生资源已被重建");}
        if(!nativeConfig.matches(after,observed.uid(),digest))throw new ApiException(503,"WAITING_FOR_NATIVE_CONVERGENCE","原生配置回读不一致");
        final long expected=version;
        tx.executeWithoutResult(status->{
            int changed=db.update("UPDATE capture_plan_operation SET state='NATIVE_APPLIED',observed_digest=?,error_code=NULL,version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE revision_id=? AND version=? AND state='APPLYING'",after.digest(),revision,expected);
            if(changed!=1)throw new ApiException(409,"VERSION_CONFLICT","旧执行者不能提交结果");
            db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,?,?)",KeyVault.id("audit"),actor,"capture.native.applied",revision);
        });
        return store.get(revision);
    }
    private void drift(String revision,long version) {
        if(db.update("UPDATE capture_plan_operation SET state='DRIFT',error_code='NATIVE_CONFIGURATION_DRIFT',version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE revision_id=? AND version=?",revision,version)!=1)
            throw new ApiException(409,"VERSION_CONFLICT","操作版本已变化");
    }
}
