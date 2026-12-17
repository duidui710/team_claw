package vip.mate.llm.embedding;

import com.alibaba.cloud.ai.autoconfigure.dashscope.DashScopeConnectionProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.service.ModelProviderService;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmbeddingModelFactoryHttpTest {

    private static final String PROVIDER_ID = "company-embedding-test";
    private static final String API_KEY = "sk-test-only";
    private static final String RESPONSE = """
            {"object":"list","model":"qwen3-embedding-4b","data":[
              {"object":"embedding","index":0,"embedding":[0.1,0.2]}
            ],"usage":{"prompt_tokens":1,"total_tokens":1}}
            """;

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> protocol = new AtomicReference<>();
    private final AtomicReference<String> upgrade = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void connectivityTestSendsJsonBodyOverHttp11() throws Exception {
        startServer(200);
        EmbeddingModel model = factory().buildForTest(config());

        model.call(new EmbeddingRequest(List.of("test"), null));

        assertEquals(1, requests.get());
        assertEquals("HTTP/1.1", protocol.get());
        assertNull(upgrade.get(), "Embedding calls must not attempt an h2c upgrade");
        assertEquals("Bearer " + API_KEY, authorization.get());
        JsonNode json = new ObjectMapper().readTree(body.get());
        assertEquals("qwen3-embedding-4b", json.path("model").asText());
        assertEquals("test", json.path("input").get(0).asText());
    }

    @Test
    void connectivityTestDoesNotRetryUpstreamFailure() throws Exception {
        startServer(500);
        EmbeddingModel model = factory().buildForTest(config());

        assertThrows(RuntimeException.class,
                () -> model.call(new EmbeddingRequest(List.of("test"), null)));

        assertEquals(1, requests.get());
    }

    @Test
    void normalEmbeddingCallsAlsoUseHttp11() throws Exception {
        startServer(200);
        EmbeddingModel model = factory().build(config());

        model.call(new EmbeddingRequest(List.of("test"), null));

        assertEquals("HTTP/1.1", protocol.get());
        assertNull(upgrade.get());
    }

    private void startServer(int status) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/llm/apis/ais-v2/embeddings", exchange -> {
            requests.incrementAndGet();
            protocol.set(exchange.getProtocol());
            upgrade.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = (status == 200 ? RESPONSE : "{\"error\":{\"message\":\"upstream failed\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.length);
            try (var output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
    }

    private EmbeddingModelFactory factory() {
        ModelProviderEntity provider = new ModelProviderEntity();
        provider.setProviderId(PROVIDER_ID);
        provider.setChatModel("OpenAIChatModel");
        provider.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/llm/apis/ais-v2");
        provider.setApiKey(API_KEY);
        provider.setRequireApiKey(true);

        ModelProviderService providerService = mock(ModelProviderService.class);
        when(providerService.getProviderConfig(PROVIDER_ID)).thenReturn(provider);
        when(providerService.isProviderConfigured(PROVIDER_ID)).thenReturn(true);
        when(providerService.hasUsableApiKey(API_KEY)).thenReturn(true);
        when(providerService.readProviderGenerateKwargs(provider)).thenReturn(Map.of());
        return new EmbeddingModelFactory(providerService, mock(DashScopeConnectionProperties.class));
    }

    private ModelConfigEntity config() {
        ModelConfigEntity config = new ModelConfigEntity();
        config.setId(1L);
        config.setProvider(PROVIDER_ID);
        config.setModelName("qwen3-embedding-4b");
        config.setModelType("embedding");
        return config;
    }
}
