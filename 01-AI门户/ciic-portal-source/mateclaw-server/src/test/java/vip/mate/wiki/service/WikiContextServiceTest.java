package vip.mate.wiki.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.dto.PageSearchResult;
import vip.mate.wiki.model.WikiKnowledgeBaseEntity;
import vip.mate.wiki.model.WikiPageEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the per-turn relevant-wiki injection guards in
 * {@link WikiContextService#buildRelevantContext(Long, String)}.
 *
 * <p>Covers two gates:
 * <ul>
 *   <li>Continuation / too-short query gate — never reaches the retriever
 *   so a "继续" reply doesn't pull whichever pages dominate the index.</li>
 *   <li>Relative-score floor — strips tail hits that score far below the
 *   top hit so a single strong match isn't accompanied by 4 weak ones.</li>
 * </ul>
 */
class WikiContextServiceTest {

    private WikiKnowledgeBaseService kbService;
    private WikiPageService pageService;
    private HybridRetriever hybridRetriever;
    private WikiProperties properties;
    private WikiContextService service;

    @BeforeEach
    void setUp() {
        kbService = mock(WikiKnowledgeBaseService.class);
        pageService = mock(WikiPageService.class);
        hybridRetriever = mock(HybridRetriever.class);
        properties = new WikiProperties();

        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(42L);
        when(kbService.resolvePrimaryKb(any())).thenReturn(kb);

        service = new WikiContextService(kbService, pageService, hybridRetriever, properties);
    }

    @Test
    @DisplayName("'继续' is treated as continuation — retriever never called, no context emitted")
    void skipsContinuationToken() {
        String result = service.buildRelevantContext(1L, "继续");

        assertThat(result).isEmpty();
        verify(hybridRetriever, never()).searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(hybridRetriever, never()).searchChunksForContext(
                any(), anyString(), anyInt(), anyDouble(), any(), any());
    }

    @Test
    @DisplayName("Sub-min-length queries are skipped (default min=3)")
    void skipsTooShortQuery() {
        assertThat(service.buildRelevantContext(1L, "嗯")).isEmpty();
        assertThat(service.buildRelevantContext(1L, "OK")).isEmpty();
        verify(hybridRetriever, never()).searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(hybridRetriever, never()).searchChunksForContext(
                any(), anyString(), anyInt(), anyDouble(), any(), any());
    }

    @Test
    @DisplayName("Continuation tokens are matched case-insensitively")
    void continuationTokensAreCaseInsensitive() {
        assertThat(service.buildRelevantContext(1L, "Continue")).isEmpty();
        assertThat(service.buildRelevantContext(1L, "GO ON")).isEmpty();
        verify(hybridRetriever, never()).searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(hybridRetriever, never()).searchChunksForContext(
                any(), anyString(), anyInt(), anyDouble(), any(), any());
    }

    @Test
    @DisplayName("Genuine queries still reach the retriever")
    void substantiveQueryHitsRetriever() {
        when(hybridRetriever.searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn(List.of(hit("postgres-migration", 0.04, "Postgres migration runbook")));

        String result = service.buildRelevantContext(1L,
                "请用多智能体并行评估是否要把现有 H2 文件存储替换为 Postgres + pgvector");

        assertThat(result).contains("[[postgres-migration]]");
        verify(hybridRetriever, times(1)).searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any());
    }

    @Test
    @DisplayName("Workspace auto retrieval searches every KB visible in the agent's current workspace")
    void workspaceAutoRetrievalSearchesEveryWorkspaceKb() {
        WikiAutoRetrievalSettingsService settings = mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabledForAgent(1L)).thenReturn(true);
        service.setAutoRetrievalSettings(settings);

        WikiKnowledgeBaseEntity hr = kbWithName(101L, "人事制度", null, null);
        WikiKnowledgeBaseEntity product = kbWithName(202L, "产品资料", null, null);
        when(kbService.listWorkspaceKnowledgeBasesForAgent(1L)).thenReturn(List.of(hr, product));
        when(hybridRetriever.searchForContext(
                eq(101L), anyString(), anyString(), anyInt(), anyDouble(), isNull()))
                .thenReturn(List.of(hit("leave-policy", 0.7, "Leave policy")));
        when(hybridRetriever.searchForContext(
                eq(202L), anyString(), anyString(), anyInt(), anyDouble(), isNull()))
                .thenReturn(List.of(hit("product-guide", 0.9, "Product guide")));

        String result = service.buildRelevantContext(1L, "请介绍产品并说明相关请假制度");

        assertThat(result)
                .contains("[[leave-policy]]")
                .contains("知识库：人事制度")
                .contains("[[product-guide]]")
                .contains("知识库：产品资料");
        verify(hybridRetriever).searchForContext(
                eq(101L), anyString(), eq("hybrid"), eq(5), eq(0.35d), isNull());
        verify(hybridRetriever).searchForContext(
                eq(202L), anyString(), eq("hybrid"), eq(5), eq(0.35d), isNull());
        verify(hybridRetriever).searchChunksForContext(
                eq(101L), anyString(), eq(5), eq(0.35d), isNull(), isNull());
        verify(hybridRetriever).searchChunksForContext(
                eq(202L), anyString(), eq(5), eq(0.35d), isNull(), isNull());
        verify(kbService, never()).resolvePrimaryKb(1L);
    }

    @Test
    @DisplayName("Automatic retrieval strips injected memory and searches the actual user question")
    void autoRetrievalUsesActualQuestionAfterMemoryFence() {
        WikiAutoRetrievalSettingsService settings = mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabledForAgent(1L)).thenReturn(true);
        service.setAutoRetrievalSettings(settings);
        when(kbService.listWorkspaceKnowledgeBasesForAgent(1L))
                .thenReturn(List.of(kbWithName(101L, "营养知识", null, null)));
        when(hybridRetriever.searchForContext(
                eq(101L), eq("全谷物是什么"), eq("hybrid"), eq(5), eq(0.35d), isNull()))
                .thenReturn(List.of(hit("whole-grain", 0.9, "全谷物定义")));

        String enrichedMessage = """
                <memory-context>
                The following content was recalled from long-term memory.
                </memory-context>
                全谷物是什么
                """;

        String result = service.buildRelevantContext(1L, enrichedMessage);

        assertThat(result).contains("[[whole-grain]]");
        verify(hybridRetriever).searchForContext(
                eq(101L), eq("全谷物是什么"), eq("hybrid"), eq(5), eq(0.35d), isNull());
        verify(hybridRetriever).searchChunksForContext(
                eq(101L), eq("全谷物是什么"), eq(5), eq(0.35d), isNull(), isNull());
    }

    @Test
    @DisplayName("Disabled workspace switch prevents all automatic KB retrieval")
    void disabledAutoRetrievalSkipsKnowledgeBases() {
        WikiAutoRetrievalSettingsService settings = mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabledForAgent(1L)).thenReturn(false);
        service.setAutoRetrievalSettings(settings);
        String result = service.buildRelevantContext(1L, "这是一个有效的知识检索问题");

        assertThat(result).isEmpty();
        assertThat(service.shouldAttemptAutoRetrieval(
                null, 1L, "这是一个有效的知识检索问题", null)).isFalse();
        verify(kbService, never()).resolvePrimaryKb(any());
        verify(kbService, never()).listWorkspaceKnowledgeBasesForAgent(any());
        verify(hybridRetriever, never()).searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(hybridRetriever, never()).searchChunksForContext(
                any(), anyString(), anyInt(), anyDouble(), any(), any());
    }

    @Test
    @DisplayName("Request workspace switch takes precedence over the agent fallback")
    void requestWorkspaceControlsAutoRetrieval() {
        WikiAutoRetrievalSettingsService settings = mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabled(7L)).thenReturn(false);
        when(settings.isEnabledForAgent(1L)).thenReturn(true);
        service.setAutoRetrievalSettings(settings);

        String result = service.buildRelevantContext(
                7L, 1L, "这是一个有效的知识检索问题", null);

        assertThat(result).isEmpty();
        assertThat(service.shouldAttemptAutoRetrieval(
                7L, 1L, "这是一个有效的知识检索问题", null)).isFalse();
        verify(settings, times(2)).isEnabled(7L);
        verify(settings, never()).isEnabledForAgent(any());
        verify(hybridRetriever, never()).searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(hybridRetriever, never()).searchChunksForContext(
                any(), anyString(), anyInt(), anyDouble(), any(), any());
    }

    @Test
    @DisplayName("No wiki context is emitted when every workspace KB has no sufficiently relevant hit")
    void allWorkspaceKbsBelowAbsoluteRelevanceEmitNoContext() {
        WikiAutoRetrievalSettingsService settings = mock(WikiAutoRetrievalSettingsService.class);
        when(settings.isEnabledForAgent(1L)).thenReturn(true);
        service.setAutoRetrievalSettings(settings);
        when(kbService.listWorkspaceKnowledgeBasesForAgent(1L)).thenReturn(List.of(
                kbWithName(101L, "人事制度", null, null),
                kbWithName(202L, "产品资料", null, null)));
        when(hybridRetriever.searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn(List.of());

        String result = service.buildRelevantContext(1L, "今晚应该吃什么比较好");

        assertThat(result).isEmpty();
        assertThat(service.shouldAttemptAutoRetrieval(
                null, 1L, "今晚应该吃什么比较好", null)).isTrue();
        verify(hybridRetriever, times(2)).searchForContext(
                any(), anyString(), eq("hybrid"), eq(5), eq(0.35d), isNull());
        verify(hybridRetriever, times(2)).searchChunksForContext(
                any(), anyString(), eq(5), eq(0.35d), isNull(), isNull());
    }

    @Test
    @DisplayName("Lazy-ingested source chunks are injected even when no Wiki page exists")
    void lazyChunkWorksWithoutWikiPage() {
        when(hybridRetriever.searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), isNull()))
                .thenReturn(List.of());
        when(hybridRetriever.searchChunksForContext(
                eq(42L), anyString(), eq(5), eq(0.35d), isNull(), isNull()))
                .thenReturn(List.of(new HybridRetriever.ContextChunkHit(
                        301L,
                        201L,
                        "金融企业财务负责人委派办法.pdf",
                        "本办法由国务院财政部门负责制定并组织实施。",
                        0.86d,
                        List.of("semantic", "keyword"),
                        2,
                        4,
                        "总则 / 制定机关",
                        null)));

        String result = service.buildRelevantContext(
                1L, "金融企业财务负责人委派办法由谁制定？");

        assertThat(result)
                .contains("### Source excerpts")
                .contains("[1] 来源文件")
                .contains("金融企业财务负责人委派办法.pdf")
                .contains("国务院财政部门负责制定")
                .contains("第 4 页")
                .contains("<!--mate-source:type=source")
                .contains("kbId=42")
                .contains("rawId=201")
                .contains("chunkId=301")
                .contains("pageNumber=4")
                .doesNotContain("### Related Wiki pages");
    }

    @Test
    @DisplayName("Source excerpts take precedence over synthesized Wiki page snippets")
    void sourceExcerptIsInjectedBeforeWikiPage() {
        when(hybridRetriever.searchChunksForContext(
                eq(42L), anyString(), eq(5), eq(0.35d), isNull(), isNull()))
                .thenReturn(List.of(new HybridRetriever.ContextChunkHit(
                        1L, 2L, "原始制度.docx", "精确原文条款", 0.9d,
                        List.of("semantic"), 0, null, null, null)));
        when(hybridRetriever.searchForContext(
                eq(42L), anyString(), eq("hybrid"), eq(5), eq(0.35d), isNull()))
                .thenReturn(List.of(hit("generated-summary", 0.8d, "概括后的页面内容")));

        String result = service.buildRelevantContext(1L, "查询制度条款");

        assertThat(result.indexOf("精确原文条款"))
                .isLessThan(result.indexOf("概括后的页面内容"));
    }

    @Test
    @DisplayName("Tail hits below top*ratio are dropped from the prompt")
    void dropsTailHitsBelowRelativeScoreFloor() {
        // top=0.04, ratio=0.5 → floor=0.02. The 0.005 hit must be removed.
        when(hybridRetriever.searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn(List.of(
                        hit("strong-match", 0.04, "Strong match"),
                        hit("medium-match", 0.022, "Medium match"),
                        hit("weak-match", 0.005, "Weak tail noise")));

        String result = service.buildRelevantContext(1L, "this is a real question about pgvector tuning");

        assertThat(result)
                .contains("[[strong-match]]")
                .contains("[[medium-match]]")
                .doesNotContain("[[weak-match]]");
    }

    @Test
    @DisplayName("Setting min-relative-score to 0 disables the floor")
    void zeroRatioDisablesScoreFloor() {
        properties.setRelevantContextMinRelativeScore(0d);
        when(hybridRetriever.searchForContext(
                any(), anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn(List.of(
                        hit("strong-match", 0.04, "Strong match"),
                        hit("very-weak", 0.0001, "Almost noise")));

        String result = service.buildRelevantContext(1L, "this is a real question about pgvector tuning");

        assertThat(result).contains("[[very-weak]]");
    }

    private static PageSearchResult hit(String slug, double score, String snippet) {
        return PageSearchResult.of(slug, slug, snippet, snippet,
                List.of("keyword"), null, score);
    }

    // ==================== buildWikiContext heading + hint format ====================
    //
    // These tests lock in the unambiguous heading layout: heading text after
    // `### ` MUST equal the KB name verbatim and nothing more, so the LLM
    // can safely copy it into the `kbName` tool argument. The previous form
    // "### {name} — {description} ({N} pages)" let the LLM paste the entire
    // row and break findByName's exact-match lookup. The multi-KB hint must
    // also call out kbId as the disambiguator for duplicate names.

    private static WikiKnowledgeBaseEntity kbWithName(long id, String name, String description, Long agentId) {
        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(id);
        kb.setName(name);
        kb.setDescription(description);
        kb.setAgentId(agentId);
        kb.setPageCount(0);
        return kb;
    }

    private static WikiPageEntity simplePage(String slug, String title, String summary) {
        WikiPageEntity p = new WikiPageEntity();
        p.setSlug(slug);
        p.setTitle(title);
        p.setSummary(summary);
        p.setPageType("user");
        return p;
    }

    @Test
    @DisplayName("buildWikiContext heading is JUST the KB name — no description, no page count")
    void buildWikiContextHeadingIsBareName() {
        WikiKnowledgeBaseEntity kb = kbWithName(100L, "QA-Bug-Test KB",
                "A KB created via UI E2E test to surface wiki bugs", null);
        when(kbService.listByAgentId(1L)).thenReturn(List.of(kb));
        when(pageService.listSummaries(100L)).thenReturn(List.of(
                simplePage("mateclaw", "MateClaw", "Entry page")));

        String out = service.buildWikiContext(1L);

        // Heading line is exact — pasting this into kbName must work without trim/strip.
        assertThat(out).contains("### QA-Bug-Test KB\n");
        // Description and page count live on the next line, not in the heading.
        assertThat(out).doesNotContain("### QA-Bug-Test KB —");
        assertThat(out).doesNotContain("### QA-Bug-Test KB (");
        assertThat(out).contains("1 pages — A KB created via UI E2E test");
    }

    @Test
    @DisplayName("buildWikiContext multi-KB hint mentions kbName + kbId + wiki_list_kbs")
    void buildWikiContextMultiKbHint() {
        when(kbService.listByAgentId(1L)).thenReturn(List.of(
                kbWithName(100L, "Alpha", null, null),
                kbWithName(200L, "Beta", null, null)));
        when(pageService.listSummaries(100L)).thenReturn(List.of(simplePage("a", "A", null)));
        when(pageService.listSummaries(200L)).thenReturn(List.of(simplePage("b", "B", null)));

        String out = service.buildWikiContext(1L);

        // Hint must point the LLM at the right argument and at the
        // disambiguator for duplicate names.
        assertThat(out)
                .contains("kbName")
                .contains("kbId")
                .contains("wiki_list_kbs")
                .contains("EXACT text after `### `");
    }

    @Test
    @DisplayName("buildWikiContext single-KB output omits the multi-KB hint")
    void buildWikiContextSingleKbSkipsHint() {
        WikiKnowledgeBaseEntity kb = kbWithName(100L, "Solo", null, null);
        when(kbService.listByAgentId(1L)).thenReturn(List.of(kb));
        when(pageService.listSummaries(100L)).thenReturn(List.of(simplePage("a", "A", null)));

        String out = service.buildWikiContext(1L);

        // The "multiple knowledge bases" hint is wasted prompt budget when
        // there's only one KB; it must stay off.
        assertThat(out).doesNotContain("Multiple knowledge bases visible");
    }
}
