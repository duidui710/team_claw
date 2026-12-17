package vip.mate.agent.graph.executor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import vip.mate.agent.AgentToolSet;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.tool.guard.ToolGuard;
import vip.mate.tool.guard.ToolGuardResult;
import vip.mate.wiki.service.WikiAutoRetrievalSettingsService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolExecutionExecutorWikiSwitchTest {

    private ToolCallback wikiCallback() {
        ToolCallback callback = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn("wiki_search_pages");
        when(definition.description()).thenReturn("search wiki");
        when(definition.inputSchema()).thenReturn("{}");
        when(callback.getToolDefinition()).thenReturn(definition);
        when(callback.call(anyString(), any())).thenReturn("{\"matchCount\":1}");
        return callback;
    }

    private ToolExecutionExecutor executor(ToolCallback callback,
                                           WikiAutoRetrievalSettingsService settings) {
        AgentToolSet toolSet = AgentToolSet.fromCallbacks(List.of(), List.of(callback));
        ToolGuard alwaysAllow = (name, arguments) -> ToolGuardResult.allow();
        ToolExecutionExecutor executor =
                new ToolExecutionExecutor(toolSet, alwaysAllow, null, null);
        executor.setWikiAutoRetrievalSettingsService(settings);
        return executor;
    }

    @Test
    @DisplayName("关闭当前工作区自动问答后，即使模型从历史中复现 Wiki 工具名也不会执行")
    void disabledWorkspaceBlocksStaleWikiToolCall() {
        ToolCallback callback = wikiCallback();
        WikiAutoRetrievalSettingsService settings =
                mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabled(7L)).thenReturn(false);
        ToolExecutionExecutor executor = executor(callback, settings);

        var result = executor.execute(
                List.of(new AssistantMessage.ToolCall(
                        "wiki-1", "function", "wiki_search_pages",
                        "{\"agentId\":1000000001,\"query\":\"全谷物\"}")),
                "conv", "1000000001", false, "admin", null,
                ChatOrigin.web("conv", "admin", 7L, null));

        assertEquals(1, result.responses().size());
        assertTrue(result.responses().get(0).responseData().contains("知识库检索已关闭"));
        assertTrue(executor.filterWikiCallbacksForChat(
                List.of(callback), ChatOrigin.web("conv", "admin", 7L, null),
                "1000000001").isEmpty());
        verify(callback, never()).call(anyString(), any());
        verify(settings, org.mockito.Mockito.times(2)).isEnabled(7L);
        verify(settings, never()).isEnabledForAgent(1000000001L);
    }

    @Test
    @DisplayName("开启当前工作区自动问答后，Wiki 工具正常执行")
    void enabledWorkspaceAllowsWikiToolCall() {
        ToolCallback callback = wikiCallback();
        WikiAutoRetrievalSettingsService settings =
                mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabled(7L)).thenReturn(true);
        ToolExecutionExecutor executor = executor(callback, settings);

        var result = executor.execute(
                List.of(new AssistantMessage.ToolCall(
                        "wiki-2", "function", "wiki_search_pages",
                        "{\"agentId\":1000000001,\"query\":\"全谷物\"}")),
                "conv", "1000000001", false, "admin", null,
                ChatOrigin.web("conv", "admin", 7L, null));

        assertEquals("{\"matchCount\":1}", result.responses().get(0).responseData());
        assertEquals(1, executor.filterWikiCallbacksForChat(
                List.of(callback), ChatOrigin.web("conv", "admin", 7L, null),
                "1000000001").size());
        verify(callback).call(anyString(), any());
    }
}
