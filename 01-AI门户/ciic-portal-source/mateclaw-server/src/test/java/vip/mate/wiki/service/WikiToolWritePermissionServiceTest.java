package vip.mate.wiki.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.tool.builtin.ToolExecutionContext;
import vip.mate.workspace.core.service.WorkspaceService;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WikiToolWritePermissionServiceTest {

    private final AuthService authService = mock(AuthService.class);
    private final WorkspaceService workspaceService = mock(WorkspaceService.class);
    private final WikiToolWritePermissionService service =
            new WikiToolWritePermissionService(authService, workspaceService);

    @AfterEach
    void clearContext() {
        ToolExecutionContext.clear();
    }

    @Test
    void workspaceMemberCannotMutateKnowledgeBaseThroughModel() {
        UserEntity user = user(8L, "user");
        when(authService.findById(8L)).thenReturn(user);
        when(workspaceService.hasPermissionCached(20L, 8L, "admin")).thenReturn(false);
        setOrigin(20L, 8L);

        assertFalse(service.canMutateCurrentWorkspace());
    }

    @Test
    void workspaceAdminCanMutateKnowledgeBaseThroughModel() {
        UserEntity user = user(8L, "user");
        when(authService.findById(8L)).thenReturn(user);
        when(workspaceService.hasPermissionCached(20L, 8L, "admin")).thenReturn(true);
        setOrigin(20L, 8L);

        assertTrue(service.canMutateCurrentWorkspace());
    }

    @Test
    void globalAdminCanMutateWithoutWorkspaceMembership() {
        UserEntity user = user(8L, "admin");
        when(authService.findById(8L)).thenReturn(user);
        setOrigin(20L, 8L);

        assertTrue(service.canMutateCurrentWorkspace());
    }

    @Test
    void missingAuthenticatedIdentityFailsClosed() {
        ToolExecutionContext.set("conv", "external-user", null, ChatOrigin.EMPTY);

        assertFalse(service.canMutateCurrentWorkspace());
    }

    private void setOrigin(Long workspaceId, Long userId) {
        ChatOrigin origin = ChatOrigin.web(
                "conv", "tester", workspaceId, null, null, userId);
        ToolExecutionContext.set("conv", "tester", null, origin);
    }

    private UserEntity user(Long id, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setRole(role);
        user.setEnabled(true);
        return user;
    }
}
