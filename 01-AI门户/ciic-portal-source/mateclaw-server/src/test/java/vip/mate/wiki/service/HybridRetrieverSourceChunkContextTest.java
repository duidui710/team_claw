package vip.mate.wiki.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.metrics.WikiMetrics;
import vip.mate.wiki.model.WikiChunkEntity;
import vip.mate.wiki.repository.WikiPageMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HybridRetrieverSourceChunkContextTest {

    private WikiChunkService chunkService;
    private WikiEmbeddingService embeddingService;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        chunkService = mock(WikiChunkService.class);
        embeddingService = mock(WikiEmbeddingService.class);
        retriever = new HybridRetriever(
                mock(WikiPageService.class),
                chunkService,
                embeddingService,
                new WikiProperties(),
                mock(WikiPageMapper.class),
                mock(WikiMetrics.class),
                mock(WikiContentNormalizer.class));
    }

    @Test
    @DisplayName("Chinese keyword fallback retrieves source chunks without an embedding provider")
    void chineseKeywordFallbackWorksWithoutEmbedding() {
        when(embeddingService.isAvailable()).thenReturn(false);
        when(chunkService.listByKbId(9L)).thenReturn(List.of(chunk(
                1L,
                "第一条 为加强金融企业管理，金融企业财务负责人委派办法"
                        + "由国务院财政部门负责制定并组织实施。",
                null,
                "policy-hash",
                0,
                100)));

        List<HybridRetriever.ContextChunkHit> hits = retriever.searchChunksForContext(
                9L, "金融企业财务负责人委派办法由谁制定？", 5, 0.35d);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).snippet()).contains("国务院财政部门负责制定");
        assertThat(hits.get(0).matchedBy()).containsExactly("keyword");
    }

    @Test
    @DisplayName("Weak semantic nearest-neighbour chunks are rejected by the absolute floor")
    void weakSemanticChunkIsRejected() {
        when(embeddingService.isAvailable()).thenReturn(true);
        when(embeddingService.embedQuery(anyLong(), anyString()))
                .thenReturn(new float[]{1f, 0f});
        when(chunkService.listByKbId(9L)).thenReturn(List.of(chunk(
                2L,
                "完全无关的设备维护记录",
                vectorWithCosine(0.20f),
                "weak-hash",
                0,
                100)));

        assertThat(retriever.searchChunksForContext(
                9L, "今晚吃什么", 5, 0.35d)).isEmpty();
    }

    @Test
    @DisplayName("Semantic source retrieval works without any generated Wiki page")
    void semanticChunkDoesNotRequireWikiPage() {
        when(embeddingService.isAvailable()).thenReturn(true);
        when(embeddingService.embedQuery(anyLong(), anyString()))
                .thenReturn(new float[]{1f, 0f});
        when(chunkService.listByKbId(9L)).thenReturn(List.of(chunk(
                3L,
                "全谷物保留了完整的谷皮、胚乳与胚芽。",
                vectorWithCosine(0.82f),
                "grain-hash",
                0,
                100)));

        List<HybridRetriever.ContextChunkHit> hits = retriever.searchChunksForContext(
                9L, "膳食结构建议", 5, 0.35d);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).matchedBy()).contains("semantic");
        assertThat(hits.get(0).snippet()).contains("谷皮、胚乳与胚芽");
    }

    @Test
    @DisplayName("Duplicate chunk hashes are injected only once")
    void duplicateContentHashesAreDeduplicated() {
        when(embeddingService.isAvailable()).thenReturn(false);
        WikiChunkEntity first = chunk(
                4L, "轻断食方案要求每周两天控制能量摄入。", null, "same-hash", 0, 100);
        WikiChunkEntity duplicate = chunk(
                5L, "轻断食方案要求每周两天控制能量摄入。", null, "same-hash", 101, 201);
        when(chunkService.listByKbId(9L)).thenReturn(List.of(first, duplicate));

        assertThat(retriever.searchChunksForContext(
                9L, "轻断食方案是什么", 5, 0.35d)).hasSize(1);
    }

    private static WikiChunkEntity chunk(
            Long id,
            String content,
            byte[] embedding,
            String hash,
            int start,
            int end) {
        WikiChunkEntity chunk = new WikiChunkEntity();
        chunk.setId(id);
        chunk.setKbId(9L);
        chunk.setRawId(99L);
        chunk.setOrdinal(id.intValue());
        chunk.setContent(content);
        chunk.setEmbedding(embedding);
        chunk.setContentHash(hash);
        chunk.setStartOffset(start);
        chunk.setEndOffset(end);
        return chunk;
    }

    private static byte[] vectorWithCosine(float cosine) {
        return WikiEmbeddingService.floatsToBytes(
                new float[]{cosine, (float) Math.sqrt(1 - cosine * cosine)});
    }
}
