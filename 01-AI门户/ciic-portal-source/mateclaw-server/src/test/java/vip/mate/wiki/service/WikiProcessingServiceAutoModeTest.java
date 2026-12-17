package vip.mate.wiki.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WikiProcessingServiceAutoModeTest {

    @Test
    void parsesWikiJsonResponse() {
        assertThat(WikiProcessingService.parseAutomaticIngestMode(
                "```json\n{\"mode\":\"wiki\",\"reason\":\"适合知识页\"}\n```"))
                .isEqualTo("wiki");
    }

    @Test
    void parsesStandardJsonResponse() {
        assertThat(WikiProcessingService.parseAutomaticIngestMode(
                "{\"mode\": \"standard\", \"reason\": \"需要保留条款\"}"))
                .isEqualTo("standard");
    }

    @Test
    void acceptsPlainWikiButFallsBackSafelyForAmbiguousResponses() {
        assertThat(WikiProcessingService.parseAutomaticIngestMode("wiki")).isEqualTo("wiki");
        assertThat(WikiProcessingService.parseAutomaticIngestMode("建议使用 wiki 模式"))
                .isEqualTo("standard");
        assertThat(WikiProcessingService.parseAutomaticIngestMode(null)).isEqualTo("standard");
    }
}
