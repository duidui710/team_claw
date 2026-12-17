package com.ciic.platform;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** Durable admission for a protected old-protocol release, separate from both exact routes and
 * the direct-route diagnostic executor. This neither dispatches the job nor writes native resources. */
final class LegacyMcpProtectedReleaseAdmission {
    static final String PROFILE = "LEGACY_MCP_PROTECTED_RELEASE";
    static final String PHASE = "LEGACY_VERIFY_PROTECTED_OWNER";
    static final String PREPARE = "LEGACY_PREPARE_PROTECTED_MOUNTS";
    private final CapabilityCatalog catalog;

    LegacyMcpProtectedReleaseAdmission(CapabilityCatalog catalog) { this.catalog = catalog; }

    /** The caller owns authorization, review and idempotency and publishes its active job pointer
     * in the same transaction. The observation must be deployment-owned, never from the form. */
    void reserve(String jobId, String capability, String actor, String revision, String previous,
                 LegacyMcpProtectedReleaseBinding.Owner observed) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected legacy MCP admission requires the catalog transaction");
        requireAvailableCapability(capability,previous);
        var revisionReader=new LegacyMcpRevision(catalog);
        var inputs=revisionReader.releaseInputs(job(jobId,capability,revision,previous));
        reserveAttested(actor,inputs,revisionReader.verifyProtected(inputs,observed));
    }

    static Map<String,Object> job(String jobId,String capability,String revision,String previous) {
        var job = new HashMap<String,Object>(Map.of("id",jobId,"kind","RELEASE","capability_id",capability,"revision_id",revision));
        job.put("previous_revision_id",previous);
        return job;
    }

    /** All external I/O is already complete; compare the sealed SQL inputs again under the lock. */
    void reserveAttested(String actor,LegacyMcpRevision.ReleaseInputs inputs,LegacyMcpProtectedReleaseBinding binding) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected legacy MCP admission requires the catalog transaction");
        var scope=binding.job();
        String jobId=scope.jobId(),capability=scope.capabilityId(),revision=scope.revisionId(),previous=scope.previousRevisionId();
        requireAvailableCapability(capability,previous);
        if (!scope.equals(inputs.scope()) || !binding.approved().equals(inputs.plan())
            || !inputs.equals(new LegacyMcpRevision(catalog).releaseInputs(job(jobId,capability,revision,previous))))
            throw conflict();
        if (!catalog.db.queryForList("SELECT id FROM capability_job WHERE id=?",String.class,jobId).isEmpty())
            throw new ApiException(409,"LEGACY_MCP_ENROLLMENT_ALREADY_USED","该旧版 MCP 部署已用于一次发布。请管理员重新登记发布后重试");
        var mounts = mounts(binding);
        String seal = binding.seal(catalog.vault);
        new OperationClaims(catalog).check(capability,new CapabilityModels.Snapshot(List.of()),mounts,true);
        if (catalog.db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,
                phase,execution_profile,legacy_mcp_protected_binding)
            VALUES(?,?,?,'RELEASE',?,?,?,?,?)
            """,jobId,capability,actor,revision,previous,PHASE,PROFILE,seal) != 1) throw conflict();
    }

    private void requireAvailableCapability(String capability,String previous) {
        var capabilityRow = catalog.revisionRow("""
            SELECT type,status,active_revision_id,active_operation_id FROM capability WHERE id=? FOR UPDATE
            """,capability);
        if (!"MCP".equals(capabilityRow.get("type")) || capabilityRow.get("active_operation_id") != null
            || !Objects.equals(previous, capabilityRow.get("active_revision_id"))
            || (previous == null ? !"DRAFT".equals(capabilityRow.get("status")) : !"PUBLISHED".equals(capabilityRow.get("status"))))
            throw conflict();
    }

    /** Reconstruct with a fresh observer result on execution/retry. A changed lease, mount, source,
     * owner or ciphertext does not authorize a new binding or fallback to a direct route. */
    LegacyMcpProtectedReleaseBinding requireCurrent(Map<String,Object> job, String token,
                                      LegacyMcpProtectedReleaseBinding.Owner observed) {
        if (!PHASE.equals(job.get("phase")) || !PROFILE.equals(job.get("execution_profile"))
            || token == null || token.isBlank()) throw conflict();
        var binding = new LegacyMcpRevision(catalog).protectedReleaseBinding(job,observed);
        binding.requireCurrent(catalog.vault,currentSeal(binding.job(), mounts(binding), token, OwnerPhase.VERIFY, false));
        return binding;
    }

    private static List<LegacyMcpRoute> mounts(LegacyMcpProtectedReleaseBinding binding) {
        var plan = binding.approved().route();
        return List.of(plan.publicRoute(),plan.preview(LegacyMcpRevision.previewName(binding.job().jobId())));
    }

    enum OwnerPhase {
        VERIFY(PHASE), MOUNT(PREPARE);
        private final String value;
        OwnerPhase(String value){this.value=value;}
    }

    record OwnerCheck(Map<String,Object> job, LegacyMcpRevision.ReleaseInputs inputs, String seal, OwnerPhase phase) {
        @Override public String toString(){return "Legacy MCP owner stage fence";}
    }

    OwnerCheck beginOwnerCheck(String jobId,String token,OwnerPhase phase) {
        if (jobId==null || !jobId.matches("release-[0-9a-f]{32}") || token==null || token.isBlank()) throw conflict();
        var rows=catalog.db.queryForList("""
            SELECT id,capability_id,revision_id,previous_revision_id,kind FROM capability_job
            WHERE id=? AND kind='RELEASE' AND execution_profile=? AND phase=? AND state='EXECUTING'
              AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)
            """,jobId,PROFILE,phase.value,token);
        if (rows.size()!=1)throw conflict();
        var job=java.util.Collections.unmodifiableMap(rows.getFirst());
        var inputs=new LegacyMcpRevision(catalog).releaseInputs(job);
        var seal=currentSeal(inputs.scope(),mounts(inputs),token,phase,false);
        return new OwnerCheck(job,inputs,seal,phase);
    }

    void requireOwnerCheck(OwnerCheck check,String token) {
        if (!check.seal().equals(currentSeal(check.inputs().scope(),mounts(check.inputs()),token,check.phase(),false))) throw conflict();
    }

    void requireMountCheck(OwnerCheck check,String token,LegacyMcpProtectedReleaseBinding verified) {
        if (check.phase()!=OwnerPhase.MOUNT) throw conflict();
        verified.requireCurrent(catalog.vault,check.seal());
        requireOwnerCheck(check,token);
        if (!check.inputs().equals(new LegacyMcpRevision(catalog).releaseInputs(check.job()))) throw conflict();
        requireOwnerCheck(check,token);
    }

    void advanceOwnerCheck(OwnerCheck check,String token,LegacyMcpProtectedReleaseBinding verified) {
        if (check.phase()!=OwnerPhase.VERIFY) throw conflict();
        verified.requireCurrent(catalog.vault,check.seal());
        catalog.tx.executeWithoutResult(tx->{
            var inputs=check.inputs();
            if (!check.seal().equals(currentSeal(inputs.scope(),mounts(inputs),token,check.phase(),true))
                || !inputs.equals(new LegacyMcpRevision(catalog).releaseInputs(check.job()))) throw conflict();
            if (catalog.db.update("""
                UPDATE capability_job SET phase=?,error_code=NULL WHERE id=? AND kind='RELEASE' AND execution_profile=?
                  AND phase=? AND state='EXECUTING' AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)
                """,PREPARE,inputs.scope().jobId(),PROFILE,PHASE,token)!=1) throw conflict();
        });
    }

    private static List<LegacyMcpRoute> mounts(LegacyMcpRevision.ReleaseInputs inputs) {
        var plan=inputs.plan().route();
        return List.of(plan.publicRoute(),plan.preview(LegacyMcpRevision.previewName(inputs.scope().jobId())));
    }

    private String currentSeal(LegacyMcpProtectedReleaseBinding.Scope scope, List<LegacyMcpRoute> mounts, String token, OwnerPhase phase, boolean lock) {
        var rows = catalog.db.queryForList("""
            SELECT j.legacy_mcp_protected_binding FROM capability_job j
            JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
            JOIN capability_revision r ON r.capability_id=c.id AND r.id=j.revision_id
            JOIN capability_mcp_mount_claim formal ON formal.capability_id=c.id AND formal.path=?
            JOIN capability_mcp_mount_claim preview ON preview.capability_id=c.id AND preview.path=?
            WHERE j.id=? AND j.capability_id=? AND j.revision_id=? AND j.previous_revision_id <=> ?
              AND c.active_revision_id <=> j.previous_revision_id AND c.status='PUBLISHING' AND r.state='RELEASING'
              AND j.kind='RELEASE' AND j.execution_profile=? AND j.phase=? AND j.state='EXECUTING'
              AND j.lease_token=? AND j.lease_until>CURRENT_TIMESTAMP(6)
            """+(lock?" FOR UPDATE":""),String.class,mounts.getFirst().publicPrefix(),mounts.getLast().publicPrefix(),scope.jobId(),
            scope.capabilityId(),scope.revisionId(),scope.previousRevisionId(),PROFILE,phase.value,token);
        if (rows.size() != 1 || rows.getFirst()==null || rows.getFirst().isBlank()) throw conflict();
        return rows.getFirst();
    }
}
