package vip.mate.wiki.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.tool.builtin.ToolExecutionContext;
import vip.mate.workspace.core.service.WorkspaceService;

/**
 * Authorizes knowledge-base mutations initiated by an LLM tool call.
 *
 * <p>Controller annotations cannot protect an {@code @Tool} invocation because
 * the call executes later on an agent worker thread. The authenticated user and
 * workspace therefore travel in {@link ChatOrigin}; this service resolves that
 * immutable identity and fails closed unless the requester is a global
 * administrator or an admin/owner of the current workspace.</p>
 */
@Service
@RequiredArgsConstructor
public class WikiToolWritePermissionService {

    private final AuthService authService;
    private final WorkspaceService workspaceService;

    public boolean canMutateCurrentWorkspace() {
        ChatOrigin origin = ToolExecutionContext.chatOrigin();
        if (origin == null || origin.workspaceId() == null || origin.requesterUserId() == null) {
            return false;
        }

        UserEntity user = authService.findById(origin.requesterUserId());
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            return false;
        }
        if ("admin".equalsIgnoreCase(user.getRole())) {
            return true;
        }
        return workspaceService.hasPermissionCached(
                origin.workspaceId(), user.getId(), "admin");
    }
}
