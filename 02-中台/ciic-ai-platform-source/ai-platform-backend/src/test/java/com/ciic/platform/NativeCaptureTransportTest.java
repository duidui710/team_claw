package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeCaptureTransportTest {
    private static final Map<String,String> HOST = Map.of("name", "PLATFORM_CAPTURE_KEY", "valueFrom", "HOST");
    private static final Map<String,Object> CLIENT = Map.of("phase", "AUTHN", "defaultConfigDisable", false);
    private static final String CLUSTER = "outbound|18872||group-collector.fixture.dns";
    private static final String AUTHORITY = "group-collector.fixture.dns";

    private static Map<String,Object> upstream(String phase, List<?> env) {
        return Map.of("spec", Map.of("phase", phase, "failStrategy", "FAIL_OPEN", "defaultConfigDisable", false,
            "defaultConfig", Map.of("capture_role", "upstream", "four_views", true, "accept_signed_scope", true,
                "collector_cluster", CLUSTER, "collector_authority", AUTHORITY), "vmConfig", Map.of("env", env)));
    }

    private static void rejects(Map<String,Object> client, Map<String,Object> upstream) {
        assertEquals("NATIVE_CAPTURE_TRANSPORT_UNAVAILABLE", assertThrows(ApiException.class,
            () -> NativeRouteCapture.sharedTransport(client, upstream)).code);
    }

    @Test void acceptsGroupHostReferenceAndExistingSyncedPhaseWithoutCopyingOtherVariables() {
        var unrelated = Map.of("name", "OTHER", "valueFrom", "INLINE", "value", "unrelated-fixture-value");
        var expected = Map.of("collector_cluster", CLUSTER, "collector_authority", AUTHORITY,
            "vmConfig", Map.of("env", List.of(HOST)));
        for (String phase : List.of("STATS", "UNSPECIFIED_PHASE"))
            assertEquals(expected, NativeRouteCapture.sharedTransport(CLIENT, upstream(phase, List.of(HOST, unrelated))));
    }

    @Test void refusesToInheritInlineMissingOrAmbiguousCredentials() {
        var inline = Map.of("name", "PLATFORM_CAPTURE_KEY", "valueFrom", "INLINE", "value", "a".repeat(64));
        var mixed = Map.of("name", "PLATFORM_CAPTURE_KEY", "valueFrom", "HOST", "value", "a".repeat(64));
        for (List<?> env : List.of(List.of(), List.of(inline), List.of(mixed), List.of(HOST, HOST), List.of(HOST, inline)))
            rejects(CLIENT, upstream("STATS", env));
    }

    @Test void rejectsWrongPhaseAndDisabledOrScopedSharedClient() {
        rejects(CLIENT, upstream("AUTHZ", List.of(HOST)));
        rejects(Map.of("defaultConfigDisable", true), upstream("STATS", List.of(HOST)));
        rejects(Map.of("matchRules", List.of(Map.of("ingress", List.of("fixture")))), upstream("STATS", List.of(HOST)));
    }
}
