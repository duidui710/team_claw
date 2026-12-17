package vip.mate.llm.chatmodel;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.http.*;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.http.codec.HttpMessageWriter;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.reactive.function.BodyInserter;
import org.springframework.web.reactive.function.client.*;
import reactor.core.publisher.Mono;
import vip.mate.llm.model.ModelProviderEntity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LlmLoggingPrivacyTest {
    private static final String SECRET = "PRIVATE_DIALOGUE_72819";
    private static final String TOKEN = "PRIVATE_API_TOKEN_97123";
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Map<Logger, Level> levels = new HashMap<>();

    @BeforeEach
    void captureAllLevels() {
        appender.start();
        for (Class<?> type : List.of(OpenAiCompatibleChatModelBuilder.class, RateLimitDiagnosticInterceptor.class,
                RateLimitDiagnosticExchangeFilter.class)) {
            Logger logger = (Logger) LoggerFactory.getLogger(type);
            levels.put(logger, logger.getLevel());
            logger.setLevel(Level.TRACE);
            logger.addAppender(appender);
        }
    }

    @AfterEach
    void cleanup() {
        levels.forEach((logger, level) -> { logger.detachAppender(appender); logger.setLevel(level); });
        appender.stop();
    }

    private String logs() {
        String text = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertFalse(text.contains(SECRET));
        assertFalse(text.contains(TOKEN));
        assertTrue(appender.list.stream().allMatch(event -> event.getThrowableProxy() == null));
        return text;
    }

    @Test
    void requestLogsOnlyMetadataEvenAtTraceLevel() throws Exception {
        var mapper = new ObjectMapper();
        var request = mapper.readValue("""
                {"model":"company-model","stream":true,"messages":[
                  {"role":"system","content":"PRIVATE_DIALOGUE_72819-system"},
                  {"role":"user","content":"PRIVATE_DIALOGUE_72819-user PRIVATE_API_TOKEN_97123"}],
                 "tools":[{"type":"function","function":{"name":"lookup","description":"PRIVATE_DIALOGUE_72819-tool",
                     "parameters":{"type":"object"}}}]}
                """, OpenAiApi.ChatCompletionRequest.class);
        String before = mapper.writeValueAsString(request);
        var provider = new ModelProviderEntity();
        provider.setProviderId("company");
        provider.setApiKey(TOKEN);
        new OpenAiCompatibleChatModelBuilder(null, mapper, null, null, null).logOpenAiRequest(provider, request);
        String text = logs();
        assertTrue(text.contains("provider=company"));
        assertTrue(text.contains("model=company-model"));
        assertTrue(text.contains("messages=2"));
        assertTrue(text.contains("tools=1"));
        assertEquals(before, mapper.writeValueAsString(request));
        assertTrue(before.contains(SECRET));
    }

    @Test
    void providerErrorBodyAndStatusTextAreNotLogged() {
        var provider = new ModelProviderEntity();
        provider.setProviderId("company");
        var error = WebClientResponseException.create(400, SECRET,
                HttpHeaders.EMPTY, (SECRET + TOKEN).getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        new OpenAiCompatibleChatModelBuilder(null, new ObjectMapper(), null, null, null).logOpenAiError(provider, error);
        assertTrue(logs().contains("status=400"));
        assertTrue(error.getResponseBodyAsString().contains(SECRET));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer ", "Basic ", "custom "})
    void sync429KeepsPayloadUnchangedWithoutLoggingBodyOrCredentials(String authScheme) throws Exception {
        HttpRequest request = mock(HttpRequest.class);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, authScheme + TOKEN);
        headers.set("x-app", SECRET);
        when(request.getHeaders()).thenReturn(headers);
        byte[] body = ("{\"messages\":[\"" + SECRET + "\"]}").getBytes(StandardCharsets.UTF_8);
        byte[] before = body.clone();
        ClientHttpResponse response = mock(ClientHttpResponse.class);
        when(response.getStatusCode()).thenReturn(HttpStatus.TOO_MANY_REQUESTS);
        HttpHeaders limits = new HttpHeaders();
        limits.set("retry-after", "30");
        when(response.getHeaders()).thenReturn(limits);
        ClientHttpRequestExecution execution = (actualRequest, actualBody) -> {
            assertSame(request, actualRequest);
            assertSame(body, actualBody);
            return response;
        };
        assertSame(response, new RateLimitDiagnosticInterceptor().intercept(request, body, execution));
        assertArrayEquals(before, body);
        String text = logs();
        assertTrue(text.contains("bytes=" + body.length));
        assertTrue(text.contains("retry-after=30"));
        assertTrue(text.contains("authorization=<redacted>"));
        assertEquals(authScheme + TOKEN, headers.getFirst(HttpHeaders.AUTHORIZATION));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 429})
    void streamingFilterPreservesRequestBodyHeadersAndResponse(int status) {
        ClientRequest request = ClientRequest.create(HttpMethod.POST, URI.create("http://localhost/model"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body(org.springframework.web.reactive.function.BodyInserters.fromValue(Map.of("messages", List.of(SECRET)))).build();
        ClientResponse response = ClientResponse.create(HttpStatusCode.valueOf(status))
                .header("retry-after", "5").body(SECRET + "-response").build();
        ExchangeFunction next = actual -> {
            assertSame(request, actual);
            assertEquals("Bearer " + TOKEN, actual.headers().getFirst(HttpHeaders.AUTHORIZATION));
            var output = new MockClientHttpRequest(HttpMethod.POST, URI.create("http://localhost/model"));
            actual.body().insert(output, new BodyInserter.Context() {
                public List<HttpMessageWriter<?>> messageWriters() { return ExchangeStrategies.withDefaults().messageWriters(); }
                public Optional<ServerHttpRequest> serverRequest() { return Optional.empty(); }
                public Map<String, Object> hints() { return Map.of(); }
            }).block();
            assertTrue(output.getBodyAsString().block().contains(SECRET));
            return Mono.just(response);
        };
        ClientResponse actual = new RateLimitDiagnosticExchangeFilter().filter(request, next).block();
        assertSame(response, actual);
        assertEquals(SECRET + "-response", actual.bodyToMono(String.class).block());
        String text = logs();
        if (status == 429) assertTrue(text.contains("retry-after=5"));
        else assertTrue(text.isEmpty());
    }
}
