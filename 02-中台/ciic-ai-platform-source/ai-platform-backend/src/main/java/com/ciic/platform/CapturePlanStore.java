package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Frozen management snapshots and preflight facts, never a claim of gateway publication. */
@Service
public final class CapturePlanStore {
    private final JdbcTemplate db;
    private final CapturePlans plans;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    CapturePlanStore(JdbcTemplate db, CapturePlans plans, PlatformTransactionManager manager) {
        this.db=db; this.plans=plans; tx=new TransactionTemplate(manager);
    }

    public Map<String,Object> freeze(String actor, String idem, List<CapturePlans.Binding> declarations) {
        if (idem==null || !idem.matches("[A-Za-z0-9._:-]{1,128}"))
            throw new ApiException(422,"INVALID_IDEMPOTENCY_KEY","必须提供1至128位有效幂等标识");
        var plan=plans.preview(declarations);
        return tx.execute(status -> {
            // Same actor serializes only management snapshot creation; no native I/O under lock.
            var users=db.queryForList("SELECT id FROM platform_user WHERE id=? AND status='ACTIVE' AND role='PLATFORM_ADMIN' FOR UPDATE",actor);
            if(users.isEmpty()) throw new ApiException(403,"FORBIDDEN","需要平台运维权限");
            var previous=db.queryForList("SELECT id,configuration_digest FROM capture_plan_revision WHERE actor_id=? AND idempotency_key=?",actor,idem);
            if(!previous.isEmpty()) {
                if(!plan.configurationDigest().equals(previous.getFirst().get("configuration_digest")))
                    throw new ApiException(409,"IDEMPOTENCY_CONFLICT","相同幂等标识对应不同计划");
                return get((String)previous.getFirst().get("id"));
            }
            String id=KeyVault.id("revision"), operation=KeyVault.id("captureop");
            db.update("INSERT INTO capture_plan_revision(id,actor_id,idempotency_key,configuration_digest,snapshot_json) VALUES(?,?,?,?,?)",
                id,actor,idem,plan.configurationDigest(),json.writeValueAsString(plan));
            db.update("INSERT INTO capture_plan_operation(id,revision_id) VALUES(?,?)",operation,id);
            db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,?,?)",KeyVault.id("audit"),actor,"capture.plan.freeze",id);
            return get(id);
        });
    }

    public Map<String,Object> get(String id) {
        var rows=db.queryForList("SELECT r.id,r.configuration_digest,r.snapshot_json,o.id AS operation_id,o.state,o.version,o.baseline_digest,o.observed_digest,o.error_code FROM capture_plan_revision r JOIN capture_plan_operation o ON o.revision_id=r.id WHERE r.id=?",id);
        if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","配置快照不存在");
        var r=rows.getFirst(); var view=new LinkedHashMap<String,Object>();
        view.put("revisionId",r.get("id")); view.put("operationId",r.get("operation_id"));
        view.put("configurationDigest",r.get("configuration_digest"));
        view.put("plan",json.readValue((String)r.get("snapshot_json"),CapturePlans.Plan.class));
        view.put("state",r.get("state")); view.put("version",r.get("version"));
        view.put("baselineDigest",r.get("baseline_digest"));view.put("observedDigest",r.get("observed_digest"));
        view.put("errorCode",r.get("error_code"));view.put("publicationState","NOT_PUBLISHED");
        return view;
    }

    /** Adapter-only entry point. A browser cannot submit native observations or mark success. */
    void observe(String id, long expectedVersion, String observedDigest) {
        if(observedDigest!=null && !observedDigest.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid observation digest");
        tx.executeWithoutResult(status -> {
            var rows=db.queryForList("SELECT id,state,version,baseline_digest FROM capture_plan_operation WHERE revision_id=? FOR UPDATE",id);
            if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","配置操作不存在");
            var row=rows.getFirst();
            if(((Number)row.get("version")).longValue()!=expectedVersion)
                throw new ApiException(409,"VERSION_CONFLICT","操作已由其他执行者推进");
            if("DRIFT".equals(row.get("state"))) throw new ApiException(409,"DRIFT_REQUIRES_REVIEW","配置漂移需要复核，禁止自动覆盖");
            if(!Set.of("WAITING_FOR_ADAPTER","BASELINE_VERIFIED").contains((String)row.get("state")))
                throw new ApiException(409,"OPERATION_IN_PROGRESS","原生更新已经开始，不能重置预检查");
            String baseline=(String)row.get("baseline_digest");
            String state=observedDigest==null?"WAITING_FOR_ADAPTER":baseline!=null&&!baseline.equals(observedDigest)?"DRIFT":"BASELINE_VERIFIED";
            String error=observedDigest==null?"NATIVE_OBSERVATION_UNAVAILABLE":"DRIFT".equals(state)?"NATIVE_CONFIGURATION_DRIFT":null;
            db.update("UPDATE capture_plan_operation SET state=?,baseline_digest=COALESCE(baseline_digest,?),observed_digest=?,error_code=?,version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",state,observedDigest,observedDigest,error,row.get("id"));
        });
    }
}
