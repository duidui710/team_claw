package vip.mate.workspace.conversation;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import vip.mate.exception.MateClawException;

/** SQL-side scope for private records linked to a conversation. No administrator override. */
public final class PersonalConversationQueries {
    private PersonalConversationQueries() {}

    public static void requireIdentity(String username, Long workspaceId) {
        if (username == null || username.isBlank() || "anonymousUser".equals(username))
            throw new MateClawException(401, "Authentication required");
        if (workspaceId == null || workspaceId <= 0)
            throw new MateClawException(403, "Workspace context required");
    }

    public static <T> LambdaQueryWrapper<T> restrict(LambdaQueryWrapper<T> query,
                                                     String username, Long workspaceId) {
        requireIdentity(username, workspaceId);
        // Values are bound parameters. Missing/deleted/unowned conversations never match.
        return query.apply("conversation_id IN (SELECT c.conversation_id FROM mate_conversation c "
                + "WHERE c.username = {0} AND c.workspace_id = {1} AND c.deleted = 0)", username, workspaceId);
    }
}
