package vip.mate.agent.graph.node;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.StringUtils;
import vip.mate.agent.AgentToolSet;
import vip.mate.agent.GraphEventPublisher;
import vip.mate.llm.chatmodel.ThinkingLevelHolder;
import vip.mate.agent.graph.NodeStreamingChatHelper;
import vip.mate.agent.context.ConversationWindowManager;
import vip.mate.agent.context.LoopBudgetConfig;
import vip.mate.agent.context.PrefixBudgetPlan;
import vip.mate.agent.context.LoopMessageBudgeter;
import vip.mate.agent.context.NetworkAccessPolicy;
import vip.mate.agent.context.RuntimeContextInjector;
import vip.mate.agent.context.TokenEstimator;
import vip.mate.agent.graph.state.FinishReason;
import vip.mate.agent.graph.state.MateClawStateAccessor;
import vip.mate.agent.graph.state.MateClawStateKeys;
import vip.mate.agent.graph.state.SourceEvidenceLedger;
import vip.mate.agent.graph.executor.ToolExecutionExecutor;

import vip.mate.channel.web.ChatStreamTracker;

import java.util.*;
import java.util.concurrent.CancellationException;

import static vip.mate.agent.graph.state.MateClawStateKeys.*;

/**
 * 推理节点（ReAct Thought 阶段）
 * <p>
 * 调用 LLM 进行单次推理，判断是否需要工具调用。
 * 关键：通过 internalToolExecutionEnabled=false 禁用 ChatModel 内部工具循环，
 * 使 StateGraph 完全控制 ReAct 循环。
 * <p>
 * 支持 forced_tool_call 机制：当审批通过后的重放请求到达时，
 * 跳过 LLM 调用，直接发出预批准的工具调用。
 * <p>
 * 使用 {@link NodeStreamingChatHelper} 进行流式调用，实时推送 content/thinking 增量。
 *
 * @author MateClaw Team
 */
@Slf4j
public class ReasoningNode implements NodeAction {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /** Optional schema filter; execution remains authoritatively gated downstream. */
    private ToolExecutionExecutor toolExecutionExecutor;

    public void setToolExecutionExecutor(ToolExecutionExecutor executor) {
        this.toolExecutionExecutor = executor;
    }

    private static MateClawStateAccessor.OutputBuilder reasonOutput() {
        return MateClawStateAccessor.output();
    }

    /**
     * 单次 LLM 调用的默认最大输出 token 数，防止退化输出无限生成。
     * <p>
     * RFC-049 follow-up (2026-04-27): bumped 4096 → 16384. 4096 was hitting
     * the cap when models emit large generative tool_call args (e.g. renderDocx
     * with a multi-thousand-character markdown body) on top of thinking
     * content for reasoning_effort=high — the JSON args got truncated mid-
     * stream, the tool failed to parse, the docx was never generated. 16k is
     * the conservative ceiling that covers typical "write a long document"
     * tool calls without enabling true runaway loops (those are bounded by
     * iteration count, not per-call tokens).
     */
    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 16384;

    /**
     * Stateless singleton used to budget the per-iteration working message
     * list. Static-final because the budgeter holds no mutable state — the
     * choice keeps the existing ReasoningNode constructor surface unchanged
     * (it already carries 13 parameters across 5 overloads) and makes the
     * dependency obvious to anyone reading the class.
     */
    private static final LoopMessageBudgeter LOOP_BUDGETER = new LoopMessageBudgeter();

    /**
     * Fallback context window used when no provider-level value is wired in.
     * Calibrated to the same default {@code ConversationWindowProperties}
     * uses for its multi-turn budget so the two layers stay in sync. Models
     * with smaller windows still benefit — the budgeter triggers earlier on
     * raw message volume via {@code absoluteMaxMessages}.
     */
    private static final int DEFAULT_LOOP_CONTEXT_WINDOW_TOKENS = 128_000;

    /**
     * Conservative buffer added to the per-loop budget's reservedPrefixTokens
     * to cover non-history prompt segments that are appended <em>after</em>
     * the budget runs: the runtime-rendered skill catalog, runtime-context
     * snapshot, wiki injection, progress ledger snapshot, and assorted
     * marker SystemMessages. Underestimating here only delays the trigger
     * slightly; loop invariants (anchor preservation, tool-pair integrity)
     * are unaffected. Sized for a typical agent with 20–30 skills and
     * moderate wiki content.
     */
    private static final int LOOP_PREFIX_AUXILIARY_RESERVE_TOKENS = 4_000;

    /**
     * DashScope's native chat API caps {@code max_tokens} at 8192 and returns a
     * 400 {@code InvalidParameter} ("Range of max_tokens should be [1, 8192]")
     * for anything larger. The failover layer misclassifies that 400 as
     * "model not found" and silently switches to a different provider, so the
     * per-call ceiling must be clamped to this value for DashScope-backed
     * models — keeping {@link #DEFAULT_MAX_OUTPUT_TOKENS} for every other
     * provider that does accept the larger budget.
     */
    private static final int DASHSCOPE_MAX_OUTPUT_TOKENS = 8192;

    /**
     * Max times to re-prompt the model when it returns a completely empty turn
     * (no tool call, no content, no thinking) before accepting termination.
     * A blank turn is otherwise treated as a final answer and ends the run; on
     * long multi-step tasks that surfaces as the agent quitting mid-way.
     */
    private static final int MAX_EMPTY_COMPLETION_RETRIES = 2;

    /**
     * Number of newest tool-response messages kept verbatim in the model
     * input; older ones have their bodies collapsed to a one-line "old
     * output cleared" placeholder while keeping the toolCallId / tool name
     * so the assistant/tool pairing remains valid. The latest few results
     * are what the model is reasoning over right now — beyond that, the
     * content is history and re-call (or read_file on the spill path) is
     * cheaper than carrying every previous body forward across iterations.
     */
    private static final int KEEP_RECENT_TOOL_RESPONSES = 3;

    /** Continuation nudge appended to the prompt when the model returns an empty turn. */
    private static final String EMPTY_COMPLETION_NUDGE =
            "Your previous turn was empty. If the task is not yet complete, continue now "
            + "with the next concrete step — call a tool or write the next part. If every "
            + "required step is already done, output the final answer to the user now.";

    /**
     * Continuation nudge for the most common premature-stop pattern: an empty
     * turn immediately after a successful tool call. The tool result is already
     * in context but the model stopped before writing the user-facing answer
     * (e.g. a download URL produced by a send-file tool). Anchoring the nudge to
     * the tool result recovers the answer in the same run instead of leaving the
     * user to send another message to resume.
     */
    private static final String POST_TOOL_EMPTY_NUDGE =
            "上一步工具已成功返回(结果在上文)。请基于工具结果直接给出面向用户的最终答复"
            + "(例如下载地址 / 执行结论),不要停在思考阶段,也不要只描述\"接下来要做什么\"。";

    /**
     * Continuation nudge for a turn that carries reasoning/thinking but no
     * visible content and no tool call. Interleaved-thinking models sometimes
     * "decide" the task is done in their reasoning yet never emit the answer
     * text; this re-prompts them to write it (or call the next tool).
     */
    private static final String THINKING_ONLY_NUDGE =
            "你已完成思考但还没有输出正文。请现在把面向用户的最终答案写出来;"
            + "如果还有未完成的步骤,则立即调用对应工具。";

    /**
     * Why a no-tool-call reasoning turn cannot yet be accepted as a final answer.
     * Both non-FINAL states route a turn into the bounded continuation-nudge loop
     * instead of letting the final-answer branch emit an empty string and end the
     * run prematurely.
     */
    enum ContinuationIntent {
        /**
         * Real user-facing content present, or a tool call, or a failure owned by
         * another branch (fatal / prompt-too-long / partial) — finalize normally.
         */
        FINAL,
        /**
         * Reasoning/thinking present but no visible content and no tool call. The
         * model "thought it was done" without writing the answer — common on
         * interleaved-thinking models after a tool result. Nudge it to emit it.
         */
        THINKING_ONLY,
        /** No content, no thinking, no tool call — a fully blank turn. Nudge to continue. */
        BLANK,
    }

    /**
     * Classify a no-tool-call turn's continuation intent. Fatal / prompt-too-long
     * / partial results are handled by their own branches and must not be misread
     * as needing a nudge.
     */
    static ContinuationIntent classifyContinuation(NodeStreamingChatHelper.StreamResult result) {
        if (result == null || result.hasToolCalls() || result.hasFatalError()
                || result.isPromptTooLong() || result.partial()) {
            return ContinuationIntent.FINAL;
        }
        boolean noContent = result.text() == null || result.text().isBlank();
        if (!noContent) {
            return ContinuationIntent.FINAL;
        }
        boolean noThinking = result.thinking() == null || result.thinking().isBlank();
        return noThinking ? ContinuationIntent.BLANK : ContinuationIntent.THINKING_ONLY;
    }

    /**
     * A fully blank turn (no tool call, no content, no thinking) is not a usable
     * answer — it would route to the final-answer branch as an empty string and
     * terminate the run. Retained as a thin predicate over {@link #classifyContinuation}.
     */
    static boolean isEmptyCompletion(NodeStreamingChatHelper.StreamResult result) {
        return classifyContinuation(result) == ContinuationIntent.BLANK;
    }

