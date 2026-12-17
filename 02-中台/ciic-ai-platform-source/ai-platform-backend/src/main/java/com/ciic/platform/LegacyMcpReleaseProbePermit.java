package com.ciic.platform;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Objects;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseAdmission.PROFILE;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** Committed-primary authority for internal verification. Not used by the app-key path.
 * Only a dedicated executor may issue a permit, after its conditioned prepare stage.
 * Neither a permit nor a positive decision is an external request, native write, or app grant. */
final class LegacyMcpReleaseProbePermit {
    static final String PHASE = "LEGACY_VERIFY_PROTECTED_PREVIEW";
    private static final String AUTH = "Bearer mp-[A-Za-z0-9_-]{43}";
    private static final String JOB = "release-[0-9a-f]{32}";
    private static final String PREVIEW = "/mcp-servers/" + LegacyMcpIngress.PREVIEW_NAME_PREFIX;
    private static final String ACTIVE = """
        FROM capability_job j
        JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
        JOIN capability_revision r ON r.capability_id=c.id AND r.id=j.revision_id
        JOIN capability_mcp_mount_claim formal ON formal.capability_id=c.id AND formal.path=?
        JOIN capability_mcp_mount_claim preview ON preview.capability_id=c.id AND preview.path=?
        """;
    private static final String READY = """
        j.kind='RELEASE' AND j.execution_profile=? AND j.phase=? AND j.state='EXECUTING'
        AND j.lease_token IS NOT NULL AND j.lease_until>CURRENT_TIMESTAMP(6)
        AND c.type='MCP' AND c.status='PUBLISHING' AND c.active_revision_id <=> j.previous_revision_id
        AND r.state='RELEASING'
        """;
    private final JdbcTemplate db;
    private final KeyVault vault;

    LegacyMcpReleaseProbePermit(JdbcTemplate db, KeyVault vault) {
        this.db=Objects.requireNonNull(db);
        this.vault=Objects.requireNonNull(vault);
    }

    record Permit(String authorization) {
        @Override public String toString() { return "Legacy MCP internal probe permit"; }
    }

    /** A session must bind to the whole decision (including this permit's identity), not just job ID. */
    record Decision(String jobId, String fingerprint, LegacyMcpRoute route, Issuance issuance) {
        Decision(String jobId,String fingerprint,LegacyMcpRoute route) { this(jobId,fingerprint,route,null); }
        @Override public String toString() { return "Legacy MCP internal probe decision"; }
    }

    private record Issuance(String leaseDigest,String bindingDigest,String revisionDigest,LocalDateTime expiresAt) {
        @Override public String toString(){return "Legacy MCP internal probe issuance";}
    }

    /** Low-level transport fixtures use the unreserved path. A reserved job always requires its exact attempt. */
    Permit issue(LegacyMcpProtectedReleaseBinding binding, String token) { return issue(binding,token,null); }

    Permit issue(LegacyMcpProtectedReleaseBinding binding,String token,String attempt) { return issue(binding,token,attempt,null); }

