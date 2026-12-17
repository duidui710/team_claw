package vip.mate.system.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import vip.mate.exception.MateClawException;
import vip.mate.system.model.PortalLink;
import vip.mate.system.controller.PortalLinkController;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PortalLinkServiceTest {
    private final SystemSettingService settings = mock(SystemSettingService.class);
    private final PortalLinkService service = new PortalLinkService(settings, new ObjectMapper());
    @Test void retainsCurrentNavigationUntilConfigured() {
        assertEquals(List.of("中台", "MASS", "使用手册"), service.get().stream().map(PortalLink::name).toList());
    }
    @Test void persistsTrimmedConfigurationAndReadsItAgain() {
        var saved = service.save(List.of(link("custom", "  公司平台  ", " https://ai-agent-platform.ciic.com.cn ")));
        assertEquals("公司平台", saved.getFirst().name());
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(settings).saveString(eq("portal.headerLinks"), captor.capture(), anyString());
        when(settings.getString("portal.headerLinks", null)).thenReturn(captor.getValue());
        assertEquals(saved, service.get());
    }
    @Test void deliberatelyEmptyConfigurationStaysEmpty() {
        when(settings.getString("portal.headerLinks", null)).thenReturn("[]");
        assertTrue(service.get().isEmpty());
    }
    @Test void rejectsScriptNetworkPathCredentialAndMalformedUrls() {
        for (String url : List.of("javascript:alert(1)", "data:text/html,test", "//evil.test", "/\\evil.test", "/%2fevil.test", "https://u:p@example.com", "https://", "https:/bad.test", "https://example.com/\n"))
            assertFalse(PortalLinkService.safeUrl(url), url);
        for (String url : List.of("https://ai-agent-platform.ciic.com.cn", "http://company.test/path", "/help", "/settings?tab=test#links"))
            assertTrue(PortalLinkService.safeUrl(url), url);
    }
    @Test void rejectsDuplicateIdsUnknownIconsAndInvalidFieldsBeforeWriting() {
        var valid = link("test", "公司平台", "https://example.com");
        assertThrows(MateClawException.class, () -> service.save(List.of(valid, valid)));
        assertThrows(MateClawException.class, () -> service.save(List.of(link("test", " ", "/help"))));
        assertThrows(MateClawException.class, () -> service.save(List.of(new PortalLink("test", "名字", "<svg>", "", "/help", true, false, true))));
        verify(settings, never()).saveString(anyString(), anyString(), anyString());
    }
    @Test void saveRequiresGlobalAdministrator() throws Exception {
        assertNotNull(PortalLinkController.class.getMethod("save", List.class).getAnnotation(RequireGlobalAdmin.class));
    }
    private PortalLink link(String id, String name, String url) {
        return new PortalLink(id, name, "globe", "悬浮提示", url, true, false, true);
    }
}
