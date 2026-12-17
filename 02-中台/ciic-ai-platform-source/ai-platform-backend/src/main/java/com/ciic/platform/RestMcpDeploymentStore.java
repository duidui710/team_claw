package com.ciic.platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Read the durable handoff for a single job, never enumerate releases or use a caller-supplied route. */
final class RestMcpDeploymentStore {
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    private static final int MAX_MANIFEST_CHARS = 512 * 1024;
    private final JdbcTemplate db;

    RestMcpDeploymentStore(JdbcTemplate db) { this.db = db; }

    record Claimed(RestMcpAggregateStage.DeploymentRequest request, String manifestDigest) { }
    record Recovery(Claimed claim, String generation) { }
    private record Row(String cap, String revision, String frozenDigest, String manifest) { }
    private record RecoveryRow(Row row, String manifestDigest, String generation) { }

    // No writes and no inference from listener liveness. An admitted job can be reattached
    // only while the same revision still owns its public path and the exact config is pinned.
    Optional<Recovery> recover(String job, String iface, String ownerConfigDigest) throws IOException {
        if (!jobId(job) || !interfaceId(iface) || !digest(ownerConfigDigest)) throw invalid();
        try {
            var rows = db.query("""
                SELECT a.capability_id,j.revision_id,r.config_digest,CAST(d.manifest_json AS CHAR CHARACTER SET utf8mb4),
                       a.manifest_digest,a.generation
                  FROM capability_rest_mcp_deployment_admission a
                  JOIN capability_job j ON j.id=a.job_id AND j.capability_id=a.capability_id
                  JOIN capability c ON c.id=a.capability_id AND c.type='MCP' AND c.active_revision_id=j.revision_id
                    AND c.status IN ('PUBLISHED','PUBLISHING')
                  JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id AND r.state='RELEASED'
                  JOIN capability_rest_mcp_deployment_request d ON d.job_id=j.id
                 WHERE a.job_id=? AND a.interface_id=? AND a.owner_config_digest=?
                   AND j.kind='RELEASE' AND j.execution_profile=? AND j.state='SUCCEEDED' AND j.phase='COMPLETE'
                   AND OCTET_LENGTH(d.manifest_json)<=?
                """, (rs,i) -> new RecoveryRow(new Row(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                    rs.getString(5),rs.getString(6)),job,iface,ownerConfigDigest,RestMcpReleaseHandoff.PROFILE,MAX_MANIFEST_CHARS);
            if (rows.isEmpty()) return Optional.empty();
            if (rows.size()!=1) throw invalid();
            var row = rows.getFirst();
            if (!digest(row.generation()) || !digest(row.manifestDigest())) throw invalid();
            var claim = decode(job,row.row()).stream().filter(c -> iface.equals(c.request().enrollment().release().interfaceId()))
                .findFirst().orElseThrow(RestMcpDeploymentStore::invalid);
            if (!row.manifestDigest().equals(claim.manifestDigest())) throw invalid();
            if (!Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM capability_path_claim WHERE path=? AND capability_id=?)
                """,Boolean.class,claim.request().publicPath(),row.row().cap()))) throw invalid();
            return Optional.of(new Recovery(claim,row.generation()));
        } catch (RuntimeException invalid) { throw invalid(); }
    }

    Optional<Claimed> waiting(String job, String iface) throws IOException {
        if (!interfaceId(iface)) throw invalid();
        return waitingBatch(job, false).stream().filter(c -> iface.equals(c.request().enrollment().release().interfaceId())).findFirst();
    }

    // A locking read is used only after the admission transaction has locked the job and its capability.
    List<Claimed> waitingBatch(String job, boolean lock) throws IOException {
        return readBatch(job, lock, false);
    }

    // Starting a new owner remains restricted to WAIT. Only a running owner may reconfirm this reservation.
    Optional<Claimed> pendingReceipt(String job, String iface) throws IOException {
        if (!interfaceId(iface)) throw invalid();
        return pendingBatch(job, false).stream().filter(c -> iface.equals(c.request().enrollment().release().interfaceId())).findFirst();
    }

    List<Claimed> pendingBatch(String job, boolean lock) throws IOException {
        return readBatch(job, lock, true);
    }

    private List<Claimed> readBatch(String job, boolean lock, boolean includeVerified) throws IOException {
        if (!jobId(job)) throw invalid();
        try {
            var rows = db.query("""
                SELECT j.capability_id,j.revision_id,r.config_digest,CAST(d.manifest_json AS CHAR CHARACTER SET utf8mb4)
                  FROM capability_rest_mcp_deployment_request d
                  JOIN capability_job j ON j.id=d.job_id
                  JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
                    AND c.status='PUBLISHING' AND (c.active_revision_id <=> j.previous_revision_id)
                  JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id AND r.state='RELEASING'
                 WHERE j.id=? AND j.kind='RELEASE' AND j.execution_profile=? AND OCTET_LENGTH(d.manifest_json)<=?
                   AND ((j.state='RETRY_WAIT' AND j.phase=? AND j.lease_token IS NULL)
                     OR (?=TRUE AND j.phase IN (?,?) AND j.state IN ('RETRY_WAIT','EXECUTING')))
                """ + (lock ? " FOR UPDATE" : ""),
                (rs,i) -> new Row(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                job, RestMcpReleaseHandoff.PROFILE, MAX_MANIFEST_CHARS, RestMcpReleaseHandoff.WAIT,
                includeVerified, RestMcpReleaseHandoff.VERIFIED, RestMcpReleaseHandoff.PREPARED);
            if (rows.isEmpty()) return List.of();
            if (rows.size() != 1) throw invalid();
            return decode(job,rows.getFirst());
        } catch (RuntimeException e) { throw invalid(); }
    }

    private List<Claimed> decode(String job, Row row) throws IOException {
        var bytes = row.manifest().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_MANIFEST_CHARS) throw invalid();
        var requests = JSON.readValue(bytes, RestMcpAggregateStage.DeploymentRequest[].class);
        if (requests == null || requests.length < 1 || requests.length > 32) throw invalid();
        var seen = new HashSet<String>();
        var digest=CallContents.sha(bytes);
        var claimed=new ArrayList<Claimed>(requests.length);
        for (var entry : requests) {
            var scope = entry.enrollment().release();
            if (!job.equals(entry.jobId()) || !row.cap().equals(scope.capabilityId()) || !row.revision().equals(scope.revisionId())
                || !row.frozenDigest().equals(scope.configurationDigest()) || !interfaceId(scope.interfaceId())
                || !seen.add(scope.interfaceId())
                || !LegacyMcpRoute.safePath(entry.publicPath()) || entry.stableEntry() == null
                || !entry.stableEntry().matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
                || entry.stableEntry().equals(scope.entryIngress())) throw invalid();
            claimed.add(new Claimed(entry,digest));
        }
        return List.copyOf(claimed);
    }

    boolean admitted(Claimed claimed, String generation) {
        var scope = claimed.request().enrollment().release();
        try {
            return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM capability_rest_mcp_deployment_admission a
                    JOIN capability_job j ON j.id=a.job_id AND j.capability_id=a.capability_id
                    WHERE a.capability_id=? AND a.interface_id=? AND a.job_id=? AND a.manifest_digest=? AND a.generation=?
                      AND j.kind='RELEASE' AND j.execution_profile=? AND j.state='SUCCEEDED' AND j.phase='COMPLETE' AND j.revision_id=?)
                """, Boolean.class, scope.capabilityId(), scope.interfaceId(), claimed.request().jobId(),
                claimed.manifestDigest(), generation, RestMcpReleaseHandoff.PROFILE, scope.revisionId()));
        } catch (RuntimeException unavailable) { throw new RestMcpCommittedAccess.Unavailable(); }
    }

    static boolean jobId(String value) { return value != null && value.matches("release-[0-9a-f]{32}"); }
    static boolean interfaceId(String value) { return value != null && value.matches("interface-[0-9a-f]{32}"); }

    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    private static IOException invalid() { return new IOException("REST MCP deployment handoff is missing or invalid"); }
}
