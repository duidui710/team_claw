package vip.mate.wiki.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.dto.ImageRef;
import vip.mate.wiki.dto.PageSearchResult;
import vip.mate.wiki.dto.RelatedPageResult;
import vip.mate.wiki.dto.WikiPageLite;
import vip.mate.wiki.metrics.WikiMetrics;
import vip.mate.wiki.model.WikiChunkEntity;
import vip.mate.wiki.model.WikiPageEntity;
import vip.mate.wiki.model.WikiRawMaterialEntity;
import vip.mate.wiki.repository.WikiPageMapper;
import vip.mate.wiki.retrieval.SnippetExtractor;

import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

/**
 * RFC-011 + RFC-032: Hybrid retrieval service.
 * <p>
 * Three search modes: keyword (DB LIKE), semantic (chunk vectors),
 * hybrid (RRF fusion). RFC-032 adds: N+1 fix, two-phase keyword search,
 * relation boost, snippet extraction, and PageSearchResult DTO.
 */
@Slf4j
@Service
public class HybridRetriever {

    private final WikiPageService pageService;
    private final WikiChunkService chunkService;
    private final WikiEmbeddingService embeddingService;
    private final WikiProperties properties;
    private final WikiPageMapper pageMapper;
    private final WikiMetrics metrics;
    private final WikiContentNormalizer contentNormalizer;

    @Autowired(required = false)
    private WikiRelationService relationService;

    @Autowired(required = false)
    private WikiRawMaterialService rawMaterialService;

    private static final double RELATION_BOOST = 0.15;

    /** Cap how many image references one search hit carries — large pages can have
     *  dozens; we only need a couple of thumbnails for the result panel. */
    private static final int MAX_IMAGE_REFS_PER_HIT = 3;

    public HybridRetriever(WikiPageService pageService,
                            WikiChunkService chunkService,
                            WikiEmbeddingService embeddingService,
                            WikiProperties properties,
                            WikiPageMapper pageMapper,
                            WikiMetrics metrics,
                            WikiContentNormalizer contentNormalizer) {
        this.pageService = pageService;
        this.chunkService = chunkService;
        this.embeddingService = embeddingService;
        this.properties = properties;
        this.pageMapper = pageMapper;
        this.metrics = metrics;
        this.contentNormalizer = contentNormalizer;
    }

    public enum Mode { KEYWORD, SEMANTIC, HYBRID }

    /**
     * Legacy page hit record (kept for backward compatibility).
     */
    public record PageHit(Long pageId, String slug, String title, String summary, double score) {}

    /**
     * Chunk-level search result (semantic search).
     * <p>
     * RFC-051 PR-1c: {@code pageNumber} and {@code headerBreadcrumb} are
     * populated when the chunk has those columns set (lazy ingest with
     * preprocessor on, or backfilled chunks). Both are nullable.
     */
    public record ChunkHit(Long chunkId, Long rawId, String snippet, float score,
                            Integer pageNumber, String headerBreadcrumb) {

        /** Backwards-compatible factory for callers that don't yet pass metadata. */
        public ChunkHit(Long chunkId, Long rawId, String snippet, float score) {
            this(chunkId, rawId, snippet, score, null, null);
        }
    }

    /**
     * Source-first result used by automatic conversation context. Unlike
     * {@link PageSearchResult}, this carries text from the parsed source chunk
     * itself, so lazy-ingested knowledge bases and details omitted by generated
     * Wiki pages remain answerable.
     */
    public record ContextChunkHit(
            Long chunkId,
            Long rawId,
            String rawTitle,
            String snippet,
            double score,
            List<String> matchedBy,
            Integer ordinal,
            Integer pageNumber,
            String headerBreadcrumb,
            String sourceSection) {}

    /**
     * RFC-032: Enhanced search returning PageSearchResult with snippet and matchedBy metadata.
     */
    public List<PageSearchResult> search(Long kbId, String query, String modeStr, int topK) {
        return searchInternal(kbId, query, modeStr, topK, null, null, null);
    }

    /**
     * Automatic-chat variant with an absolute semantic relevance floor.
     *
     * <p>The threshold is applied to raw cosine similarity before RRF fusion,
     * because fused scores and keyword ranks use different scales. Keeping
     * this separate from {@link #search(Long, String, String, int)} means a
     * user performing a manual Wiki search can still inspect weak matches.</p>
     */
    public List<PageSearchResult> searchForContext(
            Long kbId, String query, String modeStr, int topK) {
        double semanticFloor = properties == null
                ? 0.35d
                : Math.max(0d, properties.getRelevantContextMinSemanticScore());
        return searchForContext(kbId, query, modeStr, topK, semanticFloor);
    }

