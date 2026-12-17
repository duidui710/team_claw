package com.ciic.platform;

import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CapabilityProbeResponseTest {
    @Test
    void quickRecheckRequiresTheGatewayNoRouteResponse() {
        var unmatched=Map.of("Server", List.of("istio-envoy"), "Content-Length", List.of("0"));
        var headers=HttpHeaders.of(unmatched,(name,value)->true);
        assertTrue(CapabilityNativeAdapter.unmatchedGatewayRoute(404, headers));
        assertTrue(CapabilityNativeAdapter.unmatchedGatewayRoute(404,HttpHeaders.of(Map.of(
                "Server", List.of("local-proxy", "istio-envoy"), "Content-Length", List.of("0")),(name,value)->true)));
        assertFalse(CapabilityNativeAdapter.unmatchedGatewayRoute(401, headers));
        assertFalse(CapabilityNativeAdapter.unmatchedGatewayRoute(503, headers));
        assertFalse(CapabilityNativeAdapter.unmatchedGatewayRoute(404,HttpHeaders.of(Map.of(
                "Server", List.of("istio-envoy"), "Content-Length", List.of("10")),(name,value)->true)));
        assertFalse(CapabilityNativeAdapter.unmatchedGatewayRoute(404,HttpHeaders.of(Map.of(
                "Server", List.of("istio-envoy"), "Content-Length", List.of("0"),
                "X-Platform-Revision", List.of("revision-new")),(name,value)->true)));
        assertFalse(CapabilityNativeAdapter.unmatchedGatewayRoute(404,HttpHeaders.of(Map.of(
                "Server", List.of("istio-envoy"), "Content-Length", List.of("0"),
                "X-Envoy-Upstream-Service-Time", List.of("0")),(name,value)->true)));
    }

    @Test
    void distinguishesAwaitingReleaseRoutingFromUpstreamErrors() {
        assertEquals("RELEASE_ROUTE_PENDING", assertThrows(ApiException.class, () ->
                CapabilityNativeAdapter.verifyProbeResponse(404, 200, null, "revision-new", true)).code);
        assertEquals("PROBE_HTTP_404", assertThrows(ApiException.class, () ->
                CapabilityNativeAdapter.verifyProbeResponse(404, 200, "revision-new", "revision-new", true)).code);
        assertEquals("PROBE_HTTP_401", assertThrows(ApiException.class, () ->
                CapabilityNativeAdapter.verifyProbeResponse(401, 200, null, "revision-new", true)).code);
        assertEquals("PROBE_HTTP_404", assertThrows(ApiException.class, () ->
                CapabilityNativeAdapter.verifyProbeResponse(404, 200, null, "revision-new", false)).code);
    }

    @Test
    void releaseStillRequiresTheExpectedStatusAndRevision() {
        assertDoesNotThrow(() -> CapabilityNativeAdapter.verifyProbeResponse(200, 200, "revision-new", "revision-new", true));
        assertEquals("ROUTE_NOT_EFFECTIVE", assertThrows(ApiException.class, () ->
                CapabilityNativeAdapter.verifyProbeResponse(200, 200, "revision-old", "revision-new", true)).code);
    }
}
