package vip.mate.agent.graph.state;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.ai.chat.messages.ToolResponseMessage;

import java.io.Serializable;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracks source references that were actually observed through tool results.
 */
public record SourceEvidenceLedger(
        Set<String> sourcePaths,
        Set<String> sourceSymbols,
        Set<String> failedPaths,
        Set<String> wikiPageTitles,
        Set<String> wikiChunkIds,
        Set<SourceEvidenceLedger.WikiCitation> wikiCitations
) implements Serializable {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern JAVA_PATH = Pattern.compile(
            "(?:[A-Za-z]:)?[A-Za-z0-9_./\\\\-]+\\.java\\b");
    private static final Pattern JAVA_FILE_REF = Pattern.compile("\\b[A-Za-z][A-Za-z0-9_]*\\.java\\b");
    private static final Pattern JAVA_SYMBOL_REF = Pattern.compile(
            "\\b[A-Z][A-Za-z0-9_]*(?:Controller|Service|ServiceImpl|Node|Tool|Parser|Resolver|Manager|Syncer|Mapper|Entity|Repository|Dispatcher|Executor|Accessor|Builder|Policy|Guard)\\b");
    private static final Pattern DECLARED_TYPE = Pattern.compile(
            "\\b(?:class|interface|enum|record)\\s+([A-Z][A-Za-z0-9_]*)\\b");
    private static final Pattern CITATION_MARKER = Pattern.compile("\\[(\\d+)\\]");
    private static final Pattern WIKI_LINK = Pattern.compile(
            "\\[\\[([^\\]|#]+)(?:#[^\\]|]+)?(?:\\|[^\\]]+)?]]");
    private static final Pattern BARE_WIKI_REFERENCE = Pattern.compile(
            "(?<!\\[)\\[([^\\[\\]\\r\\n]+)](?!\\]|\\()");
    private static final Pattern EXPLICIT_SOURCE_LINE = Pattern.compile(
            "(?m)^\\s*(?:\\*\\*)?来源(?:\\*\\*)?\\s*[：:].*$");
    private static final Pattern AUTO_WIKI_CITATION = Pattern.compile(
            "(?m)^\\s*-?\\s*\\[(\\d+)]\\s+.*?<!--mate-source:([^>]+)-->\\s*$");
    private static final Pattern SOURCE_EXCERPT = Pattern.compile(
            "(?s)\\G\\s*\\R?\\s*<source-excerpt>(.*?)</source-excerpt>");

    public SourceEvidenceLedger {
        sourcePaths = Set.copyOf(sourcePaths == null ? Set.of() : sourcePaths);
        sourceSymbols = Set.copyOf(sourceSymbols == null ? Set.of() : sourceSymbols);
        failedPaths = Set.copyOf(failedPaths == null ? Set.of() : failedPaths);
        wikiPageTitles = Set.copyOf(wikiPageTitles == null ? Set.of() : wikiPageTitles);
        wikiChunkIds = Set.copyOf(wikiChunkIds == null ? Set.of() : wikiChunkIds);
        wikiCitations = Set.copyOf(wikiCitations == null ? Set.of() : wikiCitations);
    }

    public static SourceEvidenceLedger empty() {
        return new SourceEvidenceLedger(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }

    public static SourceEvidenceLedger fromToolResponses(List<ToolResponseMessage.ToolResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return empty();
        }
        Builder builder = new Builder();
        for (ToolResponseMessage.ToolResponse response : responses) {
            String data = response.responseData();
            if (data == null || data.isBlank()) {
                continue;
            }
            if (isReadFileTool(response.name())) {
                recordReadFile(data, builder);
            } else {
                recordPlainTextEvidence(data, builder);
                // Only mine wiki citations from wiki retrieval tools. Sniffing every
                // tool's JSON for a top-level title/pages/chunks field would let
                // unrelated tools (e.g. getGoalStatus, which returns a top-level
                // "title") populate the citation set and falsely force [n] citation
                // enforcement on the final answer.
                if (isWikiTool(response.name())) {
                    recordWikiEvidence(data, builder);
                }
            }
        }
        return builder.build();
    }

    /**
     * Builds evidence from the source-first {@code <wiki-relevant>} block that
     * is injected before the model call. This evidence never passes through
     * ActionNode, so it must be registered explicitly for numbered citations
     * and source-preview links to survive into the final answer.
     */
    public static SourceEvidenceLedger fromWikiRelevantContext(String context) {
        if (context == null || context.isBlank() || !context.contains("<wiki-relevant>")) {
            return empty();
        }
        Builder builder = new Builder();
        Matcher matcher = AUTO_WIKI_CITATION.matcher(context);
        while (matcher.find()) {
            int index;
            try {
                index = Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            Map<String, String> metadata = parseSourceMetadata(matcher.group(2));
            String title = metadata.getOrDefault("title", "");
            String chunkId = metadata.getOrDefault("chunkId", "");
            String section = metadata.getOrDefault("section", "");
            String kbId = metadata.getOrDefault("kbId", "");
            String rawId = metadata.getOrDefault("rawId", "");
            String slug = metadata.getOrDefault("slug", "");
            String citationType = metadata.getOrDefault("type", "source");
            String excerpt = extractFollowingSourceExcerpt(context, matcher.end());
            Integer pageNumber = null;
            try {
                String rawPage = metadata.get("pageNumber");
                if (rawPage != null && !rawPage.isBlank()) {
                    pageNumber = Integer.parseInt(rawPage);
                }
            } catch (NumberFormatException ignored) {
                // A malformed optional page number must not discard the source.
            }
            if (!title.isBlank()) {
                builder.wikiPageTitle(title);
            }
            if (!chunkId.isBlank()) {
                builder.wikiChunkId(chunkId);
            }
            if (!title.isBlank() || !chunkId.isBlank()) {
                builder.wikiCitation(new WikiCitation(index, chunkId, title, section,
                        pageNumber, kbId, rawId, slug, citationType, excerpt));
            }
        }
        return builder.build();
    }

    public SourceEvidenceLedger merge(SourceEvidenceLedger other) {
        if (other == null || !other.hasEvidence()) {
            return this;
        }
        Builder builder = new Builder();
        sourcePaths.forEach(builder::sourcePath);
        sourceSymbols.forEach(builder::symbol);
        failedPaths.forEach(builder::failedPath);
        wikiPageTitles.forEach(builder::wikiPageTitle);
        wikiChunkIds.forEach(builder::wikiChunkId);
        wikiCitations.forEach(builder::wikiCitation);
        other.sourcePaths.forEach(builder::sourcePath);
        other.sourceSymbols.forEach(builder::symbol);
        other.failedPaths.forEach(builder::failedPath);
        other.wikiPageTitles.forEach(builder::wikiPageTitle);
        other.wikiChunkIds.forEach(builder::wikiChunkId);
        other.wikiCitations.forEach(builder::wikiCitation);
        return builder.build();
    }

    public SourceEvidenceLedger withSourcePath(String path) {
        Builder builder = new Builder();
        sourcePaths.forEach(builder::sourcePath);
        sourceSymbols.forEach(builder::symbol);
        failedPaths.forEach(builder::failedPath);
        wikiPageTitles.forEach(builder::wikiPageTitle);
        wikiChunkIds.forEach(builder::wikiChunkId);
        wikiCitations.forEach(builder::wikiCitation);
        builder.sourcePath(path);
        return builder.build();
    }

    public SourceEvidenceLedger withWikiPageTitle(String title) {
        Builder builder = new Builder();
        sourcePaths.forEach(builder::sourcePath);
        sourceSymbols.forEach(builder::symbol);
        failedPaths.forEach(builder::failedPath);
        wikiPageTitles.forEach(builder::wikiPageTitle);
        wikiChunkIds.forEach(builder::wikiChunkId);
        wikiCitations.forEach(builder::wikiCitation);
        builder.wikiPageTitle(title);
        return builder.build();
    }

    public SourceEvidenceLedger withWikiChunkId(String chunkId) {
        Builder builder = new Builder();
        sourcePaths.forEach(builder::sourcePath);
        sourceSymbols.forEach(builder::symbol);
        failedPaths.forEach(builder::failedPath);
        wikiPageTitles.forEach(builder::wikiPageTitle);
        wikiChunkIds.forEach(builder::wikiChunkId);
        wikiCitations.forEach(builder::wikiCitation);
        builder.wikiChunkId(chunkId);
        return builder.build();
    }

    public boolean hasEvidence() {
        return !sourcePaths.isEmpty() || !sourceSymbols.isEmpty() || !failedPaths.isEmpty()
                || hasWikiEvidence();
    }

    public boolean hasWikiEvidence() {
        return !wikiPageTitles.isEmpty() || !wikiChunkIds.isEmpty() || !wikiCitations.isEmpty();
    }

    public boolean hasWikiPageTitle(String title) {
        if (title == null || title.isBlank()) {
            return false;
        }
        String normalized = title.trim();
        return wikiPageTitles.contains(normalized)
                || wikiPageTitles.stream().anyMatch(t -> t.equalsIgnoreCase(normalized));
    }

    public boolean hasWikiChunkId(String chunkId) {
        return chunkId != null && wikiChunkIds.contains(chunkId);
    }

    public boolean hasWikiCitationIndex(int index) {
        return wikiCitations.stream().anyMatch(c -> c.index() == index);
    }

    /**
     * Returns the largest citation number already exposed to the model.
     * Subsequent wiki searches must start after this number; wiki tools number
     * every individual response from one, so merging them without an offset
     * silently replaces evidence from earlier searches.
     */
    public int maxWikiCitationIndex() {
        return wikiCitations.stream()
                .mapToInt(WikiCitation::index)
                .max()
                .orElse(0);
    }

    /**
     * Moves all wiki citation numbers forward by {@code offset}. Other evidence
     * remains unchanged.
     */
    public SourceEvidenceLedger offsetWikiCitationIndexes(int offset) {
        if (offset <= 0 || wikiCitations.isEmpty()) {
            return this;
        }
        Builder builder = new Builder();
        sourcePaths.forEach(builder::sourcePath);
        sourceSymbols.forEach(builder::symbol);
        failedPaths.forEach(builder::failedPath);
        wikiPageTitles.forEach(builder::wikiPageTitle);
        wikiChunkIds.forEach(builder::wikiChunkId);
        wikiCitations.forEach(citation -> builder.wikiCitation(new WikiCitation(
                citation.index() + offset,
                citation.chunkId(),
                citation.title(),
                citation.section(),
                citation.pageNumber(),
                citation.kbId(),
                citation.rawId(),
                citation.slug(),
                citation.citationType(),
                citation.excerpt())));
        return builder.build();
    }

    /**
     * Rewrites the citation indexes in wiki tool JSON before the response is
     * shown to the model. This keeps the model-visible numbers and the evidence
     * ledger aligned across repeated searches in the same turn.
     */
    public static List<ToolResponseMessage.ToolResponse> offsetWikiResponseIndexes(
            List<ToolResponseMessage.ToolResponse> responses, int offset) {
        if (responses == null || responses.isEmpty() || offset <= 0) {
            return responses == null ? List.of() : responses;
        }
        List<ToolResponseMessage.ToolResponse> adjusted = new ArrayList<>(responses.size());
        for (ToolResponseMessage.ToolResponse response : responses) {
            if (!isWikiTool(response.name())) {
                adjusted.add(response);
                continue;
            }
            String rewritten = offsetWikiResponseJson(response.responseData(), offset);
            adjusted.add(new ToolResponseMessage.ToolResponse(
                    response.id(), response.name(), rewritten));
        }
        return List.copyOf(adjusted);
    }

    private static String offsetWikiResponseJson(String data, int offset) {
        if (data == null || data.isBlank()) {
            return data;
        }
        try {
            JsonNode root = MAPPER.readTree(data);
            offsetIndexes(root.path("chunks"), offset);
            offsetIndexes(root.path("sourceExcerpts"), offset);
            offsetIndexes(root.path("pages"), offset);
            return MAPPER.writeValueAsString(root);
        } catch (Exception ignored) {
            // Spill previews and plain-text errors are intentionally preserved.
            return data;
        }
    }

    private static void offsetIndexes(JsonNode nodes, int offset) {
        if (!(nodes instanceof ArrayNode array)) {
            return;
        }
        for (JsonNode node : array) {
            if (node instanceof ObjectNode object && object.path("index").canConvertToInt()) {
                object.put("index", object.path("index").asInt() + offset);
            }
        }
    }

    public boolean hasPath(String path) {
        String normalized = normalizePath(path);
        return sourcePaths.contains(normalized) || sourcePaths.stream().anyMatch(p -> p.endsWith("/" + normalized));
    }

    public boolean hasSymbol(String symbol) {
        return sourceSymbols.contains(symbol);
    }

    public Validation validateAnswer(String answer) {
        if (answer == null || answer.isBlank() || !hasEvidence()) {
            return Validation.ok();
        }
        LinkedHashSet<String> unsupported = new LinkedHashSet<>();
        LinkedHashSet<String> unsupportedFileStems = new LinkedHashSet<>();

        Matcher fileMatcher = JAVA_FILE_REF.matcher(answer);
        while (fileMatcher.find()) {
            String ref = fileMatcher.group();
            if (!hasFileName(ref)) {
                unsupported.add(ref);
                unsupportedFileStems.add(ref.substring(0, ref.length() - ".java".length()));
            }
        }

        Matcher symbolMatcher = JAVA_SYMBOL_REF.matcher(answer);
        while (symbolMatcher.find()) {
            String ref = symbolMatcher.group();
            if (!unsupportedFileStems.contains(ref) && !sourceSymbols.contains(ref) && !hasFileName(ref + ".java")) {
                unsupported.add(ref);
            }
        }

        validateWikiCitations(answer, unsupported);

        return unsupported.isEmpty() ? Validation.ok() : new Validation(false, List.copyOf(unsupported));
    }

    public String appendWikiSourceTable(String answer) {
        if (answer == null || answer.isBlank() || wikiCitations.isEmpty()) {
            return answer;
        }
        answer = removeCrossKbOutlierCitations(answer);
        answer = appendMarkersForNamedWikiReferences(answer);
        LinkedHashSet<Integer> used = citationIndexesIn(answer);
        if (used.isEmpty()) {
            // A full-page Wiki read has exactly one authoritative source, while
            // semantic search may return several chunks from that same page.
            // Models occasionally name the page in prose
            // ("来源：知识库页面《…》") but omit machine-readable [n] markers.
            // In these unambiguous cases we can safely repair the formatting
            // instead of downgrading an otherwise grounded answer.
            //
            // If several pages were retrieved, only repair when the answer
            // explicitly names exactly one of them. Otherwise only the model
            // knows which claim came from which page, so keep strict validation.
            List<WikiCitation> repairCitations = unambiguousWikiCitations(answer);
            if (repairCitations.isEmpty()) {
                return answer;
            }
            StringBuilder markers = new StringBuilder();
            for (WikiCitation citation : repairCitations) {
                markers.append(" [").append(citation.index()).append("]");
                used.add(citation.index());
            }
            answer = answer.stripTrailing() + markers;
        }

        String result = answer;
        StringBuilder additions = new StringBuilder();

        for (Integer index : used) {
            WikiCitation citation = wikiCitation(index);
            if (citation == null) {
                continue;
            }
            String canonicalLine = citation.sourceLine();
            if (sourceLineFor(result, index) != null) {
                // Normalize in-place: replace the existing (possibly
                // non-canonical) source line with the standard format so
                // the frontend can reliably parse the source table.
                result = replaceSourceLine(result, index, canonicalLine);
            } else {
                if (additions.isEmpty()) {
                    additions.append("\n\n来源：");
                }
                additions.append("\n").append(canonicalLine);
            }
        }

        // If source lines were normalized in-place but no 来源： header
        // exists, insert one before the first source line so the frontend
        // preprocessWikiCitations() can locate the source table.
        if (additions.isEmpty() && !result.contains("来源：")) {
            Matcher firstSource = Pattern
                    .compile("(?m)^\\[")
                    .matcher(result);
            if (firstSource.find()) {
                int pos = firstSource.start();
                result = result.substring(0, pos) + "\n\n来源：\n" + result.substring(pos);
            }
        }

        return additions.isEmpty() ? result : result + additions;
    }

    /**
     * Converts model-authored Wiki links such as {@code [[Human Resources]]}
     * into machine-readable citations. Models naturally use Wiki links when
     * they have read a page, while the evidence validator and source table use
     * numbered markers. Only an exact, unambiguous page title/slug match is
     * repaired; same-named pages from different knowledge bases are left
     * untouched rather than guessed.
     */
    private String appendMarkersForNamedWikiReferences(String answer) {
        String repaired = appendMarkersForPattern(answer, WIKI_LINK);
        return appendMarkersForPattern(repaired, BARE_WIKI_REFERENCE);
    }

    private String appendMarkersForPattern(String answer, Pattern pattern) {
        Matcher matcher = pattern.matcher(answer);
        StringBuffer repaired = new StringBuffer(answer.length() + 32);
        while (matcher.find()) {
            String link = matcher.group();
            String target = matcher.group(1).trim();
            WikiCitation citation = unambiguousWikiLinkCitation(target);
            if (citation == null || hasCitationImmediatelyAfter(answer, matcher.end())) {
                matcher.appendReplacement(repaired, Matcher.quoteReplacement(link));
                continue;
            }
            matcher.appendReplacement(repaired,
                    Matcher.quoteReplacement(link + " [" + citation.index() + "]"));
        }
        matcher.appendTail(repaired);
        return repaired.toString();
    }

    private WikiCitation unambiguousWikiLinkCitation(String target) {
        if (target == null || target.isBlank()) {
            return null;
        }
        List<WikiCitation> matches = wikiCitations.stream()
                .filter(citation -> "wiki".equalsIgnoreCase(citation.citationType()))
                .filter(citation -> target.equalsIgnoreCase(citation.title())
                        || target.equalsIgnoreCase(citation.slug()))
                .toList();
        if (matches.isEmpty()) {
            return null;
        }

        List<WikiCitation> actionable = matches.stream()
                .filter(citation -> citation.kbId() != null && !citation.kbId().isBlank()
                        && citation.slug() != null && !citation.slug().isBlank())
                .toList();
        if (!actionable.isEmpty()) {
            long distinctPages = actionable.stream()
                    .map(citation -> citation.kbId().trim().toLowerCase(Locale.ROOT)
                            + "/" + citation.slug().trim().toLowerCase(Locale.ROOT))
                    .distinct()
                    .count();
            if (distinctPages != 1) {
                return null;
            }
            return actionable.stream()
                    .min(Comparator.comparingInt(WikiCitation::index))
                    .orElse(null);
        }

        long distinctTitles = matches.stream()
                .map(citation -> citation.title().trim().toLowerCase(Locale.ROOT))
                .distinct()
                .count();
        return distinctTitles == 1
                ? matches.stream().min(Comparator.comparingInt(WikiCitation::index)).orElse(null)
                : null;
    }

    private static boolean hasCitationImmediatelyAfter(String answer, int offset) {
        int cursor = offset;
        while (cursor < answer.length() && Character.isWhitespace(answer.charAt(cursor))) {
            cursor++;
        }
        return cursor < answer.length()
                && CITATION_MARKER.matcher(answer.substring(cursor)).lookingAt();
    }

    /**
     * Appends the source rows that are safe to attach to an answer.
     *
     * <p>Despite the historical method name, this deliberately does not dump
     * every registered citation. Automatic retrieval may include near-miss
     * chunks from other knowledge bases; appending all of them creates exactly
     * the kind of misleading source card users reported ("Dietary Guidelines"
     * attached to a financial-regulation answer). Prefer citations already
     * present in the answer, or a single unambiguous retrieved source when the
     * model omitted markers altogether.</p>
     */
    public String appendAllWikiSources(String answer) {
        if (answer == null || answer.isBlank() || wikiCitations.isEmpty()) {
            return answer;
        }
        String result = removeCrossKbOutlierCitations(answer).stripTrailing();
        LinkedHashSet<Integer> used = citationIndexesIn(result);
        List<WikiCitation> selected;
        if (!used.isEmpty()) {
            selected = used.stream()
                    .map(this::wikiCitation)
                    .filter(java.util.Objects::nonNull)
                    .sorted(Comparator.comparingInt(WikiCitation::index))
                    .toList();
        } else {
            selected = safeMissingMarkerCitations(result);
        }
        if (selected.isEmpty()) {
            return result;
        }
        StringBuilder additions = new StringBuilder();
        for (WikiCitation citation : selected) {
            if (sourceLineFor(result, citation.index()) == null) {
                additions.append("\n").append(citation.sourceLine());
            }
        }
        if (additions.isEmpty()) {
            return result;
        }
        return result + "\n\n来源：" + additions;
    }

    private List<WikiCitation> safeMissingMarkerCitations(String answer) {
        List<WikiCitation> named = unambiguousWikiCitations(answer);
        if (!named.isEmpty()) {
            return named;
        }
        Set<String> identities = wikiCitations.stream()
                .map(SourceEvidenceLedger::citationSourceIdentity)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (identities.size() == 1) {
            String nonSourceText = answerWithoutSourceRows(answer).toLowerCase(Locale.ROOT);
            boolean mentioned = wikiCitations.stream()
                    .anyMatch(citation -> citationTitleMentioned(nonSourceText, citation)
                            || citationSectionMentioned(nonSourceText, citation)
                            || citationExcerptOverlaps(nonSourceText, citation));
            if (!mentioned) {
                return List.of();
            }
            return wikiCitations.stream()
                    .sorted(Comparator.comparingInt(WikiCitation::index))
                    .toList();
        }
        return List.of();
    }

    private String removeCrossKbOutlierCitations(String answer) {
        LinkedHashSet<Integer> indexes = citationIndexesIn(answer);
        if (indexes.size() < 2) {
            return answer;
        }
        Map<Integer, Integer> markerCounts = citationMarkerCountsIn(answerWithoutSourceRows(answer));
        Map<String, Integer> countsByKb = new HashMap<>();
        Map<Integer, WikiCitation> cited = new HashMap<>();
        for (Integer index : indexes) {
            WikiCitation citation = wikiCitation(index);
            if (citation == null || citation.kbId() == null || citation.kbId().isBlank()) {
                continue;
            }
            cited.put(index, citation);
            String kb = citation.kbId().trim();
            countsByKb.merge(kb, markerCounts.getOrDefault(index, 1), Integer::sum);
        }
        if (countsByKb.size() < 2) {
            return answer;
        }
        Map.Entry<String, Integer> dominant = countsByKb.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .orElse(null);
        if (dominant == null) {
            return answer;
        }
        String nonSourceText = answerWithoutSourceRows(answer).toLowerCase(Locale.ROOT);
        String result = answer;
        for (Map.Entry<Integer, WikiCitation> entry : cited.entrySet()) {
            Integer index = entry.getKey();
            WikiCitation citation = entry.getValue();
            String kb = citation.kbId().trim();
            int count = countsByKb.getOrDefault(kb, 0);
            if (kb.equals(dominant.getKey()) || count >= dominant.getValue()) {
                continue;
            }
            if (citationTitleMentioned(nonSourceText, citation)) {
                continue;
            }
            result = removeCitationMarkerAndSourceLine(result, index);
        }
        return result;
    }

    private static String answerWithoutSourceRows(String answer) {
        if (answer == null || answer.isBlank()) {
            return "";
        }
        String withoutSourceRows = Pattern
                .compile("(?m)^\\s*-?\\s*\\[\\d+]\\s+.*(?:\\R|$)")
                .matcher(answer)
                .replaceAll("\n");
        int zh = withoutSourceRows.indexOf("来源：");
        int en = withoutSourceRows.toLowerCase(Locale.ROOT).indexOf("sources:");
        int cut = -1;
        if (zh >= 0) cut = zh;
        if (en >= 0) cut = cut < 0 ? en : Math.min(cut, en);
        return cut >= 0 ? withoutSourceRows.substring(0, cut) : withoutSourceRows;
    }

    private static boolean citationTitleMentioned(String lowerAnswerWithoutSources, WikiCitation citation) {
        if (lowerAnswerWithoutSources == null || lowerAnswerWithoutSources.isBlank()
                || citation == null || citation.title() == null || citation.title().isBlank()) {
            return false;
        }
        String title = citation.title().trim().toLowerCase(Locale.ROOT);
        return lowerAnswerWithoutSources.contains(title)
                || lowerAnswerWithoutSources.contains(stripFileExtension(title));
    }

    private static boolean citationSectionMentioned(String lowerAnswerWithoutSources, WikiCitation citation) {
        if (lowerAnswerWithoutSources == null || lowerAnswerWithoutSources.isBlank()
                || citation == null || citation.section() == null || citation.section().isBlank()) {
            return false;
        }
        return lowerAnswerWithoutSources.contains(citation.section().trim().toLowerCase(Locale.ROOT));
    }

    private static boolean citationExcerptOverlaps(String lowerAnswerWithoutSources, WikiCitation citation) {
        if (lowerAnswerWithoutSources == null || lowerAnswerWithoutSources.isBlank()
                || citation == null || citation.excerpt() == null || citation.excerpt().isBlank()) {
            return false;
        }
        String excerpt = citation.excerpt().trim().toLowerCase(Locale.ROOT);
        Matcher hanMatcher = Pattern.compile("[\\p{IsHan}]{2,}").matcher(excerpt);
        while (hanMatcher.find()) {
            String token = hanMatcher.group();
            for (int i = 0; i <= token.length() - 2; i++) {
                if (lowerAnswerWithoutSources.contains(token.substring(i, i + 2))) {
                    return true;
                }
            }
        }
        Matcher matcher = Pattern.compile("[a-z0-9]{4,}").matcher(excerpt);
        while (matcher.find()) {
            String token = matcher.group();
            if (lowerAnswerWithoutSources.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static String stripFileExtension(String title) {
        int dot = title.lastIndexOf('.');
        if (dot <= 0) {
            return title;
        }
        String ext = title.substring(dot + 1);
        return ext.length() <= 5 ? title.substring(0, dot) : title;
    }

    private static String removeCitationMarkerAndSourceLine(String answer, int index) {
        String marker = "\\[" + index + "]";
        String result = Pattern.compile("(?m)^\\s*-?\\s*" + marker + "\\s+.*(?:\\R|$)")
                .matcher(answer)
                .replaceAll("");
        return Pattern.compile("\\s*" + marker)
                .matcher(result)
                .replaceAll("");
    }

    public boolean canRepairMissingWikiCitationMarkers(Validation validation) {
        return validation != null
                && !validation.valid()
                && hasWikiEvidence()
                && validation.unsupportedReferences().size() == 1
                && validation.unsupportedReferences().contains("missing wiki citation [n]");
    }

    /**
     * Resolve citations that can be attached without guessing claim-to-source
     * relationships. Multiple chunks with the same title are one logical Wiki
     * source. A model-authored source declaration may explicitly name several
     * pages; every unambiguous named page is safe to convert into the canonical
     * clickable source table.
     */
    private List<WikiCitation> unambiguousWikiCitations(String answer) {
        LinkedHashSet<String> allSources = new LinkedHashSet<>();
        LinkedHashSet<String> mentionedSources = new LinkedHashSet<>();
        Map<String, LinkedHashSet<String>> sourcesByTitle = new HashMap<>();
        for (WikiCitation citation : wikiCitations) {
            String source = citationSourceIdentity(citation);
            allSources.add(source);
            if (citation.title() != null && !citation.title().isBlank()) {
                sourcesByTitle.computeIfAbsent(
                        citation.title().trim().toLowerCase(Locale.ROOT),
                        ignored -> new LinkedHashSet<>()).add(source);
            }
        }

        StringBuilder sourceDeclarations = new StringBuilder();
        Matcher sourceLineMatcher = EXPLICIT_SOURCE_LINE.matcher(answer);
        while (sourceLineMatcher.find()) {
            sourceDeclarations.append(sourceLineMatcher.group()).append('\n');
        }
        String declaredText = sourceDeclarations.toString();
        if (!declaredText.isBlank()) {
            for (Map.Entry<String, LinkedHashSet<String>> entry : sourcesByTitle.entrySet()) {
                if (entry.getValue().size() == 1
                        && declaredText.toLowerCase(Locale.ROOT).contains(entry.getKey())) {
                    mentionedSources.add(entry.getValue().iterator().next());
                }
            }
        }

        Set<String> selectedSources;
        if (!mentionedSources.isEmpty()) {
            selectedSources = mentionedSources;
        } else if (allSources.size() == 1 && mentionsOnlySourceTitle(answer, sourcesByTitle, allSources.iterator().next())) {
            // A single retrieved candidate is not automatically a used source.
            // Only repair an omitted marker when the answer actually names that
            // source; otherwise unrelated auto-retrieval would leak into every
            // general-knowledge response as a misleading citation card.
            selectedSources = allSources;
        } else {
            return List.of();
        }
        return wikiCitations.stream()
                .filter(citation -> selectedSources.contains(citationSourceIdentity(citation)))
                .sorted(java.util.Comparator.comparingInt(WikiCitation::index))
                .toList();
    }

    private static boolean mentionsOnlySourceTitle(
            String answer,
            Map<String, LinkedHashSet<String>> sourcesByTitle,
            String onlySource) {
        if (answer == null || answer.isBlank()) return false;
        String normalizedAnswer = answer.toLowerCase(Locale.ROOT);
        return sourcesByTitle.entrySet().stream()
                .anyMatch(entry -> entry.getValue().contains(onlySource)
                        && normalizedAnswer.contains(entry.getKey()));
    }

    private static String citationSourceIdentity(WikiCitation citation) {
        if ("wiki".equalsIgnoreCase(citation.citationType())
                && citation.kbId() != null && !citation.kbId().isBlank()
                && citation.slug() != null && !citation.slug().isBlank()) {
            return "wiki:" + citation.kbId().trim().toLowerCase(Locale.ROOT)
                    + "/" + citation.slug().trim().toLowerCase(Locale.ROOT);
        }
        if (citation.title() != null && !citation.title().isBlank()) {
            return "title:" + citation.title().trim().toLowerCase(Locale.ROOT);
        }
        return "chunk:" + (citation.chunkId() == null ? "" : citation.chunkId().trim());
    }

    private void validateWikiCitations(String answer, LinkedHashSet<String> unsupported) {
        if (wikiCitations.isEmpty()) {
            return;
        }

        LinkedHashSet<Integer> indexes = citationIndexesIn(answer);
        if (indexes.isEmpty()) {
            unsupported.add("missing wiki citation [n]");
            return;
        }

        for (Integer index : indexes) {
            WikiCitation citation = wikiCitation(index);
            if (citation == null) {
                unsupported.add("wiki citation [" + index + "]");
                continue;
            }
            String sourceLine = sourceLineFor(answer, index);
            if (sourceLine == null) {
                unsupported.add("wiki source table [" + index + "]");
            } else if (!citation.matchesSourceLine(sourceLine)) {
                unsupported.add("wiki source title for [" + index + "]");
            }
        }
    }

    private LinkedHashSet<Integer> citationIndexesIn(String answer) {
        LinkedHashSet<Integer> indexes = new LinkedHashSet<>();
        Matcher citationMatcher = CITATION_MARKER.matcher(answer);
        while (citationMatcher.find()) {
            try {
                indexes.add(Integer.parseInt(citationMatcher.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return indexes;
    }

    private static Map<Integer, Integer> citationMarkerCountsIn(String answer) {
        Map<Integer, Integer> counts = new HashMap<>();
        if (answer == null || answer.isBlank()) {
            return counts;
        }
        Matcher citationMatcher = CITATION_MARKER.matcher(answer);
        while (citationMatcher.find()) {
            try {
                counts.merge(Integer.parseInt(citationMatcher.group(1)), 1, Integer::sum);
            } catch (NumberFormatException ignored) {
            }
        }
        return counts;
    }

    private WikiCitation wikiCitation(int index) {
        return wikiCitations.stream()
                .filter(c -> c.index() == index)
                .findFirst()
                .orElse(null);
    }

    private static String sourceLineFor(String answer, int index) {
        // Models commonly format the source table as a Markdown list
        // (`- [1] ...`). Treat that as a source row too; otherwise the
        // non-canonical line survives without mate-source metadata and the UI
        // can only render a dead # link.
        Pattern pattern = Pattern.compile("(?m)^\\s*(?:[-*+]\\s+)?\\[" + index + "\\]\\s+(.+)$");
        Matcher matcher = pattern.matcher(answer);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    /**
     * Replace the existing source line for {@code index} with the canonical
     * form. Matches a full line starting with optional whitespace, {@code [N]},
     * then any content, and replaces it in-place so the frontend can reliably
     * parse the source table to build a citation index → title map.
     */
    private static String replaceSourceLine(String answer, int index, String canonicalLine) {
        Pattern pattern = Pattern.compile("(?m)^\\s*(?:[-*+]\\s+)?\\[" + index + "\\]\\s+.+$");
        return pattern.matcher(answer).replaceFirst(
                Matcher.quoteReplacement(canonicalLine));
    }

    private boolean hasFileName(String fileName) {
        String normalized = normalizePath(fileName);
        return sourcePaths.stream().anyMatch(p -> p.equals(normalized) || p.endsWith("/" + normalized));
    }

    private static boolean isReadFileTool(String name) {
        if (name == null) {
            return false;
        }
        String normalized = name.toLowerCase(Locale.ROOT).replace("-", "_");
        return normalized.equals("read_file");
    }

    private static boolean isWikiTool(String name) {
        if (name == null) {
            return false;
        }
        return name.toLowerCase(Locale.ROOT).replace("-", "_").startsWith("wiki_");
    }

    private static void recordReadFile(String data, Builder builder) {
        try {
            JsonNode root = MAPPER.readTree(data);
            String filePath = root.path("filePath").asText("");
            if (root.path("error").asBoolean(false)) {
                builder.failedPath(filePath);
                return;
            }
            builder.sourcePath(filePath);
            String content = root.path("content").asText("");
            recordSymbols(content, builder);
        } catch (Exception ignored) {
            recordPlainTextEvidence(data, builder);
        }
    }

    private static void recordPlainTextEvidence(String text, Builder builder) {
        Matcher matcher = JAVA_PATH.matcher(text);
        while (matcher.find()) {
            builder.sourcePath(matcher.group());
        }
        recordSymbols(text, builder);
    }

    private static void recordWikiEvidence(String text, Builder builder) {
        if (text == null || text.isBlank()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(text);
            String rootKbId = root.path("kbId").asText("");
            recordWikiArray(root.path("chunks"), builder, "source", rootKbId);
            recordWikiArray(root.path("sourceExcerpts"), builder, "source", rootKbId);
            recordWikiArray(root.path("pages"), builder, "wiki", rootKbId);
            String title = root.path("title").asText("");
            String rawTitle = root.path("rawTitle").asText("");
            if (!title.isBlank()) {
                builder.wikiPageTitle(title);
                builder.wikiCitation(new WikiCitation(
                        1, "", title, "", null, rootKbId, "",
                        root.path("slug").asText(""), "wiki", root.path("content").asText("")));
            }
            if (!rawTitle.isBlank()) {
                builder.wikiPageTitle(rawTitle);
                builder.wikiCitation(new WikiCitation(
                        1, "", rawTitle, "", null, "", "", "", "source", root.path("snippet").asText("")));
            }
        } catch (Exception ignored) {
        }
    }

    private static void recordWikiArray(
            JsonNode nodes, Builder builder, String fallbackCitationType, String fallbackKbId) {
        if (!nodes.isArray()) {
            return;
        }
        int ordinal = 1;
        for (JsonNode node : nodes) {
            int index = node.path("index").isInt() ? node.path("index").asInt() : ordinal;
            String title = firstNonBlank(node.path("rawTitle").asText(""), node.path("title").asText(""));
            String chunkId = node.path("chunkId").asText("");
            String section = node.path("section").asText("");
            Integer pageNumber = node.hasNonNull("pageNumber") ? node.path("pageNumber").asInt() : null;
            String kbId = node.path("kbId").asText(fallbackKbId == null ? "" : fallbackKbId);
            String rawId = node.path("rawId").asText("");
            String slug = node.path("slug").asText("");
            String citationType = node.path("citationType").asText(fallbackCitationType);
            String excerpt = firstNonBlank(node.path("snippet").asText(""), node.path("content").asText(""));
            if (!title.isBlank()) {
                builder.wikiPageTitle(title);
            }
            if (!chunkId.isBlank()) {
                builder.wikiChunkId(chunkId);
            }
            if (!title.isBlank() || !chunkId.isBlank()) {
                builder.wikiCitation(new WikiCitation(
                        index,
                        chunkId,
                        title,
                        section,
                        pageNumber,
                        kbId,
                        rawId,
                        slug,
                        citationType,
                        excerpt));
            }
            ordinal++;
        }
    }

    private static String extractFollowingSourceExcerpt(String context, int start) {
        if (context == null || start < 0 || start >= context.length()) {
            return "";
        }
        Matcher matcher = SOURCE_EXCERPT.matcher(context.substring(start));
        return matcher.find() ? matcher.group(1).replaceAll("\\s+", " ").trim() : "";
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : (second == null ? "" : second);
    }

    private static Map<String, String> parseSourceMetadata(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        for (String pair : raw.split("&")) {
            int separator = pair.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String key = pair.substring(0, separator);
            String value = pair.substring(separator + 1);
            try {
                result.put(key, URLDecoder.decode(value, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
                // Ignore only the malformed pair; retain other metadata.
            }
        }
        return result;
    }

    private static void recordSymbols(String text, Builder builder) {
        Matcher matcher = DECLARED_TYPE.matcher(text);
        while (matcher.find()) {
            builder.symbol(matcher.group(1));
        }
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        String normalized = path.replace('\\', '/').trim();
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        return normalized;
    }

    private static final class Builder {
        private final LinkedHashSet<String> sourcePaths = new LinkedHashSet<>();
        private final LinkedHashSet<String> sourceSymbols = new LinkedHashSet<>();
        private final LinkedHashSet<String> failedPaths = new LinkedHashSet<>();
        private final LinkedHashSet<String> wikiPageTitles = new LinkedHashSet<>();
        private final LinkedHashSet<String> wikiChunkIds = new LinkedHashSet<>();
        private final LinkedHashSet<WikiCitation> wikiCitations = new LinkedHashSet<>();

        void sourcePath(String path) {
            String normalized = normalizePath(path);
            if (normalized.isBlank()) {
                return;
            }
            sourcePaths.add(normalized);
            String fileName = Path.of(normalized).getFileName() != null
                    ? Path.of(normalized).getFileName().toString() : normalized;
            if (fileName.endsWith(".java")) {
                sourceSymbols.add(fileName.substring(0, fileName.length() - ".java".length()));
            }
        }

        void symbol(String symbol) {
            if (symbol != null && !symbol.isBlank()) {
                sourceSymbols.add(symbol.trim());
            }
        }

        void failedPath(String path) {
            String normalized = normalizePath(path);
            if (!normalized.isBlank()) {
                failedPaths.add(normalized);
            }
        }

        void wikiPageTitle(String title) {
            if (title != null && !title.isBlank()) {
                wikiPageTitles.add(title.trim());
            }
        }

        void wikiChunkId(String chunkId) {
            if (chunkId != null && !chunkId.isBlank()) {
                wikiChunkIds.add(chunkId.trim());
            }
        }

        void wikiCitation(WikiCitation citation) {
            if (citation == null || citation.index() < 1) {
                return;
            }
            WikiCitation normalized = citation.normalized();
            boolean duplicateEvidence = false;
            boolean indexCollision = false;
            for (WikiCitation existing : wikiCitations) {
                duplicateEvidence |= sameEvidence(existing, normalized);
                indexCollision |= existing.index() == normalized.index();
            }
            if (duplicateEvidence) {
                return;
            }
            if (indexCollision) {
                int nextIndex = wikiCitations.stream()
                        .mapToInt(WikiCitation::index)
                        .max()
                        .orElse(0) + 1;
                normalized = normalized.withIndex(nextIndex);
            }
            wikiCitations.add(normalized);
        }

        private static boolean sameEvidence(WikiCitation left, WikiCitation right) {
            if ("wiki".equalsIgnoreCase(left.citationType())
                    && "wiki".equalsIgnoreCase(right.citationType())
                    && !left.kbId().isBlank() && !left.slug().isBlank()
                    && !right.kbId().isBlank() && !right.slug().isBlank()) {
                return left.kbId().equalsIgnoreCase(right.kbId())
                        && left.slug().equalsIgnoreCase(right.slug());
            }
            if (!left.chunkId().isBlank() && !right.chunkId().isBlank()) {
                return left.chunkId().equals(right.chunkId())
                        && left.kbId().equalsIgnoreCase(right.kbId());
            }
            return left.citationType().equalsIgnoreCase(right.citationType())
                    && !left.title().isBlank()
                    && left.title().equalsIgnoreCase(right.title())
                    && left.section().equalsIgnoreCase(right.section())
                    && left.kbId().equalsIgnoreCase(right.kbId());
        }

        SourceEvidenceLedger build() {
            return new SourceEvidenceLedger(sourcePaths, sourceSymbols, failedPaths,
                    wikiPageTitles, wikiChunkIds, wikiCitations);
        }
    }

    public record WikiCitation(
            int index,
            String chunkId,
            String title,
            String section,
            Integer pageNumber,
            String kbId,
            String rawId,
            String slug,
            String citationType,
            String excerpt) implements Serializable {
        WikiCitation normalized() {
            return new WikiCitation(index,
                    chunkId == null ? "" : chunkId.trim(),
                    title == null ? "" : title.trim(),
                    section == null ? "" : section.trim(),
                    pageNumber,
                    kbId == null ? "" : kbId.trim(),
                    rawId == null ? "" : rawId.trim(),
                    slug == null ? "" : slug.trim(),
                    citationType == null ? "" : citationType.trim(),
                    excerpt == null ? "" : excerpt.trim());
        }

        WikiCitation withIndex(int newIndex) {
            return new WikiCitation(newIndex, chunkId, title, section, pageNumber,
                    kbId, rawId, slug, citationType, excerpt);
        }

        String sourceLine() {
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(index).append("] ");
            sb.append(title == null || title.isBlank() ? "chunkId=" + chunkId : title);
            if (section != null && !section.isBlank()) {
                sb.append(" - ").append(section);
            }
            if (pageNumber != null) {
                sb.append(" - page ").append(pageNumber);
            }
            String metadata = sourceMetadata();
            if (!metadata.isBlank()) {
                sb.append(" <!--mate-source:").append(metadata).append("-->");
            }
            return sb.toString();
        }

        private String sourceMetadata() {
            boolean actionableSource = kbId != null && !kbId.isBlank()
                    && rawId != null && !rawId.isBlank();
            boolean actionableWiki = kbId != null && !kbId.isBlank()
                    && slug != null && !slug.isBlank();
            if (!actionableSource && !actionableWiki) {
                return "";
            }
            List<String> pairs = new ArrayList<>();
            addMetadata(pairs, "type", citationType);
            addMetadata(pairs, "kbId", kbId);
            addMetadata(pairs, "rawId", rawId);
            addMetadata(pairs, "chunkId", chunkId);
            addMetadata(pairs, "slug", slug);
            if (pageNumber != null) {
                pairs.add("pageNumber=" + pageNumber);
            }
            return String.join("&", pairs);
        }

        private static void addMetadata(
                List<String> pairs, String key, String value) {
            if (value == null || value.isBlank()) return;
            pairs.add(key + "=" + java.net.URLEncoder.encode(
                    value, java.nio.charset.StandardCharsets.UTF_8));
        }

        boolean matchesSourceLine(String line) {
            if (line == null || line.isBlank()) {
                return false;
            }
            if (title != null && !title.isBlank() && line.contains(title)) {
                return true;
            }
            return chunkId != null && !chunkId.isBlank() && line.contains(chunkId);
        }
    }

    public record Validation(boolean valid, List<String> unsupportedReferences) {
        public static Validation ok() {
            return new Validation(true, List.of());
        }
    }
}
