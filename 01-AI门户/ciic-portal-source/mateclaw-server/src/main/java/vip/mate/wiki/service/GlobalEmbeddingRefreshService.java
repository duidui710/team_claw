package vip.mate.wiki.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

import java.util.concurrent.atomic.AtomicBoolean;

/** Rebuilds stored vectors after the global embedding model changes. */
@Slf4j
@Service
@RequiredArgsConstructor
public class GlobalEmbeddingRefreshService {

    private final WikiKnowledgeBaseService knowledgeBaseService;
    private final WikiEmbeddingService embeddingService;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Async
    public void refreshAllKnowledgeBases() {
        refreshAll();
    }

    /** Align legacy KB vectors with the current global default after startup. */
    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void refreshAfterStartup() {
        refreshAll();
    }

    private void refreshAll() {
        if (!running.compareAndSet(false, true)) {
            log.info("[WikiEmbedding] Global re-embedding is already running");
            return;
        }
        try {
            knowledgeBaseService.listAll().forEach(kb -> {
                try {
                    int refreshed = embeddingService.embedMissingChunks(kb.getId());
                    log.info("[WikiEmbedding] Global model refresh: kbId={}, refreshed={}", kb.getId(), refreshed);
                } catch (Exception e) {
                    log.warn("[WikiEmbedding] Global model refresh failed for kbId={}: {}", kb.getId(), e.getMessage());
                }
            });
        } finally {
            running.set(false);
        }
    }
}