    public List<PageSearchResult> searchForContext(
            Long kbId, String query, String modeStr, int topK, double minSemanticScore) {
        double keywordFloor = properties == null
                ? 0.35d
                : Math.max(0d, properties.getRelevantContextMinKeywordScore());
        return searchInternal(
                kbId,
                query,
                modeStr,
                topK,
                Math.max(0d, minSemanticScore),
                keywordFloor,
                null);
    }

    /**
     * Context search using a query vector already computed for the workspace
     * retrieval pass. The vector must come from the model resolved for this KB.
     */
    public List<PageSearchResult> searchForContext(
            Long kbId,
            String query,
            String modeStr,
            int topK,
            double minSemanticScore,
            float[] queryVector) {
        double keywordFloor = properties == null
                ? 0.35d
                : Math.max(0d, properties.getRelevantContextMinKeywordScore());
        return searchInternal(
                kbId,
                query,
                modeStr,
                topK,
                Math.max(0d, minSemanticScore),
                keywordFloor,
                queryVector);
    }

    private List<PageSearchResult> searchInternal(
            Long kbId,
            String query,
            String modeStr,
            int topK,
            Double minSemanticScore,
            Double minKeywordScore,
            float[] precomputedQueryVector) {
        Mode mode = parseMode(modeStr);

        long startNanos = System.nanoTime();

        List<RankedItem> semantic = List.of();
        List<RankedItem> keyword = List.of();

        if (mode != Mode.KEYWORD && embeddingService.isAvailable()) {
            semantic = semanticSearch(
                    kbId, query, topK * 3, minSemanticScore, precomputedQueryVector);
        }
        if (mode != Mode.SEMANTIC) {
            keyword = keywordSearch(kbId, query, topK * 3, minKeywordScore);
        }

        if (mode == Mode.SEMANTIC && semantic.isEmpty()) {
            keyword = keywordSearch(kbId, query, topK * 3, minKeywordScore);
        }

        List<RankedItem> fused;
        if (mode == Mode.KEYWORD || semantic.isEmpty()) {
            fused = keyword;
        } else if (mode == Mode.SEMANTIC) {
            fused = semantic;
        } else {
            fused = rrfFuse(semantic, keyword, 60);
        }

        // Relation expansion is useful for an exploratory/manual Wiki search,
        // but it must not introduce pages that did not themselves pass the
        // absolute relevance floors used by automatic chat.
        if (minSemanticScore == null && minKeywordScore == null) {
            fused = applyRelationBoost(fused, kbId, topK);
        }

        // Batch-fetch page info (N+1 fix)
        List<Long> topIds = fused.stream().limit(topK).map(ri -> ri.pageId).toList();
        if (topIds.isEmpty()) {
            metrics.recordRetrieval(mode.name().toLowerCase(),
                    Duration.ofNanos(System.nanoTime() - startNanos), 0);
            return List.of();
        }

        Map<Long, WikiPageLite> liteMap = pageMapper.selectBatchLite(topIds)
            .stream().collect(Collectors.toMap(WikiPageLite::id, p -> p));

        // Build result with snippets
        List<PageSearchResult> results = new ArrayList<>();
        for (RankedItem ri : fused.stream().limit(topK).toList()) {
            WikiPageLite lite = liteMap.get(ri.pageId);
            if (lite == null) continue;
            // RFC-051 PR-2: hide system pages (overview / log) from search results.
            if (lite.isSystem()) continue;

            String snippet = null;
            List<ImageRef> imageRefs = List.of();
            if (!ri.matchedBy.contains("relation_boost")) {
                String content = pageMapper.selectContentById(ri.pageId);
                if (content != null) {
                    snippet = SnippetExtractor.extract(content, query);
                    // Surface up to N image references inline with the hit so the UI
                    // can render thumbnails without re-fetching the page body.
                    List<ImageRef> all = contentNormalizer.extractImageRefs(content);
                    imageRefs = all.size() > MAX_IMAGE_REFS_PER_HIT
                            ? all.subList(0, MAX_IMAGE_REFS_PER_HIT)
                            : all;
                }
            }

            String reason = buildReason(lite, ri.matchedBy, query);
            // RFC-051 §9.4: when the entry came from relation boost, override / append
            // the reason with the seed slug + dominant signals so callers can explain
            // why an out-of-search-corpus page surfaced.
            if (ri.relationReason() != null && !ri.relationReason().isBlank()) {
                reason = (reason == null || reason.isBlank())
                        ? ri.relationReason()
                        : reason + " · " + ri.relationReason();
            }
            results.add(new PageSearchResult(
                lite.slug(), lite.title(), lite.summary(),
                snippet != null ? snippet : lite.summary(),
                ri.matchedBy, reason, ri.score, imageRefs));
        }
        metrics.recordRetrieval(mode.name().toLowerCase(),
                Duration.ofNanos(System.nanoTime() - startNanos), results.size());
        return results;
    }

