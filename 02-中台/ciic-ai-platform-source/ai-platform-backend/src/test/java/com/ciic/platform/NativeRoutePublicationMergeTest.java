package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeRoutePublicationMergeTest {
    private Map<String,Object> route(Map<String,Object> annotations, Map<String,Object> spec) {
        return Map.of("kind", "Ingress", "metadata", Map.of("annotations", annotations, "uid", "u", "resourceVersion", "3"), "spec", spec);
    }
    private Map<String,Object> route(Map<String,Object> annotations) { return route(annotations, Map.of("rules", List.of("old"))); }
    private Map<String,Object> annotations(Map<String,Object> route) {
        return GatewayInventory.map(GatewayInventory.map(route.get("metadata")).get("annotations"));
    }
    @Test void preservesNativeChangeOnUnrelatedPublicationAndOnNextPublication() {
        var before = route(Map.of("time", "5", "revision", "1"));
        var live = route(Map.of("time", "10", "revision", "1", "native-only", "true"));
        var next = route(Map.of("time", "5", "revision", "2"));
        var effective = NativeRoutePublicationMerge.merge(before, live, next, "NATIVE_DRIFT");
        assertEquals(Map.of("time", "10", "revision", "2", "native-only", "true"), annotations(effective));
        assertEquals("3", GatewayInventory.map(effective.get("metadata")).get("resourceVersion"));
        assertEquals("1", annotations(live).get("revision"));
        var newer = route(Map.of("time", "5", "revision", "3"));
        assertEquals("10", annotations(NativeRoutePublicationMerge.merge(next, effective, newer, "NATIVE_DRIFT")).get("time"));
        assertThrows(ApiException.class, () -> NativeRoutePublicationMerge.merge(next, effective, route(Map.of("time", "12")), "NATIVE_DRIFT"));
    }
    @Test void rejectsOverlappingChangesAndNeverExposesValues() {
        var ex = assertThrows(ApiException.class, () -> NativeRoutePublicationMerge.merge(
                route(Map.of("auth", "base")), route(Map.of("auth", "native-secret")),
                route(Map.of("auth", "proposed-secret")), "NATIVE_DRIFT"));
        assertEquals("NATIVE_DRIFT", ex.code);
        assertFalse(ex.getMessage().contains("secret"));
    }
    @Test void describesNativeChangesInMarketTermsWithoutExposingNamesOrValues() {
        var expected = route(Map.of("higress.io/cors-allow-origin", "private-one", "higress.io/cors-max-age", "1",
                "higress.io/rewrite-path", "/private-two", "higress.io/exact-match-header-secret-name", "private-three"));
        var live = route(Map.of("higress.io/cors-allow-origin", "private-four", "higress.io/cors-max-age", "2",
                "higress.io/rewrite-path", "/private-five", "higress.io/exact-match-header-secret-name", "private-six",
                "example.com/internal-secret", "private-seven"));
        assertEquals(List.of("其他网关路由设置", "跨域访问（CORS）", "请求头匹配", "转发路径改写"),
                NativeRoutePublicationMerge.differences(expected,live));
        var conflict = assertThrows(ApiException.class, () -> NativeRoutePublicationMerge.merge(
                route(Map.of("higress.io/rewrite-path", "/old")), route(Map.of("higress.io/rewrite-path", "/native-secret")),
                route(Map.of("higress.io/rewrite-path", "/market-secret")), "NATIVE_DRIFT"));
        assertTrue(conflict.getMessage().contains("转发路径改写"));
        assertFalse(conflict.getMessage().contains("secret"));
    }
    @Test void compensatesOnlyTheMarketChange() {
        var target = route(Map.of("a", "2"));
        var live = route(Map.of("a", "2", "native-only", "true"));
        var before = route(Map.of("a", "1"));
        assertEquals(Map.of("a", "1", "native-only", "true"), annotations(NativeRoutePublicationMerge.merge(target, live, before, "ROLLBACK_NATIVE_CONFLICT")));
        assertThrows(ApiException.class, () -> NativeRoutePublicationMerge.merge(target, route(Map.of("a", "3")), before, "ROLLBACK_NATIVE_CONFLICT"));
    }
    @Test void handlesRemovalConvergenceAndAtomicRules() {
        assertEquals(Map.of(), annotations(NativeRoutePublicationMerge.merge(route(Map.of("a", "1")), route(Map.of()), route(Map.of()), "NATIVE_DRIFT")));
        assertThrows(ApiException.class, () -> NativeRoutePublicationMerge.merge(route(Map.of()),
                route(Map.of(), Map.of("rules", List.of("native"))), route(Map.of(), Map.of("rules", List.of("market"))), "NATIVE_DRIFT"));
    }
}
