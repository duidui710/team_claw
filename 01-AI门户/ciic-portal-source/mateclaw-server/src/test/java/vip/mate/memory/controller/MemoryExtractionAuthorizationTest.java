package vip.mate.memory.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import vip.mate.memory.MemoryProperties;
import vip.mate.memory.identity.MemoryOwnerResolver;
import vip.mate.memory.scheduler.DreamingScheduler;
import vip.mate.memory.service.*;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.document.WorkspaceFileService;
import vip.mate.workspace.conversation.*;
import vip.mate.workspace.conversation.model.ConversationEntity;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MemoryExtractionAuthorizationTest {
    private final ConversationService conversations = mock(ConversationService.class);
    private final MemorySummarizationService summaries = mock(MemorySummarizationService.class);
    private final MemoryOwnerResolver owners = mock(MemoryOwnerResolver.class);
    private final ConversationEntity row = new ConversationEntity();
    private final MemoryController controller = new MemoryController(mock(MemoryEmergenceService.class), summaries,
            mock(MemoryRecallService.class), mock(MemoryProperties.class), mock(DreamingScheduler.class),
            mock(WorkspaceFileService.class), mock(StructuredMemoryConsolidationService.class), owners,
            new ConversationAccessService(conversations));
    private final UsernamePasswordAuthenticationToken alice = new UsernamePasswordAuthenticationToken("alice", null, List.of());
    @BeforeEach void setup() {
        row.setUsername("alice"); row.setWorkspaceId(11L); row.setAgentId(101L);
        when(conversations.findByConversationId("conv")).thenReturn(row);
        when(owners.resolveWebUser("alice", 11L)).thenReturn("user:alice:workspace:11");
    }
    @Test void rejectsForeignConversationWithoutExtractionOrOwnerResolution() {
        row.setUsername("bob");
        assertThatThrownBy(() -> controller.triggerSummarize(101L, "conv", 11L, alice))
                .isInstanceOfSatisfying(MateClawException.class, e -> assertThat(e.getCode()).isEqualTo(403));
        verifyNoInteractions(summaries, owners);
    }
    @Test void rejectsWrongAgentAndWorkspaceWithoutExtraction() {
        assertThatThrownBy(() -> controller.triggerSummarize(102L, "conv", 11L, alice)).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> controller.triggerSummarize(101L, "conv", 22L, alice)).isInstanceOf(MateClawException.class);
        verifyNoInteractions(summaries, owners);
    }
    @Test void successfulExtractionPreservesPersonalOwnerKey() {
        controller.triggerSummarize(101L, "conv", 11L, alice);
        verify(summaries).analyzeAndUpdateMemory(101L, "conv", "user:alice:workspace:11");
    }
    @Test void anonymousRequestsCannotTriggerExtraction() {
        assertThatThrownBy(() -> controller.triggerSummarize(101L, "conv", 11L, null)).isInstanceOf(MateClawException.class);
        verifyNoInteractions(conversations, summaries, owners);
    }
}
