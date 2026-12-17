package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** SQL-only cancellation of an untouched protected first release, not native compensation. */
final class LegacyMcpProtectedCancellation {
    private final CapabilityCatalog catalog;

    LegacyMcpProtectedCancellation(CapabilityCatalog catalog) { this.catalog=catalog; }

    /** Called after the request is recorded, while its job row is still locked. An ineligible job
     * keeps the durable cancellation request for the dedicated recovery path. */
    void restoreIfUnwritten(String id) {
        if(id==null || !id.matches("release-[0-9a-f]{32}")
            || !TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        var jobs=catalog.db.queryForList("""
            SELECT actor_id,capability_id,revision_id FROM capability_job
            WHERE id=? AND execution_profile=? AND kind='RELEASE' AND state='ROLLBACK_REQUESTED'
              AND phase IN (?,?) AND previous_revision_id IS NULL AND legacy_mcp_protected_binding IS NOT NULL
              AND legacy_mcp_probe_attempt IS NULL AND lease_token IS NULL AND lease_until IS NULL FOR UPDATE
            """, id,LegacyMcpProtectedReleaseAdmission.PROFILE,LegacyMcpProtectedReleaseAdmission.PHASE,
            LegacyMcpProtectedReleaseAdmission.PREPARE);
        if(jobs.isEmpty()) return;
        var job=jobs.getFirst();
        String capability=(String)job.get("capability_id"), revision=(String)job.get("revision_id");
        single("""
            SELECT id FROM capability WHERE id=? AND type='MCP' AND status='PUBLISHING'
              AND active_operation_id=? AND active_revision_id IS NULL FOR UPDATE
            """,capability,id);
        var candidate=single("""
            SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=? AND state='RELEASING' FOR UPDATE
            """,revision,capability);
        // A writer must persist its intent under the same job-row fence before sending native I/O.
        // Any trace of a step, even without a successful response, rules out this SQL-only path.
        if(!catalog.db.queryForList("SELECT step_key FROM capability_native_step WHERE job_id=? FOR UPDATE",id).isEmpty()
            || !catalog.db.queryForList("SELECT job_id FROM legacy_mcp_release_probe_permit WHERE job_id=? FOR UPDATE",id).isEmpty()
            || !catalog.db.queryForList("SELECT resource_path FROM capability_native_binding WHERE capability_id=? FOR UPDATE",capability).isEmpty())
            return;
        var snapshot=CapabilityModels.decode((String)candidate.get("snapshot_json"));
        var entries=new LegacyMcpRevision(catalog).load(revision,snapshot).entries();
        if(snapshot.interfaces().size()!=1 || entries.size()!=1) throw conflict();
        var plan=entries.getFirst().binding().route();
        var paths=List.of(plan.publicRoute().publicPrefix(),plan.preview(LegacyMcpRevision.previewName(id)).publicPrefix());
        try {
            new OperationClaims(catalog).requireReservedMounts(capability,paths);
        } catch (ApiException e) {
            // This check only obtained locks. Preserve the request without releasing either
            // path when stored ownership is no longer what the release reserved.
            if("PATH_CONFLICT".equals(e.code)) return;
            throw e;
        }
        for(var path:paths) if(catalog.db.update("""
            DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?
            """,path,capability)!=1) throw conflict();
        if(catalog.db.update("UPDATE capability_revision SET state='READY' WHERE id=?",revision)!=1
            || catalog.db.update("""
                UPDATE capability SET status='DRAFT',health_state='UNKNOWN',active_operation_id=NULL,version=version+1 WHERE id=?
                """,capability)!=1
            || catalog.db.update("""
                UPDATE capability_job SET state='CANCELLED',phase='RESTORED',error_code=NULL WHERE id=?
                """,id)!=1) throw conflict();
        catalog.audit((String)job.get("actor_id"),"capability.operation.restored",capability);
    }

    private Map<String,Object> single(String sql,Object... parameters) {
        var rows=catalog.db.queryForList(sql,parameters);
        if(rows.size()!=1) throw conflict();
        return rows.getFirst();
    }
}
