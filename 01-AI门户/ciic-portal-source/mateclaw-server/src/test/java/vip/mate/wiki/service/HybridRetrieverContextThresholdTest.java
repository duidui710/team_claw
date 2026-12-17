package vip.mate.wiki.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.dto.PageSearchResult;
import vip.mate.wiki.dto.WikiPageLite;
import vip.mate.wiki.metrics.WikiMetrics;
import vip.mate.wiki.model.WikiPageEntity;
import vip.mate.wiki.repository.WikiPageMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HybridRetrieverContextThresholdTest {

    private WikiPageService pageService;
    private WikiChunkService chunkService;
    private WikiEmbeddingService embeddingService;
    private WikiPageMapper pageMapper;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        pageService = mock(WikiPageService.class);
        chunkService = mock(WikiChunkService.class);
        embeddingService = mock(WikiEmbeddingService.class);
        pageMapper = mock(WikiPageMapper.class);
        WikiMetrics metrics = mock(WikiMetrics.class);
        WikiContentNormalizer normalizer = mock(WikiContentNormalizer.class);
        retriever = new HybridRetriever(
                pageService,
                chunkService,
                embeddingService,
                new WikiProperties(),
                pageMapper,
                metrics,
                normalizer);

        when(embeddingService.isAvailable()).thenReturn(true);
        when(embeddingService.embedQuery(anyLong(), anyString()))
                .thenReturn(new float[]{1f, 0f});
        when(chunkService.listByKbId(anyLong())).thenReturn(List.of());
        when(pageMapper.searchFastIds(anyLong(), anyString(), anyInt())).thenReturn(List.of());
        when(pageMapper.searchContentIds(anyLong(), anyString(), anyList(), anyInt()))
                .thenReturn(List.of());
    }

    @Test
    @DisplayName("Automatic context rejects a weak nearest vector hit while manual search can still show it")
    void weakSemanticHitIsRejectedOnlyForAutomaticContext() {
        stubSemanticPage(1L, 0.20f);

        List<PageSearchResult> manual = retriever.search(9L, "今晚吃什么", "semantic", 5);
        List<PageSearchResult> automatic =
                retriever.searchForContext(9L, "今晚吃什么", "semantic", 5, 0.35d);

        assertThat(manual).extracting(PageSearchResult::slug).containsExactly("company-policy");
        assertThat(automatic).isEmpty();
    }

    @Test
    @DisplayName("Automatic context keeps a semantic hit above the absolute similarity floor")
    void sufficientlyRelevantSemanticHitIsKept() {
        stubSemanticPage(2L, 0.80f);

        List<PageSearchResult> automatic =
                retriever.searchForContext(9L, "公司的请假规定", "semantic", 5, 0.35d);

        assertThat(automatic).extracting(PageSearchResult::slug).containsExactly("company-policy");
    }

    private void stubSemanticPage(Long pageId, float cosine) {
        WikiPageEntity page = new WikiPageEntity();
        page.setId(pageId);
        page.setSlug("company-policy");
        page.setTitle("公司制度");
        page.setEmbedding(WikiEmbeddingService.floatsToBytes(
                new float[]{cosine, (float) Math.sqrt(1 - cosine * cosine)}));
        when(pageService.listByKbId(9L)).thenReturn(List.of(page));
        when(pageMapper.selectBatchLite(eq(List.of(pageId))))
                .thenReturn(List.of(new WikiPageLite(
                        pageId, "company-policy", "公司制度", "请假与考勤规则")));
        when(pageMapper.selectContentById(pageId)).thenReturn("请假与考勤规则");
    }
}
