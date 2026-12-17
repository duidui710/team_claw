package vip.mate.wiki.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import vip.mate.agent.AgentGraphBuilder;
import vip.mate.llm.service.ModelConfigService;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.model.WikiKnowledgeBaseEntity;
import vip.mate.wiki.model.WikiRawMaterialEntity;
import vip.mate.wiki.sse.WikiProgressBus;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * RFC-051 PR-1b: lazy ingest short-circuits the heavy pipeline.
 * <p>
 * These tests pin the lazy branch's contract so later PRs (1c preprocessor,
 * structured output, etc.) can't accidentally re-enable LLM calls for a
 * lazy-configured KB.
 */
class WikiProcessingServiceLazyTest {

    private WikiKnowledgeBaseService kbService;
    private WikiRawMaterialService rawService;
    private WikiPageService pageService;
    private WikiChunkService chunkService;
    private WikiEmbeddingService embeddingService;
    private WikiProperties properties;
    private ModelConfigService modelConfigService;
    private AgentGraphBuilder agentGraphBuilder;
    private WikiProgressBus progressBus;
    private WikiCitationService citationService;

    private WikiProcessingService service;

    private static final Long KB_ID = 42L;
    private static final Long RAW_ID = 4479907L;

    @BeforeEach
    void setUp() {
        kbService = mock(WikiKnowledgeBaseService.class);
        rawService = mock(WikiRawMaterialService.class);
        pageService = mock(WikiPageService.class);
        chunkService = mock(WikiChunkService.class);
        embeddingService = mock(WikiEmbeddingService.class);
        properties = new WikiProperties();
        modelConfigService = mock(ModelConfigService.class);
        agentGraphBuilder = mock(AgentGraphBuilder.class);
        progressBus = mock(WikiProgressBus.class);
        citationService = mock(WikiCitationService.class);

        ObjectMapper om = new ObjectMapper();
        service = new WikiProcessingService(
                kbService, rawService, pageService, chunkService, embeddingService,
                new WikiLinkService(om),
                properties, modelConfigService, agentGraphBuilder, om,
                progressBus, citationService,
                mock(org.springframework.context.ApplicationEventPublisher.class),
                mock(WikiEntityExtractionService.class));
    }

    private WikiRawMaterialEntity raw() {
        WikiRawMaterialEntity r = new WikiRawMaterialEntity();
        r.setId(RAW_ID);
        r.setKbId(KB_ID);
        r.setContentHash("abc123");
        r.setProcessingStatus("pending");
        return r;
    }

    private ChatModel extractionModel(String text) {
        WikiRawMaterialEntity material = raw();
        material.setTitle("test.docx");
        material.setIngestMode("wiki");
        properties.setUseDocumentAnalysis(false);
        properties.setMaxChunkSize(30000);
        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(material);
        when(rawService.getTextContent(material)).thenReturn(text);
        when(kbService.getById(KB_ID)).thenReturn(kb("wiki"));
        ChatModel model = mock(ChatModel.class);
        when(agentGraphBuilder.buildRuntimeChatModel(any(), any())).thenReturn(model);
        return model;
    }

