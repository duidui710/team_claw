package vip.mate.llm.embedding;

import com.alibaba.cloud.ai.autoconfigure.dashscope.DashScopeConnectionProperties;
import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.alibaba.cloud.ai.dashscope.embedding.text.DashScopeEmbeddingModel;
import com.alibaba.cloud.ai.dashscope.embedding.text.DashScopeEmbeddingOptions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.model.NoopApiKey;
import org.springframework.ai.model.SimpleApiKey;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import vip.mate.exception.MateClawException;
import vip.mate.llm.chatmodel.HttpTimeouts;
import vip.mate.llm.model.EmbeddingProtocol;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.service.ModelProviderService;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Embedding 模型工厂
 * <p>
 * 根据 {@link ModelConfigEntity}（model_type='embedding'）构造对应的 {@link EmbeddingModel}：
 * <ul>
 *   <li>DashScope：复用 provider UI 配置的 apiKey/baseUrl，构造 {@link DashScopeEmbeddingModel}</li>
 *   <li>OpenAI 兼容（OpenAI / DeepSeek / 智谱 / Kimi / Moonshot / Ollama 本地等）：构造 {@link OpenAiEmbeddingModel}</li>
 * </ul>
 * <p>
 * 设计要点：
 * <ol>
 *   <li><b>Provider api_key 共用</b>：与 chat 模型共用 {@code mate_model_provider.api_key}，避免重复配置</li>
 *   <li><b>缓存</b>：按 ModelConfigEntity.id 缓存 EmbeddingModel 实例，避免每次查询都重建</li>
 *   <li><b>回落</b>：provider apiKey 未配时，DashScope 走 yml 的 {@code spring.ai.dashscope.api-key}
 *       （兼容老用户），其他 provider 直接报错让用户去 UI 配置</li>
 *   <li><b>独立实现</b>：不引用 {@code AgentGraphBuilder} 的 chat-specific 重写（如 reasoning content patch），
 *       embedding 的请求格式稳定，不需要这些补丁</li>
 * </ol>
 *
 * @author MateClaw Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmbeddingModelFactory {

    private final ModelProviderService providerService;
    private final DashScopeConnectionProperties dashScopeConnectionProperties;

    /** Normal embedding calls keep their existing retry behavior. */
    private static final RetryTemplate DEFAULT_RETRY = RetryUtils.DEFAULT_RETRY_TEMPLATE;
    /** Connectivity tests must finish before the UI's 30-second timeout. */
    private static final RetryTemplate TEST_RETRY = RetryTemplate.builder().maxAttempts(1).build();
    private static final Duration TEST_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration TEST_READ_TIMEOUT = Duration.ofSeconds(20);

    /**
     * Trailing "/v{digits}" or "-v{digits}" path suffix in a base URL — the OpenAI-compatible
     * convention (/v1 OpenAI, /v3 Volcano Ark, /v4 Zhipu). When the base URL
     * already carries a version segment, the default "/v1/embeddings" path
     * would build a broken URL like ".../api/paas/v4/v1/embeddings".
     */

    /** 按 modelConfig.id 缓存 EmbeddingModel，config 变更时调用 {@link #evict} 清除 */
    private final ConcurrentHashMap<Long, EmbeddingModel> cache = new ConcurrentHashMap<>();

    /**
     * 构造或复用指定配置对应的 EmbeddingModel
     *
     * @throws MateClawException 当 provider 未配置或协议不支持时
     */
    public EmbeddingModel build(ModelConfigEntity modelConfig) {
        if (modelConfig == null) {
            throw new MateClawException("err.embedding.config_null", "Embedding model config is null");
        }
        if (modelConfig.getId() != null) {
            EmbeddingModel cached = cache.get(modelConfig.getId());
            if (cached != null) return cached;
        }

        EmbeddingModel fresh = doBuild(modelConfig, DEFAULT_RETRY, false);
        if (modelConfig.getId() != null) {
            cache.put(modelConfig.getId(), fresh);
        }
        return fresh;
    }

    /** Build a fresh, single-attempt model for the admin connectivity test. */
    public EmbeddingModel buildForTest(ModelConfigEntity modelConfig) {
        if (modelConfig == null) {
            throw new MateClawException("err.embedding.config_null", "Embedding model config is null");
        }
        return doBuild(modelConfig, TEST_RETRY, true);
    }

    /**
     * 清除指定配置的缓存实例（provider api_key 变更 / 模型切换时调用）
     */
    public void evict(Long modelConfigId) {
        if (modelConfigId != null) {
            cache.remove(modelConfigId);
        }
    }

    /** 清空所有缓存（provider 表刷新后调用） */
    public void evictAll() {
        cache.clear();
    }

    /**
     * Pick the embedding protocol from the provider's {@code chatModel} column.
     * Package-private for unit testing.
     * <p>
     * dashscope-compat carries 'dashscope' in its providerId but is wired with
     * OpenAIChatModel + compatible-mode base URL, so substring-matching the
     * providerId routed it to the native DashScope embedding endpoint and 404'd.
     * Using the {@code chatModel} column matches {@link ModelProtocol#fromChatModel}
     * for the chat path — same signal, same case-insensitive trim semantics.
     */
    static EmbeddingProtocol resolveEmbeddingProtocol(String chatModel) {
        if (chatModel == null || chatModel.isBlank()) {
            return EmbeddingProtocol.OPENAI_EMBEDDING;
        }
        return "DashScopeChatModel".equalsIgnoreCase(chatModel.trim())
                ? EmbeddingProtocol.DASHSCOPE_EMBEDDING
                : EmbeddingProtocol.OPENAI_EMBEDDING;
    }

    // ==================== 内部实现 ====================

    private EmbeddingModel doBuild(ModelConfigEntity modelConfig, RetryTemplate retry, boolean connectivityTest) {
        ModelProviderEntity provider = providerService.getProviderConfig(modelConfig.getProvider());
        if (provider == null) {
            throw new MateClawException("err.embedding.provider_missing",
                    "Embedding provider '" + modelConfig.getProvider() + "' not found in mate_model_provider");
        }

        EmbeddingProtocol protocol = resolveEmbeddingProtocol(provider.getChatModel());
        log.info("[EmbeddingFactory] Building embedding model: provider={}, chatModel={}, model={}, protocol={}",
                provider.getProviderId(), provider.getChatModel(), modelConfig.getModelName(), protocol);

        return switch (protocol) {
            case DASHSCOPE_EMBEDDING -> buildDashScope(provider, modelConfig, retry);
            case OPENAI_EMBEDDING -> buildOpenAi(provider, modelConfig, retry, connectivityTest);
        };
    }

    private EmbeddingModel buildDashScope(ModelProviderEntity provider, ModelConfigEntity modelConfig,
            RetryTemplate retry) {
        // API Key 回落链：provider UI → yml
        String apiKey = provider.getApiKey();
        if (!StringUtils.hasText(apiKey) || !providerService.hasUsableApiKey(apiKey)) {
            apiKey = dashScopeConnectionProperties.getApiKey();
        }
        if (!providerService.hasUsableApiKey(apiKey)) {
            throw new MateClawException("err.embedding.dashscope_key_missing",
                    "DashScope API Key 未配置。请在模型设置中填写 dashscope provider 的 API Key。");
        }

        DashScopeApi.Builder apiBuilder = DashScopeApi.builder().apiKey(apiKey.trim());

        // Base URL 可选
        String baseUrl = provider.getBaseUrl();
        if (!StringUtils.hasText(baseUrl)) {
            baseUrl = dashScopeConnectionProperties.getBaseUrl();
        }
        if (StringUtils.hasText(baseUrl)) {
            apiBuilder.baseUrl(baseUrl.trim());
        }

        DashScopeApi api = apiBuilder.build();

        DashScopeEmbeddingOptions options = DashScopeEmbeddingOptions.builder()
                .withModel(modelConfig.getModelName())
                .build();

        return new DashScopeEmbeddingModel(api, MetadataMode.EMBED, options, retry);
    }

    private EmbeddingModel buildOpenAi(ModelProviderEntity provider, ModelConfigEntity modelConfig,
            RetryTemplate retry, boolean connectivityTest) {
        if (!providerService.isProviderConfigured(provider.getProviderId())) {
            throw new MateClawException("err.embedding.provider_not_configured",
                    "Provider '" + provider.getProviderId() + "' 未完成配置（缺少 API Key 或 Base URL）");
        }
        String apiKey = provider.getApiKey();
        // Mirror the chat model builder: only require an API key when the provider row says so.
        // Keyless providers (requireApiKey=false, e.g. OpenCode, local Ollama) must be allowed
        // through; otherwise their cloud-model connection test passes but embedding test fails.
        boolean keyRequired = !Boolean.FALSE.equals(provider.getRequireApiKey());
        if (keyRequired && !providerService.hasUsableApiKey(apiKey)) {
            throw new MateClawException("err.embedding.openai_key_invalid",
                    "Provider API Key 未配置或无效: " + provider.getProviderId());
        }
        String baseUrl = normalizeOpenAiBaseUrl(provider.getBaseUrl());
        if (!StringUtils.hasText(baseUrl)) {
            throw new MateClawException("err.embedding.openai_baseurl_missing",
                    "Provider Base URL 未配置: " + provider.getProviderId());
        }

        // Mirror the chat path: real keys go through SimpleApiKey so a Bearer header
        // is attached, while keyless providers (requireApiKey=false, e.g. Ollama,
        // OpenCode) get a NoopApiKey so no Authorization header is sent at all —
        // strict gateways reject "Authorization: Bearer " with an empty token.
        ApiKey apiKeyImpl = providerService.hasUsableApiKey(apiKey)
                ? new SimpleApiKey(apiKey.trim())
                : new NoopApiKey();
        Map<String, Object> kwargs = providerService.readProviderGenerateKwargs(provider);
        // 最简构造：不做 chat-specific 的 header 重写、reasoning patch 等
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKeyImpl)
                .embeddingsPath(resolveEmbeddingsPath(baseUrl, kwargs))
                .restClientBuilder(openAiRestClientBuilder(modelConfig, connectivityTest))
                .build();

        OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                .model(modelConfig.getModelName())
                .build();

        return new OpenAiEmbeddingModel(api, MetadataMode.EMBED, options, retry);
    }

    private RestClient.Builder openAiRestClientBuilder(ModelConfigEntity modelConfig, boolean connectivityTest) {
        // The default JDK client attempts an h2c upgrade over cleartext HTTP.
        // Some OpenAI-compatible gateways reject it before forwarding the JSON body.
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectivityTest ? TEST_CONNECT_TIMEOUT : HttpTimeouts.CONNECT_TIMEOUT)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(client);
        requestFactory.setReadTimeout(connectivityTest
                ? TEST_READ_TIMEOUT
                : HttpTimeouts.resolveReadTimeout(modelConfig.getRequestTimeoutSeconds()));
        return RestClient.builder().requestFactory(requestFactory);
    }

    /** 归一化 OpenAI base URL：去掉末尾的 /v1 / 斜杠（避免双 /v1） */
    private String normalizeOpenAiBaseUrl(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) return null;
        String u = baseUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith("/v1")) u = u.substring(0, u.length() - 3);
        return u;
    }

    /**
     * Resolve the embeddings path. Defaults to {@code /v1/embeddings}; when the
     * base URL already ends with a version segment (Zhipu {@code /v4}, Volcano
     * Ark {@code /v3}, …), drop the leading {@code /v1} so the request hits
     * {@code <base>/embeddings} instead of a 404 at {@code <base>/v1/embeddings}.
     */
    static String resolveEmbeddingsPath(String baseUrl, Map<String, Object> kwargs) {
        Object raw = kwargs != null ? kwargs.get("embeddingsPath") : null;
        boolean explicit = raw instanceof String value && StringUtils.hasText(value);
        String path = explicit ? ((String) raw).trim() : "/v1/embeddings";
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        // Explicit provider configuration is authoritative. The suffix heuristic
        // only applies to the OpenAI-compatible default path.
        if (!explicit
                && baseUrl != null
                && vip.mate.llm.util.OpenAiCompatibleUrls.hasVersionedPath(baseUrl)
                && path.startsWith("/v1/")) {
            path = path.substring(3);
        }
        return path;
    }
}
