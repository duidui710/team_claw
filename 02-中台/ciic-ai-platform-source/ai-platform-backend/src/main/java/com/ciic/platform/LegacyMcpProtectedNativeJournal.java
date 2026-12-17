package com.ciic.platform;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static com.ciic.platform.CapabilityModels.encode;
import static com.ciic.platform.LegacyMcpProtectedNativeObjects.Form;
import static com.ciic.platform.LegacyMcpProtectedNativeObjects.Resource;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** First-release journal for exact protected native objects and the fenced SQL publication tail.
 * Does not claim jobs, issue permits or run generic rollback. */
final class LegacyMcpProtectedNativeJournal {
    static final String RETIRE_PHASE="LEGACY_RETIRE_PROTECTED_PREVIEW";
    static final String PREFIX="legacy-mcp-protected:";
    private static final java.util.Set<String> AFTER_DELETE=java.util.Set.of("DELETED","APPLIED");
    private static final List<Step> MOUNT_STEPS=List.of(Step.EXTENSION,Step.FORMAL,Step.INTERNAL);
    private static final List<Resource> RECOVERY_ORDER=List.of(Resource.INTERNAL,Resource.FORMAL,Resource.EXTENSION);
    private final CapabilityNativeAdapter adapter;
    private final GatewayInventory inventory;
    private final LegacyMcpProtectedNativeObjects objects;
    private final LegacyMcpProtectedReleaseBinding binding;

    enum Step {
        EXTENSION(Resource.EXTENSION), FORMAL(Resource.FORMAL), INTERNAL(Resource.INTERNAL),
        NARROW(Resource.EXTENSION), REMOVE_INTERNAL(Resource.INTERNAL);
        final Resource resource;
        Step(Resource resource){this.resource=resource;}
        String key(){return PREFIX+name();}
        boolean create(){return ordinal()<=INTERNAL.ordinal();}
        boolean remove(){return this==REMOVE_INTERNAL;}
        String phase(){return create()?LegacyMcpProtectedReleaseAdmission.PREPARE:RETIRE_PHASE;}
    }

    LegacyMcpProtectedNativeJournal(CapabilityNativeAdapter adapter,GatewayInventory inventory,
                                   LegacyMcpProtectedNativeProjection renderer,
                                   LegacyMcpProtectedReleaseBinding binding) {
        this.adapter=adapter;
        this.inventory=inventory;
        this.objects=new LegacyMcpProtectedNativeObjects(adapter.connection,renderer,binding);
        this.binding=binding;
        objects.requireConnection(inventory.connection);
        // Replacements need their own durable previous-revision receipt and recovery path.
        if (binding.job().previousRevisionId()!=null) throw conflict();
    }

    /** Only call with the complete-inventory and replica checks required for this particular write.
     * Supplied rollout checks run outside of a database transaction and must not issue entitlements;
     * the journal itself verifies the complete native Ingress inventory. */
    void advance(Step step,String token,NativeMutationLease.Handle writer,Runnable beforeWrite) {
        advance(step,token,writer,()->{},beforeWrite);
    }

