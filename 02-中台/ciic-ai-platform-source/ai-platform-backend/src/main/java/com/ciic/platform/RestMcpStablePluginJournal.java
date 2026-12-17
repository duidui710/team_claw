package com.ciic.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.CapabilityModels.encode;

/** Moves only this release's two existing private plugins to their disabled stable-entry projection. */
final class RestMcpStablePluginJournal {
    static final String PREFIX="rest-mcp-stable-plugin:";
    static final String ENABLE_PREFIX="rest-mcp-stable-enable:";
    private final CapabilityNativeAdapter n;
    RestMcpStablePluginJournal(CapabilityNativeAdapter n) { this.n=n; }

    RestMcpAggregateStage.ResourceReceipt promote(Map<String,Object> job, RestMcpAggregateStage.StablePreparation checked,
                                                  boolean router, NativeMutationLease.Handle writer, Runnable renew) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Native stable plugin write inside SQL transaction");
        String id=(String)job.get("id"), cap=(String)job.get("capability_id");
        Runnable lease=() -> { renew.run(); requireClaim(job,writer); };
        lease.run();
        if (checked==null || checked.projection()==null) throw conflict();
        var mount=checked.projection();
        var matches=checked.preparation().resources().stream().filter(r -> router ? RestMcpAggregateStage.routerName(r.name())
            : RestMcpAggregateStage.formatterName(r.name())).toList();
        if(matches.size()!=1) throw conflict();
        var predecessor=matches.getFirst();
        String name=predecessor.name(), path=n.wasm+name, parent=RestMcpAggregateStage.protectedStep(name), key=PREFIX+name;
        var source=row(id,parent);
        if(source==null || !"APPLIED".equals(source.get("state")) || !path.equals(source.get("resource_path"))
            || !predecessor.uid().equals(source.get("applied_uid")) || !predecessor.version().equals(source.get("rest_mcp_stage_create_version")))
            throw conflict();
        var record=row(id,key);
        var oldDigest=(String)source.get("desired_digest");
        Map<String,Object> target;
        if(record==null) {
            var before=read(parent,path,cap);
            if(!predecessor.equals(identity(before, name,cap)) || !oldDigest.equals(n.digest(before))) throw conflict();
            target=target(before,checked.preparation().entry(),mount,router);
            lease.run();
            if(n.catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                  baseline_digest,desired_digest,encrypted_baseline,encrypted_target,rest_mcp_stable_base_version)
                VALUES(?,?,?,FALSE,?,?,?,?,?,?)
                """,id,key,path,predecessor.uid(),oldDigest,n.digest(target),seal(before,id,key),seal(target,id,key),predecessor.version())!=1)
                throw conflict();
            record=row(id,key);
        }
        target=recordTarget(id,key,path,cap,predecessor,oldDigest,record,checked.preparation().entry(),mount,router);
        if("PLANNED".equals(record.get("state"))) {
            requireUnsent(record);
            var before=read(parent,path,cap);
            if(!predecessor.equals(identity(before,name,cap)) || !oldDigest.equals(n.digest(before))) throw conflict();
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='STABLE_WRITING' WHERE job_id=? AND step_key=? AND state='PLANNED'",id,key)!=1)
                throw conflict();
            lease.run();
            var applied=n.restMcpStablePluginPut(path,target,cap);
            var receipt=identity(applied,name,cap);
            if(!predecessor.uid().equals(receipt.uid()) || predecessor.version().equals(receipt.version()) || !n.digest(target).equals(n.digest(applied)))
                throw conflict();
            // Preserve the returned version before readback; a subsequent read outage must not repeat the PUT.
            lease.run();
            if(n.catalog.db.update("""
                UPDATE capability_native_step SET state='APPLIED',applied_uid=?,rest_mcp_stable_write_version=?
                 WHERE job_id=? AND step_key=? AND state='STABLE_WRITING' AND rest_mcp_stable_write_version IS NULL
                """,receipt.uid(),receipt.version(),id,key)!=1) throw conflict();
            record=row(id,key);
        }
        var actual=read(parent,path,cap);
        var enabled=router?row(id,ENABLE_PREFIX+name):null;
        if(enabled!=null) {
            // Activation may have succeeded before the worker was interrupted or its observer timed out.
            requirePreparedHead(job,predecessor,oldDigest,checked.preparation().entry(),mount,actual);
            if("APPLIED".equals(enabled.get("state")))return appliedReceipt(appliedReceipt(predecessor,record),enabled);
        }
        var receipt=requireHead(predecessor,record,target,actual,cap);
        lease.run();
        return receipt;
    }

    @FunctionalInterface interface Delivery {
        List<String> verify(String jobId,String publicPath,String formatter,RestMcpStableEntry.Projection projection,
                            boolean enabled,Runnable lease);
    }

    /** Activate only the previously acknowledged router, after the closed entry is delivered on both replicas. */
    List<String> activateRouter(Map<String,Object> job,RestMcpAggregateStage.StablePreparation checked,
                                NativeMutationLease.Handle writer,Runnable renew,Delivery delivery) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Native stable router write inside SQL transaction");
        Runnable lease=() -> { renew.run(); requireClaim(job,writer); };
        lease.run();
        String id=(String)job.get("id"),cap=(String)job.get("capability_id");
        var stable=checked.projection();
        var objects=new RestMcpStableNativeObjects(n.connection,cap,id,checked);
        var entry=new RestMcpStableEntryJournal(n);
        var preparation=checked.preparation();
        var router=preparation.resources().stream().filter(r->RestMcpAggregateStage.routerName(r.name())).findFirst().orElseThrow(RestMcpStablePluginJournal::conflict);
        var formatter=preparation.resources().stream().filter(r->RestMcpAggregateStage.formatterName(r.name())).findFirst().orElseThrow(RestMcpStablePluginJournal::conflict);
        String name=router.name(),path=n.wasm+name,parent=RestMcpAggregateStage.protectedStep(name),key=ENABLE_PREFIX+name;
        var promoted=row(id,PREFIX+name);
        var base=appliedReceipt(router,promoted);
        var desired=enabledTarget(id,cap,router,promoted,preparation.entry(),stable);
        entry.requireClosedReceipts(job,objects,lease);
        requirePromotedFormatter(id,cap,formatter,preparation.entry(),stable);
        var record=row(id,key);
        if(record==null) {
            var before=read(parent,path,cap);
            requireDisabled(base,promoted,before,cap);
            lease.run();
            if(n.catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                  baseline_digest,desired_digest,encrypted_baseline,encrypted_target,rest_mcp_stable_base_version)
                VALUES(?,?,?,FALSE,?,?,?,?,?,?)
                """,id,key,path,base.uid(),n.digest(before),n.digest(desired),seal(before,id,key),seal(desired,id,key),base.version())!=1)
                throw conflict();
            record=row(id,key);
        }
        requireEnableRecord(id,cap,base,promoted,record,desired);
        var publicPath=objects.publicPath();
        Set<String> beforeEpochs=null;
        if("PLANNED".equals(record.get("state"))) {
            requireUnsent(record);
            // The observer also rejects competing batches still selecting this stable entry.
            beforeEpochs=epochs(delivery.verify(id,publicPath,formatter.name(),stable,false,lease));
            entry.requireClosedReceipts(job,objects,lease);
            requirePromotedFormatter(id,cap,formatter,preparation.entry(),stable);
            requireDisabled(base,promoted,read(parent,path,cap),cap);
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='STABLE_WRITING' WHERE job_id=? AND step_key=? AND state='PLANNED'",id,key)!=1)
                throw conflict();
            lease.run();
            var applied=n.restMcpStableRouterEnable(path,desired,cap);
            var receipt=identity(applied,name,cap);
            if(!base.uid().equals(receipt.uid()) || base.version().equals(receipt.version()) || !n.digest(desired).equals(n.digest(applied)))
                throw conflict();
            lease.run();
            // A successful API reply is recorded before either Kubernetes readback or data-plane observation.
            if(n.catalog.db.update("""
                UPDATE capability_native_step SET state='APPLIED',applied_uid=?,rest_mcp_stable_write_version=?
                 WHERE job_id=? AND step_key=? AND state='STABLE_WRITING' AND rest_mcp_stable_write_version IS NULL
                """,receipt.uid(),receipt.version(),id,key)!=1) throw conflict();
            record=row(id,key);
        }
        requireHead(base,record,desired,read(parent,path,cap),cap);
        var delivered=delivery.verify(id,publicPath,formatter.name(),stable,true,lease);
        var afterEpochs=epochs(delivered);
        if(beforeEpochs!=null && !beforeEpochs.equals(afterEpochs))
            throw new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","网关副本在发布期间发生变化，请等待重新确认。");
        entry.requireClosedReceipts(job,objects,lease);
        requirePromotedFormatter(id,cap,formatter,preparation.entry(),stable);
        requireHead(base,record,desired,read(parent,path,cap),cap);
        lease.run();
        return List.copyOf(delivered);
    }

    private static Set<String> epochs(List<String> observed) {
        if(observed==null || observed.size()!=2 || observed.stream().anyMatch(e->e==null||!e.matches("[0-9a-f]{64}"))
            || observed.getFirst().equals(observed.getLast())) throw conflict();
        return Set.copyOf(observed);
    }

    private void requirePromotedFormatter(String id,String cap,RestMcpAggregateStage.ResourceReceipt formatter,
                                          String hidden,RestMcpStableEntry.Projection stable) {
        var name=formatter.name();
        var path=n.wasm+name;
        var parent=RestMcpAggregateStage.protectedStep(name);
        var source=row(id,parent);
        var record=row(id,PREFIX+name);
        if(source==null || !"APPLIED".equals(source.get("state"))) throw conflict();
        var desired=recordTarget(id,PREFIX+name,path,cap,formatter,(String)source.get("desired_digest"),record,hidden,stable,false);
        requireHead(formatter,record,desired,read(parent,path,cap),cap);
    }

    private Map<String,Object> enabledTarget(String id,String cap,RestMcpAggregateStage.ResourceReceipt router,
                                              Map<String,Object> promoted,String hidden,RestMcpStableEntry.Projection stable) {
        var name=router.name();
        var path=n.wasm+name;
        var source=row(id,RestMcpAggregateStage.protectedStep(name));
        if(source==null || !"APPLIED".equals(source.get("state"))) throw conflict();
        var disabled=recordTarget(id,PREFIX+name,path,cap,router,(String)source.get("desired_digest"),promoted,hidden,stable,true);
        var base=appliedReceipt(router,promoted);
        var spec=new LinkedHashMap<>(GatewayInventory.map(disabled.get("spec")));
        var rule=new LinkedHashMap<>(GatewayInventory.map(((List<?>)spec.get("matchRules")).getFirst()));
        rule.put("config",Map.of("enable",true));
        spec.put("matchRules",List.of(Map.copyOf(rule)));
        if(!spec.equals(stable.enabledRouter())) throw conflict();
        var meta=new LinkedHashMap<>(GatewayInventory.map(disabled.get("metadata")));
        meta.put("resourceVersion",base.version());
        var target=new LinkedHashMap<>(disabled);
        target.put("metadata",Map.copyOf(meta));
        target.put("spec",Map.copyOf(spec));
        n.connection.restMcpStableRouterEnablePath(path,encode(target),cap);
        return Map.copyOf(target);
    }

    private void requireDisabled(RestMcpAggregateStage.ResourceReceipt base,Map<String,Object> promoted,
                                 Map<String,Object> live,String cap) {
        if(!base.equals(identity(live,base.name(),cap)) || !n.digest(live).equals(promoted.get("desired_digest"))) throw conflict();
    }

    private void requireEnableRecord(String id,String cap,RestMcpAggregateStage.ResourceReceipt base,Map<String,Object> promoted,
                                     Map<String,Object> record,Map<String,Object> desired) {
        var key=ENABLE_PREFIX+base.name();
        if(record==null || !(n.wasm+base.name()).equals(record.get("resource_path")) || !base.uid().equals(record.get("resource_uid"))
            || !base.version().equals(record.get("rest_mcp_stable_base_version"))
            || !Objects.equals(promoted.get("desired_digest"),record.get("baseline_digest"))
            || !n.digest(desired).equals(record.get("desired_digest")) || !desired.equals(unseal(record,"encrypted_target",id,key))) throw conflict();
        requireDisabled(base,promoted,unseal(record,"encrypted_baseline",id,key),cap);
    }

    /** Revalidate a partially promoted batch without changing its creation identity. */
    void requirePreparedHead(Map<String,Object> job,RestMcpAggregateStage.ResourceReceipt creation,String originalDigest,
                             String hidden,RestMcpStableEntry.Projection stable,Map<String,Object> live) {
        var name=creation.name();
        var id=(String)job.get("id");
        var cap=(String)job.get("capability_id");
        var key=PREFIX+name;
        var record=row(id,key);
        boolean planned=record!=null&&"PLANNED".equals(record.get("state"));
        if(record==null||planned) {
            if(!creation.equals(identity(live,name,cap))||!originalDigest.equals(n.digest(live))) throw conflict();
            if(planned) {
                recordTarget(id,key,n.wasm+name,cap,creation,originalDigest,record,hidden,stable,RestMcpAggregateStage.routerName(name));
                requireUnsent(record);
            }
            return;
        }
        boolean router=RestMcpAggregateStage.routerName(name);
        var target=recordTarget(id,key,n.wasm+name,cap,creation,originalDigest,record,hidden,stable,router);
        var activated=router?row(id,ENABLE_PREFIX+name):null;
        if(activated!=null) {
            var base=appliedReceipt(creation,record);
            var enabledTarget=enabledTarget(id,cap,creation,record,hidden,stable);
            requireEnableRecord(id,cap,base,record,activated,enabledTarget);
            if(!"PLANNED".equals(activated.get("state"))) {
                requireHead(base,activated,enabledTarget,live,cap);
                return;
            }
            requireUnsent(activated);
        }
        requireHead(creation,record,target,live,cap);
    }

    private Map<String,Object> recordTarget(String id,String key,String path,String cap,
        RestMcpAggregateStage.ResourceReceipt creation,String originalDigest,Map<String,Object> record,
        String hidden,RestMcpStableEntry.Projection stable,boolean router) {
        if(record==null || !path.equals(record.get("resource_path")) || !originalDigest.equals(record.get("baseline_digest"))
            || !creation.uid().equals(record.get("resource_uid")) || !creation.version().equals(record.get("rest_mcp_stable_base_version")))
            throw conflict();
        var before=unseal(record,"encrypted_baseline",id,key);
        if(!creation.equals(identity(before,creation.name(),cap)) || !originalDigest.equals(n.digest(before))) throw conflict();
        var target=target(before,hidden,stable,router);
        if(!n.digest(target).equals(record.get("desired_digest")) || !target.equals(unseal(record,"encrypted_target",id,key))) throw conflict();
        return target;
    }

    private static void requireUnsent(Map<String,Object> record) {
        if(record.get("rest_mcp_stable_write_version")!=null || record.get("applied_uid")!=null) throw conflict();
    }

    private RestMcpAggregateStage.ResourceReceipt requireHead(RestMcpAggregateStage.ResourceReceipt creation,
        Map<String,Object> record,Map<String,Object> target,Map<String,Object> actual,String cap) {
        var receipt=appliedReceipt(creation,record);
        if(!receipt.equals(identity(actual,creation.name(),cap)) || !n.digest(target).equals(n.digest(actual))) throw conflict();
        return receipt;
    }

    private static RestMcpAggregateStage.ResourceReceipt appliedReceipt(RestMcpAggregateStage.ResourceReceipt creation,Map<String,Object> record) {
        // STABLE_WRITING without a receipt is ambiguous even if the live spec matches.
        if(record==null || !"APPLIED".equals(record.get("state")) || !creation.uid().equals(record.get("applied_uid"))
            || !(record.get("rest_mcp_stable_write_version") instanceof String version) || version.isBlank()
            || creation.version().equals(version)) throw conflict();
        return new RestMcpAggregateStage.ResourceReceipt(creation.name(),creation.uid(),version);
    }

    static boolean promotionKey(String key) { return key.startsWith(PREFIX); }

    private record Removal(String name,String parent,String child,String path,String state,
                           RestMcpAggregateStage.ResourceReceipt live) { }

    /** Retire only plugins created and moved by the same, not-yet-activated job. */
    Set<String> compensatePreparation(Map<String,Object> job,List<Map<String,Object>> records,Runnable lease) {
        var journalRows=new LinkedHashMap<String,Map<String,Object>>();
        for(var record:records) journalRows.put((String)record.get("step_key"),record);
        var removals=new ArrayList<Removal>();
        var handled=new LinkedHashSet<String>();
        String id=(String)job.get("id"), cap=(String)job.get("capability_id");
        boolean hasPromotions=journalRows.keySet().stream().anyMatch(RestMcpStablePluginJournal::promotionKey);
        if(!hasPromotions) return Set.of();
        lease.run();
        if(!RestMcpReleaseHandoff.PREPARED.equals(job.get("phase")) || Boolean.TRUE.equals(n.catalog.db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM capability_rest_mcp_deployment_admission WHERE job_id=?)",Boolean.class,id))) throw rollbackConflict();
        // Check the entire promoted subset before any delete; a lost PUT reply must not let us start dismantling the batch.
        for(var child:journalRows.entrySet()) {
            if(!promotionKey(child.getKey())) continue;
            var name=child.getKey().substring(PREFIX.length());
            var parent=RestMcpAggregateStage.protectedStep(name);
            var path=n.wasm+name;
            var base=journalRows.get(parent);
            var head=child.getValue();
            if(base==null || !RestMcpAggregateStage.stagePath(n,parent,path) || !path.equals(head.get("resource_path"))
                || !path.equals(base.get("resource_path"))) throw rollbackConflict();
            handled.add(parent); handled.add(child.getKey());
            var state=(String)head.get("state");
            if("COMPENSATED".equals(state)&&"COMPENSATED".equals(base.get("state"))) continue;
            lease.run();
            var current=read(parent,path,cap);
            try {
                var expected=compensationVersion(id,cap,name,base,head,state,current);
                removals.add(new Removal(name,parent,child.getKey(),path,state,current==null?null:expected));
            } catch(ApiException invalid) { throw rollbackConflict(); }
        }
        for(var removal:removals) {
            lease.run();
            var live=removal.live();
            if(live!=null) {
                n.restMcpStageRequest(removal.parent(),removal.path(),"DELETE",Map.of("apiVersion","v1","kind","DeleteOptions",
                    "preconditions",Map.of("uid",live.uid(),"resourceVersion",live.version())),cap);
            }
            var after=read(removal.parent(),removal.path(),cap);
            if(after!=null) {
                if(live==null || !Objects.equals(live.uid(),n.uid(after))) throw rollbackConflict();
                throw new ApiException(503,"ROLLBACK_NOT_APPLIED","网关尚未确认本次发布的插件已移除，稍后重试。");
            }
            n.catalog.tx.executeWithoutResult(s -> {
                lease.run();
                if(markRemoved(id,removal.child(),removal.state())!=1 || markRemoved(id,removal.parent(),"APPLIED")!=1)
                    throw rollbackConflict();
            });
        }
        return Set.copyOf(handled);
    }

    private RestMcpAggregateStage.ResourceReceipt compensationVersion(String id,String cap,String name,
        Map<String,Object> base,Map<String,Object> head,String state,Map<String,Object> current) {
        var key=PREFIX+name;
        if(!"APPLIED".equals(base.get("state")) || base.get("resource_uid")!=null || !n.digest(null).equals(base.get("baseline_digest"))
            || !(base.get("applied_uid") instanceof String uid) || !(base.get("rest_mcp_stage_create_version") instanceof String created)
            || !uid.equals(head.get("resource_uid")) || !created.equals(head.get("rest_mcp_stable_base_version"))
            || !Objects.equals(base.get("desired_digest"),head.get("baseline_digest"))) throw conflict();
        var creation=new RestMcpAggregateStage.ResourceReceipt(name,uid,created);
        var original=unseal(head,"encrypted_baseline",id,key);
        var target=unseal(head,"encrypted_target",id,key);
        if(!creation.equals(identity(original,name,cap)) || !n.digest(original).equals(base.get("desired_digest"))
            || !creation.equals(identity(target,name,cap)) || !n.digest(target).equals(head.get("desired_digest"))
            || !move(original,entrySelector(original),entrySelector(target)).equals(target)) throw conflict();
        n.connection.restMcpStablePluginPath(n.wasm+name,encode(target),cap);
        if("PLANNED".equals(state)) {
            requireUnsent(head);
            if(current!=null && (!creation.equals(identity(current,name,cap)) || !n.digest(original).equals(n.digest(current)))) throw conflict();
            return creation;
        }
        // Even absence is not a recovery decision if no original PUT result was recorded.
        var applied=appliedReceipt(creation,head);
        if(current!=null) requireHead(creation,head,target,current,cap);
        return applied;
    }

    private int markRemoved(String job,String key,String state) {
        return n.catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED',restored_uid=NULL WHERE job_id=? AND step_key=? AND state=?",job,key,state);
    }

    private static ApiException rollbackConflict() {
        return new ApiException(409,"ROLLBACK_NATIVE_CONFLICT","无法确认网关插件仍由本次发布管理，未自动清理。请管理员核对配置。");
    }

    void requireClaim(Map<String,Object> job,NativeMutationLease.Handle writer) {
        requireClaim(job,writer,"EXECUTING");
    }

    void requireRollbackClaim(Map<String,Object> job,NativeMutationLease.Handle writer) {
        requireClaim(job,writer,"ROLLING_BACK");
    }

    private void requireClaim(Map<String,Object> job,NativeMutationLease.Handle writer,String state) {
        if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES || !writer.uses(n.catalog.db)
            || !RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))
            || !RestMcpReleaseHandoff.PREPARED.equals(job.get("phase")) || !(job.get("lease_token") instanceof String token)) throw conflict();
        writer.requireCurrent((String)job.get("id"),false);
        if(n.catalog.db.queryForList("""
            SELECT j.id FROM capability_job j
              JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id AND c.status='PUBLISHING'
                AND c.active_revision_id <=> j.previous_revision_id
              JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id AND r.state='RELEASING'
             WHERE j.id=? AND j.capability_id=? AND j.revision_id=? AND j.kind='RELEASE' AND j.execution_profile=?
               AND j.state=? AND j.phase=? AND j.lease_token=? AND j.lease_until>CURRENT_TIMESTAMP(6)
               AND (j.previous_revision_id <=> ?)
            """,String.class,job.get("id"),job.get("capability_id"),job.get("revision_id"),RestMcpReleaseHandoff.PROFILE,
            state,RestMcpReleaseHandoff.PREPARED,token,job.get("previous_revision_id")).size()!=1) throw conflict();
    }

    private Map<String,Object> target(Map<String,Object> before,String hidden,RestMcpStableEntry.Projection stable,boolean router) {
        var next=router?stable.disabledRouter():stable.formatter();
        var result=move(before,hidden,stable.entry());
        if(!next.equals(result.get("spec"))) throw conflict();
        return result;
    }

    private static String entrySelector(Map<String,Object> body) {
        var spec=GatewayInventory.map(body.get("spec"));
        if(!(spec.get("matchRules") instanceof List<?> rules) || rules.isEmpty()
            || !(GatewayInventory.map(rules.getLast()).get("ingress") instanceof List<?> entries) || entries.size()!=1
            || !(entries.getFirst() instanceof String entry)) throw conflict();
        return entry;
    }

    static Map<String,Object> move(Map<String,Object> before,String hidden,String entry) {
        if(!hidden.equals(entrySelector(before)) || !hidden.startsWith("platform-probe-") || !entry.matches("platform-route-[a-z0-9]{1,48}")) throw conflict();
        var baseline=GatewayInventory.map(before.get("spec"));
        var rules=new ArrayList<Object>((List<?>)baseline.get("matchRules"));
        var mount=new LinkedHashMap<>(GatewayInventory.map(rules.getLast()));
        mount.put("ingress",List.of(entry));
        rules.set(rules.size()-1,Map.copyOf(mount));
        var expected=new LinkedHashMap<>(baseline);
        expected.put("matchRules",List.copyOf(rules));
        var doc=new LinkedHashMap<>(before);
        var meta=new LinkedHashMap<>(GatewayInventory.map(before.get("metadata")));
        meta.remove("creationTimestamp"); meta.remove("managedFields"); meta.remove("generation"); meta.remove("selfLink");
        doc.remove("status"); doc.put("metadata",meta); doc.put("spec",expected);
        return doc;
    }

    private RestMcpAggregateStage.ResourceReceipt identity(Map<String,Object> value,String name,String cap) {
        if(value==null || !"extensions.higress.io/v1alpha1".equals(value.get("apiVersion")) || !"WasmPlugin".equals(value.get("kind"))) throw conflict();
        n.owned(value,cap);
        var meta=GatewayInventory.map(value.get("metadata"));
        if(!name.equals(meta.get("name")) || !n.connection.namespace.equals(meta.get("namespace")) || meta.get("deletionTimestamp")!=null
            || !(meta.get("uid") instanceof String uid) || uid.isBlank() || !(meta.get("resourceVersion") instanceof String version)
            || version.isBlank() || !(value.get("spec") instanceof Map<?,?>)) throw conflict();
        return new RestMcpAggregateStage.ResourceReceipt(name,uid,version);
    }
    private Map<String,Object> row(String id,String key) {
        var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
        return rows.isEmpty()?null:rows.getFirst();
    }
    private Map<String,Object> read(String key,String path,String cap) { return n.restMcpStageRequest(key,path,"GET",null,cap); }
    private String seal(Map<String,Object> body,String id,String key) { return n.catalog.vault.encrypt(encode(body),id+":"+key); }
    private Map<String,Object> unseal(Map<String,Object> row,String field,String id,String key) {
        if(!(row.get(field) instanceof String value)) throw conflict();
        return n.json.readValue(n.catalog.vault.decrypt(value,id+":"+key),Map.class);
    }
    static ApiException conflict() {
        return new ApiException(409,"REST_MCP_STABLE_PLUGIN_CONFLICT","无法确认 MCP 插件仍属于本次发布，未覆盖网关中的配置。请管理员核对。");
    }
}
