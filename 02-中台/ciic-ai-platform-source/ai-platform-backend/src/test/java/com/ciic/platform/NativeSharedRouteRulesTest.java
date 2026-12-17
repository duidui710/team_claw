package com.ciic.platform;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeSharedRouteRulesTest {
    private Map<String,Object> rule(List<String> routes, String value) { return Map.of("ingress", routes, "config", Map.of("value", value)); }
    private Map<String,Object> plugin(Object... rules) { return Map.of("spec", Map.of("matchRules", List.of(rules))); }
    @Test void comparesOnlyTheNamedRouteScope() {
        var own = rule(List.of("owned"), "enabled");
        var before = plugin(own, rule(List.of("independent"), "before"));
        var live = plugin(own, rule(List.of("independent"), "after"));
        assertEquals(List.of(own), NativeSharedRouteRules.select(live, Set.of("owned")));
        assertEquals(NativeSharedRouteRules.select(before, Set.of("owned")), NativeSharedRouteRules.select(live, Set.of("owned")));
        assertNotEquals(NativeSharedRouteRules.select(before, Set.of("owned")), NativeSharedRouteRules.select(plugin(rule(List.of("owned"), "edited")), Set.of("owned")));
    }
    @Test void neverTreatsAnOverlappingMixedRuleAsExclusivelyOwned() {
        var ex = assertThrows(ApiException.class, () -> NativeSharedRouteRules.select(plugin(rule(List.of("owned", "external"), "unchanged")), Set.of("owned")));
        assertEquals("NATIVE_SCOPE_CONFLICT", ex.code);
    }
}
