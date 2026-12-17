package vip.mate.system.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import vip.mate.exception.MateClawException;
import vip.mate.system.controller.PortalToolController;
import vip.mate.system.model.PortalTool;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PortalToolServiceTest {
    private final SystemSettingService settings = mock(SystemSettingService.class);
    private final PortalToolService service = new PortalToolService(settings, new ObjectMapper());

    @Test void firstVisitUsesFirstFourOfExistingCatalog() {
        var configuration = service.getConfiguration(12L);
        assertEquals(20, configuration.tools().size());
        assertEquals(List.of("visa", "service", "policy", "risk"), configuration.selectedIds());
    }

    @Test void selectionsBelongToAuthenticatedAccountAndCanBeEmpty() {
        var ids = service.saveSelection(12L, List.of("risk", "visa"));
        assertEquals(List.of("risk", "visa"), ids);
        verify(settings).saveString(eq("portal.tools.selection.12"), eq("[\"risk\",\"visa\"]"), anyString());
        when(settings.getString("portal.tools.selection.12", null)).thenReturn("[]");
        assertTrue(service.getConfiguration(12L).selectedIds().isEmpty());
    }

    @Test void rejectsUnknownDuplicateAndOverLimitSelections() {
        assertThrows(MateClawException.class, () -> service.saveSelection(1L, List.of("unknown")));
        assertThrows(MateClawException.class, () -> service.saveSelection(1L, List.of("visa", "visa")));
        assertThrows(MateClawException.class, () -> service.saveSelection(1L,
                List.of("visa", "service", "policy", "risk", "meeting", "translate", "prompt", "document", "hr")));
        verify(settings, never()).saveString(startsWith("portal.tools.selection."), anyString(), anyString());
    }

    @Test void catalogEditsAreValidatedAndAdminOnly() throws Exception {
        var tool = new PortalTool("new-tool", " 新工具 ", " 说明 ", "office", " 提示词 ");
        assertEquals("新工具", service.saveTools(List.of(tool)).getFirst().name());
        assertThrows(MateClawException.class, () -> service.saveTools(List.of(tool, tool)));
        assertThrows(MateClawException.class, () -> service.saveTools(List.of(new PortalTool("bad", "工具", "", "office", " "))));
        assertNotNull(PortalToolController.class.getMethod("saveTools", List.class).getAnnotation(RequireGlobalAdmin.class));
    }

    @Test void savedCatalogSupportsLinksAndLegacyPromptEntries() {
        var link = new PortalTool("wiki", "内部文档", "", "office", "", " https://wiki.example.com/help ");
        assertEquals("https://wiki.example.com/help", service.saveTools(List.of(link)).getFirst().url());
        when(settings.getString("portal.tools.catalog", null)).thenReturn("""
                [
                  {"id":"old","name":"旧工具","category":"office","prompt":"旧提示词"},
                  {"id":"wiki","name":"内部文档","category":"office","url":"https://wiki.example.com/help"}
                ]
                """);
        assertEquals("旧提示词", service.getTools().getFirst().prompt());
        assertEquals("https://wiki.example.com/help", service.getTools().get(1).url());
    }

    @Test void rejectsUnsafeUrlsAndToolsWithTwoActions() {
        for (String url : List.of("javascript:alert(1)", "data:text/html,test", "//example.com",
                "https:///example.com", "https://user:pass@example.com", "https://example.com:99999")) {
            assertThrows(MateClawException.class,
                    () -> service.saveTools(List.of(new PortalTool("link", "网页", "", "office", "", url))));
        }
        assertThrows(MateClawException.class, () -> service.saveTools(List.of(
                new PortalTool("link", "网页", "", "office", "提示词", "https://example.com"))));
    }
}
