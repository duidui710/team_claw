package com.ciic.platform;

import java.sql.Connection;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import static com.ciic.platform.CapabilityModels.decode;

/** Committed authorization for one tool on a formal REST→MCP aggregate. No release or dispatch side effects. */
final class RestMcpCommittedAccess {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate db;
    private final KeyVault vault;

    RestMcpCommittedAccess(JdbcTemplate db, KeyVault vault) {
        this.db = db;
        this.vault = vault;
    }

    /** Deployment configuration only: never construct this from client-controlled headers or body. */
    record Mount(String capabilityId, String revisionId, String interfaceId, String path, String entryIngress) {
        Mount {
            if (!identifier(capabilityId, "cap") || !identifier(revisionId, "revision")
                || !identifier(interfaceId, "interface") || entryIngress == null
                || !entryIngress.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
                || entryIngress.startsWith("platform-mcpmember-"))
                throw new IllegalArgumentException("Invalid trusted REST MCP mount");
            CapturePlans.validateRoute(path, CapturePlans.Protocol.MCP_STREAMABLE_HTTP);
        }

        private static boolean identifier(String value, String kind) {
            return value != null && value.matches(kind + "-[0-9a-f]{32}");
        }
    }

    // The member is a frozen declaration, NOT proof of an upstream destination or receiving process.
    record Decision(String applicationId, Mount mount, String configurationDigest, RestMcpAggregateProjection.Member member) {}

    static final class Unavailable extends RuntimeException {
        Unavailable() { super("REST MCP authorization state is unavailable"); }
    }

    /** Never reuse this decision as authorization for a later request or as an upstream proof. */
    Optional<Decision> authorize(Mount mount, String key, String wireToolName) {
        return fingerprint(key).flatMap(value -> recheck(mount, value, wireToolName));
    }

    Optional<String> fingerprint(String key) {
        return key == null || !key.matches("sk-[A-Za-z0-9_-]{43}") ? Optional.empty() : Optional.of(vault.fingerprint(key));
    }

    /** Fingerprints come only from the issuer's private, single-use proof store; never from HTTP. */
    Optional<Decision> recheck(Mount mount, String fingerprint, String wireToolName) {
        Objects.requireNonNull(mount);
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}") || wireToolName == null
            || !wireToolName.matches("rest-[0-9a-f]{24}___[A-Za-z][A-Za-z0-9_.-]{0,63}")) return Optional.empty();
        // Refuse a nested transaction, manually pinned snapshots, and dirty reads.
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new Unavailable();
        // A protected replacement is not a withdrawal. Resolve only the committed revision,
        // even while its successor is being prepared or cancelled. The owner also checks V69.
        try {
            return db.query((PreparedStatementCreator) connection -> {
                if (!connection.getAutoCommit() || connection.getTransactionIsolation() < Connection.TRANSACTION_READ_COMMITTED)
                    throw new Unavailable();
                var statement = connection.prepareStatement("""
                SELECT a.id, r.snapshot_json, r.legacy_mcp_intent, r.config_digest, g.scope_json,
                       p.path AS whole_path
                FROM credential k
                JOIN application a ON a.id=k.app_id AND a.status IN ('ACTIVE','ROTATING_KEY')
                JOIN credential current_key ON current_key.id=a.current_credential_id
                    AND current_key.app_id=a.id AND current_key.state='ACTIVE'
                JOIN capability_grant g ON g.app_id=a.id AND g.state='ACTIVE'
                    AND (g.valid_from IS NULL OR g.valid_from <= CURRENT_TIMESTAMP(6))
                    AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP(6))
                JOIN capability c ON c.id=g.capability_id AND c.id=? AND c.type='MCP' AND c.active_revision_id=?
                JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id AND r.state='RELEASED'
                JOIN capability_path_claim p ON p.path=? AND p.capability_id=c.id
                WHERE k.fingerprint=? AND (c.status='PUBLISHED' OR (c.status='PUBLISHING' AND EXISTS (
                    SELECT 1 FROM capability_job pending
                    JOIN capability_revision candidate ON candidate.id=pending.revision_id
                        AND candidate.capability_id=c.id AND candidate.state='RELEASING'
                    WHERE pending.id=c.active_operation_id AND pending.capability_id=c.id
                        AND pending.previous_revision_id=r.id AND candidate.id<>r.id
                        AND pending.kind='RELEASE' AND pending.execution_profile=?
                        AND pending.state IN ('ACCEPTED','EXECUTING','RETRY_WAIT','BLOCKED','ROLLBACK_REQUESTED','ROLLING_BACK')
                ))) AND (
                    (k.state='ACTIVE' AND k.id=current_key.id) OR
                    (k.state='RETIRING' AND a.status='ROTATING_KEY' AND EXISTS (
                        SELECT 1 FROM operation o
                        WHERE o.app_id=a.id AND o.previous_credential_id=k.id AND o.credential_id=current_key.id
                            AND o.kind='KEY_CHANGE' AND o.execution_phase='HANDOVER' AND o.retire_at > CURRENT_TIMESTAMP(6)
                    ))
                )
                """);
                statement.setString(1, mount.capabilityId());
                statement.setString(2, mount.revisionId());
                statement.setString(3, mount.path());
                statement.setString(4, fingerprint);
                statement.setString(5, RestMcpReleaseHandoff.PROFILE);
                return statement;
            }, (ResultSetExtractor<Optional<Decision>>) rows -> {
                if (!rows.next()) return Optional.empty();
                var snapshot = decode(rows.getString("snapshot_json"));
                var digest = rows.getString("config_digest");
                if (LegacyMcpRevision.hasLegacy(snapshot)) {
                    LegacyMcpRevision.open(vault, mount.revisionId(), snapshot, rows.getString("legacy_mcp_intent"), digest);
                } else if (!LegacyMcpRevision.Intent.empty().digest(vault, snapshot).equals(digest)) {
                    throw new Unavailable();
                }
                var matches = snapshot.interfaces().stream().filter(i -> mount.interfaceId().equals(i.interfaceId())).toList();
                if (matches.size() != 1 || !mount.path().equals(matches.getFirst().path())) return Optional.empty();
                var iface = matches.getFirst();
                // Streamable MCP does not support OperationScope; a selector or legacy mount claim
                // cannot authorize this whole path, even if it was inserted independently.
                if (iface.operation() != null || !McpRestNative.perToolPaths(iface.restMcp())
                    || !mount.path().equals(rows.getString("whole_path"))) return Optional.empty();
                var plan = RestMcpAggregateProjection.compile(iface, mount.revisionId(), mount.entryIngress());
                var member = plan.members().stream().filter(m -> wireToolName.equals(m.wireToolName())).findFirst();
                if (member.isEmpty()) return Optional.empty();
                do {
                    if (containsInterface(rows.getString("scope_json"), mount.interfaceId()))
                        return Optional.of(new Decision(rows.getString("id"), mount, digest, member.get()));
                } while (rows.next());
                return Optional.empty();
            });
        } catch (RuntimeException e) {
            // Never attach SQL results or request data to errors surfaced to the admission caller.
            if (e instanceof Unavailable unavailable) throw unavailable;
            throw new Unavailable();
        }
    }

    private static boolean containsInterface(String json, String interfaceId) {
        var scope = JSON.readTree(json);
        if (!scope.isArray()) return false;
        boolean matched = false;
        for (var value : scope) {
            if (!value.isTextual()) return false;
            if (interfaceId.equals(value.asString())) matched = true;
        }
        return matched;
    }
}
