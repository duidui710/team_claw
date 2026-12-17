package vip.mate.tool.search;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchResultTest {

    @Test
    void rendersARealClickableMarkdownCitation() {
        SearchResult result = SearchResult.builder()
                .title("Example [News]")
                .url("https://example.com/news?id=1")
                .source("example.com")
                .date("2026-08-02")
                .snippet("Summary")
                .build();

        assertThat(result.toMarkdown())
                .startsWith("[Example \\[News\\]](<https://example.com/news?id=1>)")
                .contains("example.com | 2026-08-02")
                .contains("Summary")
                .doesNotContain("🔗");
    }

    @Test
    void keepsResultsWithoutAUrlAsPlainTitles() {
        SearchResult result = SearchResult.builder().title("No link").build();
        assertThat(result.toMarkdown()).startsWith("**No link**");
    }
}
