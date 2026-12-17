package vip.mate.tool.security;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.workspace.core.service.WorkspaceService;

import java.util.Locale;
import java.util.Set;

/**
 * Request-scoped authorization for tools whose effects exceed ordinary chat.
 * Agent bindings describe what the shared agent may use; this service applies
 * the current requester's role as a second, non-cacheable intersection.
 */
@Service
@RequiredArgsConstructor
public class ToolAccessAuthorizationService {

    private static final Set<String> ADMIN_TOOLS = Set.of(
            "create_employee", "workflow_draft_generate", "skill_manage",
            "create_cron_job", "create_reminder", "toggle_cron_job", "delete_cron_job"
    );

    private static final Set<String> MEMBER_TOOLS = Set.of(
            "execute_code", "execute_shell_command", "browser_use",
            "write_file", "edit_file", "runskillscript",
            "local_execute_shell", "local_write_file", "local_edit_file",
            "record_lesson"
    );

    private final AuthService authService;
    private final WorkspaceService workspaceService;

    public Decision authorize(String toolName, ChatOrigin origin) {
        String normalized = normalize(toolName);
        String minimumRole = ADMIN_TOOLS.contains(normalized) ? "admin"
                : MEMBER_TOOLS.contains(normalized) ? "member" : null;
        if (minimumRole == null) {
            return Decision.permit();
        }

        ChatOrigin safeOrigin = origin != null ? origin : ChatOrigin.EMPTY;
        Long userId = safeOrigin.requesterUserId();
        Long workspaceId = safeOrigin.workspaceId();
        if (userId == null || workspaceId == null) {
            return Decision.deny("该工具需要已登录的工作区" + roleLabel(minimumRole) + "权限");
        }

        UserEntity user = authService.findById(userId);
        if (user != null && "admin".equalsIgnoreCase(user.getRole())) {
            return Decision.permit();
        }
        if (workspaceService.hasPermissionCached(workspaceId, userId, minimumRole)) {
            return Decision.permit();
        }
        return Decision.deny("当前用户没有使用该工具所需的工作区" + roleLabel(minimumRole) + "权限");
    }

    private static String normalize(String toolName) {
        return toolName == null ? "" : toolName.trim().toLowerCase(Locale.ROOT);
    }

    private static String roleLabel(String role) {
        return "admin".equals(role) ? "管理员" : "成员";
    }

    public record Decision(boolean allowed, String reason) {
        public static Decision permit() {
            return new Decision(true, "");
        }

        public static Decision deny(String reason) {
            return new Decision(false, reason);
        }
    }
}
