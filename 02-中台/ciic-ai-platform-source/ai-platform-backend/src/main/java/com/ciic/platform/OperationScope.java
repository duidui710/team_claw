package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;

/** The additional exact match on a public path. A null scope covers the whole path. */
public record OperationScope(String method, String jsonField, String jsonValue,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String source) {
    public OperationScope(String method, String jsonField, String jsonValue) { this(method, jsonField, jsonValue, null); }
    static final String HEADER = "x-platform-operation";
    static final String MATCH_HEADER = "higress.io/exact-match-header-" + HEADER;
    static final String MATCH_METHOD = "higress.io/match-method";
    static final String ANNOTATION = "platform.ciic.com/operation-scope";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    boolean hasSelector() { return jsonField != null; }
    boolean readsBody() { return hasSelector() && !"QUERY".equals(source); }

    void validate(CapturePlans.Protocol protocol, Probe probe) {
        if (!protocol.selectsModel() && !protocol.isHttp()) throw invalid("此协议不支持按请求操作授权");
        if (method == null || !METHODS.contains(method)) throw invalid("请选择请求方法");
        if (jsonField == null ? jsonValue != null
            : !jsonField.matches("[A-Za-z_][A-Za-z0-9_-]{0,63}") || invalidValue(jsonValue))
            throw invalid("请填写 JSON 字段名和一个非空的字符串值");
        if (!Objects.equals(source, protocol.scopeSource())) throw invalid("授权字段位置须与接口规格一致");
        if (protocol.selectsModel() && (!protocol.method.equals(method) || !"model".equals(jsonField)
            || !jsonValue.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")))
            throw invalid("模型接口须按规格定义的请求方法和 model 授权");
        if (probe == null || !method.equals(probe.method())) throw invalid("上线检查须使用此接口配置的请求方法");
        if (hasSelector() && !jsonValue.equals(probeValue(probe, jsonField)))
            throw invalid("上线检查正文须包含此接口配置的 " + jsonField + " 字段值");
    }

    private static boolean invalidValue(String value) {
        return value == null || value.isBlank() || value.length() > 128 || value.codePoints().anyMatch(Character::isISOControl);
    }

    static String probeValue(Probe probe, String field) {
        if (probe == null || probe.body() == null) return null;
        try {
            var body = JSON.readTree(probe.body());
            if (body == null || !body.isObject()) return null;
            var value = body.get(field);
            return value != null && value.isString() ? value.asText() : null;
        } catch (tools.jackson.core.JacksonException e) {
            return null;
        }
    }

    static OperationScope model(InterfaceInput input) {
        String value = input.aiRouting() == null ? probeValue(input.probe(), "model") : input.aiRouting().logicalModel();
        if (value == null || value.isBlank()) throw invalid("请填写此接口调用时使用的模型名称");
        return new OperationScope(input.protocol().method, "model", value, input.protocol().scopeSource());
    }

    static boolean overlaps(OperationScope first, OperationScope second) {
        return first == null || second == null || first.method.equals(second.method)
            && (!first.hasSelector() || !second.hasSelector() || !Objects.equals(first.source, second.source)
                || !first.jsonField.equals(second.jsonField)
                || first.jsonValue.equals(second.jsonValue));
    }

    String dispatchValue() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(jsonValue.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static OperationScope decode(String value) {
        return value == null || value.isEmpty() ? null : JSON.readValue(value, OperationScope.class);
    }
}
