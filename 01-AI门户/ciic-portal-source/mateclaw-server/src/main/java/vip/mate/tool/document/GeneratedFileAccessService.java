package vip.mate.tool.document;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.auth.service.AuthService;
import vip.mate.workspace.conversation.ConversationService;
import vip.mate.exception.MateClawException;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class GeneratedFileAccessService {
    private final AuthService authService;
    private final ConversationService conversations;
    public void requireDownload(GeneratedFileCache.Entry entry, String username, Long workspaceId) {
        if (username == null || username.isBlank()) throw new MateClawException(401, "Authentication required");
        var user = authService.findByUsername(username);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) throw new MateClawException(401, "Authentication required");
        var scope = entry.scope();
        if (scope == null || workspaceId == null || !Objects.equals(scope.workspaceId(), workspaceId))
            throw new MateClawException(403, "File access denied; legacy files without ownership must be regenerated");
        var conversation = conversations.findByConversationId(scope.conversationId());
        // No global-admin override for someone else's private file.
        if (conversation == null || !Objects.equals(conversation.getWorkspaceId(), scope.workspaceId())
                || !Objects.equals(conversation.getUsername(), username))
            throw new MateClawException(403, "File access denied");
    }
}
