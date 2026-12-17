package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Service;

/** Management-side declarations. No gateway writes or calls on the request data path. */
@Service
public final class CapturePlans {
    public enum Protocol {
        HTTP("BUSINESS", "通用 HTTP", null, null, null),
        MODEL("CHAT", "OpenAI Chat Completions", "/v1/chat/completions", "POST", "JSON"),
        OCR("BUSINESS", "HTTP 识别接口", null, null, null),
        MCP_STREAMABLE_HTTP("TOOLS", "MCP Streamable HTTP", null, null, null),
        MCP_LEGACY_HTTP_SSE("TOOLS", "MCP 旧版 HTTP + SSE", null, null, null),
        OPENAI_RESPONSES("CHAT", "OpenAI Responses", "/v1/responses", "POST", "JSON"),
        OPENAI_EMBEDDINGS("EMBEDDING", "OpenAI Embeddings", "/v1/embeddings", "POST", "JSON"),
        VLLM_RERANK("RERANK", "vLLM Rerank", "/v1/rerank", "POST", "JSON"),
        COHERE_RERANK("RERANK", "Cohere Rerank v2", "/v2/rerank", "POST", "JSON"),
        OPENAI_TRANSCRIPTIONS("AUDIO", "OpenAI 音频转写", "/v1/audio/transcriptions", "POST", "MULTIPART"),
        OPENAI_SPEECH("AUDIO", "OpenAI 语音合成", "/v1/audio/speech", "POST", "JSON"),
        OPENAI_IMAGE_GENERATION("IMAGE", "OpenAI 图像生成", "/v1/images/generations", "POST", "JSON"),
        OPENAI_IMAGE_EDIT("IMAGE", "OpenAI 图像编辑", "/v1/images/edits", "POST", "MULTIPART"),
        OPENAI_REALTIME("REALTIME", "OpenAI Realtime WebSocket", "/v1/realtime", "GET", "QUERY");

        final String purpose, label, path, method, selector;
        Protocol(String purpose, String label, String path, String method, String selector) {
            this.purpose=purpose;
            this.label=label;
            this.path=path;
            this.method=method;
            this.selector=selector;
        }
        boolean isHttp() { return this == HTTP || this == OCR; }
        boolean isRerank() { return this == VLLM_RERANK || this == COHERE_RERANK; }
        boolean acceptsAiService() { return this == MODEL || name().startsWith("OPENAI_") || isRerank(); }
        boolean selectsModel() { return selector != null; }
        boolean fixedContract() { return selectsModel() && this != MODEL; }
        boolean multipart() { return "MULTIPART".equals(selector); }
        boolean realtime() { return this == OPENAI_REALTIME; }
        String scopeSource() { return "JSON".equals(selector) ? null : selector; }
    }
    public record Binding(String interfaceId, String path, Protocol protocol) {}
    public record Plan(String state, String publicationState, String contentPolicy,
                       boolean productionEligible, String configurationDigest, List<Binding> routes) {}

    public Plan preview(List<Binding> declarations) {
        if (declarations == null || declarations.isEmpty() || declarations.size() > 64)
            throw invalid("路由声明数量必须为1至64，超过范围应分组发布");
        var paths = new HashSet<String>();
        var sorted = new ArrayList<Binding>();
        for (var route : declarations) {
            if (route == null || route.interfaceId() == null
                || !route.interfaceId().matches("[A-Za-z][A-Za-z0-9_-]{0,63}"))
                throw invalid("接口标识必须是1至64位字母、数字、下划线或连字符，并以字母开头");
            var path = route.path();
            validateRoute(path, route.protocol());
            if (route.protocol() == Protocol.MCP_LEGACY_HTTP_SSE)
                throw invalid("旧版 MCP 的流和消息请求需要合并采集，不支持单路径采集计划");
            if (!paths.add(path)) throw invalid("同一采集计划不能重复声明路径");
            sorted.add(route);
        }
        sorted.sort(Comparator.comparing(Binding::path));
        // Versioned canonical representation: accepted fields cannot contain delimiters.
        var canonical = new StringBuilder("capture-plan-v1\nFULL_ORIGINAL\n");
        for (var route : sorted) canonical.append(route.path()).append('\t')
            .append(route.interfaceId()).append('\t').append(route.protocol()).append('\n');
        try {
            var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
            return new Plan("VALIDATED", "NOT_PUBLISHED", "FULL_ORIGINAL", false, digest, List.copyOf(sorted));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static void validateRoute(String path, Protocol protocol) {
        if (path == null || path.length() > 256 || !path.matches("/[A-Za-z0-9/._~-]*")
            || path.contains("//") || Arrays.stream(path.split("/", -1)).anyMatch(s -> s.equals(".") || s.equals("..")))
            throw invalid("当前采集计划只支持不含编码、查询参数、通配符和点路径段的精确路径");
        if (protocol == null) throw invalid("必须指定接口协议");
    }

    private static ApiException invalid(String message) { return new ApiException(422, "INVALID_CAPTURE_PLAN", message); }
}
