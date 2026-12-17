package com.ciic.platform;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Scope-only comparison: unrelated shared rules need not match the platform's journal. */
final class NativeSharedRouteRules {
    private NativeSharedRouteRules() {}

    static List<Object> select(Map<String, Object> resource, Set<String> routeNames) {
        var spec = GatewayInventory.map(resource.get("spec"));
        var rules = spec.getOrDefault("matchRules", List.of());
        if (!(rules instanceof List<?> entries)) throw conflict();
        var matching = new ArrayList<>();
        for (Object entry : entries) {
            var rule = GatewayInventory.map(entry);
            if (!(rule.get("ingress") instanceof List<?> routes) || routes.stream().noneMatch(routeNames::contains)) continue;
            // Never split or normalize a rule which also belongs to another capability.
            if (routes.stream().anyMatch(route -> !routeNames.contains(route))
                    || extraScope(rule, "domain") || extraScope(rule, "service")) throw conflict();
            matching.add(entry);
        }
        return matching;
    }

    private static boolean extraScope(Map<String,Object> rule, String selector) {
        Object value = rule.get(selector);
        return value != null && (!(value instanceof List<?> entries) || !entries.isEmpty());
    }

    static ApiException conflict() {
        return new ApiException(409, "NATIVE_SCOPE_CONFLICT", "网关共享认证中，本次涉及的路由规则已变化，请核对后重试");
    }
}
