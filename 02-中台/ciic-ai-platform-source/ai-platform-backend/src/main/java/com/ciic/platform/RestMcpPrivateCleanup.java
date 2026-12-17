package com.ciic.platform;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static com.ciic.platform.CapabilityModels.encode;
import static com.ciic.platform.RestMcpStableEntry.invalid;

/** One-shot conditional deletes bound to exact recorded ownership, never to names alone. */
final class RestMcpPrivateCleanup {
    private static final String PREFIX="rest-mcp-private-cleanup:";
    private final CapabilityNativeAdapter n;

    RestMcpPrivateCleanup(CapabilityNativeAdapter n) { this.n=n; }

    record Target(String path,String digest,RestMcpStableNativeObjects.Identity identity,
                  Supplier<Map<String,Object>> read,Consumer<RestMcpStableNativeObjects.Identity> delete) {
        String key(){return PREFIX+path.substring(path.lastIndexOf('/')+1);}
    }

    static Target member(CapabilityNativeAdapter n,String id,String cap,String key,String path) {
        var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=? AND shared_resource=FALSE",id,key);
        if(rows.size()!=1)throw invalid();
        var row=rows.getFirst();
        var context=id+":"+key;
        // Protected member creation goes through step(), which encrypts even an absent baseline as JSON null.
        if(!"APPLIED".equals(row.get("state")) || !path.equals(row.get("resource_path")) || row.get("resource_uid")!=null
            || !n.digest(null).equals(row.get("baseline_digest")) || !(row.get("encrypted_baseline") instanceof String baseline)
            || !"null".equals(n.catalog.vault.decrypt(baseline,context)))throw invalid();
        var saved=n.json.readValue(n.catalog.vault.decrypt((String)row.get("encrypted_target"),context),Map.class);
        if(!n.digest(saved).equals(row.get("desired_digest")))throw invalid();
        n.connection.restMcpStagePath(key,path,"POST",encode(saved),cap);
        var receipt=new RestMcpStableNativeObjects.Identity((String)row.get("applied_uid"),(String)row.get("rest_mcp_stage_create_version"));
        return new Target(path,(String)row.get("desired_digest"),receipt,
            ()->n.restMcpStageRequest(key,path,"GET",null,cap),
            expected->n.restMcpStageRequest(key,path,"DELETE",deleteOptions(expected),cap));
    }

    void check(String job,Target target,Runnable lease) {
        lease.run();
        var journal=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job,target.key());
        var live=target.read().get();
        if(!journal.isEmpty()) {
            var row=journal.getFirst();
            if(!matches(row,target) || live!=null)throw invalid();
        } else if(!liveMatches(target,live))throw invalid();
        lease.run();
    }

    private boolean liveMatches(Target target,Map<String,Object> live) {
        if(live==null || !target.digest().equals(n.digest(live)))return false;
        var meta=GatewayInventory.map(live.get("metadata"));
        return target.identity().uid().equals(meta.get("uid")) && target.identity().version().equals(meta.get("resourceVersion"))
            && meta.get("deletionTimestamp")==null;
    }

    void remove(String job,List<Target> targets,Runnable lease) {
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Native cleanup inside SQL transaction");
        if(targets.stream().map(Target::key).distinct().count()!=targets.size())throw invalid();
        targets.forEach(target->check(job,target,lease)); // Don't start dismantling a batch whose ownership is uncertain.
        for(var target:targets) {
            lease.run();
            var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job,target.key());
            if(rows.isEmpty()) {
                if(!liveMatches(target,target.read().get()))throw invalid();
                var receipt=target.identity();
                if(n.catalog.db.update("""
                    INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,baseline_digest,
                      desired_digest,encrypted_target,rest_mcp_stable_base_version,state)
                    VALUES(?,?,?,FALSE,?,?,?,?,?,'STABLE_WITHDRAWING')
                    """,job,target.key(),target.path(),receipt.uid(),target.digest(),n.digest(null),
                    n.catalog.vault.encrypt(encode(null),job+":"+target.key()),receipt.version())!=1)throw invalid();
                lease.run();
                target.delete().accept(receipt);
            } else if(!matches(rows.getFirst(),target))throw invalid();
            check(job,target,lease); // A lost result is resolved only by observing absence on a later claim.
            n.catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state='STABLE_WITHDRAWING'",job,target.key());
        }
    }

    static Map<String,Object> deleteOptions(RestMcpStableNativeObjects.Identity receipt) {
        return Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid",receipt.uid(),"resourceVersion",receipt.version()));
    }

    private boolean matches(Map<String,Object> row,Target target) {
        return target.path().equals(row.get("resource_path")) && target.digest().equals(row.get("baseline_digest"))
            && target.identity().uid().equals(row.get("resource_uid")) && target.identity().version().equals(row.get("rest_mcp_stable_base_version"))
            && n.digest(null).equals(row.get("desired_digest")) && Objects.equals(n.catalog.vault.decrypt((String)row.get("encrypted_target"),
                row.get("job_id")+":"+target.key()),"null")
            && ("STABLE_WITHDRAWING".equals(row.get("state")) || "COMPENSATED".equals(row.get("state")));
    }
}
