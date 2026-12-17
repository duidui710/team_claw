package vip.mate.workspace.conversation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.conversation.model.ConversationEntity;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConversationAccessServiceTest {
    private final ConversationService conversations = mock(ConversationService.class);
    private final ConversationAccessService service = new ConversationAccessService(conversations);
    private final ConversationEntity row = new ConversationEntity();
    @BeforeEach void setup() {
        row.setConversationId("conv"); row.setUsername("alice"); row.setWorkspaceId(11L); row.setAgentId(101L);
        when(conversations.findByConversationId("conv")).thenReturn(row);
    }
    private void assertForbidden(Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(MateClawException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(403));
    }
    @Test void allowsExactOwnerWorkspaceAndAgent() {
        assertThat(service.requireOwnedConversation("conv", "alice", 11L, 101L)).isSameAs(row);
    }
    @Test void deniesForeignOwnerEvenWhenLegacyAdminOverrideWouldAllow() {
        when(conversations.isConversationOwner("conv", "admin")).thenReturn(true);
        assertForbidden(() -> service.requireOwnedConversation("conv", "admin", 11L, 101L));
    }
    @Test void deniesAnotherWorkspace() {
        assertForbidden(() -> service.requireOwnedConversation("conv", "alice", 22L, 101L));
    }
    @Test void deniesAnotherAgent() {
        assertForbidden(() -> service.requireOwnedConversation("conv", "alice", 11L, 202L));
    }
    @Test void deniesNullWorkspaceAndAgent() {
        assertForbidden(() -> service.requireOwnedConversation("conv", "alice", null, 101L));
        assertForbidden(() -> service.requireOwnedConversation("conv", "alice", 11L, null));
    }
    @Test void requiresAuthenticationBeforeReadingConversation() {
        assertThatThrownBy(() -> service.requireOwnedConversation("conv", null, 11L, 101L))
                .isInstanceOfSatisfying(MateClawException.class, ex -> assertThat(ex.getCode()).isEqualTo(401));
        verifyNoInteractions(conversations);
    }
    @Test void rejectsMissingConversationForExtraction() {
        assertThatThrownBy(() -> service.requireOwnedConversation("missing", "alice", 11L, 101L))
                .isInstanceOfSatisfying(MateClawException.class, ex -> assertThat(ex.getCode()).isEqualTo(404));
    }
    @Test void pollingEmptyNewConversationIsHarmless() {
        assertThat(service.findAccessibleConversation("new", "alice", 11L)).isNull();
    }
    @Test void allowsSharedTaskConversationOnlyWithVisibilityAndMatchingWorkspace() {
        row.setUsername("system"); when(conversations.isConversationOwner("conv", "alice")).thenReturn(true);
        assertThat(service.findAccessibleConversation("conv", "alice", 11L)).isSameAs(row);
        assertForbidden(() -> service.findAccessibleConversation("conv", "alice", 22L));
    }
    @Test void rejectsAnotherOwnersConversationInSameWorkspace() {
        assertForbidden(() -> service.findAccessibleConversation("conv", "bob", 11L));
    }
}