    Permit issue(LegacyMcpProtectedReleaseBinding binding,String token,String attempt,LegacyMcpProtectedPreviewStage.Target target) {
        requireAutocommit();
        String epoch=target==null?null:target.ownerEpoch(),generation=target==null?null:target.generation();
        var scope=binding.job();
        if (!lease(scope.jobId(),token)) throw conflict();
        var formal=binding.approved().route().publicRoute();
        var preview=previewPath(scope.jobId());
        var inputs=db.query("""
            SELECT j.legacy_mcp_protected_binding, r.snapshot_json, r.legacy_mcp_intent, r.config_digest
            """+ACTIVE+"WHERE "+READY+"""
            AND j.id=? AND j.capability_id=? AND j.revision_id=? AND j.previous_revision_id <=> ? AND BINARY j.lease_token=BINARY ?
            AND j.legacy_mcp_probe_attempt <=> ? AND j.legacy_mcp_probe_owner_epoch <=> ?
            AND j.legacy_mcp_probe_target_generation <=> ?
            """,(ResultSetExtractor<IssueFence>) rs -> {
            if (!rs.next()) throw conflict();
            String seal=rs.getString("legacy_mcp_protected_binding");
            binding.requireCurrent(vault,seal);
            requireIntent(binding,rs);
            return new IssueFence(seal,rs.getString("config_digest"));
        },formal.publicPrefix(),preview,PROFILE,PHASE,scope.jobId(),scope.capabilityId(),scope.revisionId(),scope.previousRevisionId(),token,attempt,epoch,generation);
        String key="mp-"+vault.generate().substring(3);
        try {
            if (db.update("""
                INSERT INTO legacy_mcp_release_probe_permit(job_id,fingerprint,lease_digest,binding_digest,revision_digest,expires_at)
                SELECT j.id,?,SHA2(j.lease_token,256),SHA2(j.legacy_mcp_protected_binding,256),r.config_digest,
                    LEAST(j.lease_until,TIMESTAMPADD(SECOND,90,CURRENT_TIMESTAMP(6)))
                """+ACTIVE+"WHERE "+READY+"""
                AND j.id=? AND j.capability_id=? AND j.revision_id=? AND j.previous_revision_id <=> ? AND BINARY j.lease_token=BINARY ?
                AND j.legacy_mcp_probe_attempt <=> ? AND j.legacy_mcp_probe_owner_epoch <=> ?
                AND j.legacy_mcp_probe_target_generation <=> ?
                AND SHA2(j.legacy_mcp_protected_binding,256)=SHA2(?,256) AND BINARY r.config_digest=BINARY ?
                """,vault.fingerprint(key),formal.publicPrefix(),preview,PROFILE,PHASE,scope.jobId(),scope.capabilityId(),
                scope.revisionId(),scope.previousRevisionId(),token,attempt,epoch,generation,inputs.seal(),inputs.revisionDigest())!=1) throw conflict();
        } catch (DuplicateKeyException duplicate) { throw conflict(); }
        return new Permit("Bearer "+key);
    }

    private record IssueFence(String seal, String revisionDigest) {
        @Override public String toString() { return "Legacy MCP probe issue fence"; }
    }

    /** Use only from the independently configured receiver; the owner is never taken from the request.
     * Check again when consuming a proof, posting a message, or continuing the internal stream. */
    Optional<Decision> authorize(LegacyMcpProtectedReleaseBinding.Owner expected, String authority,
                                 String internalPrefix, String authorization) {
        return authorize(expected,authority,internalPrefix,authorization,null);
    }

