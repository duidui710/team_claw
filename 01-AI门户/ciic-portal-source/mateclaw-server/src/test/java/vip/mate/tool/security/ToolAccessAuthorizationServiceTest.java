package vip.mate.tool.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.workspace.core.service.WorkspaceService;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolAccessAuthorizationServiceTest {

    private AuthService authService;
    private WorkspaceService workspaceService;
    private ToolAccessAuthorizationService service;
    private ChatOrigin origin;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        workspaceService = mock(WorkspaceService.class);
        service = new ToolAccessAuthorizationService(authService, workspaceService);
        origin = ChatOrigin.web("conversation", "alice", 7L, null, null, 42L);
        UserEntity user = new UserEntity();
        user.setId(42L);
        user.setRole("user");
        when(authService.findById(42L)).thenReturn(user);
    }

    @Test
    void ordinaryChatToolRemainsAvailableToViewer() {
        assertTrue(service.authorize("read_file", origin).allowed());
    }

    @Test
    void viewerCannotUseMemberExecutionTool() {
        when(workspaceService.hasPermissionCached(7L, 42L, "member")).thenReturn(false);
        assertFalse(service.authorize("execute_shell_command", origin).allowed());
    }

    @Test
    void memberCanUseExecutionToolButCannotReconfigureSharedAgent() {
        when(workspaceService.hasPermissionCached(7L, 42L, "member")).thenReturn(true);
        when(workspaceService.hasPermissionCached(7L, 42L, "admin")).thenReturn(false);

        assertTrue(service.authorize("execute_code", origin).allowed());
        assertFalse(service.authorize("create_employee", origin).allowed());
    }

    @Test
    void workspaceAdminCanUseAgentAuthoringTool() {
        when(workspaceService.hasPermissionCached(7L, 42L, "admin")).thenReturn(true);
        assertTrue(service.authorize("create_employee", origin).allowed());
    }

    @Test
    void protectedToolFailsClosedWithoutAuthenticatedWorkspaceOrigin() {
        assertFalse(service.authorize("skill_manage", ChatOrigin.EMPTY).allowed());
    }
}