    /**
     * Legacy searchPages — returns PageHit for backward compatibility.
     */
    public List<PageHit> searchPages(Long kbId, String query, String modeStr, int topK) {
        return search(kbId, query, modeStr, topK).stream()
            .map(r -> new PageHit(null, r.slug(), r.title(), r.summary(), r.score()))
            .toList();
    }

    /**
     * Chunk-level semantic search.
     */
    public List<ChunkHit> searchChunks(Long kbId, String query, int topK) {
        if (!embeddingService.isAvailable()) return List.of();

        float[] queryVec = embeddingService.embedQuery(kbId, query);
        if (queryVec == null) return List.of();

        List<WikiChunkEntity> allChunks = chunkService.listByKbId(kbId);

        return allChunks.stream()
                .filter(c -> c.getEmbedding() != null)
                .map(c -> {
                    float[] chunkVec = WikiEmbeddingService.bytesToFloats(c.getEmbedding());
                    float score = WikiEmbeddingService.cosine(queryVec, chunkVec);
                    String snippet = c.getContent().length() > 300
                            ? c.getContent().substring(0, 300) + "..."
                            : c.getContent();
                    return new ChunkHit(c.getId(), c.getRawId(), snippet, score,
                            c.getPageNumber(), c.getHeaderBreadcrumb());
                })
                .sorted(Comparator.comparingDouble(ChunkHit::score).reversed())
                .limit(topK)
                .toList();
    }

    /**
     * Retrieve answer-bearing source excerpts for automatic chat context.
     *
     * <p>Semantic cosine remains the primary signal when embeddings exist.
     * A conservative lexical signal is fused in and also acts as the fallback
     * when the embedding provider is unavailable. Results are de-duplicated by
     * content hash and heavily-overlapping source offsets, and no more than
     * three chunks from one raw material may dominate a result set.</p>
     */
    public List<ContextChunkHit> searchChunksForContext(
            Long kbId, String query, int topK, double minSemanticScore) {
        return searchChunksForContext(kbId, query, topK, minSemanticScore, null, null);
    }

