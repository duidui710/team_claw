package vip.mate.agent.graph.node;

import com.alibaba.cloud.ai.graph.OverAllState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import vip.mate.agent.AgentToolSet;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.agent.graph.NodeStreamingChatHelper;
import vip.mate.agent.graph.state.SourceEvidenceLedger;
import vip.mate.channel.web.ChatStreamTracker;
import vip.mate.wiki.service.WikiContextService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static vip.mate.agent.graph.state.MateClawStateKeys.*;

/**
 * ReasoningNode 输出 map 断言测试。
 * <p>
 * 验证每条退出路径的输出 map 都包含 needsToolCall + shouldSummarize 的显式值，
 * 防止 stale-state 导致 ReasoningDispatcher 误路由。
 */
class ReasoningNodeOutputTest {

    private ChatModel chatModel;
    private NodeStreamingChatHelper streamingHelper;
    private ChatStreamTracker streamTracker;
    private AgentToolSet toolSet;

    @BeforeEach
    void setUp() {
        chatModel = mock(ChatModel.class);
        streamingHelper = mock(NodeStreamingChatHelper.class);
        streamTracker = mock(ChatStreamTracker.class);
        toolSet = mock(AgentToolSet.class);
        when(toolSet.callbacks()).thenReturn(List.of());
        when(streamTracker.isStopRequested(anyString())).thenReturn(false);
    }

    private ReasoningNode createNode() {
        return new ReasoningNode(chatModel, toolSet, null, streamingHelper, null, streamTracker);
    }

    private ReasoningNode createNode(WikiContextService wikiContextService) {
        return new ReasoningNode(chatModel, toolSet, null, false,
                streamingHelper, null, streamTracker, 16384, wikiContextService);
    }

    /** 构建包含前一轮残留标志的 stale state */
    private OverAllState buildStaleState() {
        Map<String, Object> map = new HashMap<>();
        map.put(CONVERSATION_ID, "test-conv");
        map.put(SYSTEM_PROMPT, "you are a helper");
        map.put(USER_MESSAGE, "hello");
        map.put(MESSAGES, List.of());
        map.put(CURRENT_ITERATION, 3);
        map.put(MAX_ITERATIONS, 10);
        map.put(LLM_CALL_COUNT, 5);
        map.put(FORCED_TOOL_CALL, "");
        // 前一轮残留标志
        map.put(NEEDS_TOOL_CALL, true);
        map.put(SHOULD_SUMMARIZE, true);
        return new OverAllState(map);
    }

    // ===== 控制流标志断言辅助 =====

    private void assertControlFlagsCleared(Map<String, Object> output, String path) {
        assertEquals(false, output.get(NEEDS_TOOL_CALL),
                path + ": needsToolCall should be explicitly false");
        assertEquals(false, output.get(SHOULD_SUMMARIZE),
                path + ": shouldSummarize should be explicitly false");
    }

    private void assertLlmCallCountWritten(Map<String, Object> output, String path) {
        assertNotNull(output.get(LLM_CALL_COUNT),
                path + ": llmCallCount should be written");
        assertTrue((int) output.get(LLM_CALL_COUNT) > 0,
                path + ": llmCallCount should be positive");
    }

    // ===== 正常 final answer =====

    @Test
    @DisplayName("正常 final answer 路径：output 包含 needsToolCall=false + shouldSummarize=false")
    void normalFinalAnswer_clearsControlFlags() throws Exception {
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "回答内容", "", new AssistantMessage("回答内容"),
                List.of(), false, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        Map<String, Object> output = createNode().apply(buildStaleState());

        assertControlFlagsCleared(output, "normalFinalAnswer");
        assertLlmCallCountWritten(output, "normalFinalAnswer");
        assertEquals("回答内容", output.get(FINAL_ANSWER));
    }