    Optional<Decision> authorize(LegacyMcpProtectedReleaseBinding.Owner expected,String authority,
                                 String internalPrefix,String authorization,String generation) {
        if (expected==null || !expected.publicAuthority().equals(authority) || internalPrefix==null
                || !internalPrefix.matches(PREVIEW+"[0-9a-f]{32}") || authorization==null || !authorization.matches(AUTH))
            return Optional.empty();
        requireAutocommit();
        var mount=expected.mount();
        String jobId="release-"+internalPrefix.substring(PREVIEW.length());
        var fingerprint=vault.fingerprint(authorization.substring("Bearer ".length()));
        try {
            return db.query("""
                SELECT j.previous_revision_id,j.legacy_mcp_protected_binding,r.snapshot_json,r.legacy_mcp_intent,r.config_digest,
                       p.lease_digest,p.binding_digest,p.expires_at
                """+ACTIVE+"""
                JOIN legacy_mcp_release_probe_permit p ON p.job_id=j.id AND p.fingerprint=?
                  AND p.expires_at>CURRENT_TIMESTAMP(6) AND p.lease_digest=SHA2(j.lease_token,256)
                  AND p.binding_digest=SHA2(j.legacy_mcp_protected_binding,256) AND p.revision_digest=BINARY r.config_digest
                WHERE
                """+READY+" AND j.id=? AND j.capability_id=? AND j.revision_id=? AND j.legacy_mcp_probe_target_generation <=> ?",
                (ResultSetExtractor<Optional<Decision>>) rs -> {
                if (!rs.next()) return Optional.empty();
                var scope=new LegacyMcpProtectedReleaseBinding.Scope(jobId,mount.capabilityId(),mount.revisionId(),
                    rs.getString("previous_revision_id"),mount.interfaceId());
                var binding=LegacyMcpProtectedReleaseBinding.open(vault,scope,rs.getString("legacy_mcp_protected_binding"));
                if (!expected.equals(binding.owner())) return Optional.empty();
                requireIntent(binding,rs);
                var issuance=new Issuance(rs.getString("lease_digest"),rs.getString("binding_digest"),rs.getString("config_digest"),
                    rs.getObject("expires_at",LocalDateTime.class));
                return Optional.of(new Decision(jobId,fingerprint,binding.approved().route().preview(LegacyMcpRevision.previewName(jobId)),issuance));
            },mount.publicPath(),internalPrefix,fingerprint,PROFILE,PHASE,jobId,mount.capabilityId(),mount.revisionId(),generation);
        } catch (DataAccessException | ApiException | tools.jackson.core.JacksonException | IllegalStateException unavailable) {
            throw new LegacyMcpCommittedAccess.Unavailable();
        }
    }

    /** Distinguish a committed removal under the original live job fence from all other reasons
     * to close a stream. In particular, expiry, phase changes and database errors produce no marker. */
    boolean wasWithdrawn(LegacyMcpProtectedReleaseBinding.Owner expected, Decision admitted) {
        requireAutocommit();
        var issued=admitted.issuance();
        if (issued==null) return false;
        var mount=expected.mount();
        try {
            return Boolean.TRUE.equals(db.query("""
                SELECT j.previous_revision_id,j.legacy_mcp_protected_binding,r.snapshot_json,r.legacy_mcp_intent,r.config_digest
                """+ACTIVE+"WHERE "+READY+"""
                  AND j.id=? AND j.capability_id=? AND j.revision_id=? AND SHA2(j.lease_token,256)=?
                  AND SHA2(j.legacy_mcp_protected_binding,256)=? AND BINARY r.config_digest=BINARY ?
                  AND CURRENT_TIMESTAMP(6) < ?
                  AND NOT EXISTS (SELECT 1 FROM legacy_mcp_release_probe_permit p WHERE p.job_id=j.id)
                """,(ResultSetExtractor<Boolean>) rs -> {
                if (!rs.next()) return false;
                var scope=new LegacyMcpProtectedReleaseBinding.Scope(admitted.jobId(),mount.capabilityId(),mount.revisionId(),
                    rs.getString("previous_revision_id"),mount.interfaceId());
                var binding=LegacyMcpProtectedReleaseBinding.open(vault,scope,rs.getString("legacy_mcp_protected_binding"));
                if (!expected.equals(binding.owner())) return false;
                requireIntent(binding,rs);
                return true;
            },mount.publicPath(),admitted.route().publicPrefix(),PROFILE,PHASE,admitted.jobId(),mount.capabilityId(),mount.revisionId(),
                issued.leaseDigest(),issued.bindingDigest(),issued.revisionDigest(),issued.expiresAt()));
        } catch (DataAccessException | ApiException | tools.jackson.core.JacksonException | IllegalStateException unavailable) {
            throw new LegacyMcpCommittedAccess.Unavailable();
        }
    }

    /** Separate committed cancellation check, not a normal withdrawal and never a write.
     * Absence of a permit or a negative admission decision alone cannot prove cancellation. */
    boolean recoveryClosed(LegacyMcpProtectedReleaseBinding.Owner expected,String jobId,String attempt) {
        return recoveryClosed(expected,jobId,attempt,null);
    }