    /**
     * Source-chunk context search with a reusable query vector and optional raw
     * material allow-list. The allow-list lets mixed knowledge bases retrieve
     * standard materials directly while Wiki-mode materials stay page-first.
     */
    public List<ContextChunkHit> searchChunksForContext(
            Long kbId,
            String query,
            int topK,
            double minSemanticScore,
            float[] precomputedQueryVector,
            Set<Long> allowedRawIds) {
        if (kbId == null || query == null || query.isBlank() || topK <= 0) {
            return List.of();
        }

        List<WikiChunkEntity> chunks = chunkService.listByKbId(kbId);
        if (chunks == null || chunks.isEmpty()) {
            return List.of();
        }
        if (allowedRawIds != null) {
            chunks = chunks.stream()
                    .filter(chunk -> chunk.getRawId() != null
                            && allowedRawIds.contains(chunk.getRawId()))
                    .toList();
        }
        if (chunks.isEmpty()) {
            return List.of();
        }

        float[] queryVector = precomputedQueryVector;
        if (queryVector == null && embeddingService.isAvailable()) {
            try {
                queryVector = embeddingService.embedQuery(kbId, query);
            } catch (Exception e) {
                // Keyword fallback must remain available during a provider
                // outage instead of making ordinary knowledge chat fail.
                log.warn("[HybridRetriever] Chunk query embedding failed for kb={}: {}",
                        kbId, e.getMessage());
            }
        }

        List<String> lexicalTerms = chunkKeywordTerms(query);
        double semanticFloor = Math.max(0d, minSemanticScore);
        double keywordFloor = properties == null
                ? 0.35d
                : Math.max(0d, properties.getRelevantContextMinKeywordScore());
        int excerptChars = properties == null
                ? 1800
                : Math.max(300, properties.getRelevantContextChunkMaxChars());

        Map<Long, String> rawTitles = loadRawTitles(kbId);
        List<ChunkCandidate> candidates = new ArrayList<>();
        for (WikiChunkEntity chunk : chunks) {
            String content = chunk.getContent();
            if (content == null || content.isBlank()) continue;

            Double semanticScore = null;
            if (queryVector != null && chunk.getEmbedding() != null) {
                try {
                    float[] chunkVector = WikiEmbeddingService.bytesToFloats(chunk.getEmbedding());
                    semanticScore = (double) WikiEmbeddingService.cosine(queryVector, chunkVector);
                } catch (Exception e) {
                    log.debug("[HybridRetriever] Invalid embedding for chunk {}: {}",
                            chunk.getId(), e.getMessage());
                }
            }

            LexicalMatch lexical = lexicalMatch(content, lexicalTerms);
            boolean semanticMatch = semanticScore != null && semanticScore >= semanticFloor;
            boolean keywordMatch = lexical.score() >= keywordFloor
                    && (lexical.longestMatch() >= 3 || lexical.matchCount() >= 2);
            if (!semanticMatch && !keywordMatch) continue;

            List<String> matchedBy = new ArrayList<>(2);
            double score = 0d;
            if (semanticMatch) {
                matchedBy.add("semantic");
                score = semanticScore;
            }
            if (keywordMatch) {
                matchedBy.add("keyword");
                // Put lexical-only hits on a cosine-like scale while keeping a
                // strong semantic hit authoritative.
                double lexicalRankScore = 0.35d + 0.45d * lexical.score();
                score = semanticMatch
                        ? Math.min(1d, score + 0.05d * lexical.score())
                        : lexicalRankScore;
            }

            String snippet = sourceExcerpt(content, lexical.bestIndex(), excerptChars);
            candidates.add(new ChunkCandidate(
                    chunk,
                    rawTitles.get(chunk.getRawId()),
                    snippet,
                    score,
                    List.copyOf(matchedBy)));
        }

        candidates.sort(Comparator.comparingDouble(ChunkCandidate::score).reversed());
        List<ChunkCandidate> selected = deduplicateChunkCandidates(candidates, topK);
        return selected.stream()
                .map(candidate -> {
                    WikiChunkEntity chunk = candidate.chunk();
                    String title = candidate.rawTitle();
                    if (title == null || title.isBlank()) {
                        title = chunk.getRawId() == null
                                ? "Unknown source"
                                : "Source #" + chunk.getRawId();
                    }
                    return new ContextChunkHit(
                            chunk.getId(),
                            chunk.getRawId(),
                            title,
                            candidate.snippet(),
                            candidate.score(),
                            candidate.matchedBy(),
                            chunk.getOrdinal(),
                            chunk.getPageNumber(),
                            chunk.getHeaderBreadcrumb(),
                            chunk.getSourceSection());
                })
                .toList();
    }

    /**
     * Source-first retrieval with the configured automatic-chat thresholds.
     * Tool callers use this overload so they cannot accidentally bypass the
     * same relevance policy used by prompt injection.
     */
    public List<ContextChunkHit> searchChunksForContext(
            Long kbId, String query, int topK) {
        double semanticFloor = properties == null
                ? 0.35d
                : Math.max(0d, properties.getRelevantContextMinSemanticScore());
        return searchChunksForContext(kbId, query, topK, semanticFloor);
    }

    // ==================== Internal methods ====================

    private Map<Long, String> loadRawTitles(Long kbId) {
        if (rawMaterialService == null) return Map.of();
        try {
            return rawMaterialService.listByKbId(kbId).stream()
                    .filter(raw -> raw.getId() != null)
                    .collect(Collectors.toMap(
                            WikiRawMaterialEntity::getId,
                            raw -> raw.getTitle() == null ? "" : raw.getTitle(),
                            (left, right) -> left));
        } catch (Exception e) {
            log.debug("[HybridRetriever] Failed to preload raw titles for kb={}: {}",
                    kbId, e.getMessage());
            return Map.of();
        }
    }

    private static List<ChunkCandidate> deduplicateChunkCandidates(
            List<ChunkCandidate> candidates, int topK) {
        List<ChunkCandidate> selected = new ArrayList<>();
        Set<String> hashes = new HashSet<>();
        Map<Long, Integer> perRaw = new HashMap<>();

        for (ChunkCandidate candidate : candidates) {
            if (selected.size() >= topK) break;
            WikiChunkEntity chunk = candidate.chunk();
            if (chunk.getContentHash() != null && !hashes.add(chunk.getContentHash())) {
                continue;
            }
            Long rawId = chunk.getRawId();
            if (rawId != null && perRaw.getOrDefault(rawId, 0) >= 3) {
                continue;
            }
            boolean overlaps = selected.stream()
                    .map(ChunkCandidate::chunk)
                    .anyMatch(existing -> substantiallyOverlaps(existing, chunk));
            if (overlaps) continue;

            selected.add(candidate);
            if (rawId != null) perRaw.merge(rawId, 1, Integer::sum);
        }
        return selected;
    }

