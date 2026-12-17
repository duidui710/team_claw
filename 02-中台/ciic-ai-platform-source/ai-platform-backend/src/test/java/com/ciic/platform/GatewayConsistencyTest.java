package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GatewayConsistencyTest {
    @Test void aiDeclarationHasNativeLocationAndDoesNotExposeOpaqueConfiguration() {
        var view = GatewayConsistency.aiRoute(Map.of(
            "metadata", Map.of("name", "market-model-fixture"),
            "spec", Map.of("upstreams", List.of(Map.of("provider", "openai-fixture", "weight", 100,
                    "credential", "test-secret")), "domains", List.of("api.example.test"),
                "pathPredicate", Map.of("matchType", "PRE", "matchValue", "/model/v1/chat/completions"),
                "customConfigs", Map.of("higress.io/full-path-regex", "true", "secret", "test-secret"),
                "headerPredicates", List.of(Map.of("key", "X-Private", "matchValue", "test-secret"),
                    Map.of("key", ":method", "matchType", "EQUAL", "matchValue", "POST")),
                "cors", Map.of("enabled", true))));
        assertEquals("AI_ROUTE_MANAGEMENT", view.get("consoleLocation"));
        assertEquals("AiRoute", view.get("nativeKind"));
        assertEquals("market-model-fixture", view.get("name"));
        assertEquals(List.of("openai-fixture"), view.get("destination"));
        assertEquals(List.of(Map.of("host", "api.example.test", "path", "/model/v1/chat/completions",
            "pathType", "FullPathRegex")), view.get("paths"));
        assertEquals(List.of("POST"), view.get("methods"));
        assertEquals(true, view.get("corsEnabled"));
        assertFalse(CapabilityModels.encode(view).contains("test-secret"));
    }

    @Test void readsAiBindingsByDeclarationAndNeverProjectsAReplacement() throws Exception {
        var connection = new NativeGatewayConnection(NativeGatewayConnection.review(
            "http://127.0.0.1:18874", "http://127.0.0.1:18322"));
        var inventory = spy(new GatewayInventory(connection, null));
        doReturn(List.of()).when(inventory).list(anyString());
        var db = mock(JdbcTemplate.class);
        var catalog = spy(new CapabilityCatalog(db, null, null, mock(PlatformTransactionManager.class)));
        doReturn(Map.of()).when(catalog).owned("owner", "cap", false);
        var snapshot = """
            {"interfaces":[{"interfaceId":"if-chat","key":"chat","path":"/model/v1/chat/completions",
                            "protocol":"MODEL","nativeAiProvider":"openai-fixture"}]}
            """;
        when(db.queryForList(contains("FROM capability c"), eq("cap")))
            .thenReturn(List.of(Map.of("id", "rev", "number", 3, "snapshot_json", snapshot)));
        String name = "market-model-fixture", path = MarketNativeAiRoute.PATH + name;
        String removed = MarketNativeAiRoute.PATH + "market-model-removed";
        when(db.queryForList(contains("FROM capability_native_binding"), eq("cap")))
            .thenReturn(List.of(Map.of("resource_path", path, "resource_uid", "uid", "spec_digest", "digest"),
                Map.of("resource_path", removed, "spec_digest", "absent")));
        var writer = mock(CapabilityNativeAdapter.class);
        String runtime = MarketNativeAiRoute.mount(name);
        when(writer.stable(any(CapabilityModels.Interface.class))).thenReturn(runtime);
        when(writer.publicationPath(runtime)).thenReturn(path);
        var actual = Map.<String,Object>of("metadata", Map.of("name",name), "spec", Map.of());
        when(writer.publicationResource(path)).thenReturn(actual);
        when(writer.publicationResource(removed)).thenReturn(null);
        when(writer.digest(actual)).thenReturn("digest");
        when(writer.digest(null)).thenReturn("absent");
        when(writer.uid(actual)).thenReturn("uid", "same-name-replacement");
        var consistency = new GatewayConsistency(inventory, catalog, writer);
        var state = consistency.state("owner", "cap");
        assertEquals("IN_SYNC", state.get("state"), String.valueOf(state.get("resources")));
        var routes = (List<?>) state.get("routes");
        assertEquals(1, routes.size());
        assertEquals("chat", GatewayInventory.map(GatewayInventory.map(routes.getFirst()).get("publicationInterface")).get("key"));
        var removedCheck = GatewayInventory.map(((List<?>) state.get("resources")).get(1));
        assertEquals("AiRoute", removedCheck.get("kind"));
        assertEquals(true, removedCheck.get("expectedAbsent"));
        verify(writer).publicationResource(removed);
        state = consistency.state("owner", "cap");
        assertEquals("DRIFTED", state.get("state"));
        assertEquals(List.of(), state.get("routes"));
        assertEquals("REPLACED", GatewayInventory.map(((List<?>) state.get("resources")).getFirst()).get("state"));
    }

}
