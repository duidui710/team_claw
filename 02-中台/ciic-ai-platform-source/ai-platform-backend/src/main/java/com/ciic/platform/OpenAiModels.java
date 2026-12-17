package com.ciic.platform;

import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Reads the credential and its published grants from the same committed snapshot. */
@Service
final class OpenAiModels {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<List<String>> SCOPE = new TypeReference<>() {};
    private final JdbcTemplate db;
    private final KeyVault vault;

    OpenAiModels(JdbcTemplate db, KeyVault vault) {
        this.db = db;
        this.vault = vault;
    }

    record Model(String id, String object, long created, String owned_by) {}

    List<Model> forKey(String key) {
        return db.query("""
            SELECT c.id AS capability_id, FLOOR(UNIX_TIMESTAMP(c.created_at)) AS created,
                   r.snapshot_json, g.scope_json, c.status AS capability_status, next_revision.snapshot_json AS next_snapshot
            FROM credential k
            JOIN application a ON a.id = k.app_id AND a.status IN ('ACTIVE', 'ROTATING_KEY')
            LEFT JOIN capability_grant g ON g.app_id = a.id AND g.state = 'ACTIVE'
                AND (g.valid_from IS NULL OR g.valid_from <= CURRENT_TIMESTAMP(6))
                AND (g.expires_at IS NULL OR g.expires_at > CURRENT_TIMESTAMP(6))
            LEFT JOIN capability c ON c.id = g.capability_id AND c.status IN ('PUBLISHED','PUBLISHING')
            LEFT JOIN capability_revision r ON r.id = c.active_revision_id
                AND r.capability_id = c.id AND (r.state = 'RELEASED'
                    OR (c.status = 'PUBLISHING' AND r.state = 'RELEASING'))
            LEFT JOIN capability_job release_job ON release_job.id = c.active_operation_id
                AND c.status = 'PUBLISHING' AND release_job.kind = 'RELEASE'
                AND release_job.capability_id = c.id AND release_job.previous_revision_id = r.id
            LEFT JOIN capability_revision next_revision ON next_revision.id = release_job.revision_id
                AND next_revision.capability_id = c.id AND next_revision.state = 'RELEASING'
            WHERE k.fingerprint = ?
                AND ((k.state = 'ACTIVE' AND a.current_credential_id = k.id)
                    OR (k.state = 'RETIRING' AND a.status = 'ROTATING_KEY' AND EXISTS (
                        SELECT 1 FROM operation o
                        WHERE o.app_id = a.id AND o.previous_credential_id = k.id
                            AND o.credential_id = a.current_credential_id AND o.kind = 'KEY_CHANGE'
                            AND o.execution_phase = 'HANDOVER' AND o.retire_at > CURRENT_TIMESTAMP(6)
                    )))
            """, (ResultSetExtractor<List<Model>>) rows -> {
                if (!rows.next()) return null;

                var entries = new TreeMap<String, Model>();
                do {
                    String snapshot = rows.getString("snapshot_json");
                    if (snapshot == null) continue;
                    boolean publishing = "PUBLISHING".equals(rows.getString("capability_status"));
                    String pendingSnapshot = rows.getString("next_snapshot");
                    if (publishing && pendingSnapshot == null) continue;
                    var pending = publishing ? CapabilityModels.decode(pendingSnapshot).interfaces() : List.<CapabilityModels.Interface>of();
                    var scope = JSON.readValue(rows.getString("scope_json"), SCOPE);
                    long created = rows.getLong("created");
                    for (var iface : CapabilityModels.decode(snapshot).interfaces()) {
                        if (!iface.protocol().selectsModel() || !scope.contains(iface.interfaceId())) continue;
                        String id = TrialModelRequest.publishedModel(iface);
                        if (id != null && (!publishing || pending.stream().anyMatch(next -> retained(iface, next, id)))) {
                            entries.merge(id, new Model(id, "model", created, "ciic"),
                                (first, second) -> first.created() <= second.created() ? first : second);
                        }
                    }
                } while (rows.next());
                return List.copyOf(entries.values());
            }, vault.fingerprint(key));
    }

    private static boolean retained(CapabilityModels.Interface current, CapabilityModels.Interface pending, String model) {
        return current.interfaceId().equals(pending.interfaceId()) && current.protocol() == pending.protocol()
                && current.path().equals(pending.path()) && Objects.equals(current.operation(), pending.operation())
                && model.equals(TrialModelRequest.publishedModel(pending));
    }
}
