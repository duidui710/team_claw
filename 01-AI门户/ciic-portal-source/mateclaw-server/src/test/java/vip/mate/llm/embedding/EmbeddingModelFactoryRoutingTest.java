package vip.mate.llm.embedding;

import org.junit.jupiter.api.Test;
import vip.mate.llm.model.EmbeddingProtocol;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Routing tests for {@link EmbeddingModelFactory#resolveEmbeddingProtocol(String)}.
 * The dashscope-compat regression (#166) lives in the OpenAIChatModel branch.
 */
class EmbeddingModelFactoryRoutingTest {

    @Test
    void dashscopeChatModel_routesToNativeEmbedding() {
        assertEquals(EmbeddingProtocol.DASHSCOPE_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("DashScopeChatModel"));
    }

    @Test
    void openaiChatModel_routesToOpenAiCompat() {
        // dashscope-compat carries chatModel='OpenAIChatModel' — must NOT take the native path
        assertEquals(EmbeddingProtocol.OPENAI_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("OpenAIChatModel"));
    }

    @Test
    void anthropicChatModel_routesToOpenAiCompat() {
        assertEquals(EmbeddingProtocol.OPENAI_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("AnthropicChatModel"));
    }

    @Test
    void nullChatModel_routesToOpenAiCompat() {
        assertEquals(EmbeddingProtocol.OPENAI_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol(null));
    }

    @Test
    void blankChatModel_routesToOpenAiCompat() {
        assertEquals(EmbeddingProtocol.OPENAI_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol(""));
        assertEquals(EmbeddingProtocol.OPENAI_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("   "));
    }

    @Test
    void chatModelMatchIsCaseInsensitiveAndTrimmed() {
        // Mirror ModelProtocol.fromChatModel's normalization: equalsIgnoreCase + trim.
        assertEquals(EmbeddingProtocol.DASHSCOPE_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("dashscopechatmodel"));
        assertEquals(EmbeddingProtocol.DASHSCOPE_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("  DashScopeChatModel  "));
    }

    @Test
    void unknownChatModel_fallsBackToOpenAiCompat() {
        // Future / custom chatModel strings default to OpenAI-compatible (safe default).
        assertEquals(EmbeddingProtocol.OPENAI_EMBEDDING,
                EmbeddingModelFactory.resolveEmbeddingProtocol("CustomGatewayChatModel"));
    }

    @Test
    void defaultEmbeddingPath_usesOpenAiV1Endpoint() {
        assertEquals("/v1/embeddings",
                EmbeddingModelFactory.resolveEmbeddingsPath("https://api.example.com", Map.of()));
    }

    @Test
    void versionedBaseUrl_deduplicatesDefaultV1Segment() {
        assertEquals("/embeddings",
                EmbeddingModelFactory.resolveEmbeddingsPath("https://api.example.com/v4", Map.of()));
    }

    @Test
    void versionedBaseUrlWithTrailingSlash_deduplicatesDefaultV1Segment() {
        assertEquals("/embeddings",
                EmbeddingModelFactory.resolveEmbeddingsPath(
                        "http://test-ai.zb.ciic/llm/apis/ais-v2/",
                        Map.of()));
    }

    @Test
    void companyGatewayVersionedBaseUrl_deduplicatesDefaultV1Segment() {
        assertEquals("/embeddings",
                EmbeddingModelFactory.resolveEmbeddingsPath(
                        "http://test-ai.zb.ciic/llm/apis/ais-v2",
                        Map.of()));
    }

    @Test
    void explicitEmbeddingPath_isUsedAsConfigured() {
        assertEquals("/embeddings",
                EmbeddingModelFactory.resolveEmbeddingsPath(
                        "http://test-ai.zb.ciic/llm/apis/ais-v2",
                        Map.of("embeddingsPath", "/embeddings")));
    }

    @Test
    void explicitEmbeddingPath_getsLeadingSlash() {
        assertEquals("/custom/embeddings",
                EmbeddingModelFactory.resolveEmbeddingsPath(
                        "https://api.example.com",
                        Map.of("embeddingsPath", "custom/embeddings")));
    }
}
