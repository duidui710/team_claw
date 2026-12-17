package vip.mate.workspace.conversation;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.conversation.model.ConversationEntity;

import java.util.Objects;

/** Object-level authorization for account data; never trusts a client resource id alone. */
@Service
@RequiredArgsConstructor
public class ConversationAccessService {
    private final ConversationService conversationService;

    /** Personal memory extraction cannot use the global-admin conversation override. */
    public ConversationEntity requireOwnedConversation(String conversationId, String username,
                                                       Long workspaceId, Long agentId) {
        requireIdentity(username, workspaceId);
        ConversationEntity conversation = conversationService.findByConversationId(conversationId);
        if (conversation == null) throw new MateClawException(404, "Conversation not found");
        if (!Objects.equals(conversation.getUsername(), username)
                || !Objects.equals(conversation.getWorkspaceId(), workspaceId)
                || agentId == null || !Objects.equals(conversation.getAgentId(), agentId)) {
            throw new MateClawException(403, "Conversation access denied");
        }
        return conversation;
    }

    /** Allows this workspace's shared system-task conversation, but never another workspace. */
    public ConversationEntity findAccessibleConversation(String conversationId, String username, Long workspaceId) {
        requireIdentity(username, workspaceId);
        ConversationEntity conversation = conversationService.findByConversationId(conversationId);
        if (conversation == null) return null; // New chat polling before its first message.
        if (!Objects.equals(conversation.getWorkspaceId(), workspaceId)
                || !conversationService.isConversationOwner(conversationId, username)) {
            throw new MateClawException(403, "Conversation access denied");
        }
        return conversation;
    }

    private void requireIdentity(String username, Long workspaceId) {
        if (username == null || username.isBlank() || "anonymousUser".equals(username))
            throw new MateClawException(401, "Authentication required");
        if (workspaceId == null || workspaceId <= 0)
            throw new MateClawException(403, "Workspace context required");
    }
}
