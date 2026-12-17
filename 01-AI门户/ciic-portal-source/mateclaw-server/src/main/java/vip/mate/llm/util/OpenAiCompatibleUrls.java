package vip.mate.llm.util;

import java.net.URI;
import java.util.regex.Pattern;

/** Shared version detection for runtime calls, probes, discovery and embeddings. */
public final class OpenAiCompatibleUrls {
    private static final Pattern VERSIONED_PATH = Pattern.compile(".*(?:/|-)v\\d+/?$");
    private OpenAiCompatibleUrls() {}

    public static boolean hasVersionedPath(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return false;
        try {
            String path = URI.create(baseUrl.trim()).getPath();
            return path != null && VERSIONED_PATH.matcher(path).matches();
        } catch (IllegalArgumentException ignored) {
            return false; // The caller retains responsibility for validating its base URL.
        }
    }
}