    boolean recoveryClosed(LegacyMcpProtectedReleaseBinding.Owner expected,String jobId,String attempt,String generation) {
        requireAutocommit();
        if (expected==null || jobId==null || !jobId.matches(JOB) || attempt==null
                || !attempt.matches("probe-[0-9a-f]{32}")) return false;
        var mount=expected.mount();
        try {
            return Boolean.TRUE.equals(db.query("""
                SELECT j.legacy_mcp_protected_binding,r.snapshot_json,r.legacy_mcp_intent,r.config_digest
                """+ACTIVE+"""
                WHERE j.kind='RELEASE' AND j.execution_profile=? AND j.state='ROLLING_BACK'
                  AND j.phase IN (?,?) AND j.previous_revision_id IS NULL AND j.lease_token IS NOT NULL
                  AND j.lease_until>CURRENT_TIMESTAMP(6) AND BINARY j.legacy_mcp_probe_attempt=BINARY ?
                  AND j.id=? AND j.capability_id=? AND j.revision_id=? AND j.legacy_mcp_probe_target_generation <=> ?
                  AND c.type='MCP' AND c.status='PUBLISHING' AND c.active_revision_id IS NULL AND r.state='RELEASING'
                  AND NOT EXISTS (SELECT 1 FROM legacy_mcp_release_probe_permit p WHERE p.job_id=j.id)
                """,(ResultSetExtractor<Boolean>) rs -> {
                if (!rs.next()) return false;
                var scope=new LegacyMcpProtectedReleaseBinding.Scope(jobId,mount.capabilityId(),mount.revisionId(),
                    null,mount.interfaceId());
                var binding=LegacyMcpProtectedReleaseBinding.open(vault,scope,rs.getString("legacy_mcp_protected_binding"));
                if (!expected.equals(binding.owner())) return false;
                requireIntent(binding,rs);
                return true;
            },mount.publicPath(),previewPath(jobId),PROFILE,PHASE,LegacyMcpProtectedNativeJournal.RETIRE_PHASE,
                attempt,jobId,mount.capabilityId(),mount.revisionId(),generation));
        } catch (DataAccessException | ApiException | tools.jackson.core.JacksonException | IllegalStateException unavailable) {
            throw new LegacyMcpCommittedAccess.Unavailable();
        }
    }

    boolean revoke(String jobId, String token) { return revoke(jobId,token,null); }

    boolean revoke(String jobId,String token,String attempt) {
        requireAutocommit();
        if (!lease(jobId,token)) throw conflict();
        return db.update("""
            DELETE p FROM legacy_mcp_release_probe_permit p
            JOIN capability_job j ON j.id=p.job_id AND j.kind='RELEASE' AND j.execution_profile=?
            WHERE j.id=? AND j.state='EXECUTING' AND j.lease_until>CURRENT_TIMESTAMP(6)
              AND BINARY j.lease_token=BINARY ? AND j.legacy_mcp_probe_attempt <=> ?
            """,PROFILE,jobId,token,attempt)==1;
    }

    private void requireIntent(LegacyMcpProtectedReleaseBinding binding,ResultSet row) throws SQLException {
        var snapshot=CapabilityModels.decode(row.getString("snapshot_json"));
        var intent=LegacyMcpRevision.open(vault,binding.job().revisionId(),snapshot,
            row.getString("legacy_mcp_intent"),row.getString("config_digest"));
        if (!intent.entries().equals(java.util.List.of(new LegacyMcpRevision.Entry(binding.job().interfaceId(),binding.approved()))))
            throw conflict();
    }

    private static String previewPath(String jobId) { return "/mcp-servers/"+LegacyMcpRevision.previewName(jobId); }
    private static boolean lease(String jobId,String secret) {
        return jobId!=null && jobId.matches(JOB) && secret!=null && !secret.isBlank() && secret.length()<=128;
    }
    private static void requireAutocommit() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new LegacyMcpCommittedAccess.Unavailable();
    }
}