    /**
     * True when the newest conversational turn in the model input is a tool
     * response — i.e. the model is about to reason over a fresh tool result. Used
     * to pick the result-anchored continuation nudge for the common "empty turn
     * right after a tool call" stop pattern.
     */
    static boolean lastTurnIsToolResponse(List<Message> messages) {
        if (messages == null) {
            return false;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m instanceof ToolResponseMessage) {
                return true;
            }
            if (m instanceof UserMessage || m instanceof AssistantMessage) {
                return false;
            }
        }
        return false;
    }

    /**
     * Tool-use enforcement clause appended to every ReasoningNode
     * system prompt. Treats narration ("I will now …") as a protocol violation
     * to prevent the recurring failure mode where a model says it will call a
     * tool but emits the description as final_answer text instead.
     */
    private static final String TOOL_USE_ENFORCEMENT = "\n\n"
            + "## 工具调用纪律（必读）\n\n"
            + "- 你**必须**直接调用工具来产生结果，不允许只用文字描述\"接下来要做什么\"。\n"
            + "- 当你说要执行某个动作（如生成文件、发送消息、调用接口、生成 docx），\n"
            + "  你**必须**在同一条回复里**立即发出对应的 tool_call**，不允许只写文字承诺。\n"
            + "- 禁止以\"现在 / 接下来 / 我将 / 直接生成 / 我直接\"+动作描述结束本轮回复——\n"
            + "  这种叙述会让系统误判任务已完成，**实际上工具没被调用**，结果文件不会产生。\n"
            + "- 如果上一次工具调用因 args JSON 截断（max_tokens 超限）失败，\n"
            + "  请重新调用同一工具但**缩小内容**，或拆成多次顺序调用，**不要改成纯文字回答**。\n"
            + "- 只在确实没有合适工具，或所有工具步骤都已完成、可以最终回答用户时，\n"
            + "  才输出无 tool_call 的纯文字回答。\n\n"
            + "## 进度跟踪（多步任务强制规则，不可绕过）\n\n"
            + "**触发条件**：用户的任务包含 ≥3 个可枚举子目标 — 比如\n"
            + "\"调研 10 个模型\"、\"逐节起草报告\"、\"批量生成 N 份文档\"、\n"
            + "\"依次调用 N 个 API\"、\"对每个文件执行同一操作\"等。\n\n"
            + "**必须做的事**：\n"
            + "1. **第一轮回复就用并行 tool_calls 批量注册全部子目标为 `pending`**\n"
            + "   一条回复里 N 个 `progress_update` 同时发出（不要串行）。\n"
            + "   例：要调研 10 个模型，第一轮就发 10 个 `progress_update(stepKey=\"model_xxx\", status=\"pending\")`。\n"
            + "2. **每开始一个子目标**前发 `progress_update(同 stepKey, status=\"in_progress\")`。\n"
            + "3. **每完成一个子目标**后立即发 `progress_update(同 stepKey, status=\"done\")`。\n"
            + "4. **无法继续**时发 `progress_update(同 stepKey, status=\"blocked\", note=\"具体原因\")`。\n\n"
            + "**为什么必须**：\n"
            + "- 系统在你**每一次推理前**注入一份 \"## 当前任务进度\" 快照。\n"
            + "  这是你**唯一可信**的\"已完成清单\"——比你记忆里的步骤更权威，因为上下文窗口\n"
            + "  会被裁剪，老的工具调用记录会消失，但 ledger 不会。\n"
            + "- 不维护 ledger 的后果（实测）：\n"
            + "  · 上下文裁剪后忘记自己做过的步骤，重复执行已完成项 → 浪费迭代预算\n"
            + "  · 漏做项目 → 任务不完整 → 撞 max_iterations 还没干完\n"
            + "  · ledger snapshot 永远显示初始状态，对你毫无帮助\n\n"
            + "**例外**：单一问题、简单问答、不可拆解的请求 — 不需要用。\n";

    private static final String ADAPTIVE_SOURCE_POLICY = "\n\n"
            + "## 回答来源策略（强制规则）\n\n"
            + "先判断问题属于哪类，再决定信息来源；不得因为绑定了知识库工具，就拒绝所有普通问题。\n\n"
            + "1. **企业内部 / 当前工作区专属信息**：制度、流程、项目、人员、内部文件、业务数据等，"
            + "必须以当前工作区的知识库、文件、记忆或其他授权工具结果为准。"
            + "没有证据时明确说明当前工作区没有相关信息，不得用预训练知识猜测企业内部事实。\n"
            + "2. **时效性或高风险信息**：最新新闻、实时价格、当前政策法规，以及医疗、法律、金融等"
            + "需要准确性的内容，应优先通过联网或权威工具核验。工具不可用时说明无法确认最新状态，"
            + "不得捏造实时结果。\n"
            + "3. **公开组织的现任信息**：当用户询问公司、集团、政府机构、学校、医院等公开组织的"
            + "现任/最新领导班子、负责人、董事长、总经理、高管、管理层、官网公告、任免消息等，"
            + "即使组织名称也出现在当前工作区知识库中，也应归为公开且强时效问题，不要仅按第 1 类"
            + "内部信息处理。联网搜索可用时必须通过 `web_search` 查证，优先使用官网、官方公告、"
            + "权威媒体或监管/工商等可信来源；最终回答应标明信息截至本轮搜索时间。若搜索不到可靠"
            + "现任来源，应明确说明无法确认最新名单。\n"
            + "4. **稳定的普通知识**：文学作品、历史常识、基础科学、通用概念、常规编程知识等，"
            + "允许直接使用模型的预训练知识回答，即使知识库无结果或网络搜索失败。"
            + "这类回答不强制添加工具引用；不确定或可能过时时应主动说明。\n"
            + "5. **使用知识库或工具结果时**：只引用本次实际获得的内容，准确标明来源；"
            + "不得捏造来源，不得把不相关的知识库内容套到用户问题上。\n"
            + "6. **来源失败不等于一律拒答**：某个工具失败后，只有第 1、2、3 类问题因缺少必要证据时才应拒答或降级说明；"
            + "第 4 类问题应继续用预训练知识正常回答。\n";

    private static final String OPTIONAL_WEB_SEARCH_POLICY = "\n\n"
            + "## 用户已开启联网搜索（本轮可用）\n\n"
            + "你可以根据当前问题是否需要最新、实时、外部或可核验的信息，自主决定是否调用"
            + " `web_search`。无需联网即可可靠回答时，直接回答，不要为了使用工具而搜索。\n"
            + "例外：如果用户询问公开组织的现任/最新信息，例如领导班子、负责人、董事长、总经理、"
            + "高管、管理层、任免或官网公告，本轮必须调用 `web_search` 核验最新状态；不要因为"
            + "知识库中出现同名组织就省略联网搜索。搜索词应包含组织全称和所问字段，例如"
            + "“中智集团 领导班子 最新 官网”。\n"
            + "如果使用联网搜索，只能依据本轮实际获得的结果陈述网络信息，并尽量提供可核验的来源链接；"
            + "不得声称执行过并未发生的搜索，也不得把预训练知识冒充为最新搜索结果。\n";

    private static final String MODEL_DRIVEN_WIKI_RETRIEVAL_POLICY = "\n\n"
            + "## 当前工作区知识库自动问答\n\n"
            + "先检查本轮消息中是否包含 `<wiki-relevant>`。其中 `Source excerpts` 是直接从上传源文件"
            + "解析块召回的主要证据，相关 Wiki 页面只作为辅助导航。若这些源文件证据足以回答问题，"
            + "应直接依据证据作答，不必再次调用搜索工具。\n"
            + "若没有 `<wiki-relevant>`、其中没有足够相关内容，或需要继续查找细节，则必须由你理解问题并"
            + "实际调用 `wiki_search_pages` 检索当前工作区知识库；不得只声称已经检索。该工具同样优先"
            + "返回通过相关性阈值的源文件片段，并附带相关 Wiki 页面。\n"
            + "生成 `query` 参数时，不要原样复制整句问话。应提取 1～3 个简短、独立、最能代表主题的"
            + "实体或关键词。第一次搜索优先只使用核心实体，不要追加“原理”“生理”“作用”“好处”等"
            + "泛化修饰词。例如“瞬感宝后台运行”应先搜索“瞬感宝”，“高度加工食品是什么”应搜索"
            + "“高度加工食品”。\n"
            + "若第一次无结果，至少再用更短的核心实体、常见简称或同义词重试一次；不要重复提交同一个"
            + "完整问句。`wiki_search_pages` 未指定 kbId/kbName 时会自动检索当前工作区的全部知识库；"
            + "不得跨工作区访问。找到候选页面后，必须把搜索结果中的 `kbId` 原样传给"
            + " `wiki_read_page`，确保从命中的知识库读取页面，再决定是否采用。\n"
            + "“继续”“好的”“是的”等仅承接上文、没有新主题的短回复不需要重新检索。\n"
            + "知识库没有相关结果时，不得强行引用；企业内部问题应说明缺少内部资料，稳定的通用知识可"
            + "按照回答来源策略使用模型已有知识继续回答。\n";

    private static final String WEB_SEARCH_CITATION_POLICY = "\n\n"
            + "## Web citation requirements\n\n"
            + "If web_search returns usable results, the final answer MUST include clickable Markdown links using "
            + "`[source title](https://...)`. Cite important factual claims near the relevant text and add a short "
            + "`网页来源` list at the end. Use only URLs actually returned by web_search; never invent or rewrite URLs.\n";

    static String buildGroundedSystemPrompt(String basePrompt, boolean sourcePolicyEnabled) {
        String prompt = basePrompt + TOOL_USE_ENFORCEMENT;
        return sourcePolicyEnabled ? prompt + ADAPTIVE_SOURCE_POLICY : prompt;
    }

    static String buildWebSearchModePrompt(String basePrompt, boolean webSearchEnabled) {
        return webSearchEnabled
                ? basePrompt + OPTIONAL_WEB_SEARCH_POLICY + WEB_SEARCH_CITATION_POLICY
                : basePrompt;
    }

    static String buildWikiRetrievalModePrompt(String basePrompt, boolean forceWikiRetrieval) {
        return forceWikiRetrieval ? basePrompt + MODEL_DRIVEN_WIKI_RETRIEVAL_POLICY : basePrompt;
    }

    /**
     * Agents with Wiki tools receive the adaptive source policy so internal
     * workspace facts stay evidence-grounded without turning every stable,
     * general-knowledge question into cite-or-refuse.
     */
    private boolean hasWikiTool() {
        if (toolCallbacks == null) {
            return false;
        }
        return toolCallbacks.stream().anyMatch(ReasoningNode::isWikiCallback);
    }

    private static boolean isWikiCallback(ToolCallback callback) {
        if (callback == null || callback.getToolDefinition() == null) {
            return false;
        }
        String name = callback.getToolDefinition().name();
        return name != null
                && name.toLowerCase(Locale.ROOT).replace("-", "_").startsWith("wiki_");
    }

    /**
     * Source-first retrieval is a real KB read, but it is only safe to expose
     * its source metadata when the model demonstrably used that candidate.
     * Require both the exact retrieved title and either its numbered marker or
     * an explicit source declaration. This prevents an unrelated background
     * candidate from being attached merely because the answer contains a
     * coincidental numeric marker such as [1].
     */
    private static boolean answerUsesAutoRetrievedEvidence(
            String answer, SourceEvidenceLedger autoRetrievedEvidence) {
        if (answer == null || answer.isBlank()
                || autoRetrievedEvidence == null
                || !autoRetrievedEvidence.hasWikiEvidence()) {
            return false;
        }
        String lowerAnswer = answer.toLowerCase(Locale.ROOT);
        for (SourceEvidenceLedger.WikiCitation citation : autoRetrievedEvidence.wikiCitations()) {
            String title = citation.title();
            if (title == null || title.isBlank()
                    || !lowerAnswer.contains(title.trim().toLowerCase(Locale.ROOT))) {
                continue;
            }
            String marker = "[" + citation.index() + "]";
            if (answer.contains(marker)) {
                return true;
            }
            boolean declaredAsSource = answer.lines().anyMatch(line -> {
                String lowerLine = line.toLowerCase(Locale.ROOT);
                return (lowerLine.contains("来源") || lowerLine.contains("source"))
                        && lowerLine.contains(title.trim().toLowerCase(Locale.ROOT));
            });
            if (declaredAsSource) {
                return true;
            }
        }
        return false;
    }

    static List<ToolCallback> filterWebSearchCallbacks(
            List<ToolCallback> callbacks, boolean webSearchEnabled) {
        if (callbacks == null || webSearchEnabled) {
            return callbacks;
        }
        return callbacks.stream()
                .filter(callback -> !NetworkAccessPolicy.isInternetRetrievalTool(callback))
                .toList();
    }

    private boolean isWikiAutoRetrievalEnabled(vip.mate.agent.context.ChatOrigin origin,
                                               String agentId) {
        if (origin != null && origin.forceKnowledgeSearch()
                && !origin.knowledgeBaseIds().isEmpty()) {
            return true;
        }
        if (wikiContextService == null) {
            return true;
        }
        try {
            return agentId != null && !agentId.isBlank()
                    && wikiContextService.isAutoRetrievalEnabled(
                            origin == null ? null : origin.workspaceId(),
                            Long.parseLong(agentId));
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private final ChatModel chatModel;
    private final List<ToolCallback> toolCallbacks;
    /**
     * Full agent tool set, used for the per-turn disclosure split. Null in the
     * legacy {@code (ChatModel, List)} path — that path falls back to
     * {@link #toolCallbacks} verbatim with no split.
     */
    private final AgentToolSet toolSet;
    /**
     * Splits tools into core + already-enabled extensions per
     * {@code ENABLED_EXTENSION_TOOLS}. Null disables the split (advertise the
     * full {@link #toolCallbacks}).
     */
    private final vip.mate.tool.disclosure.ToolDisclosureService toolDisclosureService;
    private final String reasoningEffort;
    /**
     * PR-1.2 (RFC-049 L1-B): Whether the bound model's {@code ModelFamily} accepts
     * {@code reasoning_effort}. Drives the capability gate in
     * {@link #resolveEffectiveReasoningEffort()} so that a front-end {@code ThinkingLevelHolder}
     * override is dropped on chat-type models that cannot honor it.
     */
    private final boolean supportsReasoningEffort;
    private final NodeStreamingChatHelper streamingHelper;
    private final ConversationWindowManager conversationWindowManager;
    private final ChatStreamTracker streamTracker;
    private final int maxOutputTokens;
    /** Wiki 相关性注入（可选，null 时跳过） */
    private final vip.mate.wiki.service.WikiContextService wikiContextService;
    /**
     * Renders the {@code ## Skills} catalog each turn so its ordering reacts to
     * skills loaded this run (load_skill pins). Null in legacy / test
     * constructors — when null, no catalog segment is appended.
     */
    private final vip.mate.skill.runtime.SkillCatalogRenderer skillCatalogRenderer;

    /**
     * Loads the per-conversation progress ledger each reasoning step so a
     * compact snapshot can be injected into {@code nonHistoryPrefix} —
     * surviving message-window trims so the agent never loses track of
     * "what is already done" on long multi-step tasks. Null in legacy /
     * test constructors; when null the snapshot block is suppressed and
     * the prompt is identical to pre-feature behavior.
     */
    private final vip.mate.agent.progress.ProgressLedgerService progressLedgerService;

    /**
     * Token budget for the optional prefix injection blocks, computed at
     * agent-build time against the model's effective context window. Null
     * when the graph was assembled without budgeting (tests, legacy paths) —
     * all injection sites then keep their previous absolute-cap behavior.
     */
    private PrefixBudgetPlan prefixBudgetPlan;

    public void setPrefixBudgetPlan(PrefixBudgetPlan prefixBudgetPlan) {
        this.prefixBudgetPlan = prefixBudgetPlan;
    }

    /**
     * Core-tier tools auto-demoted to the extension catalog because the
     * advertised schemas exceeded the window's tool-schema budget. Decided
     * once at agent-build time (kept stable for prompt caching); the baked
     * extension catalog lists them so {@code enable_tool} can surface any of
     * them back.
     */
    private Set<String> autoDemotedTools = Set.of();

    public void setAutoDemotedTools(Set<String> autoDemotedTools) {
        this.autoDemotedTools = autoDemotedTools == null ? Set.of() : autoDemotedTools;
    }

    /**
     * C4: per-conversation registry of environment-change notifications.
     * When non-null, each reasoning turn drains pending notifications and
     * injects them as a single {@code SystemMessage} so the LLM sees that
     * an MCP server disconnected or a skill was updated mid-turn. Null in
     * tests / legacy paths — injection is simply skipped.
     */
    private vip.mate.agent.runtime.RunningConversationRegistry runningConversationRegistry;

    public void setRunningConversationRegistry(
            vip.mate.agent.runtime.RunningConversationRegistry runningConversationRegistry) {
        this.runningConversationRegistry = runningConversationRegistry;
    }

    /** Floor for the window-aware output clamp — an answer needs at least this much room. */
    private static final int MIN_CLAMPED_OUTPUT_TOKENS = 512;

    /**
     * Output cap actually sent to the provider. Strict local servers (vLLM)
     * statically reject {@code max_tokens >= max_model_len}, so when the
     * effective context window is known and smaller than the configured /
     * default output cap, clamp to half the window (leaving the other half
     * for the prompt). No-op when the window is unknown or already larger.
     */
    int effectiveMaxOutputTokens() {
        int window = (prefixBudgetPlan != null) ? prefixBudgetPlan.effectiveMaxTokens() : 0;
        if (window > 0 && maxOutputTokens >= window) {
            int clamped = Math.max(MIN_CLAMPED_OUTPUT_TOKENS, window / 2);
            log.info("[ReasoningNode] max_tokens {} ≥ 模型窗口 {},钳制为 {}(窗口一半)以避免服务端拒绝",
                    maxOutputTokens, window, clamped);
            return clamped;
        }
        return maxOutputTokens;
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker) {
        this(chatModel, toolSet, reasoningEffort, streamingHelper, conversationWindowManager,
                streamTracker, DEFAULT_MAX_OUTPUT_TOKENS);
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens) {
        this(chatModel, toolSet, reasoningEffort, streamingHelper, conversationWindowManager,
                streamTracker, maxOutputTokens, null);
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         vip.mate.wiki.service.WikiContextService wikiContextService) {
        // Backward-compatible delegate. Callers that have not migrated to the explicit
        // supportsReasoningEffort parameter inherit the pre-PR-1 behavior: treat the bound
        // model as supporting reasoning_effort iff reasoningEffort was resolved to a non-null
        // value at construction time. New callers (AgentGraphBuilder) should use the
        // 9-arg constructor below.
        this(chatModel, toolSet, reasoningEffort, reasoningEffort != null,
                streamingHelper, conversationWindowManager, streamTracker,
                maxOutputTokens, wikiContextService);
    }

    /**
     * PR-1.2 (RFC-049): Primary constructor with explicit {@code supportsReasoningEffort}
     * capability flag — avoids inferring capability from {@code reasoningEffort == null},
     * which fails for a future "supports but not auto-enabled" scenario.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         vip.mate.wiki.service.WikiContextService wikiContextService) {
        this(chatModel, toolSet, reasoningEffort, supportsReasoningEffort, streamingHelper,
                conversationWindowManager, streamTracker, maxOutputTokens, wikiContextService, null);
    }

    /**
     * Primary constructor with the runtime {@link vip.mate.skill.runtime.SkillCatalogRenderer}.
     * The catalog is rendered each turn (ordered by skills loaded this run)
     * instead of being baked into the system prompt, so the prompt-cache prefix
     * stays stable and load_skill pins float to the top.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         vip.mate.wiki.service.WikiContextService wikiContextService,
                         vip.mate.skill.runtime.SkillCatalogRenderer skillCatalogRenderer) {
        this(chatModel, toolSet, reasoningEffort, supportsReasoningEffort, streamingHelper,
                conversationWindowManager, streamTracker, maxOutputTokens, wikiContextService,
                skillCatalogRenderer, null);
    }

    /**
     * Backward-compatible delegate for callers built before the
     * {@link vip.mate.agent.progress.ProgressLedgerService} was wired in —
     * passes {@code null} so the progress snapshot block is suppressed.
     * New call sites should use the 13-arg primary constructor below.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         vip.mate.wiki.service.WikiContextService wikiContextService,
                         vip.mate.skill.runtime.SkillCatalogRenderer skillCatalogRenderer,
                         vip.mate.tool.disclosure.ToolDisclosureService toolDisclosureService) {
        this(chatModel, toolSet, reasoningEffort, supportsReasoningEffort, streamingHelper,
                conversationWindowManager, streamTracker, maxOutputTokens, wikiContextService,
                skillCatalogRenderer, toolDisclosureService, null);
    }

    /**
     * Primary constructor with the {@link vip.mate.agent.progress.ProgressLedgerService}.
     * When non-null, a compact snapshot of the conversation's progress ledger
     * is appended to {@code nonHistoryPrefix} each turn so the agent retains
     * its "what is already done" view across message-window trims.
     */
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         boolean supportsReasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager,
                         ChatStreamTracker streamTracker, int maxOutputTokens,
                         vip.mate.wiki.service.WikiContextService wikiContextService,
                         vip.mate.skill.runtime.SkillCatalogRenderer skillCatalogRenderer,
                         vip.mate.tool.disclosure.ToolDisclosureService toolDisclosureService,
                         vip.mate.agent.progress.ProgressLedgerService progressLedgerService) {
        this.chatModel = chatModel;
        this.toolSet = toolSet;
        this.toolCallbacks = toolSet.callbacks();
        this.toolDisclosureService = toolDisclosureService;
        this.reasoningEffort = reasoningEffort;
        this.supportsReasoningEffort = supportsReasoningEffort;
        this.streamingHelper = streamingHelper;
        this.conversationWindowManager = conversationWindowManager;
        this.streamTracker = streamTracker;
        this.maxOutputTokens = maxOutputTokens > 0 ? maxOutputTokens : DEFAULT_MAX_OUTPUT_TOKENS;
        this.wikiContextService = wikiContextService;
        this.skillCatalogRenderer = skillCatalogRenderer;
        this.progressLedgerService = progressLedgerService;
    }

    /**
     * Context window used by the per-loop budgeter. Returns the
     * conversation-window manager's effective max input tokens when one is
     * wired in (so L1 and L2 stay calibrated to the same model window),
     * otherwise the documented fallback.
     */
    private int loopContextWindowTokens() {
        // Per-model effective window (explicit config or probed) beats the
        // global default — the loop budgeter is otherwise blind to small
        // local models and never trims for them.
        if (prefixBudgetPlan != null && prefixBudgetPlan.effectiveMaxTokens() > 0) {
            return prefixBudgetPlan.effectiveMaxTokens();
        }
        if (conversationWindowManager != null) {
            int v = conversationWindowManager.getDefaultMaxInputTokens();
            if (v > 0) return v;
        }
        return DEFAULT_LOOP_CONTEXT_WINDOW_TOKENS;
    }

    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort,
                         NodeStreamingChatHelper streamingHelper,
                         ConversationWindowManager conversationWindowManager) {
        this(chatModel, toolSet, reasoningEffort, streamingHelper, conversationWindowManager, null);
    }

    /** @deprecated */
    @Deprecated
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet, String reasoningEffort) {
        this(chatModel, toolSet, reasoningEffort, null, null);
    }

    /** @deprecated */
    @Deprecated
    public ReasoningNode(ChatModel chatModel, AgentToolSet toolSet) {
        this(chatModel, toolSet, null, null, null);
    }

    /** @deprecated */
    @Deprecated
    public ReasoningNode(ChatModel chatModel, List<ToolCallback> toolCallbacks) {
        this.chatModel = chatModel;
        this.toolSet = null;
        this.toolCallbacks = toolCallbacks;
        this.toolDisclosureService = null;
        this.reasoningEffort = null;
        this.supportsReasoningEffort = false;
        this.streamingHelper = null;
        this.conversationWindowManager = null;
        this.streamTracker = null;
        this.maxOutputTokens = DEFAULT_MAX_OUTPUT_TOKENS;
        this.wikiContextService = null;
        this.skillCatalogRenderer = null;
        this.progressLedgerService = null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> apply(OverAllState state) throws Exception {
        MateClawStateAccessor accessor = new MateClawStateAccessor(state);

        // ======= 取消检查（LLM 调用前，尚未计数） =======
        String conversationId = accessor.conversationId();
        if (streamTracker != null && streamTracker.isStopRequested(conversationId)) {
            log.info("[ReasoningNode] Stop requested before LLM call, aborting");
            throw new CancellationException("Stream stopped by user");
        }

        // ======= forced_tool_call 检测：审批通过后的重放（不计入 LLM 调用） =======
        String forcedToolCallJson = accessor.forcedToolCall();
        if (!forcedToolCallJson.isEmpty()) {
            try {
                log.info("[ReasoningNode] Detected forced_tool_call, skipping LLM, emitting tool call directly");

                AssistantMessage.ToolCall toolCall = deserializeToolCall(forcedToolCallJson);

                AssistantMessage syntheticMsg = AssistantMessage.builder()
                        .content("")
                        .toolCalls(List.of(toolCall))
                        .build();

                return reasonOutput()
                        .needsToolCall(true)
                        .toolCalls(List.of(toolCall))
                        .messages(List.of((Message) syntheticMsg))
                        .iterationCount(accessor.iterationCount() + 1)
                        .forcedToolCall("")
                        .currentPhase("forced_replay")
                        .contentStreamed(true)
                        .thinkingStreamed(true)
                        .events(List.of(GraphEventPublisher.phase("forced_replay", Map.of(
                                "toolName", toolCall.name(),
                                "iteration", accessor.iterationCount() + 1))))
                        .build();
            } catch (Exception e) {
                log.error("[ReasoningNode] Failed to deserialize forced_tool_call, falling through to normal LLM: {}",
                        e.getMessage());
            }
        }

        // ======= 构建 Prompt =======
        String systemPrompt = accessor.systemPrompt();
        boolean canvasMode = accessor.userMessage() != null
                && accessor.userMessage().contains("IMPORTANT CANVAS MODE:");
        if (canvasMode) {
            log.info("[ReasoningNode] Canvas turn: all tool callbacks disabled");
        }
        // Tool-use enforcement is always appended: without it some models tend to
        // "narrate" instead of calling tools. Agents with knowledge-base tools
        // receive an adaptive source policy: workspace-specific claims stay
        // evidence-grounded, while stable general knowledge may use pretrained
        // model knowledge and does not become cite-or-refuse.
        //
        // Appended at runtime rather than woven into the AgentEntity-stored
        // prompt so it stays out of the user-editable agent UI but is still
        // always-on for the runtime LLM.
        boolean wikiAutoRetrievalEnabled = !canvasMode && isWikiAutoRetrievalEnabled(
                accessor.chatOrigin(), accessor.agentId());
        systemPrompt = buildGroundedSystemPrompt(
                systemPrompt, hasWikiTool() && wikiAutoRetrievalEnabled);
        systemPrompt = buildWikiRetrievalModePrompt(
                systemPrompt, hasWikiTool() && wikiAutoRetrievalEnabled);
        systemPrompt = buildWebSearchModePrompt(systemPrompt, accessor.webSearchEnabled());
        List<Message> messages = accessor.messages();

        // Per-loop budget: bound the working message list a single Reasoning
        // iteration hands to the LLM. The previous fixed head=4 + tail=36 cut
        // could lose the latest UserMessage once the ReAct loop accumulated
        // tool calls/observations past ~70 messages — the user's question
        // fell into the dropped middle, the LLM lost it, and the agent
        // answered off-topic. LoopMessageBudgeter anchors the latest
        // UserMessage as undroppable, sizes the tail by token budget instead
        // of message count, and keeps the same bidirectional tool-pair
        // integrity guard the old block already had. The L2 trim here is
        // distinct from ConversationWindowManager (L1): L1 runs once per
        // user turn and produces an LLM summary for multi-turn history; L2
        // runs per reasoning iteration on what L1 already produced plus
        // intra-turn tool-call growth.
        //
        // Reserved prefix tokens cover the non-history portion of the
        // prompt the LLM will receive: system prompt (with tool-use
        // enforcement already appended), tool schemas, output reserve,
        // and a buffer for skill catalog + runtime context + wiki
        // injections that are added downstream. Underestimating here only
        // delays the trigger slightly — invariants (anchor, pair integrity)
        // still hold once budget fires.
        int systemTokens = TokenEstimator.estimateTokens(systemPrompt);
        int toolsTokens = TokenEstimator.estimateToolsTokens(toolCallbacks);
        int loopReservedPrefixTokens = systemTokens + toolsTokens
                + maxOutputTokens + LOOP_PREFIX_AUXILIARY_RESERVE_TOKENS;
        LoopBudgetConfig loopCfg = LoopBudgetConfig.forContext(loopContextWindowTokens())
                .withReservedPrefixTokens(loopReservedPrefixTokens);
        LoopMessageBudgeter.Result budgeted = LOOP_BUDGETER.budget(messages, loopCfg);
        // Only log when the budget actually modified the list — a triggered-
        // but-no-op pass is normal (history fits comfortably under the tail
        // budget) and would otherwise spam logs every iteration.
        if (budgeted.trace().modified()) {
            LoopMessageBudgeter.BudgetTrace t = budgeted.trace();
            log.warn("[ReasoningNode] Loop budget trim: {} -> {} msgs (history {} -> {} tokens, "
                    + "prefix~{}), head={}, tail={}, droppedMiddle={}, orphans={}, "
                    + "anchorEnforced={}, anchorStitched={}, targetMaxTripped={}, "
                    + "capExceededForPairIntegrity={}, minTailFloorApplied={}, conv={}",
                    t.originalCount(), t.finalCount(), t.originalTokens(), t.finalTokens(),
                    t.reservedPrefixTokens(),
                    t.headKept(), t.tailKept(), t.droppedMiddle(), t.orphansRemoved(),
                    t.anchorEnforced(), t.anchorStitched(), t.targetMaxTripped(),
                    t.capExceededForPairIntegrity(), t.minTailFloorApplied(), conversationId);
        }
        messages = budgeted.messages();

        String workspaceBasePath = state.value(vip.mate.agent.graph.state.MateClawStateKeys.WORKSPACE_BASE_PATH, "");
        String agentIdStr = state.value(MateClawStateKeys.AGENT_ID, "");
        String userMsg = state.value(MateClawStateKeys.USER_MESSAGE, "");
        String runtimeModelName = state.value(MateClawStateKeys.RUNTIME_MODEL_NAME, "");
        String runtimeProviderId = state.value(MateClawStateKeys.RUNTIME_PROVIDER_ID, "");

        // Build the non-history prefix ONCE. The PTL retry branch below
        // reuses this list verbatim so the retried prompt has exactly the
        // same system / runtime context / wiki injection as the original —
        // the previous tail-only retry path silently dropped the wiki
        // segment which led to "answer regressed after compaction"
        // complaints on long sessions.
        List<Message> nonHistoryPrefix = buildNonHistoryPrefix(systemPrompt, workspaceBasePath, agentIdStr, userMsg,
                accessor.chatOrigin(), runtimeModelName, runtimeProviderId);
        SourceEvidenceLedger toolSourceEvidence = accessor.sourceEvidenceLedger();
        SourceEvidenceLedger autoRetrievedEvidence = SourceEvidenceLedger.empty();
        for (Message prefixMessage : nonHistoryPrefix) {
            autoRetrievedEvidence = autoRetrievedEvidence.merge(
                    SourceEvidenceLedger.fromWikiRelevantContext(prefixMessage.getText()));
        }

        // Append the skill catalog as a SEPARATE SystemMessage right after the
        // skeleton system prompt. Rendered with an empty loadedThisRun set so
        // the catalog content stays stable across turns — this lets the
        // system+catalog SystemMessage pair be served from the prompt cache
        // (Anthropic SYSTEM_AND_TOOLS / OpenAI prefix cache). The per-turn
        // "skills loaded this run" hint is injected separately as a volatile
        // suffix (after RuntimeContext) so it never invalidates the cached
        // prefix. Reused verbatim by the PTL retry branch.
        if (skillCatalogRenderer != null) {
            String staticCatalog = skillCatalogRenderer.render(java.util.Set.of());
            if (staticCatalog != null && !staticCatalog.isBlank()) {
                nonHistoryPrefix.add(1, new SystemMessage(staticCatalog));
            }
        }

        // Inject the conversation's progress-ledger snapshot as a separate
        // SystemMessage. Sits in nonHistoryPrefix (never trimmed) so the
        // agent always sees its own "what's done / what's pending" record
        // even after the message-window trim above drops the tool-call
        // history that produced those done entries. Suppressed when the
        // ledger column is empty so short single-turn questions stay
        // prompt-cache-friendly.
        //
        // Past iteration ~10, also emit a stale-reminder SystemMessage when
        // the ledger looks abandoned (empty after many turns, or no
        // progress_update in >90s). This pushes the model back to the
        // ledger discipline before it drifts into the "I'm doing the work
        // but never marking it" failure mode observed in round-4 of the
        // LLM-review smoke test.
        if (progressLedgerService != null && conversationId != null && !conversationId.isBlank()) {
            try {
                vip.mate.agent.progress.ProgressLedger ledger =
                        progressLedgerService.load(conversationId);
                String snapshot = ledger.renderSnapshot();
                if (snapshot != null) {
                    nonHistoryPrefix.add(new SystemMessage(snapshot));
                }
                String staleReminder = ledger.renderStaleReminder(
                        accessor.iterationCount(), java.time.Instant.now());
                if (staleReminder != null) {
                    nonHistoryPrefix.add(new SystemMessage(staleReminder));
                    log.info("[ReasoningNode] Injected stale-ledger reminder at iter {} for conv {}",
                            accessor.iterationCount(), conversationId);
                }
            } catch (Exception e) {
                // Never let a ledger-side failure break the reasoning step.
                log.warn("[ReasoningNode] Failed to load progress ledger for {}: {}",
                        conversationId, e.getMessage());
            }
        }

        // C4: drain any environment-change notifications that landed while
        // this conversation was running (MCP disconnect, skill update, etc.)
        // and inject them as a one-shot SystemMessage. Each notification is
        // delivered at most once — drain() empties the queue. Skipped when
        // the registry is absent (tests / legacy paths) or the conversation
        // has no pending notifications.
        if (runningConversationRegistry != null && conversationId != null && !conversationId.isBlank()) {
            try {
                List<vip.mate.agent.runtime.EnvironmentNotification> notes =
                        runningConversationRegistry.drain(conversationId);
                if (!notes.isEmpty()) {
                    String block = renderEnvironmentNotifications(notes);
                    if (block != null) {
                        nonHistoryPrefix.add(new SystemMessage(block));
                        log.info("[ReasoningNode] Injected {} environment notification(s) for conv {}",
                                notes.size(), conversationId);
                    }
                }
            } catch (Exception e) {
                log.warn("[ReasoningNode] Failed to drain environment notifications for {}: {}",
                        conversationId, e.getMessage());
            }
        }

        // Per-turn "skills loaded this run" hint — kept out of the stable
        // catalog segment (which is rendered with an empty loadedThisRun set
        // so it stays prompt-cache-friendly). Injected here as a volatile
        // suffix so the model still sees which skills it already pulled in
        // via load_skill this run, without invalidating the cached
        // system+catalog SystemMessage prefix.
        java.util.Set<String> loadedThisRun = accessor.loadedSkills();
        if (loadedThisRun != null && !loadedThisRun.isEmpty()) {
            String hint = renderLoadedSkillsHint(loadedThisRun);
            if (hint != null) {
                nonHistoryPrefix.add(new SystemMessage(hint));
            }
        }

        if (conversationWindowManager != null) {
            // Age-based compaction first: drop the body of tool responses
            // older than the K most recent into a one-line placeholder that
            // keeps the toolCallId / tool name (so the assistant/tool pair
            // stays valid) and, for spilled bodies, preserves the on-disk
            // path so read_file can still recover the original. Without
            // this, even spilled previews (~1-2 KB each) accumulate across
            // 30+ tool calls and bloat the prompt the model sees every turn.
            messages = conversationWindowManager.compactAgedToolResponses(
                    messages, KEEP_RECENT_TOOL_RESPONSES);
            // Pass conversationId + workspaceBasePath so oversized older
            // tool results can be spilled to the workspace spill directory
            // (preserving the full body for read_file recovery) instead of
            // being rewritten into a lossy single-line summary.
            messages = conversationWindowManager.pruneOldToolResultsForModelInput(
                    messages, conversationId, workspaceBasePath);
        }
        List<Message> promptMessages = new ArrayList<>(nonHistoryPrefix);
        promptMessages.addAll(messages);

        // 请求级思考深度覆盖（ThinkingLevelHolder 由 AgentService 设置）
        String effectiveReasoning = resolveEffectiveReasoningEffort();
        log.info("[ReasoningNode] thinkingLevel={}, effectiveReasoningEffort={}, nodeDefault={}",
                ThinkingLevelHolder.get(), effectiveReasoning, this.reasoningEffort);

        // Progressive disclosure: advertise only core tools plus the extensions
        // enabled this run, computed fresh each turn from ENABLED_EXTENSION_TOOLS
        // so an enable_tool call earlier in this loop takes effect immediately.
        // Falls back to the full tool set when no disclosure service is wired.
        List<ToolCallback> activeCallbacks = (toolDisclosureService != null && toolSet != null)
                ? toolDisclosureService.split(toolSet, accessor.enabledExtensionTools(), autoDemotedTools)
                        .activeCallbacks()
                : toolCallbacks;
        // Canvas edits are self-contained text transformations. Hiding every
        // tool schema prevents workspace/file instructions from competing with
        // the document that is already embedded in the current user message.
        if (canvasMode) {
            activeCallbacks = List.of();
        }
        if (!wikiAutoRetrievalEnabled) {
            activeCallbacks = activeCallbacks.stream()
                    .filter(callback -> !isWikiCallback(callback))
                    .toList();
        }
        // The system setting remains the global capability switch. The
        // composer toggle is request-scoped: when off, do not advertise
        // web_search at all; when on, merely make it available and let the
        // model decide whether this question benefits from a search.
        activeCallbacks = filterWebSearchCallbacks(
                activeCallbacks, accessor.webSearchEnabled());
        if (toolExecutionExecutor != null) {
            activeCallbacks = toolExecutionExecutor.filterCallbacksForRequester(
                    activeCallbacks, accessor.chatOrigin());
        }

        ChatOptions options = buildChatOptions(effectiveReasoning, activeCallbacks);

        Prompt prompt = new Prompt(promptMessages, options);

        // Prefix accounting: how much of the window the never-trimmed prefix
        // (system prompt + runtime context + wiki + skill catalog + ledger)
        // and the advertised tool schemas consume. Logged on the turn's first
        // call so a small-window overflow is diagnosable per block instead of
        // surfacing as an opaque provider 400.
        int prefixEstimateTokens = TokenEstimator.estimateTokens(nonHistoryPrefix);
        int toolSchemaEstimateTokens = TokenEstimator.estimateToolsTokens(activeCallbacks);
        if (accessor.llmCallCount() == 0) {
            log.info("[ReasoningNode] Prefix accounting conv={}: window={} tokens, prefix={} "
                            + "(system+context+wiki+skills+ledger), toolSchemas={}, history={}",
                    conversationId, loopContextWindowTokens(), prefixEstimateTokens,
                    toolSchemaEstimateTokens, TokenEstimator.estimateTokens(messages));
        }
        // The prefix cannot be compacted (history compaction is the only lever),
        // so a prefix that alone exceeds the window makes the request doomed —
        // fail fast with the same PROMPT_TOO_LONG shape a provider rejection
        // would produce instead of sending it. Gated on budgeting being active
        // (an estimation false-positive must not block requests otherwise).
        boolean prefixOverflow = prefixBudgetPlan != null && prefixBudgetPlan.enabled()
                && prefixEstimateTokens + toolSchemaEstimateTokens > prefixBudgetPlan.effectiveMaxTokens();

        // ======= LLM 调用区域 =======
        // nextLlmCallCount 在首次 streamCall 之前计算。
        // 所有退出路径（正常、stopped、fatal error、CancellationException）都必须写回此值。
        // PTL compact retry 会再 +1。
        int nextLlmCallCount = accessor.llmCallCount() + 1;
        log.debug("[ReasoningNode] Calling LLM with {} messages, {} tool definitions, iteration {}/{}, llmCallCount={}",
                promptMessages.size(), activeCallbacks.size(),
                accessor.iterationCount(), accessor.maxIterations(), nextLlmCallCount);

        GraphEventPublisher.GraphEvent phaseEvent = GraphEventPublisher.phase("reasoning",
                Map.of("iteration", accessor.iterationCount()));
        // Iteration boundary marker for the parent ReAct loop. Reason
        // distinguishes the very first turn of the conversation from a
        // mid-loop repeat for consumers grouping events into per-turn cards.
        boolean iterationEventsOn = streamTracker == null || streamTracker.isIterationEventsEnabled();
        GraphEventPublisher.GraphEvent iterStartEvent = iterationEventsOn
                ? GraphEventPublisher.iterationStart(
                        accessor.iterationCount(),
                        accessor.iterationCount() == 0 ? "first_turn" : "react_step",
                        "parent",
                        null)
                : null;
        pushPhase(conversationId, "reasoning", Map.of(
                "iteration", accessor.iterationCount(),
                "llmCallCount", nextLlmCallCount
        ));

        NodeStreamingChatHelper.StreamResult result;
        try {
            if (prefixOverflow) {
                String overflowMessage = "Prompt 前缀估算 " + (prefixEstimateTokens + toolSchemaEstimateTokens)
                        + " tokens(注入块 " + prefixEstimateTokens + " + 工具 schema " + toolSchemaEstimateTokens
                        + ")已超过模型上下文窗口 " + prefixBudgetPlan.effectiveMaxTokens()
                        + " tokens,历史压缩无法解决——请精简 Agent 身份 prompt、减少绑定工具/技能,"
                        + "或换用更大窗口的模型";
                log.error("[ReasoningNode] {}", overflowMessage);
                result = new NodeStreamingChatHelper.StreamResult(null, null, null, List.of(), false,
                        0, 0, false, overflowMessage,
                        NodeStreamingChatHelper.ErrorType.PROMPT_TOO_LONG, false, 0, 0, 0);
            } else {
                result = streamingHelper.streamCall(chatModel, prompt, conversationId, "reasoning");
            }

            // PTL 处理：结构化压缩后重试。复用 nonHistoryPrefix 保证重试
            // Prompt 仍带 wiki / runtime context；早期的 tail-only 路径会把
            // wiki 段一起丢掉，重试后的 prompt 比原始更短少一层信息。
            if (result.isPromptTooLong() && conversationWindowManager != null) {
                log.warn("[ReasoningNode] Prompt too long, attempting STRUCTURED compaction and retry");

                // MateClawStateAccessor.agentId() returns String per state
                // schema; the ConversationWindowManager hook expects Long
                // (nullable — onPreCompress is a no-op when null).
                Long agentIdLong = null;
                if (!agentIdStr.isEmpty()) {
                    try {
                        agentIdLong = Long.parseLong(agentIdStr);
                    } catch (NumberFormatException ignored) {
                        // Same fallback as the non-history prefix builder above.
                    }
                }

                List<Message> compactedMessages = conversationWindowManager.compactForRetry(
                        messages, chatModel, conversationId, agentIdLong);

                if (compactedMessages != null && compactedMessages.size() < messages.size()) {
                    // Reuse the SAME non-history prefix — wiki/runtime context preserved.
                    List<Message> retryPromptMessages = new ArrayList<>(nonHistoryPrefix);
                    retryPromptMessages.addAll(compactedMessages);
                    Prompt retryPrompt = new Prompt(retryPromptMessages, options);
                    log.info("[ReasoningNode] Retrying with compacted messages: {} -> {} messages",
                            messages.size(), compactedMessages.size());
                    nextLlmCallCount++;
                    pushPhase(conversationId, "reasoning", Map.of(
                            "iteration", accessor.iterationCount(),
                            "llmCallCount", nextLlmCallCount,
                            "compacted", true
                    ));
                    result = streamingHelper.streamCall(chatModel, retryPrompt, conversationId, "reasoning_compact_retry");
                } else {
                    log.warn("[ReasoningNode] Compaction did not reduce messages, cannot retry");
                }
            }

            // Continuation guard: a no-tool-call turn with no visible content is
            // not a real answer, whether it is fully blank or carries only
            // reasoning. The final-answer branch would otherwise treat it as
            // "done" (finalAnswer="") and end the run prematurely. Two shapes:
            //   BLANK         — no content, no thinking, no tool call. Seen under
            //                   heavy message-window trimming on long multi-step
            //                   tasks (a 10-item research task stopping at item 2).
            //   THINKING_ONLY — reasoning present but no content and no tool call.
            //                   Interleaved-thinking models "decide" they are done
            //                   in their reasoning yet never emit the answer text;
            //                   most often right after a tool result (e.g. a
            //                   send-file tool succeeds but the download URL is
            //                   never written, so the user has to send another
            //                   message to resume).
            // Re-prompt to continue — bounded, so a model that genuinely has
            // nothing left still terminates cleanly through the normal
            // empty-answer path below. When the newest turn is a tool result, an
            // answer-anchored nudge recovers the user-facing reply in the same run.
            int emptyRetries = 0;
            for (ContinuationIntent intent = classifyContinuation(result);
                    emptyRetries < MAX_EMPTY_COMPLETION_RETRIES && intent != ContinuationIntent.FINAL;
                    intent = classifyContinuation(result)) {
                emptyRetries++;
                boolean afterTool = lastTurnIsToolResponse(promptMessages);
                String nudge = afterTool
                        ? POST_TOOL_EMPTY_NUDGE
                        : (intent == ContinuationIntent.THINKING_ONLY
                                ? THINKING_ONLY_NUDGE
                                : EMPTY_COMPLETION_NUDGE);
                log.warn("[ReasoningNode] {} completion (afterTool={}); nudging to continue "
                                + "(retry {}/{}), conv={}",
                        intent, afterTool, emptyRetries, MAX_EMPTY_COMPLETION_RETRIES, conversationId);
                List<Message> nudgedMessages = new ArrayList<>(promptMessages);
                nudgedMessages.add(new UserMessage(nudge));
                Prompt nudgePrompt = new Prompt(nudgedMessages, options);
                nextLlmCallCount++;
                result = streamingHelper.streamCall(
                        chatModel, nudgePrompt, conversationId, "reasoning_empty_retry");
            }
        } catch (CancellationException ce) {
            // "调用已发出但尚未产出内容时用户停止" — streamHelper 抛 CancellationException。
            // 返回空 finalAnswer + STOPPED，让 FinalAnswerNode 按 STOPPED 语义处理。
            // 必须显式清零 needsToolCall/shouldSummarize，防止前一轮残留标志导致误路由。
            log.info("[ReasoningNode] CancellationException during LLM call (user stopped before first token), " +
                    "returning empty answer with STOPPED, llmCallCount={}", nextLlmCallCount);
            return reasonOutput()
                    .finalAnswer("")
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.STOPPED)
                    .contentStreamed(true)
                    .thinkingStreamed(true)
                    .build();
        }

        // ======= 处理 StreamResult =======

        // 用户主动停止且有部分内容
        if (result.stopped() && result.hasAnyContent()) {
            String partialText = result.text() != null ? result.text() : "";
            String partialThinking = result.thinking() != null ? result.thinking() : "";
            log.info("[ReasoningNode] Stop with partial content ({} chars, thinking {} chars), flushing as final answer",
                    partialText.length(), partialThinking.length());
            var builder = reasonOutput()
                    .finalAnswer(partialText)
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .contentStreamed(true)
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .finishReason(FinishReason.STOPPED);
            if (!partialThinking.isEmpty()) {
                builder.finalThinking(partialThinking);
                builder.thinkingStreamed(true);
            }
            return builder.build();
        }

        // Order matters: the partial-truncation branch MUST sit before
        // hasFatalError(). hasFatalError() is "no text + no tool calls + non-
        // null errorMessage", which is also the shape of a thinking-only cap
        // result (text is empty by definition). Without this ordering the
        // soft cap would be re-promoted to ERROR_FALLBACK and we'd lose the
        // INCOMPLETE semantics.

        if (result.partial() && "thinking_only_no_content".equals(result.errorMessage())) {
            // Soft thinking-only loop: the helper disposed the upstream stream
            // because the model accumulated >= THINKING_ONLY_HARD_CAP_CHARS of
            // reasoning_content without emitting any visible content or tool
            // calls. Treat as INCOMPLETE rather than fatal — the thinking text
            // has already been streamed and is preserved for the UI's collapse
            // panel; the user gets a short fallback line they can retry from.
            String partialThinking = result.thinking() != null ? result.thinking() : "";
            log.warn("[ReasoningNode] Thinking-only soft cap hit ({} thinking chars, no content/tools); " +
                            "INCOMPLETE",
                    partialThinking.length());
            var builder = reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer("（模型在思考阶段停留过久且未给出最终答案，请重试或拆分问题。）")
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.INCOMPLETE)
                    .contentStreamed(false)
                    .thinkingStreamed(true)
                    .mergeUsage(state, result);
            if (!partialThinking.isEmpty()) {
                builder.finalThinking(partialThinking);
            }
            return builder.build();
        }

        if (result.partial() && "content_repetition".equals(result.errorMessage())) {
            // Reasoning loop: the helper disposed the stream because the
            // model emitted the same paragraph 4+ times in a row (qwen3.6
            // / deepseek-r1 self-arguing pattern). The streamed text
            // already showed the duplicates to the user — we can't unsend
            // SSE chunks — but the persisted finalAnswer should be ONE
            // clean copy so the IM channel reply and any page-reload
            // history don't show the wall of repetition. Skip
            // FinalAnswerNode's evidence validation: the answer is
            // already truncated, applying validateAnswer on top would
            // double-stamp warnings on something the user already knows
            // is incomplete.
            String rawContent = result.text() != null ? result.text() : "";
            String dedupedAnswer = NodeStreamingChatHelper.dedupTrailingRepeats(
                    rawContent,
                    NodeStreamingChatHelper.CONTENT_REPEAT_MIN_PERIOD,
                    NodeStreamingChatHelper.CONTENT_REPEAT_MAX_PERIOD);
            log.warn("[ReasoningNode] Content-repetition cap hit (raw={} chars → deduped={} chars); " +
                            "INCOMPLETE",
                    rawContent.length(), dedupedAnswer.length());
            var builder = reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer(dedupedAnswer.isEmpty()
                            ? "（模型反复输出同一段内容，已自动截断。请尝试重新生成或换个问法。）"
                            : dedupedAnswer)
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.INCOMPLETE)
                    // contentStreamed=true because the user already saw
                    // the looping text in their bubble; persisting again
                    // via streamedContent would replay it.
                    .contentStreamed(true)
                    .thinkingStreamed(result.thinking() != null && !result.thinking().isEmpty())
                    .mergeUsage(state, result);
            if (result.thinking() != null && !result.thinking().isEmpty()) {
                builder.finalThinking(result.thinking());
            }
            return builder.build();
        }

        // Fatal error：直接设置 finalAnswer 为错误文案 + ERROR_FALLBACK，
        // 不走 LimitExceededNode（后者会再发一次 LLM 调用，语义不对且对认证/配额错误会再失败）。
        // ReasoningDispatcher 看到 !needsToolCall && !shouldSummarize → finalAnswerNode，
        // FinalAnswerNode 检测到 existingAnswer 非空时直接使用，finishReason 保持 ERROR_FALLBACK。
        if (result.hasFatalError()) {
            log.error("[ReasoningNode] Fatal LLM error: {}", result.errorMessage());
            return reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer("[错误] " + result.errorMessage())
                    .llmCallCount(nextLlmCallCount)
                    .finishReason(FinishReason.ERROR_FALLBACK)
                    .contentStreamed(true)
                    .thinkingStreamed(true)
                    .mergeUsage(state, result)
                    .build();
        }

        if (result.partial()) {
            int partialChars = result.text() != null ? result.text().length() : 0;
            log.warn("[ReasoningNode] Partial LLM result ({} chars), treating as final answer", partialChars);
        }

        if (result.hasToolCalls()) {
            log.info("[ReasoningNode] LLM requested {} tool call(s): {}",
                    result.toolCalls().size(),
                    result.toolCalls().stream().map(AssistantMessage.ToolCall::name).toList());
            pushPhase(conversationId, "executing_tool", Map.of(
                    "iteration", accessor.iterationCount(),
                    "toolCount", result.toolCalls().size()
            ));

            return reasonOutput()
                    .needsToolCall(true)
                    .shouldSummarize(false)
                    .toolCalls(result.toolCalls())
                    .messages(List.of((Message) result.assistantMessage()))
                    .currentPhase("reasoning")
                    .currentThinking(result.thinking())
                    // Some providers emit a provisional answer together with
                    // tool calls. It is not a final answer and may cite stale
                    // tool results from conversation history. The live UI
                    // discards that provisional content when tool execution
                    // starts; do not persist it into the segments timeline.
                    .streamedContent("")
                    .streamedThinking(result.thinking())
                    .contentStreamed(true)
                    .thinkingStreamed(!result.thinking().isEmpty())
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .events(buildEvents(phaseEvent, iterStartEvent))
                    .build();
        } else {
            String content = result.text();
            log.info("[ReasoningNode] LLM produced final answer ({} chars)", content != null ? content.length() : 0);
            pushPhase(conversationId, "drafting_answer", Map.of(
                    "iteration", accessor.iterationCount(),
                    "answerChars", content != null ? content.length() : 0
            ));
            // Tool evidence is always authoritative. Auto-retrieved evidence is
            // promoted only when the answer explicitly names and cites it.
            SourceEvidenceLedger effectiveSourceEvidence =
                    answerUsesAutoRetrievedEvidence(content, autoRetrievedEvidence)
                            ? toolSourceEvidence.merge(autoRetrievedEvidence)
                            : toolSourceEvidence;
            String answerWithSources = effectiveSourceEvidence
                    .appendWikiSourceTable(content != null ? content : "");
            SourceEvidenceLedger.Validation validation =
                    effectiveSourceEvidence.validateAnswer(answerWithSources);
            // Missing-marker repair is reserved for actual tool results. An
            // automatic candidate must never manufacture a source row when the
            // model did not explicitly cite it.
            if (toolSourceEvidence.canRepairMissingWikiCitationMarkers(validation)) {
                answerWithSources = effectiveSourceEvidence
                        .appendAllWikiSources(content != null ? content : "");
                validation = effectiveSourceEvidence.validateAnswer(answerWithSources);
            }
            boolean evidenceInsufficient = !validation.valid();
            String finalAnswer = evidenceInsufficient
                    ? evidenceWarning(validation.unsupportedReferences())
                    : answerWithSources;
            String rawContent = content != null ? content : "";
            boolean finalAnswerExtendsStreamedContent = !evidenceInsufficient
                    && !rawContent.isBlank()
                    && answerWithSources.startsWith(rawContent);
            if (evidenceInsufficient) {
                log.warn("[ReasoningNode] Evidence insufficient for final answer, unsupportedReferences={}",
                        validation.unsupportedReferences());
            }

            // Final-answer path: iteration ends in this same node because
            // ReAct never re-enters the loop afterwards.
            GraphEventPublisher.GraphEvent iterEndEvent = iterationEventsOn
                    ? GraphEventPublisher.iterationEnd(accessor.iterationCount(),
                            "parent", null,
                            content != null ? content.length() : 0,
                            result.thinking() != null ? result.thinking().length() : 0)
                    : null;
            return reasonOutput()
                    .needsToolCall(false)
                    .shouldSummarize(false)
                    .finalAnswer(finalAnswer)
                    .finalThinking(result.thinking())
                    .messages(List.of((Message) result.assistantMessage()))
                    .currentPhase("reasoning")
                    .streamedContent((evidenceInsufficient || finalAnswerExtendsStreamedContent) ? rawContent : "")
                    .finishReason(evidenceInsufficient ? FinishReason.EVIDENCE_INSUFFICIENT : FinishReason.NORMAL)
                    .contentStreamed(finalAnswerExtendsStreamedContent)
                    .thinkingStreamed(!result.thinking().isEmpty())
                    .llmCallCount(nextLlmCallCount)
                    .mergeUsage(state, result)
                    .events(buildEvents(phaseEvent, iterStartEvent, iterEndEvent))
                    .build();
        }
    }

    private static String evidenceWarning(List<String> unsupportedReferences) {
        return "\n\n[证据不足] 以下引用未出现在本轮已读取/搜索到的工具证据中，或缺少有效来源标注："
                + String.join(", ", unsupportedReferences)
                + "。请继续检索/读取相关证据后再下结论。";
    }

    private AssistantMessage.ToolCall deserializeToolCall(String json) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, String> map = OBJECT_MAPPER.readValue(json, Map.class);
            return new AssistantMessage.ToolCall(
                    map.getOrDefault("id", UUID.randomUUID().toString()),
                    map.getOrDefault("type", "function"),
                    map.getOrDefault("name", ""),
                    map.getOrDefault("arguments", "")
            );
        } catch (Exception e) {
            log.error("[ReasoningNode] Failed to deserialize forced_tool_call: {}", e.getMessage());
            throw new RuntimeException("无法反序列化 forced_tool_call: " + e.getMessage(), e);
        }
    }

    /**
     * Compose the per-call event list, dropping any null entries so the
     * iteration-boundary toggle ({@code mateclaw.stream.iteration-events})
     * works without forcing every caller into branching code.
     */
    private static List<GraphEventPublisher.GraphEvent> buildEvents(GraphEventPublisher.GraphEvent... events) {
        List<GraphEventPublisher.GraphEvent> out = new ArrayList<>(events.length);
        for (GraphEventPublisher.GraphEvent ev : events) {
            if (ev != null) out.add(ev);
        }
        return out;
    }

    /**
     * C4: render drained environment notifications into a single markdown
     * block suitable for injection as a {@code SystemMessage} in
     * {@code nonHistoryPrefix}. Returns {@code null} for an empty list so the
     * caller can skip injection entirely (no "(empty)" noise).
     */
    // Package-private so black-box tests in vip.mate.agent.graph.node can
    // exercise the real production rendering without duplicating the format.
    static String renderEnvironmentNotifications(
            List<vip.mate.agent.runtime.EnvironmentNotification> notes) {
        if (notes == null || notes.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append("## 📢 环境变更通知（本轮新增，请立即据此调整计划）\n\n");
        for (vip.mate.agent.runtime.EnvironmentNotification n : notes) {
            sb.append("- ").append(n.message()).append('\n');
        }
        sb.append("\n以上通知由 Java 运行时检测并注入，权威可信。")
                .append("如果通知涉及你正在使用的工具/skill，请立即调整后续步骤；")
                .append("如果与当前任务无关，可忽略。");
        return sb.toString();
    }

    /**
     * Render the per-turn "skills loaded this run" hint as a short
     * SystemMessage. Kept out of the stable skill-catalog segment (which is
     * rendered with an empty loadedThisRun set for prompt-cache stability)
     * so the model still knows which skills it already pulled in via
     * load_skill without invalidating the cached system+catalog prefix.
     * Returns {@code null} for an empty set so the caller can skip
     * injection entirely.
     */
    // Package-private so tests can exercise the format without duplicating it.
    static String renderLoadedSkillsHint(java.util.Set<String> loadedThisRun) {
        if (loadedThisRun == null || loadedThisRun.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(96);
        sb.append("Skills already loaded this run (available in context, do not re-load): ");
        sb.append(String.join(", ", loadedThisRun.stream()
                .map(n -> "`" + n + "`")
                .toList()));
        sb.append('.');
        return sb.toString();
    }

    /**
     * Build the part of the Prompt that does not depend on history messages:
     * system prompt, workspace runtime context, and (when wiring permits) the
     * wiki relevant-pages snippet. Extracted so the initial Prompt assembly
     * and the PTL retry path can share one source of truth — historically
     * these were two parallel code paths and the retry one silently dropped
     * the wiki injection.
     * <p>
     * {@code systemPrompt} is consumed as-is; the upstream callsite has
     * already appended the tool-use enforcement clause, so this helper must
     * NOT re-append it (doing so would duplicate the clause on every retry).
     *
     * @param systemPrompt      Fully-built system prompt (with tool-use
     *                          enforcement already appended upstream).
     * @param workspaceBasePath Active workspace directory; passed to
     *                          {@link RuntimeContextInjector}.
     * @param agentIdStr        Agent ID as carried in graph state — parsed
     *                          to {@code Long} only when non-empty and
     *                          numeric; otherwise the wiki segment is
     *                          skipped (matches the pre-refactor behavior).
     * @param userMsg           Current user message used by
     *                          {@code WikiContextService} to score
     *                          relevance.
     */
    // Package-private so ReasoningNodePtlPromptTest can directly assert on
    // the wiki / runtime-context layout; the production callsites inside
    // this class call it via {@code this.buildNonHistoryPrefix(...)} so
    // narrowing the visibility doesn't change behavior.
    List<Message> buildNonHistoryPrefix(String systemPrompt,
                                        String workspaceBasePath,
                                        String agentIdStr,
                                        String userMsg,
                                        vip.mate.agent.context.ChatOrigin chatOrigin,
                                        String runtimeModelName,
                                        String runtimeProviderId) {
        List<Message> prefix = new ArrayList<>();
        prefix.add(new SystemMessage(systemPrompt));
        prefix.add(new UserMessage(RuntimeContextInjector.buildContextMessage(
                workspaceBasePath, null, chatOrigin, runtimeModelName, runtimeProviderId)));

        // The composer selection is stronger than the workspace's ordinary
        // auto-QA setting: the user deliberately named these knowledge bases
        // for this turn. Make that intent visible to the model as well as to
        // the retriever, so a terse follow-up cannot be answered from general
        // chat context without first consulting the selected sources.
        if (chatOrigin != null && chatOrigin.forceKnowledgeSearch()
                && !chatOrigin.knowledgeBaseIds().isEmpty()) {
            prefix.add(new UserMessage("[本轮知识库优先级] 用户已明确选择知识库（ID: "
                    + chatOrigin.knowledgeBaseIds()
                    + "）。请先使用已注入的检索片段回答；若片段不足或没有直接答案，必须调用知识库检索工具，并且只在这些知识库范围内检索。不要跳过知识库检索而直接依据通用知识作答。"));
        }

        // Source-file chunks are the primary factual evidence for knowledge
        // chat. This call applies the workspace auto-QA switch and both
        // semantic/lexical relevance floors, so unrelated nearest neighbours
        // are not injected. The model-driven wiki tool remains available as a
        // second pass when these excerpts are absent or insufficient.
        boolean projectRecalled = userMsg != null
                && userMsg.contains(vip.mate.memory.service.StructuredMemoryService.PROJECT_RECALLED_MARKER);
        if (projectRecalled) {
            log.debug("[ReasoningNode] Skipping wiki-relevant injection: user's project was recalled from memory this turn");
        }
        if (!projectRecalled && wikiContextService != null
                && agentIdStr != null && !agentIdStr.isEmpty()) {
            try {
                Long parsedAgentId = Long.parseLong(agentIdStr);
                Long workspaceId = chatOrigin == null ? null : chatOrigin.workspaceId();
                Integer wikiBudgetTokens = (prefixBudgetPlan != null && prefixBudgetPlan.enabled())
                        ? prefixBudgetPlan.wikiTokens() : null;
                String wikiRelevant = wikiContextService.buildRelevantContext(
                        workspaceId, parsedAgentId, userMsg, wikiBudgetTokens,
                        chatOrigin == null ? List.of() : chatOrigin.knowledgeBaseIds(),
                        chatOrigin != null && chatOrigin.forceKnowledgeSearch());
                if (wikiRelevant != null && !wikiRelevant.isBlank()) {
                    prefix.add(new UserMessage(wikiRelevant));
                }
            } catch (NumberFormatException ignored) {
                // Non-numeric agent ids belong to legacy/test callers; keep
                // ordinary chat usable and leave Wiki tools as the fallback.
            } catch (Exception e) {
                // Retrieval failure must not suppress the assistant response.
                // The model can still use wiki_search_pages or answer normally.
                log.warn("[ReasoningNode] Source-first wiki injection failed: {}", e.getMessage());
            }
        }
        return prefix;
    }

    private void pushPhase(String conversationId, String phase, Map<String, Object> extra) {
        if (streamTracker == null || !StringUtils.hasText(conversationId)) {
            return;
        }
        streamTracker.updatePhase(conversationId, phase);
        streamTracker.broadcastObject(conversationId, "phase", GraphEventPublisher.phase(phase, extra).data());
    }

    /**
     * 根据 ChatModel 类型构建合适的 ChatOptions。
     * - AnthropicChatModel → AnthropicChatOptions（支持 extended thinking）
     * - 其他（OpenAI/DashScope）→ OpenAiChatOptions（支持 reasoningEffort）
     */
    private ChatOptions buildChatOptions(String effectiveReasoning, List<ToolCallback> activeCallbacks) {
        // Anthropic 协议模型（AnthropicChatModel）：MiniMax 也用此协议但不支持 thinking
        if (chatModel instanceof org.springframework.ai.anthropic.AnthropicChatModel anthropicModel) {
            org.springframework.ai.anthropic.AnthropicChatOptions.Builder builder =
                    org.springframework.ai.anthropic.AnthropicChatOptions.builder()
                    .toolCallbacks(activeCallbacks)
                    .internalToolExecutionEnabled(false);

            // 仅对真正的 Claude 模型启用 extended thinking（MiniMax 等走 Anthropic 协议但不支持）
            String thinkingLevel = ThinkingLevelHolder.get();
            boolean thinkingOn = thinkingLevel != null && !"off".equalsIgnoreCase(thinkingLevel);
            String currentModel = getAnthropicModelName(anthropicModel);
            boolean isClaudeModel = currentModel != null && currentModel.toLowerCase().contains("claude");

            if (thinkingOn && isClaudeModel) {
                int budgetTokens = switch (thinkingLevel.toLowerCase()) {
                    case "low" -> 4096;
                    case "medium" -> 8192;
                    case "high" -> 16384;
                    case "max" -> 32768;
                    default -> 16384;
                };
                builder.thinking(org.springframework.ai.anthropic.api.AnthropicApi.ThinkingType.ENABLED, budgetTokens);
                builder.maxTokens(budgetTokens + effectiveMaxOutputTokens());
                builder.temperature(1.0);
                log.info("[ReasoningNode] Anthropic extended thinking enabled: model={}, budget={}", currentModel, budgetTokens);
            } else {
                builder.maxTokens(effectiveMaxOutputTokens());
                if (thinkingOn && !isClaudeModel) {
                    log.debug("[ReasoningNode] Anthropic protocol model {} does not support thinking, skipping", currentModel);
                }
            }
            return builder.build();
        }

        if (chatModel instanceof com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel) {
            return com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions.builder()
                    .withToolCallbacks(activeCallbacks)
                    .withInternalToolExecutionEnabled(false)
                    .withMaxToken(Math.min(effectiveMaxOutputTokens(), DASHSCOPE_MAX_OUTPUT_TOKENS))
                    .withEnableSearch(vip.mate.agent.context.WebSearchModeHolder.isEnabled())
                    .build();
        }

        // OpenAI / DashScope / 其他
        // 始终使用 OpenAiChatOptions（而非 ToolCallingChatOptions），
        // 因为 ToolCallingChatOptions 会丢失 OpenAI 特有参数（streamUsage 等），
        // 导致 Kimi 等 OpenAI 兼容 API 响应异常或提前截断。
        // DashScope rejects max_tokens above its 8192 ceiling with a 400 that
        // the failover layer misreads as "model not found"; clamp so a
        // DashScope-backed model never overflows the provider limit.
        int effectiveMaxTokens = effectiveMaxOutputTokens();
        if (chatModel instanceof com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel
                && effectiveMaxTokens > DASHSCOPE_MAX_OUTPUT_TOKENS) {
            log.debug("[ReasoningNode] Clamping max_tokens {} -> {} for DashScope-backed model",
                    effectiveMaxTokens, DASHSCOPE_MAX_OUTPUT_TOKENS);
            effectiveMaxTokens = DASHSCOPE_MAX_OUTPUT_TOKENS;
        }
        OpenAiChatOptions.Builder oaiBuilder = OpenAiChatOptions.builder()
                .toolCallbacks(activeCallbacks)
                .maxTokens(effectiveMaxTokens);
        if (StringUtils.hasText(effectiveReasoning)) {
            oaiBuilder.reasoningEffort(effectiveReasoning);
        }
        OpenAiChatOptions oaiOpts = oaiBuilder.build();
        oaiOpts.setInternalToolExecutionEnabled(false);
        oaiOpts.setStreamUsage(true);
        return oaiOpts;
    }

    /**
     * 解析有效的 reasoningEffort。
     * 优先级：ThinkingLevelHolder（请求级） > 构造时的 reasoningEffort（Agent/模型默认）。
     * "off" 会清除 reasoningEffort（返回 null）。
     *
     * <p>PR-1.2 (RFC-049 L1-B): If the bound model's family does not support
     * {@code reasoning_effort} (as declared via {@link #supportsReasoningEffort} at
     * construction time), the front-end thinking-level override is ignored.
     * Chat-type models like {@code deepseek-chat} must not be forced into thinking mode
     * just because the user ticked "deep thinking" in the UI — this is a product
     * contract, not a runtime option.
     */
    private String resolveEffectiveReasoningEffort() {
        String requestLevel = ThinkingLevelHolder.get();
        if (requestLevel != null) {
            if ("off".equalsIgnoreCase(requestLevel)) {
                return null;
            }
            if (!this.supportsReasoningEffort) {
                log.debug("[ReasoningNode] Ignoring thinkingLevel='{}' — bound model family does not support reasoning_effort",
                        requestLevel);
                return null;
            }
            // thinkingLevel → reasoningEffort 映射
            return switch (requestLevel.toLowerCase()) {
                case "low" -> "low";
                case "medium" -> "medium";
                case "high" -> "high";
                case "max" -> "high"; // OpenAI 最高支持 high
                default -> requestLevel; // 透传未知值
            };
        }
        // 无请求级覆盖，使用构造时的默认值
        return this.reasoningEffort;
    }

    /**
     * 从 AnthropicChatModel 的 defaultOptions 中提取模型名称。
     * 用于判断是否为真正的 Claude 模型（vs MiniMax 等走 Anthropic 协议的非 Claude 模型）。
     */
    private String getAnthropicModelName(org.springframework.ai.anthropic.AnthropicChatModel model) {
        try {
            var options = model.getDefaultOptions();
            if (options instanceof org.springframework.ai.anthropic.AnthropicChatOptions aOpts) {
                return aOpts.getModel();
            }
        } catch (Exception e) {
            log.debug("[ReasoningNode] Failed to extract Anthropic model name: {}", e.getMessage());
        }
        return null;
    }
}
