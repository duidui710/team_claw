package com.ciic.platform;

import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseAdmission.*;

/** Separate leases for untouched publication and for explicitly requested first-release recovery.
 * A recovery lease can never resume publication or issue a probe permit. */
final class LegacyMcpProtectedQueue {
    // One owner observation may take 23 seconds. Renew ahead of subsequent bounded I/O,
    // never after losing ownership. The shared native writer has its own lease.
    private static final int LEASE_SECONDS = 75;
    static final String RECOVERY_REQUIRED = "LEGACY_MCP_PROTECTED_RECOVERY_REQUIRED";
    private static final String UNTOUCHED = """
        j.legacy_mcp_probe_attempt IS NULL
          AND NOT EXISTS(SELECT 1 FROM capability_native_step n WHERE n.job_id=j.id)
          AND NOT EXISTS(SELECT 1 FROM legacy_mcp_release_probe_permit p WHERE p.job_id=j.id)
          AND NOT EXISTS(SELECT 1 FROM capability_native_binding b WHERE b.capability_id=j.capability_id)
        """;
    private static final String HELD = """
        j.id=? AND j.execution_profile=? AND j.kind='RELEASE' AND j.state='EXECUTING'
          AND BINARY j.lease_token=BINARY ? AND j.lease_until>CURRENT_TIMESTAMP(6)
        """;
    private static final String RECOVERING = """
        j.id=? AND j.execution_profile=? AND j.kind='RELEASE' AND j.state='ROLLING_BACK'
          AND j.previous_revision_id IS NULL AND j.legacy_mcp_protected_binding IS NOT NULL
          AND BINARY j.lease_token=BINARY ? AND j.lease_until>CURRENT_TIMESTAMP(6)
          AND NOT EXISTS(SELECT 1 FROM legacy_mcp_release_probe_permit p WHERE p.job_id=j.id)
        """;
    private final CapabilityCatalog catalog;

    record Lease(String id, String phase, String token) {
        @Override public String toString() { return "Protected release lease"; }
    }

    record RecoveryLease(String id, String phase, String token) {
        @Override public String toString() { return "Protected recovery lease"; }
    }

    LegacyMcpProtectedQueue(CapabilityCatalog catalog) { this.catalog=catalog; }

    Lease claim() {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected claim requires a separate transaction");
        parkExpiredUncertain();
        return catalog.tx.execute(tx->{
            var rows=catalog.db.queryForList("""
                SELECT j.id,j.phase FROM capability_job j
                WHERE j.execution_profile=? AND j.kind='RELEASE' AND j.previous_revision_id IS NULL
                  AND j.legacy_mcp_protected_binding IS NOT NULL AND j.phase IN (?,?)
                  AND j.state IN ('ACCEPTED','RETRY_WAIT','EXECUTING') AND j.next_run_at<=CURRENT_TIMESTAMP(6)
                  AND (j.lease_until IS NULL OR j.lease_until<=CURRENT_TIMESTAMP(6))
                  AND
                """+UNTOUCHED+"ORDER BY j.created_at,j.id LIMIT 1 FOR UPDATE SKIP LOCKED",PROFILE,PHASE,PREPARE);
            if(rows.isEmpty()) return null;
            var row=rows.getFirst();
            var lease=new Lease((String)row.get("id"),(String)row.get("phase"),KeyVault.id("lease"));
            if(catalog.db.update("""
                UPDATE capability_job SET state='EXECUTING',lease_token=?,
                  lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),attempts=attempts+1 WHERE id=?
                """,lease.token(),LEASE_SECONDS,lease.id())!=1) throw lost();
            return lease;
        });
    }

    /** Claim only a previously authorized cancellation. Withdraw its internal permit in the same
     * commit as the new fence; retain all paths and receipts until native recovery is verified. */
    RecoveryLease claimRecovery() {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected recovery claim requires a separate transaction");
        return catalog.tx.execute(tx->{
            var rows=catalog.db.queryForList("""
                SELECT j.id,j.phase FROM capability_job j
                JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
                  AND c.type='MCP' AND c.status='PUBLISHING' AND c.active_revision_id IS NULL
                JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id AND r.state='RELEASING'
                WHERE j.execution_profile=? AND j.kind='RELEASE' AND j.previous_revision_id IS NULL
                  AND j.legacy_mcp_protected_binding IS NOT NULL AND j.phase IN (?,?,?,?)
                  AND j.state IN ('ROLLBACK_REQUESTED','ROLLING_BACK') AND j.next_run_at<=CURRENT_TIMESTAMP(6)
                  AND (j.lease_until IS NULL OR j.lease_until<=CURRENT_TIMESTAMP(6))
                ORDER BY j.created_at,j.id LIMIT 1 FOR UPDATE OF j SKIP LOCKED
                """,PROFILE,PHASE,PREPARE,LegacyMcpReleaseProbePermit.PHASE,LegacyMcpProtectedNativeJournal.RETIRE_PHASE);
            if(rows.isEmpty()) return null;
            var row=rows.getFirst();
            var lease=new RecoveryLease((String)row.get("id"),(String)row.get("phase"),KeyVault.id("lease"));
            if(catalog.db.update("""
                UPDATE capability_job SET state='ROLLING_BACK',lease_token=?,
                  lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)),attempts=attempts+1 WHERE id=?
                """,lease.token(),LEASE_SECONDS,lease.id())!=1) throw lost();
            catalog.db.update("DELETE FROM legacy_mcp_release_probe_permit WHERE job_id=?",lease.id());
            return lease;
        });
    }

