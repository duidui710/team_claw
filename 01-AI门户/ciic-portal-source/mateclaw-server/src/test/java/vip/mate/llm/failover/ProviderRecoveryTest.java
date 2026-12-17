package vip.mate.llm.failover;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import vip.mate.llm.failover.probe.OpenAiCompatibleListModelsProbe;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.repository.ModelProviderMapper;
import vip.mate.llm.service.ModelConfigService;
import vip.mate.llm.service.ModelDiscoveryService;
import vip.mate.llm.service.ModelProviderService;

import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProviderRecoveryTest {
    private static final String ID = "deepseek-v4-flash-2";
    private static final String OK = """
            {"choices":[{"message":{"role":"assistant","content":"ok"}}]}
            """;
    private record Task(int delay, Runnable run) {}
    private final ArrayDeque<Task> pending = new ArrayDeque<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final AvailableProviderPool pool = new AvailableProviderPool();
    private final ModelProviderEntity provider = new ModelProviderEntity();
    private HttpServer gateway;
    private ModelDiscoveryService discovery;
    private ProviderInitProbe init;
    private volatile int status = 400;
    private volatile String body = "{\"error\":\"secret-fixture\"}";

    @BeforeEach
    void setup() throws Exception {
        gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/", x -> {
            try (x) {
                var headers = x.getRequestHeaders();
                byte[] bytes = x.getRequestBody().readAllBytes();
                requests.add(x.getRequestMethod() + " " + x.getRequestURI() + " " + x.getProtocol() + " "
                        + headers.getFirst("Transfer-Encoding") + " "
                        + Integer.toString(bytes.length).equals(headers.getFirst("Content-Length")) + " "
                        + "Bearer secret-fixture".equals(headers.getFirst("Authorization")));
                x.getResponseHeaders().set("Content-Type", "application/json");
                x.getResponseHeaders().set("X-Ca-Request-Id", "gateway-123");
                byte[] reply = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                x.sendResponseHeaders(status, reply.length);
                x.getResponseBody().write(reply);
            }
        });
        gateway.start();
        provider.setProviderId(ID);
        provider.setBaseUrl("http://127.0.0.1:" + gateway.getAddress().getPort() + "/llm/apis/ais-v2/");
        provider.setEnabled(true);
        provider.setIsCustom(true);
        provider.setSupportModelDiscovery(false);
        provider.setApiKey("secret-fixture");
        provider.setChatModel("OpenAIChatModel");
        var model = new ModelConfigEntity();
        model.setEnabled(true);
        model.setModelType("chat");
        model.setModelName(ID);
        var mapper = mock(ModelProviderMapper.class);
        when(mapper.selectList(null)).thenReturn(List.of(provider));
        when(mapper.selectById(ID)).thenReturn(provider);
        var providers = mock(ModelProviderService.class);
        when(providers.getProviderConfig(ID)).thenReturn(provider);
        when(providers.isProviderConfigured(ID)).thenReturn(true);
        when(providers.hasUsableApiKey("secret-fixture")).thenReturn(true);
        var cfg = mock(ModelConfigService.class);
        when(cfg.listModelsByProvider(ID)).thenReturn(List.of(model));
        discovery = new ModelDiscoveryService(providers, cfg, new ObjectMapper(), null);
        init = new ProviderInitProbe(mapper, providers, pool, List.of(new OpenAiCompatibleListModelsProbe(cfg, discovery))) {
            @Override void schedule(Runnable task, int seconds) { pending.add(new Task(seconds, task)); }
        };
    }

    @AfterEach
    void cleanup() {
        init.stop();
        gateway.stop(0);
    }

    private void advance(int seconds) {
        assertEquals(1, pending.size());
        Task next = pending.remove();
        assertEquals(seconds, next.delay());
        next.run().run();
    }

    @Test
    void delayedStartupAndFixedLengthRecovery() {
        init.onApplicationReady();
        assertTrue(requests.isEmpty());
        assertFalse(init.hasBeenProbed(ID));
        advance(15);
        assertFalse(pool.contains(ID));
        assertFalse(pool.snapshot().get(ID).message().contains("secret-fixture"));
        status = 200;
        body = OK;
        advance(5);
        assertTrue(pool.contains(ID));
        assertTrue(pending.isEmpty());
        assertEquals(2, requests.size());
        for (String req : requests) {
            assertEquals("POST /llm/apis/ais-v2/chat/completions HTTP/1.1 null true true", req);
        }
    }

    @Test
    void badRequestStopsAfterFourCalls() {
        var failure = init.probeOne(ID);
        assertEquals(400, failure.httpStatus());
        assertEquals("gateway-123", failure.requestId());
        advance(5);
        advance(15);
        advance(30);
        assertEquals(4, requests.size());
        assertTrue(pending.isEmpty());
        assertFalse(pool.contains(ID));
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 502, 503})
    void persistentTransientFailuresRecoverInBackground(int http) {
        status = http;
        init.probeAllConfigured();
        advance(5);
        advance(15);
        advance(30);
        assertFalse(pool.contains(ID));
        status = 200;
        body = OK;
        advance(300);
        assertTrue(pool.contains(ID));
        assertTrue(pending.isEmpty());
    }

    @Test
    void connectionRefusedIsRetryable() {
        gateway.stop(0);
        assertTrue(init.probeOne(ID).transportFailure());
        assertEquals(5, pending.getFirst().delay());
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void authErrorsDoNotRetry(int http) {
        status = http;
        var result = init.probeOne(ID);
        assertTrue(result.errorMessage().contains("鉴权"));
        assertFalse(result.errorMessage().contains("secret-fixture"));
        assertTrue(pending.isEmpty());
    }

    @Test
    void manualSuccessSupersedesRetry() {
        init.probeAllConfigured();
        status = 200;
        body = OK;
        assertTrue(init.probeOne(ID).success());
        status = 400;
        advance(5);
        assertEquals(2, requests.size());
        assertTrue(pool.contains(ID));
    }

    @Test
    void configurationRefreshSupersedesScheduledRetry() {
        init.probeAllConfigured();
        status = 200;
        body = OK;
        init.probeAllConfigured();
        status = 400;
        advance(5);
        assertEquals(2, requests.size());
        assertTrue(pool.contains(ID));
    }

    @Test
    void disabledProviderIsNotRetried() {
        init.probeAllConfigured();
        provider.setEnabled(false);
        advance(5);
        assertEquals(1, requests.size());
        assertFalse(pool.contains(ID));
    }

    @Test
    void runtimeEvictionTakesPrecedence() {
        init.probeAllConfigured();
        pool.remove(ID, AvailableProviderPool.RemovalSource.AUTH_ERROR, "rejected");
        advance(5);
        assertEquals(1, requests.size());
        assertEquals(AvailableProviderPool.RemovalSource.AUTH_ERROR, pool.snapshot().get(ID).source());
    }

    @Test
    void manualSuccessBeforeDelayedStartupWins() {
        init.onApplicationReady();
        status = 200;
        body = OK;
        assertTrue(init.probeOne(ID).success());
        advance(15);
        assertEquals(1, requests.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-json", "{}", "{\"error\":{}}", "{\"choices\":[]}",
            "{\"choices\":[{\"message\":{\"content\":\" \"}}]}",
            "{\"choices\":[{\"message\":{\"content\":\"ok\"}}],\"code\":400}"})
    void malformedSuccessDoesNotEnterPool(String response) {
        status = 200;
        body = response;
        assertFalse(init.probeOne(ID).success());
        assertFalse(pool.contains(ID));
        assertTrue(pending.isEmpty());
    }

    @Test
    void truncatedReasoningIsValidButNotExposed() {
        status = 200;
        body = """
                {"choices":[{"message":{"content":"","reasoning_content":"hidden"},"finish_reason":"length"}]}
                """;
        var result = discovery.testModel(ID, ID);
        assertTrue(result.isSuccess());
        assertEquals("连接正常", result.getMessage());
        assertEquals("gateway-123", result.getGatewayRequestId());
    }
}
