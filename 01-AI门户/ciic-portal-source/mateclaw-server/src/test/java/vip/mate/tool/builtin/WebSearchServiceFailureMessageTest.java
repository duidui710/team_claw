package vip.mate.tool.builtin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import vip.mate.system.model.SystemSettingsDTO;
import vip.mate.system.service.SystemSettingService;
import vip.mate.tool.search.*;

import java.net.http.HttpTimeoutException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WebSearchServiceFailureMessageTest {
    private final SystemSettingService settings = mock(SystemSettingService.class);
    private final SearchProviderRegistry registry = mock(SearchProviderRegistry.class);
    private final SearchProvider company = mock(SearchProvider.class);
    private final SystemSettingsDTO config = new SystemSettingsDTO();
    private final WebSearchService service = new WebSearchService(settings, registry, new SearchCache());

    @BeforeEach
    void setup() {
        config.setSearchEnabled(true);
        config.setSearchProvider("ciic");
        // Explicit company mode must remain exclusive even with an old fallback setting.
        config.setSearchFallbackEnabled(true);
        when(settings.getSearchSettings()).thenReturn(config);
        when(registry.getById("ciic")).thenReturn(company);
        when(company.id()).thenReturn("ciic");
        when(company.isAvailable(config)).thenReturn(true);
    }

    @ParameterizedTest
    @CsvSource({"CONFIGURATION,配置不完整", "TIMEOUT,请求超时", "AUTHENTICATION,鉴权失败",
            "RATE_LIMIT,请求过于频繁", "NETWORK,无法连接", "SERVICE,服务返回异常",
            "INVALID_RESPONSE,数据格式异常", "INTERRUPTED,请求已中断"})
    void classifiesCompanyFailuresWithoutExternalSuggestions(CiicSearchException.Reason reason, String expected) {
        when(company.search(any(SearchQuery.class), eq(config))).thenThrow(new CiicSearchException(reason));
        assertThat(service.search("测试")).contains(expected, "未取得搜索结果")
                .doesNotContain("Serper", "Tavily");
        verify(registry, never()).resolve(any());
        verify(registry, never()).allSorted();
    }

    @Test
    void missingCredentialsNeverFallBack() {
        when(company.isAvailable(config)).thenReturn(false);
        assertThat(service.search("测试")).contains("配置不完整");
        verify(company, never()).search(any(SearchQuery.class), any());
        verify(registry, never()).resolve(any());
        verify(registry, never()).allSorted();
    }

    @Test
    void missingProviderNeverFallsBack() {
        when(registry.getById("ciic")).thenReturn(null);
        assertThat(service.search("测试")).contains("配置不完整");
        verify(registry, never()).allSorted();
    }

    @Test
    void emptyResultsAreNotReportedAsServiceFailure() {
        when(company.search(any(SearchQuery.class), eq(config))).thenReturn(List.of());
        assertThat(service.search("测试")).contains("已完成", "未找到相关结果")
                .doesNotContain("服务返回异常", "Serper", "Tavily");
        verify(registry, never()).allSorted();
    }

    @Test
    void unexpectedFailureDoesNotExposeBackendMessage() {
        when(company.search(any(SearchQuery.class), eq(config)))
                .thenThrow(new IllegalStateException("secret-token https://internal/?authorization=signed"));
        assertThat(service.search("测试")).contains("服务返回异常")
                .doesNotContain("secret-token", "authorization", "internal");
    }

    @Test
    void recognizesWrappedTimeout() {
        when(company.search(any(SearchQuery.class), eq(config)))
                .thenThrow(new IllegalStateException(new HttpTimeoutException("secret endpoint")));
        assertThat(service.search("测试")).contains("请求超时").doesNotContain("secret endpoint");
    }

    @Test
    void successfulResultsRemainFormattedAndCached() {
        when(company.search(any(SearchQuery.class), eq(config))).thenReturn(List.of(SearchResult.builder()
                .title("结果").url("https://example.com").snippet("摘要").providerId("ciic").build()));
        assertThat(service.search("测试")).contains("结果", "EXTERNAL_SEARCH_RESULTS", "via ciic");
        assertThat(service.search("测试")).contains("cached", "结果");
        verify(company, times(1)).search(any(SearchQuery.class), eq(config));
    }

    @Test
    void disabledSearchDoesNotCallProvider() {
        config.setSearchEnabled(false);
        assertThat(service.search("测试")).contains("已关闭");
        verifyNoInteractions(registry);
    }
}