    @Test
    void badRequestStopsBeforeQueuedChunksAndPreservesOffsets() {
        ChatModel model = extractionModel("a".repeat(24000));
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException("wrapped",
                new org.springframework.ai.retry.NonTransientAiException("400 - Bad Request")));
        service.processRawMaterial(RAW_ID);
        verify(model).call(any(Prompt.class));
        verify(rawService).updateProcessingStatus(eq(RAW_ID), eq("failed"), eq("BAD_REQUEST"), anyString());
        verify(rawService).updateProgress(RAW_ID, "route", 0, 3);
        verify(chunkService).persistChunks(eq(KB_ID), eq(RAW_ID),
                argThat(parts -> parts.stream().map(String::length).toList().equals(List.of(12000, 12000, 1000))),
                argThat(offsets -> java.util.Arrays.deepEquals(offsets.toArray(),
                        new int[][]{{0,12000}, {11500,23500}, {23000,24000}})));
        verifyNoInteractions(embeddingService);
    }

    @Test
    void consecutiveGatewayTimeoutsStopThisMaterialOnly() {
        ChatModel model = extractionModel("a".repeat(60000));
        when(model.call(any(Prompt.class))).thenThrow(new org.springframework.ai.retry.TransientAiException("504 - Gateway Timeout"));
        service.processRawMaterial(RAW_ID);
        verify(model, times(2)).call(any(Prompt.class));
        verify(rawService).updateProcessingStatus(eq(RAW_ID), eq("failed"), eq("TIMEOUT"), anyString());
        verify(kbService).updateStatus(KB_ID, "active");
    }

    @Test
    void timeoutCanRecoverAndBadRequestIsNotRetried() {
        ChatModel model = extractionModel("one chunk");
        when(model.call(any(Prompt.class))).thenThrow(new RuntimeException(new java.net.SocketTimeoutException()),
                new RuntimeException("HTTP 400 Bad Request"));
        service.processRawMaterial(RAW_ID);
        verify(model, times(2)).call(any(Prompt.class));
        verify(rawService).updateProcessingStatus(eq(RAW_ID), eq("failed"), eq("BAD_REQUEST"), anyString());
        assertNull(WikiProcessingService.requestFailure(new RuntimeException("429 - 400 tokens, id=504")));
        assertNull(WikiProcessingService.requestFailure(new RuntimeException("4000 tokens")));
    }

    private WikiKnowledgeBaseEntity kb(String ingestMode) {
        WikiKnowledgeBaseEntity k = new WikiKnowledgeBaseEntity();
        k.setId(KB_ID);
        if (ingestMode != null) {
            k.setConfigContent("{\"ingestMode\":\"" + ingestMode + "\"}");
        }
        return k;
    }

    private WikiKnowledgeBaseEntity markdownKbWithFrontmatter(String ingestMode) {
        WikiKnowledgeBaseEntity k = new WikiKnowledgeBaseEntity();
        k.setId(KB_ID);
        k.setConfigContent("""
                ---
                ingestMode: %s
                ---
                # Wiki Processing Rules

                Keep pages concise.
                """.formatted(ingestMode));
        return k;
    }

    @Test
    @DisplayName("lazy mode: skips LLM pipeline, persists chunks, marks completed with 0 pages")
    void lazyMode_noLlmCalls() throws InterruptedException {
        WikiRawMaterialEntity rawEntity = raw();
        WikiKnowledgeBaseEntity kbEntity = kb("lazy");

        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(rawEntity);
        when(rawService.getTextContent(rawEntity)).thenReturn("Some document text for lazy ingest. ".repeat(20));
        when(kbService.getById(KB_ID)).thenReturn(kbEntity);
        when(pageService.countByKbId(KB_ID)).thenReturn(0);

        // Latch so we can deterministically wait for the async embedding submission.
        CountDownLatch embedCalled = new CountDownLatch(1);
        when(embeddingService.embedMissingChunks(KB_ID)).thenAnswer(inv -> {
            embedCalled.countDown();
            return 0;
        });

        service.processRawMaterial(RAW_ID);

        // Chunk persistence happened via the legacy (no-metadata) overload.
        verify(chunkService, times(1)).persistChunks(eq(KB_ID), eq(RAW_ID), anyList(), anyList());
        // No LLM-backed APIs touched.
        verify(pageService, never()).deleteExclusiveBySourceRawId(anyLong(), anyLong());

        // Async embedding fired.
        assertTrue(embedCalled.await(5, TimeUnit.SECONDS), "embedMissingChunks should have been invoked");

        // Raw marked completed with lastProcessedHash recorded.
        verify(rawService).updateProcessingStatus(eq(RAW_ID), eq("completed"), eq(null));
        verify(rawService).setLastProcessedHash(eq(RAW_ID), eq("abc123"));

        // Terminal progress = done.
        ArgumentCaptor<String> phaseCaptor = ArgumentCaptor.forClass(String.class);
        verify(rawService, atLeastOnce()).updateProgress(eq(RAW_ID), phaseCaptor.capture(), anyInt(), anyInt());
        assertTrue(phaseCaptor.getAllValues().contains("done"),
                "progress phase must eventually be 'done'. Got: " + phaseCaptor.getAllValues());

        // RAW_COMPLETED broadcast with totalPages=0.
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(progressBus).broadcast(eq(KB_ID), eq(WikiProgressBus.EVENT_RAW_COMPLETED), payloadCaptor.capture());
        Map<String, Object> payload = payloadCaptor.getValue();
        assertEquals("completed", payload.get("status"));
        assertEquals(0, payload.get("totalPages"));

        // KB back to active.
        verify(kbService).updateStatus(KB_ID, "active");
    }

    @Test
    @DisplayName("standard material overrides eager KB: chunks and embeds without generating Wiki pages")
    void standardMaterial_noWikiGeneration() throws InterruptedException {
        WikiRawMaterialEntity rawEntity = raw();
        rawEntity.setIngestMode("standard");
        WikiKnowledgeBaseEntity kbEntity = kb("eager");

        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(rawEntity);
        when(rawService.getTextContent(rawEntity))
                .thenReturn("Standard source document text. ".repeat(20));
        when(kbService.getById(KB_ID)).thenReturn(kbEntity);
        when(pageService.countByKbId(KB_ID)).thenReturn(0);

        CountDownLatch embedCalled = new CountDownLatch(1);
        when(embeddingService.embedMissingChunks(KB_ID)).thenAnswer(inv -> {
            embedCalled.countDown();
            return 0;
        });

        service.processRawMaterial(RAW_ID);

        verify(pageService).deleteExclusiveBySourceRawId(KB_ID, RAW_ID);
        verify(chunkService).persistChunks(eq(KB_ID), eq(RAW_ID), anyList(), anyList());
        verifyNoInteractions(agentGraphBuilder);
        assertTrue(embedCalled.await(5, TimeUnit.SECONDS));
        verify(rawService).updateProcessingStatus(RAW_ID, "completed", null);
    }

    @Test
    @DisplayName("lazy mode from markdown frontmatter: skips LLM pipeline")
    void markdownFrontmatterLazyMode_noLlmCalls() throws InterruptedException {
        WikiRawMaterialEntity rawEntity = raw();
        WikiKnowledgeBaseEntity kbEntity = markdownKbWithFrontmatter("lazy");

        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(rawEntity);
        when(rawService.getTextContent(rawEntity)).thenReturn("Some document text for lazy ingest. ".repeat(20));
        when(kbService.getById(KB_ID)).thenReturn(kbEntity);
        when(pageService.countByKbId(KB_ID)).thenReturn(0);

        CountDownLatch embedCalled = new CountDownLatch(1);
        when(embeddingService.embedMissingChunks(KB_ID)).thenAnswer(inv -> {
            embedCalled.countDown();
            return 0;
        });

        service.processRawMaterial(RAW_ID);

        verify(chunkService, times(1)).persistChunks(eq(KB_ID), eq(RAW_ID), anyList(), anyList());
        verify(pageService, never()).deleteExclusiveBySourceRawId(anyLong(), anyLong());
        assertTrue(embedCalled.await(5, TimeUnit.SECONDS), "embedMissingChunks should have been invoked");
        verify(progressBus).broadcast(eq(KB_ID),
                eq(WikiProgressBus.EVENT_RAW_STARTED),
                argThat((Map<String, Object> m) -> "lazy".equals(m.get("phase"))));
    }

    @Test
    @DisplayName("lazy mode with blank text: marks failed, no chunks persisted")
    void lazyMode_blankText_failsCleanly() {
        WikiRawMaterialEntity rawEntity = raw();
        WikiKnowledgeBaseEntity kbEntity = kb("lazy");

        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(rawEntity);
        when(rawService.getTextContent(rawEntity)).thenReturn("");
        when(kbService.getById(KB_ID)).thenReturn(kbEntity);

        service.processRawMaterial(RAW_ID);

        verify(chunkService, never()).persistChunks(anyLong(), anyLong(), anyList(), anyList());
        verify(rawService).updateProcessingStatus(eq(RAW_ID), eq("failed"), eq("NO_CONTENT"), eq("No text content available"));
        // RAW_FAILED now carries the structured errorCode alongside the message.
        verify(progressBus).broadcast(eq(KB_ID), eq(WikiProgressBus.EVENT_RAW_FAILED),
                argThat((Map<String, Object> m) -> "NO_CONTENT".equals(m.get("errorCode"))));
    }

    @Test
    @DisplayName("lazy mode: aborts cleanly when raw is deleted between extract and persist")
    void lazyMode_rawDeletedDuringExtraction() {
        WikiRawMaterialEntity rawEntity = raw();
        WikiKnowledgeBaseEntity kbEntity = kb("lazy");

        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        // First call (top-of-method): row still there.
        // Second call (post-extract abort check inside processLazyIngest): row gone (user deleted).
        when(rawService.getById(RAW_ID)).thenReturn(rawEntity, (WikiRawMaterialEntity) null);
        when(rawService.getTextContent(rawEntity)).thenReturn("Some text.");
        when(kbService.getById(KB_ID)).thenReturn(kbEntity);

        service.processRawMaterial(RAW_ID);

        // Critical: the LLM-touching boundaries (chunk persist + embed schedule) never ran.
        verify(chunkService, never()).persistChunks(anyLong(), anyLong(), anyList(), anyList());
        verify(embeddingService, never()).embedMissingChunks(anyLong());
        // KB returned to active so it doesn't sit in "processing" forever.
        verify(kbService).updateStatus(KB_ID, "active");
    }

    @Test
    @DisplayName("ingestMode=null: falls through to eager branch (heavy pipeline entered)")
    void nullMode_doesNotShortCircuit() {
        WikiRawMaterialEntity rawEntity = raw();
        // No configContent means ingestMode is null → must NOT take lazy branch.
        WikiKnowledgeBaseEntity kbEntity = kb(null);

        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(rawEntity);
        when(kbService.getById(KB_ID)).thenReturn(kbEntity);
        // Force eager to bail fast without real LLM calls.
        when(rawService.getTextContent(rawEntity)).thenReturn(null);

        service.processRawMaterial(RAW_ID);

        // Eager's blank-text path does NOT hit setLastProcessedHash. Lazy path would either
        // succeed or call the failed broadcast with different payload — so the key tell for
        // "did we enter the lazy helper?" is the RAW_STARTED phase=lazy broadcast. Verify it
        // was NOT called, which proves we fell through to the eager branch.
        verify(progressBus, never()).broadcast(eq(KB_ID),
                eq(WikiProgressBus.EVENT_RAW_STARTED),
                argThat((Map<String, Object> m) -> "lazy".equals(m.get("phase"))));
    }

    @Test
    void failedStandardPreparationDoesNotDeletePublishedPages() {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:standard-preservation;DB_CLOSE_DELAY=-1", "sa", "");
        var publication = new WikiIngestPublication(new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds)));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "ingestPublication", publication);
        WikiRawMaterialEntity material = raw();
        material.setIngestMode("standard");
        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(material);
        when(kbService.getById(KB_ID)).thenReturn(kb("eager"));
        when(rawService.getTextContent(material)).thenThrow(new IllegalStateException("simulated extraction failure"));
        service.processRawMaterial(RAW_ID);
        verify(pageService, never()).deleteExclusiveBySourceRawId(anyLong(), anyLong());
        verifyNoInteractions(chunkService, embeddingService);
        verify(rawService).updateProcessingStatus(eq(RAW_ID), eq("failed"), any(), eq("simulated extraction failure"));
        assertFalse(publication.stage(RAW_ID, () -> fail("failed batch must have been discarded")));
    }

    @Test
    void standardPublishFailureRollsBackAndReportsFailure() {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:standard-publish-failure;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE IF NOT EXISTS old_pages(id INT PRIMARY KEY)");
        jdbc.update("MERGE INTO old_pages KEY(id) VALUES(1)");
        var publication = new WikiIngestPublication(new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds)));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "ingestPublication", publication);
        WikiRawMaterialEntity material = raw();
        material.setIngestMode("standard");
        when(rawService.claimForProcessing(RAW_ID)).thenReturn(true);
        when(rawService.getById(RAW_ID)).thenReturn(material);
        when(kbService.getById(KB_ID)).thenReturn(kb("eager"));
        when(rawService.getTextContent(material)).thenReturn("Some usable document text.");
        when(pageService.deleteExclusiveBySourceRawId(KB_ID, RAW_ID)).thenAnswer(call -> jdbc.update("DELETE FROM old_pages"));
        when(chunkService.persistChunks(eq(KB_ID), eq(RAW_ID), anyList(), anyList()))
                .thenThrow(new IllegalStateException("simulated chunk publication failure"));
        service.processRawMaterial(RAW_ID);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM old_pages", Integer.class));
        verify(rawService, never()).updateProcessingStatus(RAW_ID, "completed", null);
        verifyNoInteractions(embeddingService);
    }

    // --- typed Mockito helpers for List<T> args (keeps generic-arg verify calls clean) ---
    @SuppressWarnings("unchecked")
    private static <T> List<T> anyList() {
        return any(List.class);
    }
    private static int anyInt() {
        return org.mockito.ArgumentMatchers.anyInt();
    }
}
