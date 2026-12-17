package com.ciic.platform;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Arrays;
import static com.ciic.platform.CapabilityModels.*;

final class ModelScopeMigration {
    private ModelScopeMigration() {}

    static boolean narrows(Interface previous, Interface next) {
        if (previous.protocol() != CapturePlans.Protocol.MODEL || previous.operation() != null
                || next.operation() == null || !previous.equals(next.withOperation(null))) return false;
        String model = TrialModelRequest.publishedModel(previous);
        return model != null && new OperationScope("POST", "model", model).equals(next.operation());
    }

    static ApiException incompatible() {
        return new ApiException(409, "INTERFACE_SCOPE_CONFLICT",
                "在原接口按模型授权时，只能为原模型收窄授权范围。请单独发布其他改动");
    }

    static boolean checkRelease(CapabilityCatalog catalog, Map<String,Object> capability,
                                String revision, Snapshot next) {
        var previousRevision = (String) capability.get("active_revision_id");
        if (previousRevision == null || !"PUBLISHED".equals(capability.get("status"))) return false;
        var previous = decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",
                String.class, previousRevision));
        var interfaces = new HashMap<String,Interface>();
        for (var iface : previous.interfaces()) interfaces.put(iface.interfaceId(), iface);
        boolean scopeChange = next.interfaces().stream().anyMatch(iface -> {
            var before = interfaces.get(iface.interfaceId());
            return before != null && !Objects.equals(before.operation(), iface.operation());
        });
        if (!scopeChange) return false;
        if (interfaces.size() != next.interfaces().size()) throw incompatible();
        for (var iface : next.interfaces()) {
            var before = interfaces.get(iface.interfaceId());
            if (before == null || !before.equals(iface) && !narrows(before, iface)) throw incompatible();
            if (!ConsoleRouteOptions.get(catalog, previousRevision, iface.interfaceId())
                    .equals(ConsoleRouteOptions.get(catalog, revision, iface.interfaceId()))) throw incompatible();
        }
        return true;
    }

    static List<String> replicas(String configuredOrigins) {
        var origins = Arrays.stream(configuredOrigins.split(","))
                .map(String::strip).filter(origin -> !origin.isEmpty()).distinct().toList();
        if (origins.isEmpty())
            throw new ApiException(503, "MIGRATION_GATEWAYS_UNCONFIGURED", "请先配置每个网关副本的发布检查地址");
        for (String origin : origins) NativeGatewayConnection.origin(origin);
        return origins;
    }

    static boolean applies(Map<String,Object> job) {
        Object flag = job.get("model_scope_migration");
        return Boolean.TRUE.equals(flag) || flag instanceof Number number && number.intValue() == 1;
    }

    // A scope-only release leaves the signed trial target and its issued permits
    // on their original revision. Other releases still require reconfiguration.
    static String servingSql(String pinnedRevision) {
        return """
            c.status='PUBLISHED' AND c.active_revision_id IS NOT NULL
            AND (c.active_operation_id IS NULL OR EXISTS (
                SELECT 1 FROM capability_job pending
                WHERE pending.id=c.active_operation_id AND pending.capability_id=c.id
                  AND pending.previous_revision_id=c.active_revision_id AND pending.model_scope_migration=TRUE
            ))
            AND (c.active_revision_id=%1$s OR EXISTS (
                SELECT 1 FROM capability_job migrated
                WHERE migrated.capability_id=c.id AND migrated.revision_id=c.active_revision_id
                  AND migrated.model_scope_migration=TRUE AND migrated.state='SUCCEEDED'
                  AND JSON_CONTAINS(migrated.compatible_trial_revisions,JSON_QUOTE(%1$s))
            ))
            """.formatted(pinnedRevision);
    }

    static boolean serves(CapabilityCatalog catalog, Map<String,Object> capability, Object pinnedRevision) {
        if (pinnedRevision == null || !"PUBLISHED".equals(capability.get("status"))) return false;
        if (capability.get("active_operation_id") == null && Objects.equals(pinnedRevision, capability.get("active_revision_id")))
            return true;
        return Boolean.TRUE.equals(catalog.db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM capability c CROSS JOIN (SELECT ? AS pinned) trial WHERE c.id=? AND "
                        + servingSql("trial.pinned") + ")", Boolean.class, pinnedRevision, capability.get("id")));
    }

    static String compatibleTrialRevisions(CapabilityCatalog catalog, String capability, Object previousRevision) {
        var lineage = catalog.db.queryForList("""
            SELECT compatible_trial_revisions FROM capability_job
            WHERE capability_id=? AND revision_id=? AND model_scope_migration=TRUE AND state='SUCCEEDED'
            """, String.class, capability, previousRevision);
        var revisions = new LinkedHashSet<String>();
        revisions.add(previousRevision.toString());
        for (String json : lineage) {
            for (Object value : (List<?>) ConsoleRouteOptions.decodeObject(json)) revisions.add(value.toString());
        }
        return encode(revisions);
    }
}
