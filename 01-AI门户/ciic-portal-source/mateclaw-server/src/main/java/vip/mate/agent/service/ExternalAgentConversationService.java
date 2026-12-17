package vip.mate.agent.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.agent.model.AgentEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.conversation.ConversationAccessService;
import vip.mate.workspace.conversation.ConversationService;
import vip.mate.workspace.core.service.WorkspaceService;

/** HTTP-only boundary. Internal cron/channel entry points keep their explicit origin contracts. */
@Service
@RequiredArgsConstructor
public class ExternalAgentConversationService {
    private final AuthService auth;
    private final WorkspaceService workspaces;
    private final ConversationService conversations;
    private final ConversationAccessService access;

    public ChatOrigin prepare(AgentEntity agent, String requestedId, Long workspaceId, Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) throw new MateClawException(401, "请先登录");
        var user = auth.findByUsername(authentication.getName());
        if (user == null || user.getId() == null || !Boolean.TRUE.equals(user.getEnabled()))
            throw new MateClawException(401, "请先登录");
        if (agent == null) throw new MateClawException(404, "Agent not found");
        if (workspaceId == null || !workspaceId.equals(agent.getWorkspaceId())
                || !workspaces.hasPermissionCached(workspaceId, user.getId(), "viewer"))
            throw new MateClawException(403, "Agent access denied");
        if (!Boolean.TRUE.equals(agent.getEnabled())) throw new MateClawException(403, "Agent disabled");

        // Base-36 keeps three Snowflake IDs within the conversation_id VARCHAR(64) limit.
        // Never use a globally shared literal "default" for unrelated users or agents.
        String conversationId = requestedId == null || requestedId.isBlank() || "default".equals(requestedId)
                ? "api-default-" + Long.toUnsignedString(workspaceId, 36) + "-" + Long.toUnsignedString(user.getId(), 36)
                    + "-" + Long.toUnsignedString(agent.getId(), 36) : requestedId;
        if (conversationId.length() > 64 || conversationId.chars().anyMatch(Character::isISOControl))
            throw new MateClawException(400, "Invalid conversation ID");

        var existing = conversations.findByConversationId(conversationId);
        if (existing == null) {
            try {
                conversations.getOrCreateConversation(conversationId, agent.getId(), user.getUsername(), workspaceId);
            } catch (DuplicateKeyException | IllegalArgumentException raceOrForeignOwner) {
                // The unique-key winner must still pass exact ownership; never reassign it.
            }
        }
        access.requireOwnedConversation(conversationId, user.getUsername(), workspaceId, agent.getId());
        String baseUrl = null;
        try { baseUrl = ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString(); }
        catch (IllegalStateException noRequest) { /* Unit/internal invocation has no request host. */ }
        return ChatOrigin.web(conversationId, user.getUsername(), workspaceId, null, baseUrl, user.getId()).withAgent(agent.getId());
    }
}
