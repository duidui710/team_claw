package com.ciic.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyMcpInterfaceOptionsTest {
    @Test void legacyDraftChoiceRequiresTheInstalledProtectedWorker() {
        var catalog = new CapabilityCatalog(null, null, null,
            mock(org.springframework.transaction.PlatformTransactionManager.class));
        var controller = new CapabilityController(catalog, null, null, null);
        @SuppressWarnings("unchecked")
        var workers = (ObjectProvider<LegacyMcpProtectedReleaseWorker>) mock(ObjectProvider.class);
        catalog.protectedReleaseWorkers = workers;
        var ordinary = protocols(controller);
        assertFalse(ordinary.stream().anyMatch(LegacyMcpInterfaceOptionsTest::legacy));
        when(workers.getIfAvailable()).thenReturn(mock(LegacyMcpProtectedReleaseWorker.class));
        var enabled = protocols(controller);
        assertEquals(1, enabled.stream().filter(LegacyMcpInterfaceOptionsTest::legacy).count());
        assertEquals(ordinary, enabled.stream().filter(option -> !legacy(option)).toList());
    }

    private static boolean legacy(Map<?, ?> option) {
        return "MCP_LEGACY_HTTP_SSE".equals(option.get("code"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> protocols(CapabilityController controller) {
        return (List<Map<String, Object>>) controller.interfaceProtocols().get("data");
    }
}
