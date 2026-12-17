package vip.mate.agent.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import vip.mate.agent.model.AgentEntity;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.conversation.ConversationAccessService;
import vip.mate.workspace.conversation.ConversationService;
import vip.mate.workspace.conversation.model.ConversationEntity;
import vip.mate.workspace.core.service.WorkspaceService;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ExternalAgentConversationServiceTest {
    private final AuthService auth = mock(AuthService.class);
    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final ConversationAccessService access = mock(ConversationAccessService.class);
    private final ExternalAgentConversationService service = new ExternalAgentConversationService(auth, workspaces, conversations, access);
    private final AgentEntity agent = new AgentEntity();
    private final UserEntity user = new UserEntity();
    private final UsernamePasswordAuthenticationToken identity = new UsernamePasswordAuthenticationToken("alice", "", java.util.List.of());

    @BeforeEach void setUp() {
        user.setId(11L); user.setUsername("alice"); user.setEnabled(true);
        agent.setId(31L); agent.setWorkspaceId(21L); agent.setEnabled(true);
        when(auth.findByUsername("alice")).thenReturn(user);
        when(workspaces.hasPermissionCached(21L, 11L, "viewer")).thenReturn(true);
    }
    @Test void newConversationCarriesServerTrustedIdentity() {
        var origin = service.prepare(agent, "fresh", 21L, identity);
        verify(conversations).getOrCreateConversation("fresh", 31L, "alice", 21L);
        verify(access).requireOwnedConversation("fresh", "alice", 21L, 31L);
        assertThat(origin.conversationId()).isEqualTo("fresh");
        assertThat(origin.requesterId()).isEqualTo("alice");
        assertThat(origin.requesterUserId()).isEqualTo(11L);
        assertThat(origin.workspaceId()).isEqualTo(21L);
        assertThat(origin.agentId()).isEqualTo(31L);
    }
    @Test void defaultsArePerAccountAndAgentNotGlobalLiteral() {
        var first = service.prepare(agent, "default", 21L, identity);
        user.setId(12L);
        when(workspaces.hasPermissionCached(21L, 12L, "viewer")).thenReturn(true);
        var second = service.prepare(agent, null, 21L, identity);
        agent.setId(32L);
        var third = service.prepare(agent, " ", 21L, identity);
        assertThat(java.util.Set.of(first.conversationId(), second.conversationId(), third.conversationId())).hasSize(3);
    }
    @Test void defaultIdFitsDatabaseLimitEvenForMaximumSnowflakeIds() {
        user.setId(Long.MAX_VALUE); agent.setId(Long.MAX_VALUE); agent.setWorkspaceId(Long.MAX_VALUE);
        when(workspaces.hasPermissionCached(Long.MAX_VALUE, Long.MAX_VALUE, "viewer")).thenReturn(true);
        assertThat(service.prepare(agent, "default", Long.MAX_VALUE, identity).conversationId().length()).isLessThanOrEqualTo(64);
    }
    @Test void existingForeignConversationCannotBeClaimed() {
        when(conversations.findByConversationId("foreign")).thenReturn(new ConversationEntity());
        doThrow(new MateClawException(403, "denied")).when(access).requireOwnedConversation("foreign", "alice", 21L, 31L);
        assertThatThrownBy(() -> service.prepare(agent, "foreign", 21L, identity))
                .isInstanceOf(MateClawException.class).extracting("code").isEqualTo(403);
        verify(conversations, never()).getOrCreateConversation(anyString(), anyLong(), anyString(), anyLong());
    }
    @Test void uniqueKeyRaceStillChecksTheWinningOwner() {
        when(conversations.getOrCreateConversation("race", 31L, "alice", 21L)).thenThrow(new DuplicateKeyException("race"));
        doThrow(new MateClawException(403, "denied")).when(access).requireOwnedConversation("race", "alice", 21L, 31L);
        assertThatThrownBy(() -> service.prepare(agent, "race", 21L, identity)).isInstanceOf(MateClawException.class);
        verify(access).requireOwnedConversation("race", "alice", 21L, 31L);
    }
    @Test void workspaceOrAuthenticationFailureDoesNotTouchConversations() {
        assertThatThrownBy(() -> service.prepare(agent, "x", 22L, identity)).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> service.prepare(agent, "x", 21L, null)).isInstanceOf(MateClawException.class);
        when(workspaces.hasPermissionCached(21L, 11L, "viewer")).thenReturn(false);
        assertThatThrownBy(() -> service.prepare(agent, "x", 21L, identity)).isInstanceOf(MateClawException.class);
        verifyNoInteractions(conversations, access);
    }
    @Test void rejectsDisabledAccountAgentAndMalformedId() {
        user.setEnabled(false);
        assertThatThrownBy(() -> service.prepare(agent, "x", 21L, identity)).isInstanceOf(MateClawException.class);
        user.setEnabled(true); agent.setEnabled(false);
        assertThatThrownBy(() -> service.prepare(agent, "x", 21L, identity)).isInstanceOf(MateClawException.class);
        agent.setEnabled(true);
        assertThatThrownBy(() -> service.prepare(agent, "x".repeat(65), 21L, identity)).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> service.prepare(agent, "x\n", 21L, identity)).isInstanceOf(MateClawException.class);
        verifyNoInteractions(conversations, access);
    }
}