    void advance(Step step,String token,NativeMutationLease.Handle writer,Runnable checkpoint,Runnable beforeWrite) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        checkpoint.run();
        requireWriter(step,token,writer,false);
        var row=row(step);
        if (row!=null) {
            requireIntent(step,row);
            requireUnambiguous(row);
        }
        adapter.bindTarget();
        if(step==Step.NARROW && row!=null && "APPLIED".equals(row.get("state"))) {
            // An explicitly removed internal mount is part of a valid retirement retry.
            verifyApplied(Step.FORMAL,row(Step.FORMAL),read(Resource.FORMAL));
        } else requireDependencies(step);
        verifyInventory();
        var live=read(step.resource);
        if (row==null) {
            var previous=baselineUid(step);
            if (step.create()) {
                if (live!=null || adapter.catalog.db.queryForObject("""
                    SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=? AND resource_path=?
                    """,Integer.class,binding.job().capabilityId(),objects.path(step.resource))!=0) throw conflict();
            } else objects.require(step.resource,Form.MOUNTED,live,previous);
            persist(step,token,writer,()->adapter.catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                  baseline_digest,desired_digest,encrypted_baseline,encrypted_target)
                VALUES(?,?,?,FALSE,?,?,?,?,?)
                """,binding.job().jobId(),step.key(),objects.path(step.resource),previous,digest(baseline(step)),
                digest(target(step)),seal(step,baseline(step)),seal(step,target(step))));
            row=row(step);
        }
        requireIntent(step,row);
        var state=row.get("state");
        var confirmed=(String)row.get("applied_uid");
        String receiptVersion=(String)row.get("protected_receipt_version");
        if ("APPLIED".equals(state)) {
            verifyApplied(step,row,live);
            requireWriter(step,token,writer,false);
            return;
        }
        if (step.create()) {
            if ("PLANNED".equals(state) && confirmed==null && live==null) {
                recheckBeforeWrite(step,checkpoint,beforeWrite);
                checkpoint.run();
                change(step,token,writer,"PLANNED",null,"CREATING",null);
                requireWriter(step,token,writer,false);
                // Never retry an ambiguous POST. Only the successful create response confirms its UID.
                var created=adapter.protectedLegacyCreate(objects,step.resource);
                var receipt=objects.require(step.resource,Form.MOUNTED,created,null);
                confirmed=receipt.uid();
                receiptVersion=receipt.version();
                confirm(step,token,writer,"CREATING","CREATING",confirmed,receiptVersion);
            } else if (!"CREATING".equals(state) || confirmed==null || !validVersion(receiptVersion)) throw conflict();
            objects.require(step.resource,Form.MOUNTED,read(step.resource),confirmed);
            finish(step,token,writer,"CREATING",confirmed,receiptVersion);
        } else if (step.remove()) {
            var baseline=baselineUid(step);
            if ("PLANNED".equals(state) && confirmed==null) {
                var precondition=objects.require(step.resource,Form.MOUNTED,live,baseline);
                if (!validVersion(precondition.version())) throw conflict();
                recheckBeforeWrite(step,checkpoint,beforeWrite);
                checkpoint.run();
                change(step,token,writer,"PLANNED",null,"DELETING",null);
                requireWriter(step,token,writer,false);
                adapter.protectedLegacyDeleteInternal(objects,live,baseline);
                receiptVersion=precondition.version();
                confirm(step,token,writer,"DELETING","DELETED",null,receiptVersion);
            } else if (!"DELETED".equals(state) || confirmed!=null || !validVersion(receiptVersion)) throw conflict();
            // A lost delete response is not proof that the administrator did not remove the object.
            if (read(step.resource)!=null) throw conflict();
            finish(step,token,writer,"DELETED",null,receiptVersion);
        } else {
            var baseline=baselineUid(step);
            if ("PLANNED".equals(state) && confirmed==null) {
                objects.require(step.resource,Form.MOUNTED,live,baseline);
                recheckBeforeWrite(step,checkpoint,beforeWrite);
                checkpoint.run();
                change(step,token,writer,"PLANNED",null,"UPDATING",null);
                requireWriter(step,token,writer,false);
                var updated=adapter.protectedLegacyRetireExtension(objects,live,baseline);
                receiptVersion=objects.require(step.resource,Form.RETIRED,updated,baseline).version();
                confirm(step,token,writer,"UPDATING","UPDATED",baseline,receiptVersion);
            } else if (!"UPDATED".equals(state) || !baseline.equals(confirmed) || !validVersion(receiptVersion)) throw conflict();
            objects.require(step.resource,Form.RETIRED,read(step.resource),baseline);
            finish(step,token,writer,"UPDATED",baseline,receiptVersion);
        }
    }

    void verifyMounted(String token) { verifySet(Step.EXTENSION,token,MOUNT_STEPS); }

    /** The dedicated publisher must observe both replicas' signer and independently protected target.
     * A delivery failure leaves the job in PREPARE; no short-lived permit exists yet. */
    void enterPreview(String token, NativeMutationLease.Handle writer, Runnable requireMountedDelivery) {
        enterPreview(token,writer,()->{},requireMountedDelivery);
    }

    void enterPreview(String token, NativeMutationLease.Handle writer, Runnable checkpoint,Runnable requireMountedDelivery) {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        checkpoint.run();
        var id=binding.job().jobId();
        writer.requireCurrent(id,false);
        verifyMounted(token);
        checkpoint.run();
        requireMountedDelivery.run(); // no transaction, no access grant
        checkpoint.run();
        writer.requireCurrent(id,false);
        verifyMounted(token);
        adapter.catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(id,true);
            requireLease(LegacyMcpProtectedReleaseAdmission.PREPARE,true,token,true);
            requireMountedReceipts();
            if(adapter.catalog.db.update("""
                UPDATE capability_job SET phase=? WHERE id=? AND state='EXECUTING' AND phase=? AND BINARY lease_token=BINARY ?
                  AND lease_until>CURRENT_TIMESTAMP(6)
                """,LegacyMcpReleaseProbePermit.PHASE,id,LegacyMcpProtectedReleaseAdmission.PREPARE,token)!=1) throw conflict();
        });
    }

    LegacyMcpProtectedReleaseBinding scope(){return binding;}

    void requireUnstartedPreview(String token,NativeMutationLease.Handle writer) {
        writer.requireCurrent(binding.job().jobId(),false);
        if(requireLease(LegacyMcpReleaseProbePermit.PHASE,true,token,false).get("legacy_mcp_probe_attempt")!=null) throw conflict();
    }

    /** A restarted worker cannot recreate the original two streams or replay their verification. */
    String beginPreviewDialogue(String token,NativeMutationLease.Handle writer,LegacyMcpProtectedPreviewStage.Target target) {
        var attempt=KeyVault.id("probe");
        var id=binding.job().jobId();
        writer.requireCurrent(id,false);
        verifySet(LegacyMcpReleaseProbePermit.PHASE,true,token,MOUNT_STEPS);
        adapter.catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(id,true);
            requireLease(LegacyMcpReleaseProbePermit.PHASE,true,token,true);
            requireMountedReceipts();
            if(adapter.catalog.db.update("""
                UPDATE capability_job SET legacy_mcp_probe_attempt=?,legacy_mcp_probe_owner_epoch=?,legacy_mcp_probe_target_generation=?
                WHERE id=? AND legacy_mcp_probe_attempt IS NULL AND legacy_mcp_probe_owner_epoch IS NULL
                  AND legacy_mcp_probe_target_generation IS NULL AND state='EXECUTING' AND phase=?
                  AND BINARY lease_token=BINARY ? AND lease_until>CURRENT_TIMESTAMP(6)
                """,attempt,target.ownerEpoch(),target.generation(),id,LegacyMcpReleaseProbePermit.PHASE,token)!=1) throw conflict();
        });
        return attempt;
    }

    void requirePreviewDialogue(String token,NativeMutationLease.Handle writer,String attempt) {
        writer.requireCurrent(binding.job().jobId(),false);
        requireAttempt(requireLease(LegacyMcpReleaseProbePermit.PHASE,false,token,false),attempt);
    }

    /** Invoke only after both original streams proved committed withdrawal, and pinned replicas
     * have been observed again. Losing any receipt leaves a non-replayable preview attempt. */
    void enterRetirement(String token,NativeMutationLease.Handle writer,String attempt) {
        var id=binding.job().jobId();
        requirePreviewDialogue(token,writer,attempt);
        verifySet(LegacyMcpReleaseProbePermit.PHASE,true,token,MOUNT_STEPS);
        adapter.catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(id,true);
            requireAttempt(requireLease(LegacyMcpReleaseProbePermit.PHASE,true,token,true),attempt);
            requireMountedReceipts();
            if(adapter.catalog.db.update("""
                UPDATE capability_job SET phase=? WHERE id=? AND state='EXECUTING' AND phase=?
                  AND BINARY lease_token=BINARY ? AND lease_until>CURRENT_TIMESTAMP(6)
                """,RETIRE_PHASE,id,LegacyMcpReleaseProbePermit.PHASE,token)!=1) throw conflict();
        });
    }

    private static void requireAttempt(Map<String,Object> job,String attempt) {
        if(attempt==null || !attempt.equals(job.get("legacy_mcp_probe_attempt"))) throw conflict();
    }

    private void requireMountedReceipts() {
        for(var step:MOUNT_STEPS) {
            var receipt=row(step,true);
            requireIntent(step,receipt);
            requireAppliedReceipt(step,receipt);
        }
    }

    void requireRetirement(String token,NativeMutationLease.Handle writer) {
        writer.requireCurrent(binding.job().jobId(),false);
        requireLease(RETIRE_PHASE,true,token,false);
    }

    void verifyRetired(String token) { verifySet(Step.NARROW,token,List.of(Step.NARROW,Step.FORMAL,Step.REMOVE_INTERNAL)); }

    record RecoveryObject(Form form,LegacyMcpProtectedNativeObjects.Identity identity) {}

    interface RecoveryObservation {
        void requireDrain(LegacyMcpProtectedReleaseBinding binding,RecoveryPreview preview,Runnable fence);
        void requireRoutesAbsent(LegacyMcpProtectedReleaseBinding binding,Runnable fence);
        void requireCanceled(LegacyMcpProtectedReleaseBinding binding,Runnable fence);
    }

    /** Prepared-stage recovery only: never release claims or reopen the draft here. Keep the
     * protection in place until the actual receivers have lost both routes, not just the API objects. */
    void recoverNative(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer,
                       RecoveryObservation observation) {
        recoverNative(lease,writer,observation,()->{});
    }

    void recoverNative(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer,
                       RecoveryObservation observation,Runnable checkpoint) {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        Objects.requireNonNull(observation);
        Runnable fence=()->{checkpoint.run();requireRecovery(lease,writer);};
        fence.run();
        recoveryPreview(lease,writer).ifPresent(preview->observation.requireDrain(binding,preview,fence));
        var remaining=recoveryPreflight(lease,writer);
        for(var resource:RECOVERY_ORDER) {
            var entry=remaining.get(resource);
            if(entry==null) continue;
            fence.run();
            if(resource==Resource.EXTENSION) {
                if(remaining.size()!=1) throw conflict();
                observation.requireRoutesAbsent(binding,fence);
                if(!remaining.equals(recoveryPreflight(lease,writer))) throw conflict();
            }
            recordRecoveryDelete(lease,writer,resource,entry);
            fence.run();
            adapter.protectedLegacyDeleteConfirmed(objects,resource,entry.form(),entry.identity());
            confirmRecoveryDelete(lease,writer,resource,entry);
            // An acknowledged DELETE is not itself proof of absence. Also reject a replacement
            // between the response and read-back, keeping all claims and protection (if present).
            remaining=recoveryPreflight(lease,writer);
        }
        if(!remaining.isEmpty()) throw conflict();
    }

    /** Restore only a written first-release cancellation. Keep its journal as history. */
    void completeRecovery(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer,
                          RecoveryObservation observation,Runnable checkpoint) {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        var catalog=adapter.catalog;
        var job=binding.job();
        var paths=List.of(binding.approved().route().publicRoute().publicPrefix(),
            "/mcp-servers/"+LegacyMcpRevision.previewName(job.jobId()));
        Runnable fence=()->{checkpoint.run();requireRecovery(lease,writer);};
        fence.run();
        if(!recoveryPreflight(lease,writer).isEmpty()) throw conflict();
        observation.requireCanceled(binding,fence);
        fence.run();
        if(!recoveryPreflight(lease,writer).isEmpty()) throw conflict();
        catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(job.jobId(),true);
            new OperationClaims(catalog).requireReservedMounts(job.capabilityId(),paths);
            var current=requireRecovery(lease,writer,true);
            requireRecoveryTarget(true);
            if(!recoveryExpected(lease,true).isEmpty()) throw conflict();
            for(var path:paths) if(catalog.db.update("""
                DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?
                """,path,job.capabilityId())!=1) throw conflict();
            if(catalog.db.update("""
                UPDATE capability_revision SET state='READY' WHERE id=? AND capability_id=? AND state='RELEASING'
                """,job.revisionId(),job.capabilityId())!=1 || catalog.db.update("""
                UPDATE capability SET status='DRAFT',health_state='UNKNOWN',active_operation_id=NULL,version=version+1
                WHERE id=? AND active_operation_id=? AND active_revision_id IS NULL AND status='PUBLISHING'
                """,job.capabilityId(),lease.id())!=1 || catalog.db.update("""
                UPDATE capability_job SET state='CANCELLED',phase='RESTORED',error_code=NULL,lease_token=NULL,lease_until=NULL
                WHERE id=? AND state='ROLLING_BACK' AND phase=? AND BINARY lease_token=BINARY ? AND lease_until>CURRENT_TIMESTAMP(6)
                """,lease.id(),lease.phase(),lease.token())!=1) throw conflict();
            catalog.audit((String)current.get("actor_id"),"capability.operation.restored",job.capabilityId());
        });
    }

    /** Non-mutating native preflight. Only a persisted response can establish ownership; matching
     * names, labels or specs are never evidence that the market wrote an object. A changed version
     * also stops recovery, even if an administrator reverted the object to the same shape. */
    Map<Resource,RecoveryObject> recoveryPreflight(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer) {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        requireRecovery(lease,writer);
        requireRecoveryTarget(false);
        var expected=recoveryExpected(lease,false);
        var routes=new java.util.EnumMap<Resource,String>(Resource.class);
        for(var resource:List.of(Resource.FORMAL,Resource.INTERNAL)) {
            var entry=expected.get(resource);
            if(entry!=null) routes.put(resource,entry.identity().uid());
        }
        var observed=inventory.protectedLegacyMounts(binding.job().capabilityId(),objects,routes);
        for(var resource:Resource.values()) {
            var live=read(resource);
            var entry=expected.get(resource);
            if(entry==null) {
                if(live!=null || observed.containsKey(resource)) throw conflict();
            } else if(!entry.identity().equals(objects.require(resource,entry.form(),live,entry.identity().uid()))
                || resource!=Resource.EXTENSION && !entry.identity().equals(observed.get(resource))) throw conflict();
        }
        requireRecovery(lease,writer);
        return Map.copyOf(expected);
    }

    private void requireRecoveryTarget(boolean lock) {
        var db=adapter.catalog.db;
        var suffix=lock?" FOR UPDATE":"";
        if(!List.of(adapter.connection.targetDigest()).equals(db.queryForList(
                "SELECT target_digest FROM capability_native_target WHERE id=1"+suffix,String.class))) throw conflict();
        if(!db.queryForList("""
            SELECT resource_path FROM capability_native_binding WHERE capability_id=? OR resource_path IN (?,?,?)
            """+suffix,String.class,binding.job().capabilityId(),objects.path(Resource.FORMAL),objects.path(Resource.EXTENSION),
            objects.path(Resource.INTERNAL)).isEmpty()) throw conflict();
    }

    private Map<Resource,RecoveryObject> recoveryExpected(LegacyMcpProtectedQueue.RecoveryLease lease,boolean lock) {
        var keys=adapter.catalog.db.queryForList("SELECT step_key FROM capability_native_step WHERE job_id=?"+(lock?" FOR UPDATE":""),
            String.class,lease.id());
        if(keys.isEmpty() || keys.stream().anyMatch(key->java.util.Arrays.stream(Step.values()).noneMatch(step->step.key().equals(key))
                && RECOVERY_ORDER.stream().noneMatch(resource->recoveryKey(resource).equals(key))))
            throw conflict();
        var expected=new java.util.EnumMap<Resource,RecoveryObject>(Resource.class);
        for(var step:Step.values()) {
            var entry=row(step,lock);
            if(entry==null) continue;
            requireIntent(step,entry);
            var state=entry.get("state");
            var uid=entry.get("applied_uid");
            var version=entry.get("protected_receipt_version");
            if("PLANNED".equals(state) && uid==null && version==null) continue;
            var admitted=step.create()?"CREATING":step.remove()?"DELETED":"UPDATED";
            if(!("APPLIED".equals(state)||admitted.equals(state)) || !(version instanceof String v) || !validVersion(v))
                throw conflict();
            if(step.remove()) {
                if(uid!=null) throw conflict();
                expected.remove(step.resource);
            } else {
                if(!(uid instanceof String id) || !step.create() && !id.equals(baselineUid(step))) throw conflict();
                expected.put(step.resource,new RecoveryObject(step.create()?Form.MOUNTED:Form.RETIRED,
                    new LegacyMcpProtectedNativeObjects.Identity(id,v)));
            }
        }
        boolean earlierResourcePresent=false;
        for(var resource:RECOVERY_ORDER) {
            var receipt=nativeStep(recoveryKey(resource),lock);
            var original=expected.get(resource);
            if(receipt!=null) {
                if(earlierResourcePresent || original==null) throw conflict();
                requireRecoveryDelete(resource,original,receipt,"DELETED");
                expected.remove(resource);
            } else if(original!=null) earlierResourcePresent=true;
        }
        return expected;
    }

    private String recoveryKey(Resource resource){return PREFIX+"CANCEL_"+resource.name();}

    private Map<String,Object> recoveryBaseline(Resource resource,RecoveryObject original) {
        return Map.of("document",objects.document(resource,original.form()),"uid",original.identity().uid(),
            "resourceVersion",original.identity().version());
    }

    private String recoveryContext(Resource resource){return binding.job().jobId()+":"+recoveryKey(resource);}

    private void requireRecoveryDelete(Resource resource,RecoveryObject original,Map<String,Object> row,String state) {
        var baseline=digest(recoveryBaseline(resource,original));
        if(row==null || !state.equals(row.get("state")) || !objects.path(resource).equals(row.get("resource_path"))
            || !Boolean.FALSE.equals(row.get("shared_resource")) || !original.identity().uid().equals(row.get("resource_uid"))
            || !original.identity().version().equals(row.get("protected_receipt_version")) || row.get("applied_uid")!=null
            || !baseline.equals(row.get("baseline_digest")) || !digest(null).equals(row.get("desired_digest"))) throw conflict();
        var vault=adapter.catalog.vault;
        var context=recoveryContext(resource);
        if(!baseline.equals(digest(adapter.json.readValue(vault.decrypt((String)row.get("encrypted_baseline"),context),Map.class)))
            || !"null".equals(vault.decrypt((String)row.get("encrypted_target"),context))) throw conflict();
    }

    private void recordRecoveryDelete(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer,
                                      Resource resource,RecoveryObject original) {
        var catalog=adapter.catalog;
        var baseline=recoveryBaseline(resource,original);
        var context=recoveryContext(resource);
        catalog.tx.executeWithoutResult(tx->{
            requireRecovery(lease,writer,true);
            if(nativeStep(recoveryKey(resource),true)!=null || catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                    baseline_digest,desired_digest,encrypted_baseline,encrypted_target,state,protected_receipt_version)
                VALUES(?,?,?,FALSE,?,?,?,?,?,'DELETING',?)
                """,lease.id(),recoveryKey(resource),objects.path(resource),original.identity().uid(),digest(baseline),digest(null),
                catalog.vault.encrypt(encode(baseline),context),catalog.vault.encrypt("null",context),original.identity().version())!=1)
                throw conflict();
        });
    }

    private void confirmRecoveryDelete(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer,
                                       Resource resource,RecoveryObject original) {
        var catalog=adapter.catalog;
        catalog.tx.executeWithoutResult(tx->{
            requireRecovery(lease,writer,true);
            requireRecoveryDelete(resource,original,nativeStep(recoveryKey(resource),true),"DELETING");
            if(catalog.db.update("""
                UPDATE capability_native_step SET state='DELETED' WHERE job_id=? AND step_key=? AND state='DELETING'
                """,lease.id(),recoveryKey(resource))!=1) throw conflict();
        });
    }

    record RecoveryPreview(String attempt, LegacyMcpProtectedPreviewStage.Target target) {
        RecoveryPreview {
            if(attempt==null || !attempt.matches("probe-[0-9a-f]{32}") || target==null) throw conflict();
        }
        @Override public String toString(){return "Protected recovery preview identity";}
    }

    /** Missing identity on an already reserved attempt is uncertain, not an untouched preview. */
    Optional<RecoveryPreview> recoveryPreview(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer) {
        var job=requireRecovery(lease,writer);
        var attempt=(String)job.get("legacy_mcp_probe_attempt");
        var epoch=(String)job.get("legacy_mcp_probe_owner_epoch");
        var generation=(String)job.get("legacy_mcp_probe_target_generation");
        if(attempt==null && epoch==null && generation==null) return Optional.empty();
        return Optional.of(new RecoveryPreview(attempt,new LegacyMcpProtectedPreviewStage.Target(epoch,generation)));
    }

    private Map<String,Object> requireRecovery(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer) {
        return requireRecovery(lease,writer,false);
    }

    private Map<String,Object> requireRecovery(LegacyMcpProtectedQueue.RecoveryLease lease,NativeMutationLease.Handle writer,boolean lock) {
        if(!binding.job().jobId().equals(lease.id()) || !writer.uses(adapter.catalog.db)
            || !List.of(LegacyMcpProtectedReleaseAdmission.PHASE,LegacyMcpProtectedReleaseAdmission.PREPARE,
                LegacyMcpReleaseProbePermit.PHASE,RETIRE_PHASE).contains(lease.phase())) throw conflict();
        writer.requireCurrent(lease.id(),lock);
        return requireLease(lease.phase(),true,lease.token(),lock,true);
    }

    record Receipt(String uid,String version,String desiredDigest) {}

    Map<Step,Receipt> retiredReceipts(boolean lock) {
        var result=new java.util.EnumMap<Step,Receipt>(Step.class);
        for(var step:Step.values()) {
            var row=row(step,lock);
            requireIntent(step,row);
            requireAppliedReceipt(step,row);
            var uid=(String)row.get("applied_uid");
            if(step==Step.NARROW && !baselineUid(step).equals(uid)) throw conflict();
            result.put(step,new Receipt(uid,(String)row.get("protected_receipt_version"),(String)row.get("desired_digest")));
        }
        return Map.copyOf(result);
    }

    /** Store the two surviving identities and publish in one SQL transaction. Do not reroute traffic
     * or grant application access here. This is not the dispatcher or a recovery path. */
    void commitRetiredPublication(LegacyMcpProtectedRetirementStage.VerifiedRetirement proof) {
        if(TransactionSynchronizationManager.isActualTransactionActive() || proof.journal!=this) throw conflict();
        var catalog=adapter.catalog;
        var scope=binding.job();
        String token=proof.token;
        var writer=proof.writer;
        var formal=binding.approved().route().publicRoute().publicPrefix();
        var internal="/mcp-servers/"+LegacyMcpRevision.previewName(scope.jobId());
        catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(scope.jobId(),true);
            // Membership is checked under the same locks as admission, without inserting or repairing claims.
            new OperationClaims(catalog).requireReservedMounts(scope.capabilityId(),List.of(formal,internal));
            var current=requireLease(RETIRE_PHASE,true,token,true);
            requireAttempt(current,proof.attempt);
            if(!proof.receipts.equals(retiredReceipts(true))) throw conflict();
            if(!List.of(adapter.connection.targetDigest()).equals(catalog.db.queryForList("""
                SELECT target_digest FROM capability_native_target WHERE id=1 FOR UPDATE
                """,String.class))) throw conflict();
            if(!catalog.db.queryForList("""
                SELECT resource_path FROM capability_native_binding
                WHERE capability_id=? OR resource_path IN (?,?,?) FOR UPDATE
                """,String.class,scope.capabilityId(),objects.path(Resource.FORMAL),objects.path(Resource.EXTENSION),
                objects.path(Resource.INTERNAL)).isEmpty()) throw conflict();
            for(var step:List.of(Step.FORMAL,Step.NARROW)) {
                var form=step==Step.FORMAL?Form.MOUNTED:Form.RETIRED;
                if(catalog.db.update("""
                    INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?)
                    """,scope.capabilityId(),objects.path(step.resource),proof.receipts.get(step).uid(),
                    adapter.digest(objects.document(step.resource,form)))!=1) throw conflict();
            }
            if(catalog.db.update("DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?",internal,scope.capabilityId())!=1
                || catalog.db.update("""
                    UPDATE capability_revision SET state='RELEASED' WHERE id=? AND capability_id=? AND state='RELEASING'
                    """,scope.revisionId(),scope.capabilityId())!=1
                || catalog.db.update("""
                    UPDATE capability SET active_revision_id=?,status='PUBLISHED',health_state='HEALTHY',first_review_approved=TRUE,
                      active_operation_id=NULL,version=version+1
                    WHERE id=? AND type='MCP' AND status='PUBLISHING' AND active_operation_id=? AND active_revision_id IS NULL
                    """,scope.revisionId(),scope.capabilityId(),scope.jobId())!=1) throw conflict();
            catalog.audit((String)current.get("actor_id"),"capability.release.complete",scope.capabilityId());
            // Recheck both SQL clocks at the end of the reversible commit window.
            writer.requireCurrent(scope.jobId(),true);
            if(catalog.db.update("""
                UPDATE capability_job SET state='SUCCEEDED',phase='COMPLETE',error_code=NULL,lease_token=NULL,lease_until=NULL
                WHERE id=? AND state='EXECUTING' AND phase=? AND execution_profile=? AND BINARY lease_token=BINARY ?
                  AND lease_until>CURRENT_TIMESTAMP(6)
                """,scope.jobId(),RETIRE_PHASE,LegacyMcpProtectedReleaseAdmission.PROFILE,token)!=1) throw conflict();
        });
    }

    String retirementAttempt(String token,NativeMutationLease.Handle writer) {
        writer.requireCurrent(binding.job().jobId(),false);
        var attempt=requireLease(RETIRE_PHASE,true,token,false).get("legacy_mcp_probe_attempt");
        if(!(attempt instanceof String value) || !value.matches("probe-[0-9a-f]{32}")) throw conflict();
        return value;
    }

    private void verifySet(Step fence,String token,List<Step> steps) {
        verifySet(fence.phase(),true,token,steps);
    }

    private void verifySet(String phase,boolean noPermit,String token,List<Step> steps) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        requireLease(phase,noPermit,token,false);
        for (var step:steps) {
            var receipt=row(step);
            requireIntent(step,receipt);
            if (!"APPLIED".equals(receipt.get("state"))) throw conflict();
        }
        verifyInventory();
        for (var step:steps) verifyApplied(step,row(step),read(step.resource));
        requireLease(phase,noPermit,token,false);
    }

    private void verifyInventory() {
        var known=new java.util.EnumMap<Resource,String>(Resource.class);
        var removal=row(Step.REMOVE_INTERNAL);
        if (removal!=null) requireIntent(Step.REMOVE_INTERNAL,removal);
        for (var step:List.of(Step.FORMAL,Step.INTERNAL)) {
            if (step==Step.INTERNAL && removal!=null && AFTER_DELETE.contains(removal.get("state"))) continue;
            var mounted=row(step);
            if (mounted==null) continue;
            requireIntent(step,mounted);
            if (List.of("CREATING","APPLIED").contains(mounted.get("state")) && mounted.get("applied_uid") instanceof String uid)
                known.put(step.resource,uid);
        }
        var observed=inventory.protectedLegacyMounts(binding.job().capabilityId(),objects,known);
        for (var kind:List.of(Resource.FORMAL,Resource.INTERNAL)) {
            var live=read(kind);
            var expected=observed.get(kind);
            if (expected==null ? live!=null : !expected.equals(objects.require(kind,Form.MOUNTED,live,expected.uid())))
                throw conflict();
        }
    }

    private void recheckBeforeWrite(Step step,Runnable checkpoint,Runnable beforeWrite) {
        checkpoint.run();
        beforeWrite.run();
        checkpoint.run();
        verifyInventory();
        // Independent checks can take time. Never rely on dependencies read before those checks.
        requireDependencies(step);
    }

    private void requireDependencies(Step step) {
        var dependencies=switch(step) {
            case EXTENSION -> List.<Step>of();
            case FORMAL -> List.of(Step.EXTENSION);
            case INTERNAL -> List.of(Step.EXTENSION,Step.FORMAL);
            case NARROW -> List.of(Step.FORMAL,Step.INTERNAL);
            case REMOVE_INTERNAL -> List.of(Step.FORMAL,Step.NARROW);
        };
        for (var prior:dependencies) verifyApplied(prior,row(prior),read(prior.resource));
    }

    private static void requireUnambiguous(Map<String,Object> row) {
        var state=row.get("state");
        if ("CREATING".equals(state) && row.get("applied_uid")==null
            || "UPDATING".equals(state) || "DELETING".equals(state)) throw conflict();
    }

    private void verifyApplied(Step step,Map<String,Object> row,Map<String,Object> live) {
        requireIntent(step,row);
        requireAppliedReceipt(step,row);
        if (step.remove()) {
            if (live!=null || row.get("applied_uid")!=null) throw conflict();
        } else {
            var uid=(String)row.get("applied_uid");
            if (uid==null || uid.isBlank() || !step.create() && !uid.equals(baselineUid(step))) throw conflict();
            objects.require(step.resource,step.create()?Form.MOUNTED:Form.RETIRED,live,uid);
        }
    }

    private void requireIntent(Step step,Map<String,Object> row) {
        if (row==null || !objects.path(step.resource).equals(row.get("resource_path"))
            || !Objects.equals(baselineUid(step),row.get("resource_uid"))
            || !digest(baseline(step)).equals(row.get("baseline_digest")) || !digest(target(step)).equals(row.get("desired_digest"))
            || !digest(open(step,row,"encrypted_baseline")).equals(row.get("baseline_digest"))
            || !digest(open(step,row,"encrypted_target")).equals(row.get("desired_digest"))) throw conflict();
    }

    private String baselineUid(Step step) {
        if (step.create()) return null;
        var prior=step.remove()?Step.INTERNAL:Step.EXTENSION;
        var row=row(prior);
        requireIntent(prior,row);
        requireAppliedReceipt(prior,row);
        return (String)row.get("applied_uid");
    }

    private Map<String,Object> baseline(Step step){return step.create()?null:objects.document(step.resource,Form.MOUNTED);}
    private Map<String,Object> target(Step step){return step.remove()?null:objects.document(step.resource,step.create()?Form.MOUNTED:Form.RETIRED);}
    private Map<String,Object> read(Resource resource){return adapter.protectedLegacyRead(objects,resource);}
    private String digest(Object value){return adapter.hashing.digest(value);}
    private String journalContext(Step step){return binding.job().jobId()+":"+step.key();}
    private String seal(Step step,Object value){return adapter.catalog.vault.encrypt(encode(value),journalContext(step));}
    private Object open(Step step,Map<String,Object> row,String column){
        return adapter.json.readValue(adapter.catalog.vault.decrypt((String)row.get(column),journalContext(step)),Map.class);
    }
    private Map<String,Object> row(Step step){return row(step,false);}
    private Map<String,Object> row(Step step,boolean lock){
        return nativeStep(step.key(),lock);
    }
    private Map<String,Object> nativeStep(String key,boolean lock){
        var rows=adapter.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?"
            +(lock?" FOR UPDATE":""),binding.job().jobId(),key);
        return rows.isEmpty()?null:rows.getFirst();
    }
    private void change(Step step,String token,NativeMutationLease.Handle writer,String oldState,String oldUid,String state,String uid) {
        persist(step,token,writer,()->adapter.catalog.db.update("""
            UPDATE capability_native_step SET state=?,applied_uid=?
            WHERE job_id=? AND step_key=? AND state=? AND applied_uid <=> ? AND protected_receipt_version IS NULL
            """,state,uid,binding.job().jobId(),step.key(),oldState,oldUid));
    }
    private void confirm(Step step,String token,NativeMutationLease.Handle writer,String oldState,String state,String uid,String version) {
        if (!validVersion(version)) throw conflict();
        persist(step,token,writer,()->adapter.catalog.db.update("""
            UPDATE capability_native_step SET state=?,applied_uid=?,protected_receipt_version=?
            WHERE job_id=? AND step_key=? AND state=? AND applied_uid IS NULL AND protected_receipt_version IS NULL
            """,state,uid,version,binding.job().jobId(),step.key(),oldState));
    }
    private void finish(Step step,String token,NativeMutationLease.Handle writer,String oldState,String uid,String version) {
        if (!validVersion(version)) throw conflict();
        persist(step,token,writer,()->adapter.catalog.db.update("""
            UPDATE capability_native_step SET state='APPLIED'
            WHERE job_id=? AND step_key=? AND state=? AND applied_uid <=> ? AND protected_receipt_version=?
            """,binding.job().jobId(),step.key(),oldState,uid,version));
    }
    private static boolean validVersion(Object value) {
        return value instanceof String text && text.matches("[\\x21-\\x7e]{1,256}");
    }
    private void requireAppliedReceipt(Step step,Map<String,Object> row) {
        if (!"APPLIED".equals(row.get("state")) || !validVersion(row.get("protected_receipt_version"))) throw conflict();
        var uid=row.get("applied_uid");
        if (step.remove() ? uid!=null : !(uid instanceof String text) || text.isBlank()) throw conflict();
    }
    private void persist(Step step,String token,NativeMutationLease.Handle writer,java.util.function.IntSupplier write) {
        adapter.catalog.tx.executeWithoutResult(tx->{
            requireWriter(step,token,writer,true);
            if (write.getAsInt()!=1) throw conflict();
        });
    }
    private void requireWriter(Step step,String token,NativeMutationLease.Handle writer,boolean lock) {
        writer.requireCurrent(binding.job().jobId(),lock);
        requireLease(step.phase(),!step.create(),token,lock);
    }

    private Map<String,Object> requireLease(String phase,boolean noPermit,String token,boolean lock) {
        return requireLease(phase,noPermit,token,lock,false);
    }

    private Map<String,Object> requireLease(String phase,boolean noPermit,String token,boolean lock,boolean recovery) {
        if (token==null || token.isBlank()) throw conflict();
        var scope=binding.job();
        var rows=adapter.catalog.db.queryForList("""
            SELECT j.actor_id,j.legacy_mcp_protected_binding,j.legacy_mcp_probe_attempt,j.legacy_mcp_probe_owner_epoch,
                   j.legacy_mcp_probe_target_generation,r.snapshot_json,r.legacy_mcp_intent,r.config_digest
            FROM capability_job j
            JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
            JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id
            JOIN capability_mcp_mount_claim formal ON formal.capability_id=c.id AND formal.path=?
            JOIN capability_mcp_mount_claim preview ON preview.capability_id=c.id AND preview.path=?
            WHERE j.id=? AND j.capability_id=? AND j.revision_id=? AND j.kind='RELEASE' AND j.execution_profile=?
              AND j.previous_revision_id IS NULL AND c.active_revision_id IS NULL AND c.type='MCP' AND c.status='PUBLISHING'
              AND r.state='RELEASING' AND j.phase=? AND j.state=? AND BINARY j.lease_token=BINARY ?
              AND j.lease_until>CURRENT_TIMESTAMP(6)
            """+(!noPermit?"":" AND NOT EXISTS (SELECT 1 FROM legacy_mcp_release_probe_permit p WHERE p.job_id=j.id)")
            +(lock?" FOR UPDATE":""),binding.approved().route().publicRoute().publicPrefix(),
            "/mcp-servers/"+LegacyMcpRevision.previewName(scope.jobId()),scope.jobId(),scope.capabilityId(),scope.revisionId(),
            LegacyMcpProtectedReleaseAdmission.PROFILE,phase,recovery?"ROLLING_BACK":"EXECUTING",token);
        if (rows.size()!=1) throw conflict();
        var current=rows.getFirst();
        binding.requireCurrent(adapter.catalog.vault,(String)current.get("legacy_mcp_protected_binding"));
        // A sealed owner and both claims are necessary, but cannot authorize a modified revision.
        try {
            var snapshot=CapabilityModels.decode((String)current.get("snapshot_json"));
            var intent=new LegacyMcpRevision(adapter.catalog).open(scope.revisionId(),snapshot,current);
            if (!intent.entries().equals(List.of(new LegacyMcpRevision.Entry(scope.interfaceId(),binding.approved())))) throw conflict();
        } catch (ApiException | tools.jackson.core.JacksonException invalid) { throw conflict(); }
        return current;
    }
}
