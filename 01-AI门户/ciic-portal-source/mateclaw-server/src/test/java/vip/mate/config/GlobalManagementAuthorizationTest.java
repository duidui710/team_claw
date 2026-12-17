package vip.mate.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.HandlerMethod;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.agent.repository.AgentMapper;
import vip.mate.workspace.core.service.WorkspaceService;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;
import vip.mate.workspace.core.annotation.RequireWorkspaceRole;
import vip.mate.system.controller.SystemSettingController;
import vip.mate.system.service.SystemSettingService;
import vip.mate.system.model.SystemSettingsDTO;
import vip.mate.tool.guard.controller.SecurityController;
import vip.mate.tool.guard.service.*;
import vip.mate.tool.mcp.controller.McpServerController;
import vip.mate.tool.mcp.service.McpServerService;
import vip.mate.tool.disclosure.ToolDisclosureService;
import vip.mate.approval.ApprovalWorkflowService;
import vip.mate.plugin.controller.PluginController;
import vip.mate.acp.controller.AcpEndpointController;
import vip.mate.audit.controller.AuditEventController;
import vip.mate.system.featureflag.FeatureFlagController;
import vip.mate.tool.controller.ToolController;
import vip.mate.wiki.controller.WikiAdminController;

import java.util.Arrays;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GlobalManagementAuthorizationTest {
    private final SystemSettingService settings = mock(SystemSettingService.class);
    private final ToolGuardConfigService guard = mock(ToolGuardConfigService.class);
    private final McpServerService mcp = mock(McpServerService.class);
    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final AuthService auth = mock(AuthService.class);
    private final UserEntity user = new UserEntity();
    private WorkspaceAccessInterceptor interceptor;
    private MockMvc mvc;

    @BeforeEach void setup() {
        user.setId(11L); user.setUsername("alice"); user.setRole("user"); user.setEnabled(true);
        when(auth.findByUsername("alice")).thenReturn(user);
        // A personal workspace owner legitimately satisfies all workspace roles.
        when(workspaces.hasPermissionCached(101L, 11L, "admin")).thenReturn(true);
        interceptor = new WorkspaceAccessInterceptor(workspaces, auth, mock(AgentMapper.class));
        ReflectionTestUtils.setField(interceptor, "personalDefaultEnabled", true);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("alice", null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new SystemSettingController(settings),
                new SecurityController(guard, mock(ToolGuardRuleService.class), mock(ToolGuardAuditService.class), mock(ApprovalWorkflowService.class)),
                new McpServerController(mcp, mock(ToolDisclosureService.class)))
                .addInterceptors(interceptor).build();
    }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }

    @Test void deniesGlobalWritesBeforeAnySideEffects() throws Exception {
        mvc.perform(put("/api/v1/settings").header("X-Workspace-Id", "101").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/security/guard/config").header("X-Workspace-Id", "101").contentType("application/json").content("{\"enabled\":false}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/mcp/servers").header("X-Workspace-Id", "101").contentType("application/json").content("{\"name\":\"probe\",\"transport\":\"stdio\",\"command\":\"not-executed\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(settings, guard, mcp);
    }
    @Test void globalAdminRetainsSettingsWrite() throws Exception {
        user.setRole("admin"); when(settings.saveSettings(any())).thenReturn(new SystemSettingsDTO());
        mvc.perform(put("/api/v1/settings").header("X-Workspace-Id", "101").contentType("application/json").content("{}"))
                .andExpect(status().isOk());
        verify(settings).saveSettings(any());
    }
    @Test void runtimeReadContainsOnlyNonSensitiveSwitches() throws Exception {
        SystemSettingsDTO dto = new SystemSettingsDTO(); dto.setStreamEnabled(true); dto.setDebugMode(false); dto.setSearchEnabled(true);
        dto.setSerperApiKey("synthetic-private"); dto.setSerperBaseUrl("http://internal-private");
        when(settings.getSettings()).thenReturn(dto);
        String json = mvc.perform(get("/api/v1/settings/runtime").header("X-Workspace-Id", "101"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json).contains("streamEnabled", "debugMode", "searchEnabled").doesNotContain("synthetic", "internal", "ApiKey", "BaseUrl");
    }
    @Test void everyGlobalManagementAnnotationUsesGlobalRatherThanWorkspaceRole() throws Exception {
        for (Class<?> type : List.of(SystemSettingController.class, SecurityController.class, McpServerController.class,
                PluginController.class, AcpEndpointController.class, AuditEventController.class,
                FeatureFlagController.class, ToolController.class, WikiAdminController.class)) {
            Object controller = construct(type);
            for (var method : type.getDeclaredMethods()) {
                RequireWorkspaceRole workspaceRole = method.getAnnotation(RequireWorkspaceRole.class);
                assertThat(workspaceRole == null || !"admin".equals(workspaceRole.value())).as(type.getSimpleName() + "." + method.getName()).isTrue();
                if (method.getAnnotation(RequireGlobalAdmin.class) == null) continue;
                var request = new MockHttpServletRequest("PUT", "/api/v1/audit-probe"); request.addHeader("X-Workspace-Id", "101");
                user.setRole("user");
                assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new HandlerMethod(controller, method))).isFalse();
                user.setRole("admin");
                assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new HandlerMethod(controller, method))).isTrue();
            }
        }
    }
    private Object construct(Class<?> type) throws Exception {
        var constructor = type.getConstructors()[0];
        return constructor.newInstance(Arrays.stream(constructor.getParameterTypes()).map(p -> mock(p)).toArray());
    }
}
