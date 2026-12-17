package vip.mate.wiki.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.dto.PageSearchResult;
import vip.mate.wiki.dto.WikiPageLite;
import vip.mate.wiki.metrics.WikiMetrics;
import vip.mate.wiki.repository.WikiPageMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HybridRetrieverKeywordFallbackTest {

    private WikiPageMapper pageMapper;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        WikiPageService pageService = mock(WikiPageService.class);
        WikiChunkService chunkService = mock(WikiChunkService.class);
        WikiEmbeddingService embeddingService = mock(WikiEmbeddingService.class);
        pageMapper = mock(WikiPageMapper.class);

        retriever = new HybridRetriever(
                pageService,
                chunkService,
                embeddingService,
                new WikiProperties(),
                pageMapper,
                mock(WikiMetrics.class),
                mock(WikiContentNormalizer.class));

        when(embeddingService.isAvailable()).thenReturn(false);
        when(pageMapper.searchFastIds(anyLong(), anyString(), anyInt())).thenReturn(List.of());
        when(pageMapper.searchContentIds(anyLong(), anyString(), anyList(), anyInt()))
                .thenReturn(List.of());
    }

    @Test
    @DisplayName("Multi-term model query falls back to its core topic")
    void multiTermQueryFindsCoreTopicTitle() {
        when(pageMapper.searchFastIds(9L, "%轻断食%", 15)).thenReturn(List.of(101L));
        when(pageMapper.selectBatchLite(List.of(101L)))
                .thenReturn(List.of(new WikiPageLite(
                        101L, "轻断食", "轻断食", "轻断食的原理与实践")));

        List<PageSearchResult> results = retriever.search(9L, "轻断食 生理", "hybrid", 5);

        assertThat(results).extracting(PageSearchResult::slug).containsExactly("轻断食");
    }

    @Test
    @DisplayName("Full phrase remains first and punctuation-delimited terms are escaped")
    void keywordPatternsArePrecisionFirstAndSafe() {
        assertThat(HybridRetriever.keywordPatterns("全谷物，健康_益处"))
                .containsExactly(
                        "%全谷物，健康\\_益处%",
                        "%全谷物%",
                        "%健康\\_益处%");
    }

    @Test
    @DisplayName("Automatic chat rejects a page that matches only a generic query word")
    void automaticContextRejectsGenericPartialKeywordMatch() {
        when(pageMapper.searchFastIds(
                org.mockito.ArgumentMatchers.eq(9L),
                org.mockito.ArgumentMatchers.eq("%管理%"),
                anyInt()))
                .thenReturn(List.of(202L));
        when(pageMapper.selectBatchLite(List.of(202L)))
                .thenReturn(List.of(new WikiPageLite(
                        202L,
                        "瞬感宝app",
                        "瞬感宝APP",
                        "手机后台运行管理与蓝牙权限设置")));

        List<PageSearchResult> results = retriever.searchForContext(
                9L, "派驻董事 高管 管理", "keyword", 5, 0.35d);

        assertThat(results).isEmpty();
    }
}
