package vip.mate.agent.graph.node;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReasoningNodeSourcePolicyTest {

    @Test
    @DisplayName("Wiki-enabled assistants may answer stable general knowledge from pretrained knowledge")
    void adaptivePolicyAllowsStableGeneralKnowledge() {
        String prompt = ReasoningNode.buildGroundedSystemPrompt("base", true);

        assertThat(prompt)
                .contains("稳定的普通知识")
                .contains("允许直接使用模型的预训练知识回答")
                .contains("知识库无结果或网络搜索失败")
                .doesNotContain("回答必须完全基于工具返回的信息")
                .doesNotContain("每个事实性陈述都必须用方括号数字标记来源");
    }

    @Test
    @DisplayName("Adaptive policy still forbids guessing workspace-specific facts")
    void adaptivePolicyKeepsWorkspaceFactsGrounded() {
        String prompt = ReasoningNode.buildGroundedSystemPrompt("base", true);

        assertThat(prompt)
                .contains("企业内部 / 当前工作区专属信息")
                .contains("不得用预训练知识猜测企业内部事实")
                .contains("时效性或高风险信息")
                .contains("不得捏造实时结果")
                .contains("公开组织的现任信息")
                .contains("即使组织名称也出现在当前工作区知识库中")
                .contains("标明信息截至本轮搜索时间");
    }

    @Test
    @DisplayName("Assistants without Wiki tools do not receive the Wiki source policy")
    void policyCanRemainDisabledForNonWikiAssistants() {
        String prompt = ReasoningNode.buildGroundedSystemPrompt("base", false);

        assertThat(prompt)
                .contains("base")
                .doesNotContain("回答来源策略")
                .doesNotContain("企业内部 / 当前工作区专属信息");
    }

    @Test
    @DisplayName("Enabled web-search mode lets the model decide whether search is useful")
    void enabledWebSearchModeIsOptional() {
        String prompt = ReasoningNode.buildWebSearchModePrompt("base", true);

        assertThat(prompt)
                .contains("[source title](https://...)")
                .contains("网页来源")
                .contains("用户已开启联网搜索")
                .contains("自主决定是否调用")
                .contains("无需联网即可可靠回答时，直接回答")
                .contains("领导班子")
                .contains("本轮必须调用 `web_search` 核验最新状态")
                .contains("中智集团 领导班子 最新 官网")
                .doesNotContain("本轮强制")
                .doesNotContain("必须实际调用 `web_search`");
    }

    @Test
    @DisplayName("Web-search policy is absent when the composer toggle is off")
    void explicitWebSearchModeCanRemainDisabled() {
        assertThat(ReasoningNode.buildWebSearchModePrompt("base", false))
                .isEqualTo("base");
    }

    @Test
    @DisplayName("Composer toggle removes all internet retrieval tools when disabled")
    void disabledWebSearchModeRemovesCallback() {
        ToolCallback web = callback("web_search");
        ToolCallback searchAlias = callback("search");
        ToolCallback browser = callback("browser_use");
        ToolCallback exa = callback("mcp_42_web_search_exa_ab12cd");
        ToolCallback wiki = callback("wiki_search_pages");

        assertThat(ReasoningNode.filterWebSearchCallbacks(
                List.of(web, searchAlias, browser, exa, wiki), false))
                .containsExactly(wiki);
        assertThat(ReasoningNode.filterWebSearchCallbacks(
                List.of(web, searchAlias, browser, exa, wiki), true))
                .containsExactly(web, searchAlias, browser, exa, wiki);
    }

    private static ToolCallback callback(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder()
                .name(name)
                .description("test")
                .inputSchema("{}")
                .build());
        return callback;
    }

    @Test
    @DisplayName("Wiki auto-QA requires model-written short queries and real tool calls")
    void wikiAutoQaRequiresModelDrivenKeywordSearch() {
        String prompt = ReasoningNode.buildWikiRetrievalModePrompt("base", true);

        assertThat(prompt)
                .contains("必须由你理解问题并")
                .contains("实际调用 `wiki_search_pages`")
                .contains("不要原样复制整句问话")
                .contains("“瞬感宝后台运行”应先搜索“瞬感宝”")
                .contains("第一次无结果")
                .contains("更短的核心实体")
                .contains("自动检索当前工作区的全部知识库")
                .contains("把搜索结果中的 `kbId` 原样传给")
                .contains("不得跨工作区访问");
    }

    @Test
    @DisplayName("Wiki model-driven retrieval policy is absent when auto-QA is off")
    void wikiAutoQaPolicyCanRemainDisabled() {
        assertThat(ReasoningNode.buildWikiRetrievalModePrompt("base", false))
                .isEqualTo("base");
    }
}