    @Test
    @DisplayName("未实际调用知识库工具时不得追加自动召回片段来源")
    void autoRetrievedWikiContextWithoutWikiTool_doesNotAppendSources() throws Exception {
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "这是一个普通回答。", "", new AssistantMessage("这是一个普通回答。"),
                List.of(), false, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        WikiContextService wikiContextService = mock(WikiContextService.class);
        when(wikiContextService.isAutoRetrievalEnabled(any(), anyLong())).thenReturn(true);
        when(wikiContextService.buildRelevantContext(any(), anyLong(), anyString(), any(), anyList(), anyBoolean()))
                .thenReturn("""
                        <wiki-relevant>
                        - [1] 无关资料.pdf - 片段 1 <!--mate-source:type=source&title=%E6%97%A0%E5%85%B3%E8%B5%84%E6%96%99.pdf&chunkId=chunk-1&kbId=kb-1&rawId=raw-1-->
                        <source-excerpt>与当前问题无关的候选片段。</source-excerpt>
                        </wiki-relevant>
                        """);

        Map<String, Object> stateMap = new HashMap<>();
        stateMap.put(CONVERSATION_ID, "test-conv");
        stateMap.put(SYSTEM_PROMPT, "you are a helper");
        stateMap.put(USER_MESSAGE, "你好");
        stateMap.put(AGENT_ID, "1000000001");
        stateMap.put(CHAT_ORIGIN, ChatOrigin.web("test-conv", "u1", 1L, ""));
        stateMap.put(MESSAGES, List.of());
        stateMap.put(CURRENT_ITERATION, 1);
        stateMap.put(MAX_ITERATIONS, 10);
        stateMap.put(LLM_CALL_COUNT, 0);
        stateMap.put(FORCED_TOOL_CALL, "");

        Map<String, Object> output = createNode(wikiContextService).apply(new OverAllState(stateMap));

        assertEquals("这是一个普通回答。", output.get(FINAL_ANSWER));
        assertFalse(((String) output.get(FINAL_ANSWER)).contains("来源："));
        assertFalse(((String) output.get(FINAL_ANSWER)).contains("mate-source"));
        verify(wikiContextService).buildRelevantContext(any(), anyLong(), anyString(), any(), anyList(), anyBoolean());
    }

    @Test
    @DisplayName("自动知识库召回被回答明确引用时应保留可跳转来源元数据")
    void explicitlyCitedAutoRetrievedWikiContext_appendsClickableSourceMetadata() throws Exception {
        String title = "金融企业管理办法.docx";
        String answer = "根据《" + title + "》，集团公司负责监督执行。[1]\n\n**来源：** 《"
                + title + "》第二章 [1]";
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                answer, "", new AssistantMessage(answer), List.of(), false, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        WikiContextService wikiContextService = mock(WikiContextService.class);
        when(wikiContextService.isAutoRetrievalEnabled(any(), anyLong())).thenReturn(true);
        when(wikiContextService.buildRelevantContext(any(), anyLong(), anyString(), any(), anyList(), anyBoolean()))
                .thenReturn("""
                        <wiki-relevant>
                        - [1] 金融企业管理办法.docx - 第二章 <!--mate-source:type=source&title=%E9%87%91%E8%9E%8D%E4%BC%81%E4%B8%9A%E7%AE%A1%E7%90%86%E5%8A%9E%E6%B3%95.docx&chunkId=chunk-7&kbId=kb-42&rawId=raw-84&pageNumber=3-->
                        <source-excerpt>集团公司负责制定管理办法并监督执行。</source-excerpt>
                        </wiki-relevant>
                        """);

        Map<String, Object> stateMap = new HashMap<>();
        stateMap.put(CONVERSATION_ID, "test-conv");
        stateMap.put(SYSTEM_PROMPT, "you are a helper");
        stateMap.put(USER_MESSAGE, "管理职责第七条");
        stateMap.put(AGENT_ID, "1000000001");
        stateMap.put(CHAT_ORIGIN, ChatOrigin.web("test-conv", "u1", 1L, ""));
        stateMap.put(MESSAGES, List.of());
        stateMap.put(CURRENT_ITERATION, 1);
        stateMap.put(MAX_ITERATIONS, 10);
        stateMap.put(LLM_CALL_COUNT, 0);
        stateMap.put(FORCED_TOOL_CALL, "");

        Map<String, Object> output = createNode(wikiContextService).apply(new OverAllState(stateMap));

        String finalAnswer = (String) output.get(FINAL_ANSWER);
        assertTrue(finalAnswer.contains("来源："));
        assertTrue(finalAnswer.contains("<!--mate-source:"));
        assertTrue(finalAnswer.contains("kbId=kb-42"));
        assertTrue(finalAnswer.contains("rawId=raw-84"));
        assertTrue(finalAnswer.contains("chunkId=chunk-7"));
    }

