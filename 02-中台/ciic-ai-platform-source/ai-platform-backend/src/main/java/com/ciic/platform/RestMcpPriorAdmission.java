package com.ciic.platform;

import java.util.Map;

import static com.ciic.platform.CapabilityModels.decode;
import static com.ciic.platform.RestMcpStableEntry.invalid;

/** Resolve the previous stable entry by its frozen interface, never by another interface's admission. */
record RestMcpPriorAdmission(String jobId, String interfaceId, String hidden, String batch, String publicPath) {
    static RestMcpPriorAdmission resolve(CapabilityNativeAdapter n, Map<String, Object> job, String stable) {
        var cap = (String) job.get("capability_id");
        var revision = (String) job.get("previous_revision_id");
        if (cap == null || revision == null || stable == null || !stable.matches("platform-route-[a-z0-9]{1,48}")) throw invalid();
        var revisions = n.catalog.db.queryForList("""
            SELECT r.snapshot_json FROM capability_revision r JOIN capability c ON c.id=r.capability_id AND c.active_revision_id=r.id
             WHERE r.id=? AND c.id=? AND (r.state='RELEASED' OR (r.state='RELEASING' AND r.id=? AND c.active_operation_id=?))
            """, String.class, revision, cap, job.get("revision_id"), job.get("id"));
        if (revisions.size()!=1) throw invalid();
        var found = decode(revisions.getFirst()).interfaces().stream().filter(i -> stable.equals(n.stable(i))).toList();
        if (found.size()!=1 || !RestMcpDeploymentStore.interfaceId(found.getFirst().interfaceId())
            || !McpRestNative.multipleSources(found.getFirst())) throw invalid();
        var iface = found.getFirst();
        var owners = n.catalog.db.queryForList("""
            SELECT j.id FROM capability_rest_mcp_deployment_admission a
              JOIN capability_job j ON j.id=a.job_id AND j.capability_id=a.capability_id
              JOIN capability_native_step s ON s.job_id=j.id
             WHERE a.capability_id=? AND a.interface_id=? AND j.revision_id=? AND j.kind='RELEASE'
               AND j.execution_profile=? AND j.state='SUCCEEDED' AND j.phase='COMPLETE'
               AND s.resource_path=? AND s.step_key=? AND s.state='APPLIED'
            """, String.class, cap, iface.interfaceId(), revision, RestMcpReleaseHandoff.PROFILE,
            n.ingress+stable, RestMcpStableEntryJournal.PREFIX+stable);
        if (owners.size()!=1 || !RestMcpDeploymentStore.jobId(owners.getFirst())) throw invalid();
        String owner = owners.getFirst();
        var prior = Map.<String,Object>of("id",owner,"capability_id",cap,"revision_id",revision);
        String hidden = n.hidden(prior,iface);
        return new RestMcpPriorAdmission(owner,iface.interfaceId(),hidden,RestMcpAggregateStage.batchSuffix(n,prior,hidden),iface.path());
    }
}
