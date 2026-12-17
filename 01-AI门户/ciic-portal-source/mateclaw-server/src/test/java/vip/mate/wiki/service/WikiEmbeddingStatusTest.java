package vip.mate.wiki.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import vip.mate.llm.embedding.EmbeddingModelFactory;
import vip.mate.llm.service.ModelConfigService;
import vip.mate.llm.service.ModelProviderService;
import vip.mate.system.repository.SystemSettingMapper;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.model.WikiChunkEntity;
import vip.mate.wiki.repository.WikiChunkMapper;
import vip.mate.wiki.repository.WikiPageMapper;
import vip.mate.wiki.repository.WikiRawMaterialMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Regression coverage for the four vector-readiness states surfaced to the UI.
 * This is the acceptance spec for separating "text pipeline finished"
 * ({@code processingStatus}) from "vectors ready" ({@code embeddingStatus}).
 *
 * <p>States: disabled (no usable model) / none (no chunks) / pending (partial
 * coverage) / ready (full coverage).
 */
class WikiEmbeddingStatusTest {

    static {
        // LambdaQueryWrapper resolves column metadata from MyBatis-Plus's TableInfo
        // cache, which Spring normally populates at startup. In a plain unit test we
        // seed it once so embeddingStatusByRaw can build its lambda query.
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                WikiChunkEntity.class);
    }

    private static final Long KB_ID = 7L;
    private static final Long RAW_A = 100L;
    private static final Long RAW_B = 200L;

    private WikiChunkMapper chunkMapper;
    private WikiEmbeddingService service;

    @BeforeEach
    void setUp() {
        chunkMapper = mock(WikiChunkMapper.class);
        WikiProperties properties = new WikiProperties();
        EmbeddingModelFactory factory = mock(EmbeddingModelFactory.class);
        ModelConfigService modelConfigService = mock(ModelConfigService.class);
        WikiKnowledgeBaseService kbService = mock(WikiKnowledgeBaseService.class);
        SystemSettingMapper systemSettingMapper = mock(SystemSettingMapper.class);
        ModelProviderService modelProviderService = mock(ModelProviderService.class);
        WikiRawMaterialMapper rawMaterialMapper = mock(WikiRawMaterialMapper.class);
        WikiPageMapper pageMapper = mock(WikiPageMapper.class);
        WikiEmbeddingInputBuilder inputBuilder = new WikiEmbeddingInputBuilder();
        service = spy(new WikiEmbeddingService(chunkMapper, pageMapper, rawMaterialMapper, properties, factory,
                modelConfigService, kbService, systemSettingMapper, modelProviderService, inputBuilder));
    }

    private void modelIsResolvable(boolean usable) {
        if (usable) {
            doReturn(new WikiEmbeddingService.Resolved(mock(EmbeddingModel.class), "test-model"))
                    .when(service).resolveForKb(KB_ID);
        } else {
            doReturn(null).when(service).resolveForKb(KB_ID);
        }
    }

    private WikiChunkEntity chunk(Long rawId, boolean embedded) {
        WikiChunkEntity c = new WikiChunkEntity();
        c.setRawId(rawId);
        if (embedded) {
            c.setEmbedding(new byte[]{1, 2, 3});
        }
        return c;
    }

    @Test
    @DisplayName("disabled: no usable embedding model — every raw is flagged disabled")
    void disabled_when_no_usable_model() {
        modelIsResolvable(false);
        // Chunk coverage is irrelevant when no model resolves; the query is not
        // even expected to matter.
        when(chunkMapper.selectList(any())).thenReturn(new ArrayList<>());

        Map<Long, String> statuses = service.embeddingStatusByRaw(KB_ID, List.of(RAW_A, RAW_B));

        assertEquals("disabled", statuses.get(RAW_A));
        assertEquals("disabled", statuses.get(RAW_B));
    }

    @Test
    @DisplayName("none: model usable but the material produced no chunks")
    void none_when_no_chunks() {
        modelIsResolvable(true);
        when(chunkMapper.selectList(any())).thenReturn(new ArrayList<>());

        Map<Long, String> statuses = service.embeddingStatusByRaw(KB_ID, List.of(RAW_A));

        assertEquals("none", statuses.get(RAW_A));
    }

    @Test
    @DisplayName("pending: some chunks still lack an embedding")
    void pending_when_partial_coverage() {
        modelIsResolvable(true);
        List<WikiChunkEntity> chunks = new ArrayList<>();
        chunks.add(chunk(RAW_A, true));
        chunks.add(chunk(RAW_A, false)); // one missing → not ready
        when(chunkMapper.selectList(any())).thenReturn(chunks);

        Map<Long, String> statuses = service.embeddingStatusByRaw(KB_ID, List.of(RAW_A));

        assertEquals("pending", statuses.get(RAW_A));
    }

    @Test
    @DisplayName("ready: every chunk of the material has an embedding")
    void ready_when_full_coverage() {
        modelIsResolvable(true);
        List<WikiChunkEntity> chunks = new ArrayList<>();
        chunks.add(chunk(RAW_A, true));
        chunks.add(chunk(RAW_A, true));
        chunks.add(chunk(RAW_B, true));
        when(chunkMapper.selectList(any())).thenReturn(chunks);

        Map<Long, String> statuses = service.embeddingStatusByRaw(KB_ID, List.of(RAW_A, RAW_B));

        assertEquals("ready", statuses.get(RAW_A));
        assertEquals("ready", statuses.get(RAW_B));
    }

    @Test
    @DisplayName("per-raw isolation: one material ready does not mask another pending")
    void states_are_per_raw() {
        modelIsResolvable(true);
        List<WikiChunkEntity> chunks = new ArrayList<>();
        chunks.add(chunk(RAW_A, true));
        chunks.add(chunk(RAW_B, true));
        chunks.add(chunk(RAW_B, false));
        when(chunkMapper.selectList(any())).thenReturn(chunks);

        Map<Long, String> statuses = service.embeddingStatusByRaw(KB_ID, List.of(RAW_A, RAW_B));

        assertEquals("ready", statuses.get(RAW_A));
        assertEquals("pending", statuses.get(RAW_B));
    }

    @Test
    @DisplayName("empty input returns an empty map without touching the DB")
    void empty_input_is_a_noop() {
        Map<Long, String> statuses = service.embeddingStatusByRaw(KB_ID, List.of());
        assertEquals(0, statuses.size());
    }
}
