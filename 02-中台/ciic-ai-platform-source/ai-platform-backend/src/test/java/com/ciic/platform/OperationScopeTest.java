package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ciic.platform.CapabilityModels.*;

class OperationScopeTest {
    @Test void scopesOverlapOnlyWhenARequestCouldMatchBoth() {
        var modelA = new OperationScope("POST", "model", "a");
        var modelB = new OperationScope("POST", "model", "b");
        var action = new OperationScope("POST", "action", "read");
        assertFalse(OperationScope.overlaps(modelA, modelB));
        assertTrue(OperationScope.overlaps(modelA, modelA));
        assertTrue(OperationScope.overlaps(modelA, action));
        assertTrue(OperationScope.overlaps(modelA, new OperationScope("POST", null, null)));
        assertTrue(OperationScope.overlaps(modelA, null));
        assertFalse(OperationScope.overlaps(modelA, new OperationScope("GET", null, null)));
        assertNotEquals(modelA.dispatchValue(), modelB.dispatchValue());
    }

    @Test void modelProbeMustUseTheDeclaredModel() {
        var scope = new OperationScope("POST", "model", "a");
        assertDoesNotThrow(() -> scope.validate(CapturePlans.Protocol.MODEL, new Probe("POST","{\"model\":\"a\"}",200,true)));
        for (String body : List.of("{}", "{\"model\":\"b\"}", "{\"model\":\"a\",\"model\":\"a\"}"))
            assertThrows(ApiException.class, () -> scope.validate(CapturePlans.Protocol.MODEL, new Probe("POST",body,200,true)));
    }

    @Test void oldSnapshotsRetainTheirPathScope() {
        var snapshot=decode("{\"interfaces\":[{\"interfaceId\":\"id\",\"key\":\"chat\",\"path\":\"/chat\",\"protocol\":\"MODEL\"}]}");
        assertNull(snapshot.interfaces().getFirst().operation());
        assertFalse(encode(snapshot).contains("\"operation\""));
    }

    @Test void aFrozenScopeMigrationCannotOverwriteAChangedPublishedInterface() {
        var probe = new Probe("POST", "{\"model\":\"a\"}", 200, true);
        var legacy = new Interface("iface", "chat", "/chat", CapturePlans.Protocol.MODEL, "upstream", "/old", probe);
        var next = new Snapshot(List.of(legacy.withOperation(new OperationScope("POST", "model", "a"))));
        var state = Map.<String,Object>of("status", "PUBLISHED", "active_revision_id", "previous");
        var db = mock(JdbcTemplate.class);
        var catalog = new CapabilityCatalog(db, null, null, mock(PlatformTransactionManager.class));
        String activeSnapshot = "SELECT snapshot_json FROM capability_revision WHERE id=?";
        when(db.queryForObject(activeSnapshot, String.class, "previous")).thenReturn(encode(new Snapshot(List.of(legacy))));
        assertTrue(ModelScopeMigration.checkRelease(catalog, state, "next", next));

        var changed = new Interface("iface", "chat", "/chat", CapturePlans.Protocol.MODEL, "upstream", "/new", probe);
        when(db.queryForObject(activeSnapshot, String.class, "previous")).thenReturn(encode(new Snapshot(List.of(changed))));
        var conflict = assertThrows(ApiException.class, () -> ModelScopeMigration.checkRelease(catalog, state, "next", next));
        assertEquals("INTERFACE_SCOPE_CONFLICT", conflict.code);
    }

    @Test void compiledIngressUsesTheNativeHeaderListFormat() {
        var adapter = new CapabilityNativeAdapter(null, new NativeCaptureConfiguration(false,""), false,"","");
        var scope = new OperationScope("POST", "model", "sample");
        var iface = new Interface("iface","chat","/chat",CapturePlans.Protocol.MODEL,"upstream","/chat",null).withOperation(scope);
        var resource = adapter.resource("networking.k8s.io/v1","Ingress","platform-route-iface","cap",Map.of(),
            Map.of("higress.io/request-header-control-remove","Authorization"));
        var compiled = new OperationSelectorNative(adapter).route(iface,resource);
        var annotations = adapter.map(adapter.map(compiled.get("metadata")).get("annotations"));
        assertEquals("Authorization," + OperationScope.HEADER, annotations.get("higress.io/request-header-control-remove"));
        assertEquals(scope.dispatchValue(), annotations.get(OperationScope.MATCH_HEADER));
    }
}
