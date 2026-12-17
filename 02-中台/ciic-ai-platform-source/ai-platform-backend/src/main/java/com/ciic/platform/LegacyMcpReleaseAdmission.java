package com.ciic.platform;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.CapabilityModels.Snapshot;

/** Admission for the separate SSE executor. The catalog must hold the capability row lock
 * after checking the caller, review, version, idempotency, and that no other job is active.
 * Do not expose this from the catalog until dedicated dispatch and recovery are both ready. */
final class LegacyMcpReleaseAdmission {
    static final String PHASE="LEGACY_PREPARE_PREVIEW";
    static final String PROFILE="LEGACY_MCP_RELEASE";
    private final CapabilityCatalog catalog;

    LegacyMcpReleaseAdmission(CapabilityCatalog catalog) { this.catalog=catalog; }

    void reserve(String jobId,String capability,String actor,String revision,String previous) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Legacy MCP release reservations require the catalog transaction");
        var job=new HashMap<String,Object>(Map.of("id",jobId,"capability_id",capability,"kind","RELEASE","revision_id",revision));
        job.put("previous_revision_id",previous);
        var routes=new LegacyMcpRevision(catalog).releaseMounts(job).routes();
        // Reject unapproved targets before reserving a mount or accepting asynchronous work.
        catalog.legacyMcpInventory.connection.legacyMcpReplicas.requireAllowed(routes);
        new OperationClaims(catalog).check(capability,new Snapshot(List.of()),
            List.of(routes.formal().mount(),routes.preview().mount()),true);
        catalog.db.update("""
            INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,phase,execution_profile)
            VALUES(?,?,?,'RELEASE',?,?,?,?)
            """,jobId,capability,actor,revision,previous,PHASE,PROFILE);
        // The calling transaction still owns publication status, idempotency and audit.
        // No probe Key is allocated here, and no native resource is written.
    }
}
