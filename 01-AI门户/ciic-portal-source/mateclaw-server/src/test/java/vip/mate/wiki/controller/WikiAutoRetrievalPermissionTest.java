package vip.mate.wiki.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;
import vip.mate.workspace.core.annotation.RequireWorkspaceRole;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WikiAutoRetrievalPermissionTest {

    @Test
    @DisplayName("Workspace members may update automatic Wiki retrieval")
    void updateUsesWorkspaceMemberGateInsteadOfGlobalAdminGate() throws Exception {
        Method method = WikiController.class.getMethod(
                "updateAutoRetrieval", Map.class, Long.class);

        RequireWorkspaceRole workspaceRole = method.getAnnotation(RequireWorkspaceRole.class);

        assertThat(workspaceRole).isNotNull();
        assertThat(workspaceRole.value()).isEqualTo("member");
        assertThat(method.getAnnotation(RequireGlobalAdmin.class)).isNull();
    }
}
