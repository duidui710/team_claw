package vip.mate.wiki.tool;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.wiki.dto.PageSearchResult;
import vip.mate.wiki.model.WikiKnowledgeBaseEntity;
import vip.mate.wiki.service.HybridRetriever;
import vip.mate.wiki.service.WikiKnowledgeBaseService;
import vip.mate.wiki.service.WikiPageService;
import vip.mate.wiki.service.WikiPageTypePermissionService;
import vip.mate.wiki.service.WikiRawMaterialService;
import vip.mate.wiki.service.WikiToolWritePermissionService;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WikiToolWorkspaceSearchTest {

    @Test
    @DisplayName("Unrouted search aggregates every KB in the current workspace")
    void searchesAllWorkspaceKnowledgeBasesWhenRouteIsOmitted() {
        WikiPageService pageService = mock(WikiPageService.class);
        WikiKnowledgeBaseService kbService = mock(WikiKnowledgeBaseService.class);
        HybridRetriever retriever = mock(HybridRetriever.class);
        WikiTool tool = new WikiTool(
                pageService,
                kbService,
                mock(WikiRawMaterialService.class),
                retriever,
                new ObjectMapper(),
                mock(WikiPageTypePermissionService.class),
                mock(WikiToolWritePermissionService.class));

        WikiKnowledgeBaseEntity fastingKb = kb(11L, "123");
        WikiKnowledgeBaseEntity nutritionKb = kb(22L, "心理学");
        when(kbService.listWorkspaceKnowledgeBasesForAgent(100L))
                .thenReturn(List.of(fastingKb, nutritionKb));
        when(retriever.searchChunksForContext(11L, "轻断食 生理", 5))
                .thenReturn(List.of(new HybridRetriever.ContextChunkHit(
                        701L,
                        601L,
                        "轻断食制度.docx",
                        "轻断食方案要求每周两天控制能量摄入。",
                        0.82d,
                        List.of("semantic", "keyword"),
                        1,
                        2,
                        "饮食方案",
                        "饮食方案")));
        when(retriever.searchChunksForContext(22L, "轻断食 生理", 5))
                .thenReturn(List.of(new HybridRetriever.ContextChunkHit(
                        702L,
                        602L,
                        "无关制度.docx",
                        "与轻断食无关的低相似度内容。",
                        0.40d,
                        List.of("semantic"),
                        1,
                        null,
                        null,
                        null)));
        when(retriever.searchForContext(11L, "轻断食 生理", "hybrid", 5))
                .thenReturn(List.of(result("52-轻断食", "5:2 轻断食", 1.0)));
        when(retriever.searchForContext(22L, "轻断食 生理", "hybrid", 5))
                .thenReturn(List.of(result("unrelated", "无关页面", 0.03)));

        JSONObject json = JSONUtil.parseObj(tool.wiki_search_pages(
                100L, "轻断食 生理", "hybrid", 5, null, null, null));

        assertThat(json.getStr("scope")).isEqualTo("current_workspace");
        assertThat(json.getInt("searchedKbCount")).isEqualTo(2);
        assertThat(json.getStr("evidenceOrder")).isEqualTo("source_excerpts_first");
        assertThat(json.getInt("sourceMatchCount")).isEqualTo(1);
        assertThat(json.getInt("pageMatchCount")).isEqualTo(1);
        assertThat(json.getJSONArray("sourceExcerpts").getJSONObject(0).getStr("sourceTitle"))
                .isEqualTo("轻断食制度.docx");
        assertThat(json.getJSONArray("sourceExcerpts").getJSONObject(0).getStr("snippet"))
                .contains("每周两天控制能量");
        assertThat(json.getJSONArray("pages").getJSONObject(0).getStr("kbId")).isEqualTo("11");
        assertThat(json.getJSONArray("pages").getJSONObject(0).getStr("kbName")).isEqualTo("123");
        assertThat(json.toString()).doesNotContain("无关制度").doesNotContain("无关页面");
        verify(pageService).trackReference(11L, "52-轻断食");
    }

    private static WikiKnowledgeBaseEntity kb(Long id, String name) {
        WikiKnowledgeBaseEntity kb = new WikiKnowledgeBaseEntity();
        kb.setId(id);
        kb.setName(name);
        return kb;
    }

    private static PageSearchResult result(String slug, String title, double score) {
        return new PageSearchResult(
                slug, title, title, title, List.of("title"), "Title match", score, List.of());
    }
}
