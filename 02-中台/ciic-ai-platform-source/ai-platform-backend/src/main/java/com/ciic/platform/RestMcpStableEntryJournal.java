package com.ciic.platform;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static com.ciic.platform.CapabilityModels.encode;
import static com.ciic.platform.RestMcpStableNativeObjects.Resource.AUTHORIZER;
import static com.ciic.platform.RestMcpStableNativeObjects.Resource.ENTRY;
import static com.ciic.platform.RestMcpStableEntry.invalid;

/** Records the closed fallback and issuer filter CAS writes before allowing router activation. */
final class RestMcpStableEntryJournal {
    static final String PREFIX="rest-mcp-stable-entry:";
    private static final String RESTORE_PREFIX="rest-mcp-stable-restore:";
    private final CapabilityNativeAdapter n;
    RestMcpStableEntryJournal(CapabilityNativeAdapter n) { this.n=n; }

    enum EntryWrite { ABSENT, UNSENT, ACKNOWLEDGED }
    record RecoveryTarget(String interfaceId,String stable,String hidden,String publicPath,List<String> members,EntryWrite write,RestMcpStableNativeObjects entry) { }

    /** Reconstruct all targets before any write. Cancellation removes the deployment and its issuer receipt. */
    List<RecoveryTarget> recoveryTargets(Map<String,Object> job,NativeMutationLease.Handle writer,Runnable renew) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Native stable entry recovery inside SQL transaction");
        var claimant=new RestMcpStablePluginJournal(n);
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        lease.run();
        String id=(String)job.get("id"),cap=(String)job.get("capability_id");
        var rows=n.catalog.db.queryForList("""
            SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=? AND state='RELEASING'
            """,String.class,job.get("revision_id"),cap);
        if(rows.size()!=1)throw invalid();
        var frozen=CapabilityModels.decode(rows.getFirst()).interfaces();
        if(frozen==null || frozen.isEmpty() || frozen.stream().anyMatch(iface -> !McpRestNative.multipleSources(iface)))throw invalid();
        var keys=new HashSet<String>();
        var hiddenEntries=new HashSet<String>();
        var targets=new ArrayList<RecoveryTarget>();
        for(var iface:frozen) {
            String stable=n.stable(iface),hidden=n.hidden(job,iface),path=n.ingress+stable,key=key(path);
            if(!RestMcpDeploymentStore.interfaceId(iface.interfaceId()) || !keys.add(key) || !hiddenEntries.add(hidden))throw invalid();
            var members=RestMcpAggregateProjection.compile(iface,(String)job.get("revision_id"),hidden).members().stream()
                .map(RestMcpAggregateProjection.Member::ingress).toList();
            var record=row(id,key);
            if(record==null) {
                targets.add(new RecoveryTarget(iface.interfaceId(),stable,hidden,iface.path(),members,EntryWrite.ABSENT,null));
                continue;
            }
            if(!path.equals(record.get("resource_path")))throw invalid();
            var saved=open(record,"encrypted_target",id,key);
            if(saved==null || !n.digest(saved).equals(record.get("desired_digest")))throw invalid();
            var entry=new RestMcpStableNativeObjects(n.connection,cap,id,stable,RestMcpAggregateStage.batchSuffix(n,job,hidden),iface.path(),saved);
            var state=record.get("state");
            EntryWrite write;
            if("PLANNED".equals(state)) {
                if(record.get("applied_uid")!=null || record.get("rest_mcp_stable_write_version")!=null)throw invalid();
                write=EntryWrite.UNSENT;
            } else if("APPLIED".equals(state) || job.get("previous_revision_id")==null
                    && ("STABLE_WITHDRAWING".equals(state)||"COMPENSATED".equals(state))) {
                new RestMcpStableNativeObjects.Identity((String)record.get("applied_uid"),(String)record.get("rest_mcp_stable_write_version"));
                write=EntryWrite.ACKNOWLEDGED;
            } else throw invalid(); // No acknowledged identity: both retrying and claiming a matching object are unsafe.
            targets.add(new RecoveryTarget(iface.interfaceId(),stable,hidden,iface.path(),members,write,entry));
        }
        var entryKeys=n.catalog.db.queryForList("""
            SELECT step_key FROM capability_native_step WHERE job_id=? AND step_key LIKE ? AND resource_path LIKE ?
            """,String.class,id,PREFIX+"%",n.ingress+"%");
        if(!keys.containsAll(entryKeys))throw invalid();
        lease.run();
        return List.copyOf(targets);
    }

    /** Verify an existing entry is still the exact admitted baseline, or a first entry was never created. */
    void requireUnswitched(Map<String,Object> job,RecoveryTarget target,NativeMutationLease.Handle writer,Runnable renew) {
        if(TransactionSynchronizationManager.isActualTransactionActive() || target.write()==EntryWrite.ACKNOWLEDGED)throw invalid();
        Runnable lease=() -> { renew.run(); new RestMcpStablePluginJournal(n).requireRollbackClaim(job,writer); };
        lease.run();
        var id=(String)job.get("id");
        var path=n.ingress+target.stable();
        var key=key(path);
        var record=row(id,key);
        if(target.write()==EntryWrite.ABSENT ? record!=null
            : record==null || !"PLANNED".equals(record.get("state")) || !path.equals(record.get("resource_path"))
                || record.get("applied_uid")!=null || record.get("rest_mcp_stable_write_version")!=null)throw invalid();
        Baseline prior=null;
        if(job.get("previous_revision_id")!=null) {
            prior=priorBaseline(job,target.stable(),path);
        }
        if(record!=null) {
            var saved=open(record,"encrypted_baseline",id,key);
            requireBaseline(prior,saved);
            if(!Objects.equals(prior==null?null:prior.identity().version(),record.get("rest_mcp_stable_base_version"))
                || !Objects.equals(prior==null?null:prior.identity().uid(),record.get("resource_uid"))
                || !n.digest(saved).equals(record.get("baseline_digest")))throw invalid();
        }
        requireBaseline(prior,n.request(path,"GET",null));
        lease.run();
    }

    void carryUnswitched(Map<String,Object> job,RecoveryTarget target,NativeMutationLease.Handle writer) {
        if(!TransactionSynchronizationManager.isActualTransactionActive() || target.write()==EntryWrite.ACKNOWLEDGED)throw invalid();
        new RestMcpStablePluginJournal(n).requireRollbackClaim(job,writer);
        var path=n.ingress+target.stable();
        if(target.write()==EntryWrite.ABSENT) {
            if(row((String)job.get("id"),key(path))!=null)throw invalid();
        } else if(n.catalog.db.update("""
            UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND resource_path=?
                AND state='PLANNED' AND applied_uid IS NULL AND rest_mcp_stable_write_version IS NULL
            """,job.get("id"),key(path),path)!=1)throw invalid();
    }

    @FunctionalInterface interface Withdrawal {
        List<String> verify(String jobId,String path,String entry,Runnable lease);
    }

    /** First release only. Kubernetes absence is not evidence that either gateway has stopped serving the entry. */
    List<String> withdrawFirstEntry(Map<String,Object> job,RestMcpStableNativeObjects objects,
        NativeMutationLease.Handle writer,Runnable renew,Withdrawal withdrawal) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Native stable entry withdrawal inside SQL transaction");
        if(withdrawal==null || job.get("previous_revision_id")!=null || !objects.uses(n.connection)
            || !objects.jobId().equals(job.get("id")) || !objects.capability().equals(job.get("capability_id"))) throw invalid();
        var claimant=new RestMcpStablePluginJournal(n);
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        lease.run();
        var id=objects.jobId();
        var path=objects.path(ENTRY);
        var key=key(path);
        var record=row(id,key);
        var target=objects.target(ENTRY);
        if(record==null || !path.equals(record.get("resource_path")) || record.get("resource_uid")!=null
            || record.get("rest_mcp_stable_base_version")!=null || record.get("encrypted_baseline")!=null
            || !n.digest(null).equals(record.get("baseline_digest")) || !n.digest(target).equals(record.get("desired_digest"))
            || !target.equals(open(record,"encrypted_target",id,key))) throw invalid();
        var acknowledged=new RestMcpStableNativeObjects.Identity((String)record.get("applied_uid"),
            (String)record.get("rest_mcp_stable_write_version"));
        String state=(String)record.get("state");
        boolean compensated="COMPENSATED".equals(state);
        if("APPLIED".equals(state)) {
            if(!acknowledged.equals(objects.require(ENTRY,n.readRestMcpStable(objects,ENTRY)))) throw invalid();
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='STABLE_WITHDRAWING' WHERE job_id=? AND step_key=? AND state='APPLIED'",id,key)!=1)
                throw invalid();
            lease.run();
            n.withdrawRestMcpStableEntry(objects,acknowledged);
        } else if(!compensated && !"STABLE_WITHDRAWING".equals(state)) throw invalid();
        lease.run();
        // On retry, never send a second DELETE. A lost response is recoverable only after independent
        // absence proves the intended end state; a still-present (or recreated) object is never adopted.
        if(n.readRestMcpStable(objects,ENTRY)!=null)throw invalid();
        var observed=withdrawal.verify(id,objects.publicPath(),objects.entry(),lease);
        if(observed==null || observed.size()!=2 || observed.stream().anyMatch(e->e==null || !e.matches("[0-9a-f]{64}"))
            || observed.getFirst().equals(observed.getLast()))throw invalid();
        lease.run();
        if(n.readRestMcpStable(objects,ENTRY)!=null)throw invalid();
        lease.run();
        if(!compensated && n.catalog.db.update("""
            UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state='STABLE_WITHDRAWING'
                AND applied_uid=? AND rest_mcp_stable_write_version=?
            """,id,key,acknowledged.uid(),acknowledged.version())!=1)throw invalid();
        return List.copyOf(observed);
    }

    RestMcpPrivateCleanup.Target admittedEntry(String cap,String stable,RestMcpPriorAdmission prior) {
        var path=n.ingress+stable;
        var id=prior.jobId();
        var key=key(path);
        var record=row(id,key);
        if(record==null || !"APPLIED".equals(record.get("state")) || !path.equals(record.get("resource_path")))throw invalid();
        var saved=open(record,"encrypted_target",id,key);
        var objects=new RestMcpStableNativeObjects(n.connection,cap,id,stable,prior.batch(),prior.publicPath(),saved);
        var digest=(String)record.get("desired_digest");
        if(!n.digest(objects.target(ENTRY)).equals(digest))throw invalid();
        var identity=new RestMcpStableNativeObjects.Identity((String)record.get("applied_uid"),(String)record.get("rest_mcp_stable_write_version"));
        return new RestMcpPrivateCleanup.Target(path,digest,identity,()->n.readRestMcpStable(objects,ENTRY),
            expected->n.withdrawRestMcpStableEntry(objects,expected));
    }

    /** Receipt for a restored native route, not proof of public delivery. */
    static final class RestoredEntry {
        private final String candidate, key, restoreKey;
        private final Map<String,Object> target;
        private final Baseline prior;
        private final RestMcpStableNativeObjects.Identity restored;

        private RestoredEntry(String candidate,String key,String restoreKey,Baseline prior,RestMcpStableNativeObjects.Identity restored,Map<String,Object> target) {
            this.candidate=candidate;this.key=key;this.restoreKey=restoreKey;this.prior=prior;this.restored=restored;this.target=target;
        }
    }

    /** Only after the candidate has stopped serving. Restores the acknowledged, currently admitted fallback. */
    RestoredEntry restoreReplacementEntry(Map<String,Object> job,RestMcpStableNativeObjects objects,
        NativeMutationLease.Handle writer,Runnable renew) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Native stable entry restore inside SQL transaction");
        if(job.get("previous_revision_id")==null || !objects.uses(n.connection) || !objects.jobId().equals(job.get("id"))
            || !objects.capability().equals(job.get("capability_id")))throw invalid();
        var claimant=new RestMcpStablePluginJournal(n);
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        lease.run();
        var id=objects.jobId();
        var path=objects.path(ENTRY);
        var key=key(path);
        var child=RESTORE_PREFIX+objects.entry();
        var prior=baseline(job,objects,ENTRY);
        var applied=row(id,key);
        var currentDigest=n.digest(objects.target(ENTRY));
        if(applied==null || !"APPLIED".equals(applied.get("state")) || !path.equals(applied.get("resource_path"))
            || !currentDigest.equals(applied.get("desired_digest")) || !prior.digest().equals(applied.get("baseline_digest"))
            || !prior.identity().uid().equals(applied.get("resource_uid")) || !prior.identity().uid().equals(applied.get("applied_uid"))
            || !prior.identity().version().equals(applied.get("rest_mcp_stable_base_version"))
            || !objects.target(ENTRY).equals(open(applied,"encrypted_target",id,key)))throw invalid();
        var candidate=new RestMcpStableNativeObjects.Identity((String)applied.get("applied_uid"),
            (String)applied.get("rest_mcp_stable_write_version"));
        if(candidate.version().equals(prior.identity().version()))throw invalid();
        var saved=open(applied,"encrypted_baseline",id,key);
        requireBaseline(prior,saved);
        var target=objects.previousEntry(prior.job(),saved);
        var receipt=row(id,child);
        if(receipt==null) {
            if(!candidate.equals(confirmed(objects,ENTRY,lease)))throw invalid();
            if(n.catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                    baseline_digest,desired_digest,encrypted_target,rest_mcp_stable_base_version)
                VALUES(?,?,?,FALSE,?,?,?,?,?)
                """,id,child,path,candidate.uid(),currentDigest,prior.digest(),seal(target,id,child),candidate.version())!=1)throw invalid();
            receipt=row(id,child);
        }
        if(receipt==null || !path.equals(receipt.get("resource_path")) || !candidate.uid().equals(receipt.get("resource_uid"))
            || !candidate.version().equals(receipt.get("rest_mcp_stable_base_version")) || !currentDigest.equals(receipt.get("baseline_digest"))
            || !prior.digest().equals(receipt.get("desired_digest")) || !target.equals(open(receipt,"encrypted_target",id,child)))throw invalid();
        if("PLANNED".equals(receipt.get("state"))) {
            if(receipt.get("applied_uid")!=null || receipt.get("rest_mcp_stable_write_version")!=null
                || !candidate.equals(confirmed(objects,ENTRY,lease)))throw invalid();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='STABLE_RESTORING' WHERE job_id=? AND step_key=? AND state='PLANNED'",id,child)!=1)
                throw invalid();
            lease.run();
            var restored=objects.require(target,n.restoreRestMcpStableEntry(objects,prior.job(),saved,candidate));
            if(!candidate.uid().equals(restored.uid()) || candidate.version().equals(restored.version())
                || prior.identity().version().equals(restored.version()))throw invalid();
            lease.run();
            if(n.catalog.db.update("""
                UPDATE capability_native_step SET state='APPLIED',applied_uid=?,rest_mcp_stable_write_version=?
                 WHERE job_id=? AND step_key=? AND state='STABLE_RESTORING' AND rest_mcp_stable_write_version IS NULL
                """,restored.uid(),restored.version(),id,child)!=1)throw invalid();
            receipt=row(id,child);
        }
        // An unknown PUT result never becomes a receipt, even when the visible route looks identical.
        if(receipt==null || !"APPLIED".equals(receipt.get("state")) || !candidate.uid().equals(receipt.get("applied_uid")))throw invalid();
        var restored=new RestMcpStableNativeObjects.Identity(candidate.uid(),(String)receipt.get("rest_mcp_stable_write_version"));
        lease.run();
        if(!restored.equals(objects.require(target,n.readRestMcpStable(objects,ENTRY))))throw invalid();
        lease.run();
        return new RestoredEntry(id,key,child,prior,restored,target);
    }

    @FunctionalInterface interface OldDelivery {
        List<String> verify(String previousJob,Runnable lease);
    }

    static final class VerifiedRestoration {
        private final RestoredEntry entry;
        private VerifiedRestoration(RestoredEntry entry) { this.entry=entry; }
    }

    /** Called with the old filters restored. Both old delivery and the acknowledged route must still be current. */
    VerifiedRestoration verifyRestoredEntry(Map<String,Object> job,RestMcpStableNativeObjects objects,
        NativeMutationLease.Handle writer,Runnable renew,RestoredEntry receipt,OldDelivery delivery) {
        if(TransactionSynchronizationManager.isActualTransactionActive() || receipt==null || delivery==null
            || !receipt.candidate.equals(objects.jobId()) || !receipt.candidate.equals(job.get("id"))
            || !objects.uses(n.connection) || !objects.capability().equals(job.get("capability_id")))throw invalid();
        var claimant=new RestMcpStablePluginJournal(n);
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        lease.run();
        if(!receipt.prior.equals(baseline(job,objects,ENTRY))
            || !receipt.restored.equals(objects.require(receipt.target,n.readRestMcpStable(objects,ENTRY))))throw invalid();
        var epochs=delivery.verify(receipt.prior.job(),lease);
        if(epochs==null || epochs.size()!=2 || epochs.stream().anyMatch(e -> e==null || !e.matches("[0-9a-f]{64}"))
            || epochs.getFirst().equals(epochs.getLast()))throw invalid();
        lease.run();
        if(!receipt.prior.equals(baseline(job,objects,ENTRY))
            || !receipt.restored.equals(objects.require(receipt.target,n.readRestMcpStable(objects,ENTRY))))throw invalid();
        lease.run();
        return new VerifiedRestoration(receipt);
    }

    /** In the cancellation transaction, after independent old-delivery proof and final native readback. */
    void carryRestoredEntry(Map<String,Object> job,RestMcpStableNativeObjects objects,NativeMutationLease.Handle writer,VerifiedRestoration verified) {
        if(verified==null)throw invalid();
        var receipt=verified.entry;
        if(!TransactionSynchronizationManager.isActualTransactionActive() || !receipt.candidate.equals(job.get("id"))
            || !receipt.candidate.equals(objects.jobId()) || !objects.uses(n.connection) || !objects.capability().equals(job.get("capability_id")))throw invalid();
        new RestMcpStablePluginJournal(n).requireRollbackClaim(job,writer);
        if(!receipt.prior.equals(baseline(job,objects,ENTRY)))throw invalid();
        var db=n.catalog.db;
        if(db.update("""
            UPDATE capability_native_step SET rest_mcp_stable_write_version=?
             WHERE job_id=? AND step_key=? AND state='APPLIED' AND applied_uid=? AND rest_mcp_stable_write_version=? AND desired_digest=?
            """,receipt.restored.version(),receipt.prior.job(),receipt.key,receipt.prior.identity().uid(),
            receipt.prior.identity().version(),receipt.prior.digest())!=1
            || db.update("""
            UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state='APPLIED'
             AND applied_uid=? AND rest_mcp_stable_write_version=?
            """,receipt.candidate,receipt.restoreKey,receipt.restored.uid(),receipt.restored.version())!=1
            || db.update("""
            UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state='APPLIED'
             AND applied_uid=? AND rest_mcp_stable_base_version=? AND desired_digest=?
            """,receipt.candidate,receipt.key,receipt.restored.uid(),receipt.prior.identity().version(),n.digest(objects.target(ENTRY)))!=1)throw invalid();
    }

    RestMcpStableNativeObjects.Identity apply(Map<String,Object> job,RestMcpStableNativeObjects objects,
        RestMcpStableNativeObjects.Resource resource,NativeMutationLease.Handle writer,Runnable renew) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Native stable entry write inside SQL transaction");
        if(!objects.uses(n.connection) || !objects.jobId().equals(job.get("id")) || !objects.capability().equals(job.get("capability_id")))
            throw invalid();
        var claimant=new RestMcpStablePluginJournal(n);
        Runnable lease=() -> { renew.run(); claimant.requireClaim(job,writer); };
        lease.run();
        var id=objects.jobId();
        var path=objects.path(resource);
        var key=key(path);
        // The issuer filter must exist at its own exact receipt before installing the closed fallback.
        if(resource==ENTRY) confirmed(objects,AUTHORIZER,lease);
        var previous=baseline(job,objects,resource);
        var target=objects.target(resource);
        var record=row(id,key);
        if(record==null) {
            var before=n.readRestMcpStable(objects,resource);
            requireBaseline(previous,before);
            lease.run();
            if(n.catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                    baseline_digest,desired_digest,encrypted_baseline,encrypted_target,rest_mcp_stable_base_version)
                VALUES(?,?,?,FALSE,?,?,?,?,?,?)
                """,id,key,path,previous==null?null:previous.identity().uid(),n.digest(before),n.digest(target),
                seal(before,id,key),seal(target,id,key),previous==null?null:previous.identity().version())!=1) throw invalid();
            record=row(id,key);
        }
        requirePlan(record,id,key,path,previous,target);
        if("PLANNED".equals(record.get("state"))) {
            requireBaseline(previous,n.readRestMcpStable(objects,resource));
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='STABLE_WRITING' WHERE job_id=? AND step_key=? AND state='PLANNED'",id,key)!=1)
                throw invalid();
            lease.run();
            var reply=objects.require(resource,n.writeRestMcpStable(objects,resource,previous==null?null:previous.identity()));
            if(previous!=null && (!previous.identity().uid().equals(reply.uid()) || previous.identity().version().equals(reply.version()))) throw invalid();
            lease.run();
            // Record the acknowledged version before readback. Never infer it from a matching live object.
            if(n.catalog.db.update("""
                UPDATE capability_native_step SET state='APPLIED',applied_uid=?,rest_mcp_stable_write_version=?
                 WHERE job_id=? AND step_key=? AND state='STABLE_WRITING' AND rest_mcp_stable_write_version IS NULL
                """,reply.uid(),reply.version(),id,key)!=1) throw invalid();
        }
        return confirmed(objects,resource,lease);
    }

    private void requirePlan(Map<String,Object> record,String id,String key,String path,Baseline previous,Map<String,Object> target) {
        if(record==null || !path.equals(record.get("resource_path")) || !n.digest(target).equals(record.get("desired_digest"))
            || !target.equals(open(record,"encrypted_target",id,key))
            || !Objects.equals(record.get("resource_uid"),previous==null?null:previous.identity().uid())
            || !Objects.equals(record.get("rest_mcp_stable_base_version"),previous==null?null:previous.identity().version())) throw invalid();
        var pinned=open(record,"encrypted_baseline",id,key);
        if(!n.digest(pinned).equals(record.get("baseline_digest"))) throw invalid();
        requireBaseline(previous,pinned);
        if("PLANNED".equals(record.get("state")) &&
            (record.get("applied_uid")!=null || record.get("rest_mcp_stable_write_version")!=null)) throw invalid();
    }

    // Validate all public baselines before retiring even the first old batch.
    void requirePublishable(Map<String,Object> job,RestMcpStableNativeObjects objects,Runnable lease) {
        if(!objects.uses(n.connection) || !objects.jobId().equals(job.get("id")) || !objects.capability().equals(job.get("capability_id")))
            throw invalid();
        for(var resource:List.of(AUTHORIZER,ENTRY)) {
            lease.run();
            var path=objects.path(resource);
            var key=key(path);
            var previous=baseline(job,objects,resource);
            var record=row(objects.jobId(),key);
            if(record!=null) {
                // Check the same journal data apply will require, before any previous filter is retired.
                requirePlan(record,objects.jobId(),key,path,previous,objects.target(resource));
                if("APPLIED".equals(record.get("state"))) {
                    confirmed(objects,resource,lease);
                    continue;
                }
                if(!"PLANNED".equals(record.get("state")))throw invalid();
            }
            requireBaseline(previous,n.readRestMcpStable(objects,resource));
        }
        lease.run();
    }

    void requireClosedReceipts(Map<String,Object> job,RestMcpStableNativeObjects objects,Runnable lease) {
        if(!objects.uses(n.connection) || !objects.jobId().equals(job.get("id")) || !objects.capability().equals(job.get("capability_id")))
            throw invalid();
        confirmed(objects,AUTHORIZER,lease);
        confirmed(objects,ENTRY,lease);
    }

    private RestMcpStableNativeObjects.Identity confirmed(RestMcpStableNativeObjects objects,
        RestMcpStableNativeObjects.Resource resource,Runnable lease) {
        var path=objects.path(resource);
        var record=row(objects.jobId(),key(path));
        if(record==null || !"APPLIED".equals(record.get("state")) || !path.equals(record.get("resource_path"))
            || !n.digest(objects.target(resource)).equals(record.get("desired_digest"))) throw invalid();
        lease.run();
        var receipt=objects.require(resource,n.readRestMcpStable(objects,resource));
        if(!receipt.uid().equals(record.get("applied_uid")) || !receipt.version().equals(record.get("rest_mcp_stable_write_version"))) throw invalid();
        lease.run();
        return receipt;
    }

    private record Baseline(String job,RestMcpStableNativeObjects.Identity identity,String digest) { }

    private Baseline baseline(Map<String,Object> job,RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource resource) {
        if(resource==AUTHORIZER || job.get("previous_revision_id")==null) return null;
        return priorBaseline(job,objects.entry(),objects.path(ENTRY));
    }

    private Baseline priorBaseline(Map<String,Object> job,String stable,String path) {
        // An existing entry may only be changed if the exact prior interface has committed admission.
        var prior=RestMcpPriorAdmission.resolve(n,job,stable);
        var found=n.catalog.db.queryForList("""
            SELECT job_id AS id,applied_uid,rest_mcp_stable_write_version,desired_digest
              FROM capability_native_step
             WHERE job_id=? AND resource_path=? AND step_key=? AND state='APPLIED'
            """,prior.jobId(),path,key(path));
        if(found.size()!=1) throw invalid();
        var row=found.getFirst();
        return new Baseline((String)row.get("id"),new RestMcpStableNativeObjects.Identity((String)row.get("applied_uid"),
            (String)row.get("rest_mcp_stable_write_version")),(String)row.get("desired_digest"));
    }

    private void requireBaseline(Baseline baseline,Map<String,Object> before) {
        if(baseline==null) {
            if(before!=null) throw invalid();
            return;
        }
        if(before==null) throw invalid();
        var meta=GatewayInventory.map(before.get("metadata"));
        if(!baseline.identity().uid().equals(meta.get("uid")) || !baseline.identity().version().equals(meta.get("resourceVersion"))
            || meta.get("deletionTimestamp")!=null || !baseline.digest().equals(n.digest(before))) throw invalid();
    }

    private static String key(String path) { return PREFIX+path.substring(path.lastIndexOf('/')+1); }
    private Map<String,Object> row(String id,String key) {
        var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
        return rows.isEmpty()?null:rows.getFirst();
    }
    private String seal(Map<String,Object> value,String id,String key) {
        return value==null?null:n.catalog.vault.encrypt(encode(value),id+":"+key);
    }
    private Map<String,Object> open(Map<String,Object> row,String field,String id,String key) {
        return row.get(field) instanceof String token?n.json.readValue(n.catalog.vault.decrypt(token,id+":"+key),Map.class):null;
    }
}
