package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class CapturePlansTest {
    private final CapturePlans plans = new CapturePlans();
    private CapturePlans.Binding binding(String path) { return new CapturePlans.Binding("interface_1", path, CapturePlans.Protocol.HTTP); }
    @Test void orderIndependentDigestAndImmutableSnapshot() {
        var input = new ArrayList<>(List.of(binding("/b"), binding("/a")));
        var plan = plans.preview(input);
        assertEquals(plan.configurationDigest(), plans.preview(input.reversed()).configurationDigest());
        input.clear(); assertEquals(2, plan.routes().size());
        assertThrows(UnsupportedOperationException.class, () -> plan.routes().clear());
        assertEquals("NOT_PUBLISHED", plan.publicationState()); assertFalse(plan.productionEligible());
    }
    @Test void everyRelevantChangeChangesDigest() {
        var digest = plans.preview(List.of(binding("/a"))).configurationDigest();
        for (var changed : List.of(binding("/b"), new CapturePlans.Binding("interface_2", "/a", CapturePlans.Protocol.HTTP),
                                   new CapturePlans.Binding("interface_1", "/a", CapturePlans.Protocol.MCP_STREAMABLE_HTTP)))
            assertNotEquals(digest, plans.preview(List.of(changed)).configurationDigest());
        assertNotEquals(digest, plans.preview(List.of(binding("/a"), binding("/b"))).configurationDigest());
    }
    @ParameterizedTest @ValueSource(strings={"/a?x=1", "/a*", "/a%2Fb", "/../a", "/a/./b", "/a//b", "relative", "/a#b", "/a\\b"})
    void ambiguousPathsRejected(String path) { assertEquals(422, assertThrows(ApiException.class, () -> plans.preview(List.of(binding(path)))).status); }
    @Test void rejectDuplicatesInvalidIdentifiersAndMissingProtocol() {
        assertThrows(ApiException.class, () -> plans.preview(List.of(binding("/a"), binding("/a"))));
        assertThrows(ApiException.class, () -> plans.preview(List.of(new CapturePlans.Binding("secret\nheader", "/a", CapturePlans.Protocol.HTTP))));
        assertThrows(ApiException.class, () -> plans.preview(List.of(new CapturePlans.Binding("i", "/a", null))));
    }
    @Test void boundedAndNonempty() {
        assertThrows(ApiException.class, () -> plans.preview(null));
        assertThrows(ApiException.class, () -> plans.preview(List.of()));
        var routes = new ArrayList<CapturePlans.Binding>();
        for (int i=0;i<64;i++) routes.add(binding("/route-"+i));
        assertEquals(64, plans.preview(routes).routes().size());
        routes.add(binding("/route-65")); assertThrows(ApiException.class, () -> plans.preview(routes));
    }
}