    @Test
    @DisplayName("已流式正文仅追加来源表时：最终完整答案静默入库，不二次广播整段正文")
    void finalAnswerWithAppendedSources_marksContentStreamed() throws Exception {
        String streamedContent = "根据资料，应先检查离职限制情形 [1]";
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                streamedContent, "", new AssistantMessage(streamedContent),
                List.of(), false, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        Map<String, Object> stateMap = new HashMap<>();
        stateMap.put(CONVERSATION_ID, "test-conv");
        stateMap.put(SYSTEM_PROMPT, "you are a helper");
        stateMap.put(USER_MESSAGE, "高级管理人员离职前要检查什么");
        stateMap.put(MESSAGES, List.of());
        stateMap.put(CURRENT_ITERATION, 3);
        stateMap.put(MAX_ITERATIONS, 10);
        stateMap.put(LLM_CALL_COUNT, 5);
        stateMap.put(FORCED_TOOL_CALL, "");
        stateMap.put(SOURCE_EVIDENCE_LEDGER, SourceEvidenceLedger.fromWikiRelevantContext("""
                <wiki-relevant>
                - [1] 中国国际技术智力合作集团有限公司金融企业管理办法0721.docx - 第三十五条 <!--mate-source:type=source&title=%E4%B8%AD%E5%9B%BD%E5%9B%BD%E9%99%85%E6%8A%80%E6%9C%AF%E6%99%BA%E5%8A%9B%E5%90%88%E4%BD%9C%E9%9B%86%E5%9B%A2%E6%9C%89%E9%99%90%E5%85%AC%E5%8F%B8%E9%87%91%E8%9E%8D%E4%BC%81%E4%B8%9A%E7%AE%A1%E7%90%86%E5%8A%9E%E6%B3%950721.docx&chunkId=chunk-35&kbId=kb-1&rawId=raw-1-->
                <source-excerpt>存在不得办理离职手续情形的，应先检查相关责任认定、纪律审查、监察调查等情况。</source-excerpt>
                </wiki-relevant>
                """));

        Map<String, Object> output = createNode().apply(new OverAllState(stateMap));

        assertControlFlagsCleared(output, "finalAnswerWithAppendedSources");
        String finalAnswer = (String) output.get(FINAL_ANSWER);
        assertTrue(finalAnswer.startsWith(streamedContent));
        assertTrue(finalAnswer.contains("来源："));
        assertEquals(streamedContent, output.get(STREAMED_CONTENT),
                "the raw streamed body must still be persisted for history reload");
        assertEquals(true, output.get(CONTENT_STREAMED),
                "source-only final extension should not rebroadcast the full already-streamed answer");
    }

    @Test
    @DisplayName("源码证据不足的 final answer：原文进 streamedContent，警告作为 finalAnswer 追加")
    void evidenceInsufficientFinalAnswer_splitsPersistedContentAndWarning() throws Exception {
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "SkillController.java 是入口，SkillServiceImpl.java 负责业务。", "",
                new AssistantMessage("SkillController.java 是入口，SkillServiceImpl.java 负责业务。"),
                List.of(), false, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);
        Map<String, Object> stateMap = new HashMap<>();
        stateMap.put(CONVERSATION_ID, "test-conv");
        stateMap.put(SYSTEM_PROMPT, "you are a helper");
        stateMap.put(USER_MESSAGE, "分析源码");
        stateMap.put(MESSAGES, List.of());
        stateMap.put(CURRENT_ITERATION, 3);
        stateMap.put(MAX_ITERATIONS, 10);
        stateMap.put(LLM_CALL_COUNT, 5);
        stateMap.put(FORCED_TOOL_CALL, "");
        stateMap.put(SOURCE_EVIDENCE_LEDGER, SourceEvidenceLedger.empty()
                .withSourcePath("src/main/java/vip/mate/skill/controller/SkillController.java"));

        Map<String, Object> output = createNode().apply(new OverAllState(stateMap));

