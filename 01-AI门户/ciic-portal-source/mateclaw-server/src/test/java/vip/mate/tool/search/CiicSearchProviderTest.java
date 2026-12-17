package vip.mate.tool.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;
import vip.mate.system.model.SystemSettingsDTO;

import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CiicSearchProviderTest {

    @ParameterizedTest
    @CsvSource({"401,AUTHENTICATION", "403,AUTHENTICATION", "429,RATE_LIMIT", "408,TIMEOUT", "504,TIMEOUT", "500,SERVICE"})
    void classifiesHttpErrors(int status, CiicSearchException.Reason reason) {
        assertThat(CiicSearchException.httpStatus(status).reason()).isEqualTo(reason);
    }

    @ParameterizedTest
    @CsvSource({"401,AUTHENTICATION", "403,AUTHENTICATION", "429,RATE_LIMIT", "500,SERVICE"})
    void classifiesBusinessErrorsWithoutExposingResponse(String code, CiicSearchException.Reason reason) {
        assertThatThrownBy(() -> provider.parseResponse("{\"code\":\"" + code
                + "\",\"message\":\"private-token\"}", 5))
                .isInstanceOfSatisfying(CiicSearchException.class, e -> assertThat(e.reason()).isEqualTo(reason))
                .hasMessageNotContaining("private-token");
    }

    @Test
    void reportsInvalidEndpointAsConfigurationFailureWithoutNetworkCall() {
        environment.withProperty("CIIC_SEARCH_BASE_URL", "http://invalid.example/search");
        assertThatThrownBy(() -> provider.search("test", new SystemSettingsDTO()))
                .isInstanceOfSatisfying(CiicSearchException.class,
                        e -> assertThat(e.reason()).isEqualTo(CiicSearchException.Reason.CONFIGURATION));
    }

    @Test
    void falseSuccessIsAnErrorNotAnEmptyResult() {
        assertThatThrownBy(() -> provider.parseResponse(
                "{\"success\":false,\"err_code\":401,\"message\":\"private-token\"}", 5))
                .isInstanceOfSatisfying(CiicSearchException.class,
                        e -> assertThat(e.reason()).isEqualTo(CiicSearchException.Reason.AUTHENTICATION))
                .hasMessageNotContaining("private-token");
    }

    private final MockEnvironment environment = new MockEnvironment()
            .withProperty("CIIC_SEARCH_APP_ID", "test-app")
            .withProperty("CIIC_SEARCH_API_KEY", "test-key")
            .withProperty("CIIC_SEARCH_API_SECRET", "test-secret");
    private final CiicSearchProvider provider =
            new CiicSearchProvider(environment, new ObjectMapper());

    @Test
    void isAvailableOnlyWhenAllCredentialsExist() {
        assertThat(provider.isAvailable(new SystemSettingsDTO())).isTrue();
        CiicSearchProvider missingSecret = new CiicSearchProvider(
                new MockEnvironment()
                        .withProperty("CIIC_SEARCH_APP_ID", "test-app")
                        .withProperty("CIIC_SEARCH_API_KEY", "test-key"),
                new ObjectMapper());
        assertThat(missingSecret.isAvailable(new SystemSettingsDTO())).isFalse();
    }

    @Test
    void buildsSignedRequestWithoutPuttingSecretInUrl() {
        URI uri = provider.buildAuthorizedUri(
                URI.create(CiicSearchProvider.DEFAULT_BASE_URL),
                "test-key",
                "test-secret",
                "Wed, 23 Sep 2026 02:37:36 GMT");

        assertThat(uri.getScheme()).isEqualTo("https");
        assertThat(uri.getRawQuery()).contains("host=", "date=", "authorization=");
        assertThat(uri.toString()).doesNotContain("test-secret", "test-key");
    }

    @Test
    void parsesNestedAndJsonEncodedResults() throws Exception {
        String response = """
                {
                  "code": 0,
                  "data": {
                    "results": [
                      {
                        "title": "第一条",
                        "url": "https://example.com/one",
                        "content": "摘要一",
                        "source": "example.com",
                        "publish_time": "2026-09-24"
                      },
                      "{\\\"name\\\":\\\"第二条\\\",\\\"link\\\":\\\"https://example.com/two\\\",\\\"summary\\\":\\\"摘要二\\\"}"
                    ]
                  }
                }
                """;

        List<SearchResult> results = provider.parseResponse(response, 5);

        assertThat(results).hasSize(2);
        assertThat(results.get(0).getTitle()).isEqualTo("第一条");
        assertThat(results.get(0).getSnippet()).isEqualTo("摘要一");
        assertThat(results.get(0).getProviderId()).isEqualTo("ciic");
        assertThat(results.get(1).getUrl()).isEqualTo("https://example.com/two");
    }

    @Test
    void respectsRequestedResultLimitAndDeduplicatesUrls() throws Exception {
        String response = """
                {"code":0,"results":[
                  {"title":"A","url":"https://example.com/a","content":"1"},
                  {"title":"A duplicate","url":"https://example.com/a","content":"2"},
                  {"title":"B","url":"https://example.com/b","content":"3"}
                ]}
                """;

        assertThat(provider.parseResponse(response, 1))
                .extracting(SearchResult::getTitle)
                .containsExactly("A");
    }
}
