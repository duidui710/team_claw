package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** Compare committed publication identities with live gateway state; never accept drift by reading. */
@Service
final class GatewayConsistency {
    final GatewayInventory inventory;
    final CapabilityCatalog catalog;
    final CapabilityNativeAdapter writer;

    GatewayConsistency(GatewayInventory inventory, CapabilityCatalog catalog, CapabilityNativeAdapter writer) {
        this.inventory = inventory;
        this.catalog = catalog;
        this.writer = writer;
    }

    static Object document(Map<String, Object> r) {
        if (r == null) return null;
        var m = GatewayInventory.map(r.get("metadata"));
        return Map.of("spec", r.get("spec"), "labels", m.getOrDefault("labels", Map.of()),
            "annotations", m.getOrDefault("annotations", Map.of()));
    }

    static Map<String, Object> aiRoute(Map<String, Object> route) {
        var meta = GatewayInventory.map(route.get("metadata"));
        var spec = GatewayInventory.map(route.get("spec"));
        var path = GatewayInventory.map(spec.get("pathPredicate"));
        var custom = GatewayInventory.map(spec.get("customConfigs"));
        var view = new LinkedHashMap<String, Object>();
        view.put("name", meta.get("name"));
        view.put("nativeKind", "AiRoute");
        view.put("consoleLocation", "AI_ROUTE_MANAGEMENT");
        view.put("managed", true);
        String pattern = Objects.toString(path.get("matchValue"), "");
        String type = "true".equals(custom.get("higress.io/full-path-regex")) ? "FullPathRegex"
            : "PRE".equals(path.get("matchType")) ? "Prefix" : Objects.toString(path.get("matchType"), "");
        var domains = spec.get("domains") instanceof List<?> d && !d.isEmpty() ? d : List.of("");
        view.put("paths", domains.stream().map(d -> Map.of("host", Objects.toString(d, ""),
            "path", pattern, "pathType", type)).toList());
        view.put("destination", spec.get("upstreams") instanceof List<?> upstreams ? upstreams.stream()
            .map(GatewayInventory::map).map(u -> Objects.toString(u.get("provider"), ""))
            .filter(p -> !p.isEmpty()).distinct().toList() : List.of());
        // Do not expose arbitrary header values or credential-bearing settings.
        var methods = spec.get("headerPredicates") instanceof List<?> predicates ? predicates.stream()
            .map(GatewayInventory::map).filter(p -> ":method".equals(p.get("key")) && "EQUAL".equals(p.get("matchType")))
            .map(p -> Objects.toString(p.get("matchValue"), ""))
            .filter(Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")::contains).distinct().toList() : List.of();
        view.put("methods", methods);
        var models = ConsoleBusinessView.rows(spec.get("modelPredicates")).stream()
            .filter(p -> "EQUAL".equals(p.get("matchType")))
            .map(p -> Objects.toString(p.get("matchValue"), ""))
            .filter(m -> m.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")).distinct().toList();
        if(!models.isEmpty()) view.put("models", models);
        view.put("corsEnabled", Boolean.TRUE.equals(GatewayInventory.map(spec.get("cors")).get("enabled")));
        return view;
    }

    Map<String, Object> state(String actor, String cap) {
        catalog.owned(actor, cap, false);
        try {
            var revision = catalog.db.queryForList("""
                SELECT r.id,r.number,r.snapshot_json FROM capability c
                JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id WHERE c.id=?
                """, cap);
            Map<String, Object> active = revision.isEmpty() ? Map.of() : revision.getFirst();
            Map<String, CapabilityModels.Interface> formal = new HashMap<>();
            if (active.get("snapshot_json") instanceof String snapshot) {
                for (var iface : CapabilityModels.decode(snapshot).interfaces()) {
                    formal.put(writer.publicationPath(writer.stable(iface)), iface);
                }
            }
            var resources = new HashMap<String, Map<String, Object>>();
            for (String prefix : List.of(inventory.connection.ingress(), inventory.connection.wasm())) {
                for (var obj : inventory.list(prefix.substring(0, prefix.length() - 1))) {
                    resources.put(prefix + GatewayInventory.map(obj.get("metadata")).get("name"), obj);
                }
            }
            var rows = catalog.db.queryForList("""
                SELECT resource_path,resource_uid,spec_digest FROM capability_native_binding
                WHERE capability_id=? ORDER BY resource_path
                """, cap);
            var checks = new ArrayList<Map<String, Object>>();
            var plugins = new ArrayList<Map<String, Object>>();
            var routes = new ArrayList<Map<String, Object>>();
            for (var row : rows) {
                String path = row.get("resource_path").toString();
                boolean nativeAi = path.startsWith(MarketNativeAiRoute.PATH);
                var obj = nativeAi ? writer.publicationResource(path) : resources.get(path);
                String expectedUid = Objects.toString(row.get("resource_uid"), null);
                String liveUid = writer.uid(obj);
                String comparison = GatewayPublicationLookup.compare(expectedUid, row.get("spec_digest"), liveUid, writer.digest(obj));
                var check = new LinkedHashMap<String, Object>();
                boolean ingress = path.startsWith(inventory.connection.ingress());
                check.put("name", path.substring(path.lastIndexOf('/') + 1));
                if (Set.of("IN_SYNC", "CHANGED").contains(comparison)) {
                    var differences = writer.routeIntentDifferences(cap, path, obj);
                    if (!differences.isEmpty()) {
                        check.put("changedSections", differences);
                        if (comparison.equals("IN_SYNC")) comparison = "NATIVE_OVERRIDE";
                    }
                }
                check.put("state", comparison);
                check.put("kind", nativeAi ? "AiRoute" : ingress ? "Ingress" : "WasmPlugin");
                check.put("expectedAbsent", expectedUid == null);
                checks.add(check);
                // Report a same-named replacement as drift, but never show its configuration as part of this release.
                if (obj == null || expectedUid == null || !expectedUid.equals(liveUid)) continue;
                if (nativeAi || ingress) {
                    var view = nativeAi ? aiRoute(obj) : GatewayInventory.route(obj);
                    var iface = formal.get(path);
                    if (iface != null) {
                        view.put("publicationInterface", Map.of("id", iface.interfaceId(), "key", iface.key(),
                            "protocol", iface.protocol(), "publishedPath", iface.path()));
                        var labels = GatewayInventory.map(GatewayInventory.map(obj.get("metadata")).get("labels"));
                        if (!nativeAi && inventory.connection.mode == NativeGatewayConnection.Mode.KUBERNETES
                                && "higress".equals(labels.get("higress.io/resource-definer"))) {
                            // This binding is to the formal Ingress, not a separately authored native AI Route.
                            view.put("consoleLocation", "ROUTE_MANAGEMENT");
                        }
                    }
                    routes.add(view);
                } else if (path.startsWith(inventory.connection.wasm())) {
                    plugins.add(GatewayInventory.plugin(obj));
                }
            }
            String state = checks.isEmpty() ? "NOT_DEPLOYED" : checks.stream().allMatch(x -> "IN_SYNC".equals(x.get("state")))
                ? "IN_SYNC" : "DRIFTED";
            return Map.of("capabilityId", cap, "state", state, "checkedAt", java.time.Instant.now().toString(),
                "resources", checks, "routes", routes, "plugins", plugins, "namespace", inventory.connection.namespace,
                "configurationAuthority", "LIVE_GATEWAY", "readOnly", true,
                "activeRevision", active.isEmpty() ? Map.of() : Map.of("id", active.get("id"), "number", active.get("number")));
        } catch (ApiException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503,"GATEWAY_STATE_UNAVAILABLE","网关对账中断");
        } catch (Exception e) {
            throw new ApiException(503,"GATEWAY_STATE_UNAVAILABLE","网关对账失败，不使用旧快照代替实际状态");
        }
    }
}