        assertControlFlagsCleared(output, "evidenceInsufficientFinalAnswer");
        assertEquals("evidence_insufficient", output.get(FINISH_REASON));
        assertEquals("SkillController.java 是入口，SkillServiceImpl.java 负责业务。",
                output.get(STREAMED_CONTENT));
        assertTrue(((String) output.get(FINAL_ANSWER)).contains("证据不足"));
        assertTrue(((String) output.get(FINAL_ANSWER)).contains("SkillServiceImpl.java"));
        assertEquals(false, output.get(CONTENT_STREAMED),
                "warning suffix should be broadcast and persisted as a visible final delta");
    }

    @Test
    @DisplayName("web_search final answer must not attach auto wiki-relevant sources by numeric collision")
    void webSearchFinalAnswer_doesNotAppendAutoWikiSources() throws Exception {
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "根据官网信息，当前领导班子如下 [1]\n\n网页来源：\n- [官网](https://example.com)",
                "",
                new AssistantMessage("根据官网信息，当前领导班子如下 [1]\n\n网页来源：\n- [官网](https://example.com)"),
                List.of(), false, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        WikiContextService wikiContextService = mock(WikiContextService.class);
        when(wikiContextService.isAutoRetrievalEnabled(any(), anyLong())).thenReturn(true);
        when(wikiContextService.buildRelevantContext(any(), anyLong(), anyString(), any(), anyList(), anyBoolean()))
                .thenReturn("""
                        <wiki-relevant>
                        - [1] 【中英双译】Dietary Guidelines for Americans, 2025-2030.pdf - 片段 1 - page 1 <!--mate-source:type=source&title=%E3%80%90%E4%B8%AD%E8%8B%B1%E5%8F%8C%E8%AF%91%E3%80%91Dietary%20Guidelines%20for%20Americans%2C%202025-2030.pdf&chunkId=chunk-1&kbId=kb-1&rawId=raw-1-->
                        <source-excerpt>unrelated nutrition source</source-excerpt>
                        </wiki-relevant>
                        """);

        Map<String, Object> stateMap = new HashMap<>();
        stateMap.put(CONVERSATION_ID, "test-conv");
        stateMap.put(SYSTEM_PROMPT, "you are a helper");
        stateMap.put(USER_MESSAGE, "查一下中智集团领导班子");
        stateMap.put(AGENT_ID, "1000000001");
        stateMap.put(CHAT_ORIGIN, ChatOrigin.web("test-conv", "u1", 1L, ""));
        stateMap.put(MESSAGES, List.of(ToolResponseMessage.builder().responses(List.of(
                new ToolResponseMessage.ToolResponse("call-web", "web_search",
                        "{\"results\":[{\"title\":\"官网\",\"url\":\"https://example.com\"}]}")))
                .build()));
        stateMap.put(CURRENT_ITERATION, 3);
        stateMap.put(MAX_ITERATIONS, 10);
        stateMap.put(LLM_CALL_COUNT, 5);
        stateMap.put(FORCED_TOOL_CALL, "");

        Map<String, Object> output = createNode(wikiContextService).apply(new OverAllState(stateMap));

        String finalAnswer = (String) output.get(FINAL_ANSWER);
        assertNotNull(finalAnswer);
        assertTrue(finalAnswer.contains("网页来源"));
        assertTrue(finalAnswer.contains("https://example.com"));
        assertFalse(finalAnswer.contains("Dietary Guidelines"),
                "web search numeric citations must not be resolved against auto-injected wiki citations");
        assertFalse(finalAnswer.contains("mate-source"));
    }

    // ===== 工具调用 =====

    @Test
    @DisplayName("tool call 路径：output 包含 needsToolCall=true + shouldSummarize=false")
    void toolCall_clearsShouldSummarize() throws Exception {
        AssistantMessage.ToolCall tc = new AssistantMessage.ToolCall("id1", "function", "search", "{}");
        AssistantMessage msg = AssistantMessage.builder()
                .content("temporary draft with stale sources")
                .toolCalls(List.of(tc))
                .build();
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "temporary draft with stale sources", "", msg, List.of(tc), true, 100, 50);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        Map<String, Object> output = createNode().apply(buildStaleState());

        assertEquals(true, output.get(NEEDS_TOOL_CALL));
        assertEquals(false, output.get(SHOULD_SUMMARIZE),
                "toolCall: shouldSummarize should be explicitly false");
        assertEquals("", output.getOrDefault(STREAMED_CONTENT, ""),
                "provisional content emitted alongside tool calls must not be persisted");
        assertLlmCallCountWritten(output, "toolCall");
    }

    // ===== Fatal error =====

    @Test
    @DisplayName("fatal error 路径：output 包含 needsToolCall=false + shouldSummarize=false + finalAnswer=错误文案")
    void fatalError_clearsControlFlags() throws Exception {
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "", "", new AssistantMessage(""),
                List.of(), false, 0, 0, false, "认证失败: Invalid API Key",
                NodeStreamingChatHelper.ErrorType.AUTH_ERROR);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        Map<String, Object> output = createNode().apply(buildStaleState());

        assertControlFlagsCleared(output, "fatalError");
        assertLlmCallCountWritten(output, "fatalError");
        String answer = (String) output.get(FINAL_ANSWER);
        assertNotNull(answer);
        assertTrue(answer.contains("认证失败"), "Fatal error answer should contain error message");
        assertEquals("error_fallback", output.get(FINISH_REASON));
    }

    @Test
    @DisplayName("thinking-only no-content 路径：标 INCOMPLETE 并附带可重试提示")
    void thinkingOnlyCap_preservedAsIncomplete() throws Exception {
        // Simulates the "深度思考 ... 5.4k chars never finishes" symptom:
        // helper disposes the stream after THINKING_ONLY_HARD_CAP_CHARS of
        // reasoning_content with zero visible content/tools. ReasoningNode
        // surfaces a short fallback line and preserves the thinking transcript.
        String thinkingTranscript = "我先读 X，再读 Y，再读 Z…".repeat(64);
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "", thinkingTranscript, new AssistantMessage(""),
                List.of(), false, 0, 600, true, "thinking_only_no_content",
                NodeStreamingChatHelper.ErrorType.UNKNOWN);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        Map<String, Object> output = createNode().apply(buildStaleState());

        assertControlFlagsCleared(output, "thinkingOnlyCap");
        assertLlmCallCountWritten(output, "thinkingOnlyCap");
        assertEquals("incomplete", output.get(FINISH_REASON));
        String answer = (String) output.get(FINAL_ANSWER);
        assertNotNull(answer);
        assertTrue(answer.contains("思考阶段"),
                "Fallback line should explain the thinking-only loop to the user");
        assertEquals(thinkingTranscript, output.get(FINAL_THINKING),
                "Thinking transcript must be preserved for the UI's collapse panel");
    }

    // ===== CancellationException (no content stop) =====

    @Test
    @DisplayName("CancellationException 路径：output 包含 needsToolCall=false + shouldSummarize=false + STOPPED")
    void cancellation_clearsControlFlags() throws Exception {
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString()))
                .thenThrow(new CancellationException("Stream stopped by user"));

        Map<String, Object> output = createNode().apply(buildStaleState());

        assertControlFlagsCleared(output, "cancellation");
        assertLlmCallCountWritten(output, "cancellation");
        assertEquals("stopped", output.get(FINISH_REASON));
        assertEquals("", output.get(FINAL_ANSWER));
    }

    // ===== Stopped with partial content =====

    @Test
    @DisplayName("stopped-with-partial 路径：output 包含 needsToolCall=false + shouldSummarize=false + STOPPED")
    void stoppedWithPartial_clearsControlFlags() throws Exception {
        NodeStreamingChatHelper.StreamResult result = new NodeStreamingChatHelper.StreamResult(
                "部分内容", "部分思考", new AssistantMessage("部分内容"),
                List.of(), false, 100, 30, true, null,
                NodeStreamingChatHelper.ErrorType.NONE, true);
        when(streamingHelper.streamCall(any(), any(), anyString(), anyString())).thenReturn(result);

        Map<String, Object> output = createNode().apply(buildStaleState());

        assertControlFlagsCleared(output, "stoppedWithPartial");
        assertLlmCallCountWritten(output, "stoppedWithPartial");
        assertEquals("stopped", output.get(FINISH_REASON));
        assertEquals("部分内容", output.get(FINAL_ANSWER));
    }
}
