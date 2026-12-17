package vip.mate.wiki.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lenient parser for JSON returned by Wiki-generation models.
 *
 * <p>Models occasionally emit otherwise valid JSON with unescaped quotation
 * marks inside Chinese prose (for example {@code "三重一大"}) or omit a comma
 * between two pretty-printed fields. Those formatting defects should not make
 * an otherwise usable ingestion result fail.
 */
final class WikiLlmJsonParser {

    private static final Pattern LEADING_FENCE =
            Pattern.compile("^\\s*```(?:json)?\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_FENCE =
            Pattern.compile("\\s*```\\s*$");
    private static final Pattern CONTROL_CHARS =
            Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]");

    private WikiLlmJsonParser() {
    }

    static JsonNode parse(ObjectMapper mapper, String response) {
        if (mapper == null || response == null || response.isBlank()) {
            return null;
        }

        String cleaned = TRAILING_FENCE.matcher(
                LEADING_FENCE.matcher(response.trim()).replaceFirst(""))
                .replaceFirst("")
                .trim();
        cleaned = CONTROL_CHARS.matcher(cleaned).replaceAll("");

        List<String> candidates = new ArrayList<>();
        candidates.add(cleaned);
        String extracted = extractObject(cleaned);
        if (extracted != null && !extracted.equals(cleaned)) {
            candidates.add(extracted);
        }

        for (String candidate : candidates) {
            JsonNode direct = read(mapper, candidate);
            if (direct != null) {
                return direct;
            }

            String repairedQuotes = escapeUnescapedInnerQuotes(candidate);
            JsonNode quoteRepaired = read(mapper, repairedQuotes);
            if (quoteRepaired != null) {
                return quoteRepaired;
            }

            String repairedSeparators = repairMissingSeparators(repairedQuotes);
            JsonNode fullyRepaired = read(mapper, repairedSeparators);
            if (fullyRepaired != null) {
                return fullyRepaired;
            }
        }
        return null;
    }

    private static JsonNode read(ObjectMapper mapper, String candidate) {
        try {
            return mapper.readTree(candidate);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractObject(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return start >= 0 && end > start ? text.substring(start, end + 1) : null;
    }

    /**
     * Escapes a quote encountered inside a JSON string unless the following
     * non-whitespace character proves that it closes the current JSON token.
     */
    private static String escapeUnescapedInnerQuotes(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (!inString) {
                out.append(ch);
                if (ch == '"') {
                    inString = true;
                }
                continue;
            }
            if (escaped) {
                out.append(ch);
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                out.append(ch);
                escaped = true;
                continue;
            }
            if (ch != '"') {
                out.append(ch);
                continue;
            }

            char next = nextNonWhitespace(text, i + 1);
            if (next == '\0' || next == ':' || next == ',' || next == '}' || next == ']'
                    || (next == '"' && looksLikeNextObjectKey(text, i + 1))) {
                out.append(ch);
                inString = false;
            } else {
                out.append('\\').append(ch);
            }
        }
        return out.toString();
    }

    private static char nextNonWhitespace(String text, int start) {
        for (int i = start; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (!Character.isWhitespace(ch)) {
                return ch;
            }
        }
        return '\0';
    }

    /**
     * Detects a missing-comma boundary such as
     * {@code "summary":"..."\n"page_type":"process"}. The quote after the
     * newline begins an object key, so the preceding quote must close the
     * value rather than be escaped as prose punctuation.
     */
    private static boolean looksLikeNextObjectKey(String text, int start) {
        int keyStart = start;
        while (keyStart < text.length() && Character.isWhitespace(text.charAt(keyStart))) {
            keyStart++;
        }
        if (keyStart >= text.length() || text.charAt(keyStart) != '"') {
            return false;
        }
        boolean escaped = false;
        for (int i = keyStart + 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            if (ch == '"') {
                int afterKey = i + 1;
                while (afterKey < text.length() && Character.isWhitespace(text.charAt(afterKey))) {
                    afterKey++;
                }
                return afterKey < text.length() && text.charAt(afterKey) == ':';
            }
        }
        return false;
    }

    private static String repairMissingSeparators(String text) {
        String repaired = text
                // A closing string followed by the next pretty-printed key.
                .replaceAll("(\"\\s*)(?=\\r?\\n\\s*\"[^\"]+\"\\s*:)", "$1,")
                // Same defect when the model keeps both fields on one line.
                .replaceAll("(\"\\s+)(?=\"[^\"]+\"\\s*:)", "$1,")
                // Adjacent objects/arrays in a JSON array.
                .replaceAll("([}\\]])\\s*(?=[{\\[])", "$1,")
                // Trailing commas are another frequent LLM formatting artefact.
                .replaceAll(",\\s*([}\\]])", "$1");
        return repaired;
    }
}
