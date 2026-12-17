package vip.mate.llm.failover.probe;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import vip.mate.llm.failover.ProbeResult;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.model.TestResult;
import vip.mate.llm.service.ModelConfigService;
import vip.mate.llm.service.ModelDiscoveryService;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Locks down the URL-resolution rule for {@link OpenAiCompatibleListModelsProbe}:
 *
 * <ul>
 *   <li>Vendors that point at the API root (OpenAI / Kimi / DeepSeek) get
 *       {@code /v1/models} appended.</li>
 *   <li>Vendors that include a {@code /vN} segment in their Base URL
 *       (LMStudio's {@code /v1}, ZhipuAI's {@code /v4}, etc.) get only
 *       {@code /models} appended — preventing the {@code /v1/v1/models} or
 *       {@code /v4/v1/models} 404s the original implementation produced.</li>
 * </ul>
 */
class OpenAiCompatibleListModelsProbeTest {

    @Test
    @DisplayName("API-root base URL → append /v1/models (OpenAI / DeepSeek / Kimi)")
    void apiRootBaseGetsV1Models() {
        assertEquals("/v1/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://api.openai.com"));
        assertEquals("/v1/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://api.deepseek.com"));
        assertEquals("/v1/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://api.moonshot.cn"));
    }

    @Test
    @DisplayName("Base URL ends in /v1 → append only /models (LMStudio)")
    void v1SuffixGetsOnlyModels() {
        assertEquals("/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("http://localhost:1234/v1"));
    }

    @Test
    @DisplayName("Base URL ends in /v4 → append only /models (ZhipuAI)")
    void v4SuffixGetsOnlyModels() {
        assertEquals("/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://open.bigmodel.cn/api/paas/v4"));
    }

    @Test
    @DisplayName("Base URL ends in /v2 (hypothetical) → append only /models")
    void otherVersionSuffixGetsOnlyModels() {
        assertEquals("/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://example.com/api/v2"));
        assertEquals("/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://example.com/v3"));
        assertEquals("/models", OpenAiCompatibleListModelsProbe.resolveModelsPath("http://gateway/llm/apis/ais-v2/"));
        assertEquals("/v1/models", OpenAiCompatibleListModelsProbe.resolveModelsPath("http://gateway-v2"));
    }

    @Test
    @DisplayName("Base URL contains /vN mid-path but doesn't end with it → append /v1/models")
    void midPathVersionDoesNotMatch() {
        assertEquals("/v1/models",
                OpenAiCompatibleListModelsProbe.resolveModelsPath("https://api.example.com/v1/proxy"));
    }

    @Test
    @DisplayName("Edge: null / blank base URL falls back to /v1/models (caller validates emptiness separately)")
    void nullOrBlankBase() {
        assertEquals("/v1/models", OpenAiCompatibleListModelsProbe.resolveModelsPath(null));
        assertEquals("/v1/models", OpenAiCompatibleListModelsProbe.resolveModelsPath(""));
    }

    @Test
    @DisplayName("Custom gateway without model discovery checks its configured chat model")
    void customGatewayUsesChatModelInsteadOfModelsEndpoint() {
        ModelConfigService configs = mock(ModelConfigService.class);
        ModelDiscoveryService discovery = mock(ModelDiscoveryService.class);
        ModelProviderEntity provider = provider("http://127.0.0.1:1", true, false);
        when(configs.listModelsByProvider("company-ds")).thenReturn(List.of(chatModel()));
        when(discovery.testModel("company-ds", "deepseek-v4-flash-2"))
                .thenReturn(TestResult.ok(12, "连接正常"));

        ProbeResult result = new OpenAiCompatibleListModelsProbe(configs, discovery).probe(provider);

        assertTrue(result.success());
        verify(discovery).testModel("company-ds", "deepseek-v4-flash-2");
    }

    @Test
    @DisplayName("A failed chat-model test still removes an invalid custom gateway")
    void customGatewayFailsWhenChatModelFails() {
        ModelConfigService configs = mock(ModelConfigService.class);
        ModelDiscoveryService discovery = mock(ModelDiscoveryService.class);
        when(configs.listModelsByProvider("company-ds")).thenReturn(List.of(chatModel()));
        when(discovery.testModel("company-ds", "deepseek-v4-flash-2"))
                .thenReturn(TestResult.fail(12, "chat auth failed (401)"));

        ProbeResult result = new OpenAiCompatibleListModelsProbe(configs, discovery)
                .probe(provider("http://127.0.0.1:1", true, false));

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("chat auth failed (401)"));
    }

    @Test
    @DisplayName("A custom gateway can pass via chat even when its /models endpoint returns 401")
    void customGatewayModels401FallsBackToChat() throws Exception {
        HttpServer server = unauthorizedModelsServer();
        try {
            ModelConfigService configs = mock(ModelConfigService.class);
            ModelDiscoveryService discovery = mock(ModelDiscoveryService.class);
            when(configs.listModelsByProvider("company-ds")).thenReturn(List.of(chatModel()));
            when(discovery.testModel("company-ds", "deepseek-v4-flash-2"))
                    .thenReturn(TestResult.ok(12, "连接正常"));

            ProbeResult result = new OpenAiCompatibleListModelsProbe(configs, discovery)
                    .probe(provider("http://127.0.0.1:" + server.getAddress().getPort(), true, true));

            assertTrue(result.success());
            verify(discovery).testModel("company-ds", "deepseek-v4-flash-2");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("A built-in provider still fails on /models 401")
    void builtInProviderModels401RemainsAuthFailure() throws Exception {
        HttpServer server = unauthorizedModelsServer();
        try {
            ModelConfigService configs = mock(ModelConfigService.class);
            ModelDiscoveryService discovery = mock(ModelDiscoveryService.class);
            ProbeResult result = new OpenAiCompatibleListModelsProbe(configs, discovery)
                    .probe(provider("http://127.0.0.1:" + server.getAddress().getPort(), false, true));

            assertFalse(result.success());
            assertEquals("auth failed (401)", result.errorMessage());
            verifyNoInteractions(configs, discovery);
        } finally {
            server.stop(0);
        }
    }

    private static ModelProviderEntity provider(String baseUrl, boolean custom, boolean supportsDiscovery) {
        ModelProviderEntity provider = new ModelProviderEntity();
        provider.setProviderId("company-ds");
        provider.setBaseUrl(baseUrl);
        provider.setIsCustom(custom);
        provider.setSupportModelDiscovery(supportsDiscovery);
        provider.setApiKey("test-key");
        return provider;
    }

    private static ModelConfigEntity chatModel() {
        ModelConfigEntity model = new ModelConfigEntity();
        model.setModelName("deepseek-v4-flash-2");
        model.setModelType("chat");
        model.setEnabled(true);
        return model;
    }

    private static HttpServer unauthorizedModelsServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        server.start();
        return server;
    }
}