    /** Reopen exactly the original binding for an authorized cancellation. Do not re-enroll a
     * replacement owner or read mutable upstream settings. The journal revalidates the binding,
     * current revision, both claims, writer and native receipts before each side effect. */
    LegacyMcpProtectedReleaseBinding recoveryBinding(RecoveryLease lease) {
        var rows=catalog.db.queryForList("""
            SELECT j.capability_id,j.revision_id,j.legacy_mcp_protected_binding,
                   r.snapshot_json,r.legacy_mcp_intent,r.config_digest
            FROM capability_job j
            JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
              AND c.type='MCP' AND c.status='PUBLISHING' AND c.active_revision_id IS NULL
            JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id AND r.state='RELEASING'
            WHERE
            """+RECOVERING+" AND BINARY j.phase=BINARY ?",lease.id(),PROFILE,lease.token(),lease.phase());
        if(rows.size()!=1) throw lost();
        var row=rows.getFirst();
        var revision=(String)row.get("revision_id");
        var intent=new LegacyMcpRevision(catalog).open(revision,
            CapabilityModels.decode((String)row.get("snapshot_json")),row);
        if(intent.entries().size()!=1) throw LegacyMcpProtectedReleaseBinding.conflict();
        var entry=intent.entries().getFirst();
        var scope=new LegacyMcpProtectedReleaseBinding.Scope(lease.id(),(String)row.get("capability_id"),
            revision,null,entry.interfaceId());
        var binding=LegacyMcpProtectedReleaseBinding.open(catalog.vault,scope,(String)row.get("legacy_mcp_protected_binding"));
        if(!entry.binding().equals(binding.approved())) throw LegacyMcpProtectedReleaseBinding.conflict();
        return binding;
    }

    /** Use the same lock order as the publication journal; do not perform native I/O inside it. */
    void renewRecovery(RecoveryLease lease, NativeMutationLease.Handle writer) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected recovery renewal requires a separate transaction");
        if(!writer.uses(catalog.db)) throw new IllegalArgumentException("Protected writer belongs to another store");
        catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(lease.id(),true);
            writer.renew();
            if(catalog.db.update("""
                UPDATE capability_job j SET lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)) WHERE
                """+RECOVERING+" AND BINARY j.phase=BINARY ?",LEASE_SECONDS,lease.id(),PROFILE,lease.token(),lease.phase())!=1)
                throw lost();
        });
    }

    /** Surface an interrupted write or preview instead of leaving it forever marked as running.
     * This is not recovery: keep its durable journal and reservations, and never retry it here. */
    private void parkExpiredUncertain() {
        catalog.tx.executeWithoutResult(tx->{
            var ids=catalog.db.queryForList("""
                SELECT j.id FROM capability_job j
                WHERE j.execution_profile=? AND j.kind='RELEASE' AND j.previous_revision_id IS NULL
                  AND j.legacy_mcp_protected_binding IS NOT NULL AND j.state='EXECUTING'
                  AND j.lease_until<=CURRENT_TIMESTAMP(6) AND (j.phase NOT IN (?,?) OR NOT (
                """+UNTOUCHED+"""
                  )) ORDER BY j.lease_until,j.id LIMIT 1 FOR UPDATE SKIP LOCKED
                """,String.class,PROFILE,PHASE,PREPARE);
            if(!ids.isEmpty()&&catalog.db.update("""
                UPDATE capability_job SET state='BLOCKED',error_code=?,lease_token=NULL,lease_until=NULL WHERE id=?
                """,RECOVERY_REQUIRED,ids.getFirst())!=1) throw lost();
        });
    }

    void renew(Lease lease) {
        if(catalog.db.update("""
            UPDATE capability_job j SET lease_until=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)) WHERE
            """+HELD,LEASE_SECONDS,lease.id(),PROFILE,lease.token())!=1) throw lost();
    }

    /** Both live leases belong to the same execution. Never hold this transaction open for I/O.
     * Match journal lock order: shared writer first, then the individual job. */
    void renew(Lease lease, NativeMutationLease.Handle writer) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected renewal requires a separate transaction");
        if(!writer.uses(catalog.db)) throw new IllegalArgumentException("Protected writer belongs to another store");
        catalog.tx.executeWithoutResult(tx->{
            writer.requireCurrent(lease.id(),true);
            writer.renew();
            renew(lease);
        });
    }

    /** Release the active lease on failure. Retry only before any native intent or preview,
     * and leave both mount reservations in place for authorized reconciliation otherwise. */
    void fail(Lease lease, String reason, boolean retryable) {
        if(catalog.db.update("""
            UPDATE capability_job j SET state=CASE WHEN ? AND j.phase IN (?,?) AND
            """+UNTOUCHED+"""
                  THEN 'RETRY_WAIT' ELSE 'BLOCKED' END,
                error_code=?, lease_token=NULL, lease_until=NULL,
                next_run_at=TIMESTAMPADD(SECOND,5,CURRENT_TIMESTAMP(6)) WHERE
            """+HELD,retryable,PHASE,PREPARE,reason,lease.id(),PROFILE,lease.token())!=1) throw lost();
    }

    private static ApiException lost() { return new ApiException(409,"LEASE_LOST","发布执行权已变化"); }
}