    private static boolean substantiallyOverlaps(WikiChunkEntity left, WikiChunkEntity right) {
        if (!Objects.equals(left.getRawId(), right.getRawId())
                || left.getStartOffset() == null || left.getEndOffset() == null
                || right.getStartOffset() == null || right.getEndOffset() == null) {
            return false;
        }
        int overlap = Math.min(left.getEndOffset(), right.getEndOffset())
                - Math.max(left.getStartOffset(), right.getStartOffset());
        if (overlap <= 0) return false;
        int shorter = Math.min(
                left.getEndOffset() - left.getStartOffset(),
                right.getEndOffset() - right.getStartOffset());
        return shorter > 0 && overlap >= shorter * 0.65d;
    }

    /**
     * Query terms for CJK-friendly lexical fallback. Long CJK questions are
     * expanded into four-character windows after common interrogative filler
     * is removed, so "财务负责人委派办法由谁制定" can match the source phrase
     * "财务负责人委派办法" without relying on spaces.
     */
    static List<String> chunkKeywordTerms(String query) {
        if (query == null || query.isBlank()) return List.of();
        String normalized = query.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{P}\\p{S}]+", " ")
                .trim();
        if (normalized.isBlank()) return List.of();

        LinkedHashSet<String> terms = new LinkedHashSet<>();
        for (String part : normalized.split("\\s+")) {
            String cleaned = part
                    .replace("我想知道", "")
                    .replace("请问", "")
                    .replace("告诉我", "")
                    .replace("介绍一下", "")
                    .replace("为什么", "")
                    .replace("是什么", "")
                    .replace("怎么样", "")
                    .replace("怎么", "")
                    .replace("如何", "")
                    .replace("是否", "")
                    .replace("哪些", "")
                    .replace("哪个", "")
                    .replace("哪里", "")
                    .replace("何时", "")
                    .replace("由谁", "")
                    .replace("谁", "");
            if (cleaned.length() < 2) continue;
            terms.add(cleaned);

            boolean containsCjk = cleaned.codePoints()
                    .anyMatch(cp -> cp >= 0x3400 && cp <= 0x9FFF);
            if (containsCjk && cleaned.length() > 4) {
                for (int width : new int[]{4, 3}) {
                    for (int i = 0; i + width <= cleaned.length() && terms.size() < 32; i++) {
                        terms.add(cleaned.substring(i, i + width));
                    }
                }
            }
            if (terms.size() >= 32) break;
        }
        return List.copyOf(terms);
    }

    private static LexicalMatch lexicalMatch(String content, List<String> terms) {
        if (content == null || content.isBlank() || terms.isEmpty()) {
            return new LexicalMatch(0d, -1, 0, 0);
        }
        String lower = content.toLowerCase(Locale.ROOT);
        double totalWeight = terms.stream().mapToDouble(HybridRetriever::termWeight).sum();
        double matchedWeight = 0d;
        int matches = 0;
        int longest = 0;
        int bestIndex = -1;

        for (String term : terms) {
            int index = lower.indexOf(term);
            if (index < 0) continue;
            matches++;
            matchedWeight += termWeight(term);
            if (term.length() > longest) {
                longest = term.length();
                bestIndex = index;
            }
        }
        if (matches == 0 || totalWeight <= 0) {
            return new LexicalMatch(0d, -1, 0, 0);
        }
        double coverage = matchedWeight / totalWeight;
        double score = coverage * 0.65d
                + (longest >= 4 ? 0.35d : longest >= 3 ? 0.20d : 0d)
                + (matches >= 2 ? 0.10d : 0d);
        return new LexicalMatch(Math.min(1d, score), bestIndex, matches, longest);
    }

    private static double termWeight(String term) {
        return Math.min(6, Math.max(1, term.length()));
    }

    private static String sourceExcerpt(String content, int bestIndex, int maxChars) {
        String normalized = content.replace('\u0000', ' ').trim();
        if (normalized.length() <= maxChars) return normalized;

        int start = bestIndex < 0 ? 0 : Math.max(0, bestIndex - maxChars / 3);
        int end = Math.min(normalized.length(), start + maxChars);
        if (end - start < maxChars && start > 0) {
            start = Math.max(0, end - maxChars);
        }
        String excerpt = normalized.substring(start, end).trim();
        return (start > 0 ? "…" : "") + excerpt
                + (end < normalized.length() ? "…" : "");
    }

    private record LexicalMatch(
            double score, int bestIndex, int matchCount, int longestMatch) {}

    private record ChunkCandidate(
            WikiChunkEntity chunk,
            String rawTitle,
            String snippet,
            double score,
            List<String> matchedBy) {}

    /** Semantic search: chunk cosine → aggregate to page level, then merged
     *  with direct page-level cosine when a page has its own embedding.
     *  The page-level signal covers synthesis pages whose vocabulary doesn't
     *  appear in any source raw's chunks. */
    private List<RankedItem> semanticSearch(
            Long kbId,
            String query,
            int limit,
            Double minSemanticScore,
            float[] precomputedQueryVector) {
        float[] queryVec = precomputedQueryVector != null
                ? precomputedQueryVector
                : embeddingService.embedQuery(kbId, query);
        if (queryVec == null) return List.of();

        List<WikiChunkEntity> allChunks = chunkService.listByKbId(kbId);

        Map<Long, Float> chunkScores = new HashMap<>();
        for (WikiChunkEntity chunk : allChunks) {
            if (chunk.getEmbedding() == null || chunk.getRawId() == null) continue;
            float[] vec = WikiEmbeddingService.bytesToFloats(chunk.getEmbedding());
            float score = WikiEmbeddingService.cosine(queryVec, vec);
            chunkScores.merge(chunk.getRawId(), score, Math::max);
        }

        List<WikiPageEntity> allPages = pageService.listByKbId(kbId);
        Map<Long, Double> pageScores = new HashMap<>();
        for (WikiPageEntity page : allPages) {
            // Direct page-level signal: the page carries its own embedding
            // (typical for transformation synthesis pages).
            if (page.getEmbedding() != null) {
                float[] pageVec = WikiEmbeddingService.bytesToFloats(page.getEmbedding());
                float pageScore = WikiEmbeddingService.cosine(queryVec, pageVec);
                pageScores.merge(page.getId(), (double) pageScore, Math::max);
            }
            // Transitive signal: chunks of any source raw this page references.
            String rawIds = page.getSourceRawIds();
            if (rawIds == null) continue;
            for (String rawIdStr : rawIds.replaceAll("[\\[\\]\\s]", "").split(",")) {
                try {
                    long rawId = Long.parseLong(rawIdStr.trim());
                    Float score = chunkScores.get(rawId);
                    if (score != null) {
                        pageScores.merge(page.getId(), (double) score, Math::max);
                    }
                } catch (NumberFormatException ignored) {}
            }
        }

        return pageScores.entrySet().stream()
                .filter(e -> minSemanticScore == null || e.getValue() >= minSemanticScore)
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .limit(limit)
                .map(e -> new RankedItem(e.getKey(), e.getValue(), List.of("semantic")))
                .toList();
    }

    /**
     * RFC-032: Two-phase keyword search — fast path (title+summary) first,
     * full content search only if needed to fill topK.
     */
    private List<RankedItem> keywordSearch(
            Long kbId, String query, int limit, Double minKeywordScore) {
        List<String> patterns = keywordPatterns(query);
        List<String> lexicalTerms = chunkKeywordTerms(query);

        // Phase 1: fast path (title + summary only). Try the complete model
        // query first, then its individual terms. Models commonly produce a
        // compact query such as "轻断食 生理"; treating that as one literal
        // substring (%轻断食 生理%) misses a page titled "轻断食".
        LinkedHashSet<Long> fastIdSet = new LinkedHashSet<>();
        for (String pattern : patterns) {
            if (fastIdSet.size() >= limit) break;
            fastIdSet.addAll(pageMapper.searchFastIds(kbId, pattern, limit - fastIdSet.size()));
        }
        List<Long> fastIds = new ArrayList<>(fastIdSet);

        List<RankedItem> ranked = new ArrayList<>();
        Map<Long, WikiPageLite> fastPages = fastIds.isEmpty()
                ? Map.of()
                : pageMapper.selectBatchLite(fastIds).stream()
                        .collect(Collectors.toMap(WikiPageLite::id, page -> page));
        for (Long pageId : fastIds) {
            WikiPageLite page = fastPages.get(pageId);
            if (page == null || page.isSystem()) continue;
            String searchable = nullToEmpty(page.title()) + "\n" + nullToEmpty(page.summary());
            double score = lexicalMatch(searchable, lexicalTerms).score();
            if (passesKeywordFloor(score, minKeywordScore)) {
                ranked.add(new RankedItem(pageId, score, List.of("title")));
            }
        }

        // Phase 2: full content search (supplement)
        LinkedHashSet<Long> contentIdSet = new LinkedHashSet<>();
        for (String pattern : patterns) {
            if (ranked.size() + contentIdSet.size() >= limit) break;
            List<Long> excluded = new ArrayList<>(fastIds);
            excluded.addAll(contentIdSet);
            contentIdSet.addAll(pageMapper.searchContentIds(
                    kbId, pattern, excluded, limit - ranked.size() - contentIdSet.size()));
        }
        List<Long> contentIds = new ArrayList<>(contentIdSet);
        for (Long pageId : contentIds) {
            String content = pageMapper.selectContentById(pageId);
            double score = lexicalMatch(content, lexicalTerms).score();
            if (passesKeywordFloor(score, minKeywordScore)) {
                ranked.add(new RankedItem(pageId, score, List.of("content")));
            }
        }

        return ranked.stream()
                .sorted(Comparator.comparingDouble((RankedItem item) -> item.score).reversed())
                .limit(limit)
                .toList();
    }

    private static boolean passesKeywordFloor(double score, Double minKeywordScore) {
        return score > 0d && (minKeywordScore == null || score >= minKeywordScore);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * Build LIKE patterns in precision-first order: the complete query,
     * followed by up to four whitespace/punctuation-delimited terms.
     */
    static List<String> keywordPatterns(String query) {
        if (query == null || query.isBlank()) return List.of();

        LinkedHashSet<String> terms = new LinkedHashSet<>();
        String normalized = query.trim().toLowerCase(Locale.ROOT);
        terms.add(normalized);
        Arrays.stream(normalized.split("[\\s,，、;；|/]+"))
                .map(String::trim)
                .filter(term -> term.length() >= 2)
                .limit(4)
                .forEach(terms::add);

        return terms.stream()
                .map(HybridRetriever::toLikePattern)
                .toList();
    }

    private static String toLikePattern(String value) {
        return "%" + value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }

    /** RRF fusion: score = Σ 1/(k + rank_i) */
    private List<RankedItem> rrfFuse(List<RankedItem> a, List<RankedItem> b, int k) {
        Map<Long, Double> fused = new HashMap<>();
        Map<Long, List<String>> matchedByMap = new HashMap<>();

        for (int i = 0; i < a.size(); i++) {
            fused.merge(a.get(i).pageId, 1.0 / (k + i + 1), Double::sum);
            matchedByMap.computeIfAbsent(a.get(i).pageId, x -> new ArrayList<>()).addAll(a.get(i).matchedBy);
        }
        for (int i = 0; i < b.size(); i++) {
            fused.merge(b.get(i).pageId, 1.0 / (k + i + 1), Double::sum);
            matchedByMap.computeIfAbsent(b.get(i).pageId, x -> new ArrayList<>()).addAll(b.get(i).matchedBy);
        }

        return fused.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .map(e -> new RankedItem(e.getKey(), e.getValue(),
                        matchedByMap.getOrDefault(e.getKey(), List.of()).stream().distinct().toList()))
                .toList();
    }

    /**
     * RFC-032: 1-hop relation boost on top-3 seed pages.
     * <p>
     * RFC-051 §9.4 makes the boost magnitude data-driven instead of a flat
     * constant when {@code mate.wiki.use-normalized-relation-boost} is on.
     */
    private List<RankedItem> applyRelationBoost(List<RankedItem> hits, Long kbId, int topK) {
        if (relationService == null || hits.isEmpty()) return hits;

        List<Long> seedIds = hits.stream().limit(3).map(h -> h.pageId).toList();
        // Per-candidate aggregate raw score (sum of contributions from each seed-relation
        // pair) plus a remembered "best" reason — the seed that contributed the highest
        // relation score and its dominant signals. Used for the human-readable reason
        // surfaced via PageSearchResult.reason.
        Map<Long, Double> rawScoreMap = new HashMap<>();
        Map<Long, RelationReasonRecord> reasonMap = new HashMap<>();

        for (Long seedId : seedIds) {
            List<WikiPageLite> seedLites = pageMapper.selectBatchLite(List.of(seedId));
            if (seedLites.isEmpty()) continue;
            WikiPageLite seed = seedLites.get(0);
            // RFC-051 PR-5: don't expand 1-hop neighborhood from a system page seed.
            // Otherwise the overview / log neighborhood — typically every page that
            // shares a raw with them — leaks into search results via boost. PR-2's
            // result-emit filter drops the system pages themselves; this guard ensures
            // we don't even use them as expansion roots.
            if (seed.isSystem()) continue;
            try {
                relationService.relatedPages(kbId, seed.slug(), 3)
                    .forEach(r -> {
                        WikiPageEntity relPage = pageService.getBySlug(kbId, r.slug());
                        if (relPage == null) return;
                        rawScoreMap.merge(relPage.getId(), r.score(), Double::sum);
                        // Keep the strongest single seed→neighbor pair as the reason.
                        RelationReasonRecord existing = reasonMap.get(relPage.getId());
                        if (existing == null || r.score() > existing.contribution) {
                            reasonMap.put(relPage.getId(),
                                new RelationReasonRecord(seed.slug(), r.signals(), r.score()));
                        }
                    });
            } catch (Exception e) {
                log.debug("[HybridRetriever] Relation boost failed for seed {}: {}", seed.slug(), e.getMessage());
            }
        }

        Set<Long> existingIds = hits.stream().map(h -> h.pageId).collect(Collectors.toSet());
        rawScoreMap.keySet().removeAll(existingIds);

        if (rawScoreMap.isEmpty()) return hits;

        // Choose boost magnitude per candidate: legacy flat constant or normalized × λ.
        Map<Long, Double> boostMap = new HashMap<>();
        if (properties != null && properties.isUseNormalizedRelationBoost()) {
            double maxRaw = rawScoreMap.values().stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
            double lambda = Math.max(0, properties.getRelationBoostLambda());
            if (maxRaw <= 0 || lambda <= 0) {
                rawScoreMap.forEach((pid, raw) -> boostMap.put(pid, 0.0));
            } else {
                final double maxRawF = maxRaw;
                rawScoreMap.forEach((pid, raw) -> boostMap.put(pid, (raw / maxRawF) * lambda));
            }
        } else {
            rawScoreMap.forEach((pid, raw) -> boostMap.put(pid, RELATION_BOOST));
        }

        List<RankedItem> expanded = new ArrayList<>(hits);
        boostMap.forEach((pid, score) -> {
            RelationReasonRecord rr = reasonMap.get(pid);
            String reason = rr == null ? null : formatRelationReason(rr);
            expanded.add(new RankedItem(pid, score, List.of("relation_boost"), reason));
        });
        return expanded;
    }

    private String buildReason(WikiPageLite lite, List<String> matchedBy, String query) {
        if (matchedBy.contains("relation_boost")) return "Structurally related to top search results";
        if (matchedBy.contains("title") && matchedBy.contains("semantic")) return "Title and semantic match";
        if (matchedBy.contains("title")) return "Title match";
        if (matchedBy.contains("semantic")) return "Semantic similarity";
        if (matchedBy.contains("content")) return "Content match";
        return "Keyword match";
    }

    private Mode parseMode(String mode) {
        if (mode == null || mode.isBlank()) {
            String defaultMode = properties.getSearchDefaultMode();
            return switch (defaultMode) {
                case "keyword" -> Mode.KEYWORD;
                case "semantic" -> Mode.SEMANTIC;
                default -> Mode.HYBRID;
            };
        }
        return switch (mode.toLowerCase()) {
            case "keyword" -> Mode.KEYWORD;
            case "semantic" -> Mode.SEMANTIC;
            default -> Mode.HYBRID;
        };
    }

    /**
     * RFC-051 §9.4: optional human-readable explanation for relation boost
     * entries. {@code null} when this RankedItem wasn't produced by the
     * relation pass.
     */
    private record RankedItem(Long pageId, double score, List<String> matchedBy, String relationReason) {
        /** Back-compat ctor — keyword/semantic items don't carry a relation reason. */
        RankedItem(Long pageId, double score, List<String> matchedBy) {
            this(pageId, score, matchedBy, null);
        }
    }

    /** Internal: which seed/signals contributed the strongest relation pull to a candidate. */
    private record RelationReasonRecord(String seedSlug, List<String> signals, double contribution) {}

    private static String formatRelationReason(RelationReasonRecord r) {
        if (r == null) return null;
        StringBuilder sb = new StringBuilder("related to '").append(r.seedSlug()).append("'");
        if (r.signals() != null && !r.signals().isEmpty()) {
            sb.append(" via ").append(String.join("+", r.signals()));
        }
        return sb.toString();
    }
}
