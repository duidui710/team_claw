package com.ciic.platform;

import java.net.URI;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** Admits only the active, sealed, formal revision from one committed database read.
 * The mount argument must come from trusted deployment configuration, not request headers.
 * This decision is not a ticket, proof of native configuration, or a session authorization. */
final class LegacyMcpCommittedAccess {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate db;
    private final KeyVault vault;

    LegacyMcpCommittedAccess(JdbcTemplate db, KeyVault vault) {
        this.db = db;
        this.vault = vault;
    }

    record Mount(String capabilityId, String revisionId, String interfaceId, String path) {
        Mount {
            if (!identifier(capabilityId, "cap") || !identifier(revisionId, "revision")
                    || !identifier(interfaceId, "interface") || path == null
                    || !path.matches("/mcp-servers/[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))
                throw new IllegalArgumentException("Invalid trusted legacy MCP mount");
        }

        private static boolean identifier(String value, String kind) {
            return value != null && value.matches(kind + "-[0-9a-f]{32}");
        }
    }

    record Decision(String applicationId, LegacyMcpRoute route) {}

    static final class Unavailable extends RuntimeException {
        Unavailable() { super("Legacy MCP authorization state is unavailable"); }
    }

    /** Empty is a denial. A failed read or invalid seal is also non-admission,
     * but callers can distinguish it from an ordinary denial without logging request data. */
    Optional<Decision> authorize(Mount mount, String key) {
        if (key == null || !key.matches("sk-[A-Za-z0-9_-]{43}")) return Optional.empty();
        // A caller's repeatable-read snapshot could otherwise hide a newly committed revocation.
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new Unavailable();
        try {
            return db.query("""
                SELECT a.id, r.snapshot_json, r.legacy_mcp_intent, r.config_digest, g.scope_json
                FROM credential k
                JOIN application a ON a.id=k.app_id AND a.status IN ('ACTIVE','ROTATING_KEY')
                JOIN credential current_key ON current_key.id=a.current_credential_id
                    AND current_key.app_id=a.id AND current_key.state='ACTIVE'
                JOIN capability_grant g ON g.app_id=a.id AND g.state='ACTIVE'
                    AND (g.valid_from IS NULL OR g.valid_from <= CURRENT_TIMESTAMP(6))
                    AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP(6))
                JOIN capability c ON c.id=g.capability_id AND c.id=? AND c.type='MCP'
                    AND c.status='PUBLISHED' AND c.active_revision_id=?
                JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id AND r.state='RELEASED'
                JOIN capability_mcp_mount_claim m ON m.path=? AND m.capability_id=c.id
                WHERE k.fingerprint=? AND (
                    (k.state='ACTIVE' AND k.id=current_key.id) OR
                    (k.state='RETIRING' AND a.status='ROTATING_KEY' AND EXISTS (
                        SELECT 1 FROM operation o
                        WHERE o.app_id=a.id AND o.previous_credential_id=k.id AND o.credential_id=current_key.id
                            AND o.kind='KEY_CHANGE' AND o.execution_phase='HANDOVER' AND o.retire_at > CURRENT_TIMESTAMP(6)
                    ))
                )
                """, (ResultSetExtractor<Optional<Decision>>) rows -> {
                if (!rows.next()) return Optional.empty();
                var snapshot = CapabilityModels.decode(rows.getString("snapshot_json"));
                var intent = LegacyMcpRevision.open(vault, mount.revisionId(), snapshot,
                    rows.getString("legacy_mcp_intent"), rows.getString("config_digest"));
                var route = intent.entries().stream().filter(e -> e.interfaceId().equals(mount.interfaceId()))
                    .map(e -> e.binding().route().publicRoute()).filter(r -> r.publicPrefix().equals(mount.path()))
                    .findFirst();
                if (route.isEmpty()) return Optional.empty();
                do {
                    if (containsInterface(rows.getString("scope_json"), mount.interfaceId()))
                        return Optional.of(new Decision(rows.getString("id"), route.get()));
                } while (rows.next());
                return Optional.empty();
            }, mount.capabilityId(), mount.revisionId(), mount.path(), vault.fingerprint(key));
        } catch (DataAccessException | ApiException | tools.jackson.core.JacksonException | IllegalStateException e) {
            throw new Unavailable();
        }
    }

    /** Resolve an active message only after a new database check. A target is never returned on
     * a stale or unavailable authorization read, even when the earlier GET remains open. */
    Optional<URI> authorizeMessage(Mount mount, String key, LegacyMcpSessions sessions, String messageTarget) {
        return authorize(mount, key).flatMap(decision -> sessions.target(mount, decision, messageTarget));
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
