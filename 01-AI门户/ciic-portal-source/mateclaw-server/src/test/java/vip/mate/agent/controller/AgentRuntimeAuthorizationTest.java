package vip.mate.agent.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import vip.mate.agent.AgentService;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.agent.model.AgentEntity;
import vip.mate.agent.service.ExternalAgentConversationService;
import vip.mate.exception.MateClawException;

import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AgentRuntimeAuthorizationTest {
    private final AgentService runtime = mock(AgentService.class);
    private final ExternalAgentConversationService boundary = mock(ExternalAgentConversationService.class);
    private final AgentController controller = new AgentController(runtime, null, null, null, null, null, null, null,
            new ObjectMapper(), boundary);
    private final UsernamePasswordAuthenticationToken identity = new UsernamePasswordAuthenticationToken("alice", "", List.of());
    private final AgentEntity agent = agent();
    private final ChatOrigin origin = ChatOrigin.web("api-default-2-1-3", "alice", 2L, null, null, 1L).withAgent(3L);

    private AgentEntity agent() {
        var a = new AgentEntity(); a.setId(3L); a.setWorkspaceId(2L); a.setEnabled(true); return a;
    }
    private AgentController.ChatRequest request() {
        var r = new AgentController.ChatRequest(); r.setMessage("test"); return r;
    }
    @AfterEach void close() {
        ((ExecutorService) ReflectionTestUtils.getField(controller, "sseExecutor")).shutdownNow();
    }
    @Test void syncAndExecuteUseResolvedConversationAndTrustedOrigin() {
        when(runtime.getAgent(3L)).thenReturn(agent);
        when(boundary.prepare(agent, "default", 2L, identity)).thenReturn(origin);
        when(runtime.chat(3L, "test", origin.conversationId(), origin)).thenReturn("ok");
        when(runtime.execute(3L, "test", origin.conversationId(), origin)).thenReturn("done");
        assertThat(controller.chat(3L, request(), 2L, identity).getData()).isEqualTo("ok");
        assertThat(controller.execute(3L, request(), 2L, identity).getData()).isEqualTo("done");
        verify(runtime).chat(3L, "test", origin.conversationId(), origin);
        verify(runtime).execute(3L, "test", origin.conversationId(), origin);
        verify(runtime, never()).chat(anyLong(), anyString(), anyString());
        verify(runtime, never()).execute(anyLong(), anyString(), anyString());
    }
    @Test void streamingCarriesIdentityIntoItsBackgroundWorker() {
        when(runtime.getAgent(3L)).thenReturn(agent);
        when(boundary.prepare(agent, "default", 2L, identity)).thenReturn(origin);
        when(runtime.chatStream(3L, "test", origin.conversationId(), origin)).thenReturn(Flux.just("ok"));
        assertThat(controller.chatStream(3L, "test", "default", 2L, identity)).isNotNull();
        verify(runtime, timeout(1000)).chatStream(3L, "test", origin.conversationId(), origin);
        verify(runtime, never()).chatStream(anyLong(), anyString(), anyString());
    }
    @Test void allThreeRoutesDenyBeforeModelOrAsyncWork() {
        when(runtime.getAgent(3L)).thenReturn(agent);
        when(boundary.prepare(agent, "default", 2L, identity)).thenThrow(new MateClawException(403, "denied"));
        assertThatThrownBy(() -> controller.chat(3L, request(), 2L, identity)).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> controller.execute(3L, request(), 2L, identity)).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> controller.chatStream(3L, "test", "default", 2L, identity)).isInstanceOf(MateClawException.class);
        verify(runtime, never()).chat(anyLong(), anyString(), anyString(), any());
        verify(runtime, never()).execute(anyLong(), anyString(), anyString(), any());
        verify(runtime, never()).chatStream(anyLong(), anyString(), anyString(), any());
    }
}
