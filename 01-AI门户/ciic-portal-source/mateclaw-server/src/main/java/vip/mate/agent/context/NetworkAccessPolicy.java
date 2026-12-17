package vip.mate.agent.context;

import org.springframework.ai.tool.ToolCallback;

import java.util.Locale;
import java.util.Set;

/** Identifies tools that can retrieve content from the public internet. */
public final class NetworkAccessPolicy {
    private static final Set<String> EXACT_NAMES = Set.of(
            "web_search", "search", "search_web", "browser_use", "$web_search");
    private static final Set<String> NAME_MARKERS = Set.of(
            "web_search", "search_web", "internet_search", "browser", "crawl", "scrape",
            "web_fetch", "fetch_url", "http_get", "url_reader", "exa");
    private static final Set<String> DESCRIPTION_MARKERS = Set.of(
            "search the internet", "search the web", "web search", "internet search",
            "browse the web", "public page content", "fetch url", "网页搜索", "联网搜索");

    private NetworkAccessPolicy() {}

    public static boolean isInternetRetrievalTool(ToolCallback callback) {
        if (callback == null || callback.getToolDefinition() == null) return false;
        return isInternetRetrievalTool(
                callback.getToolDefinition().name(), callback.getToolDefinition().description());
    }

    public static boolean isInternetRetrievalTool(String name, String description) {
        String normalizedName = normalize(name);
        if (EXACT_NAMES.contains(normalizedName)) return true;
        if (NAME_MARKERS.stream().anyMatch(normalizedName::contains)) return true;
        String normalizedDescription = normalize(description);
        return DESCRIPTION_MARKERS.stream().anyMatch(normalizedDescription::contains);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
    }
}
