package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Independent WASM adapter, status preserving and outside the Java request path. */
final class ErrorResponseNative {
    final CapabilityNativeAdapter nativeApi;
    ErrorResponseNative(CapabilityNativeAdapter nativeApi) { this.nativeApi = nativeApi; }
    static ApiException invalid(String message) { return new ApiException(422, "INVALID_ERROR_RESPONSE", message); }
    static int limit(ErrorResponse policy) { return policy.maxResponseBytes() == null ? 1048576 : policy.maxResponseBytes(); }
    static void validate(ErrorResponse policy, CapturePlans.Protocol protocol, MessageTransform transform) {
        if (policy == null) return;
        if (protocol == CapturePlans.Protocol.MCP_STREAMABLE_HTTP) throw invalid("首期错误响应格式不适用于MCP协议");
        GatewayErrorNative.validate(policy);
        if (policy.statuses() == null || policy.statuses().isEmpty() && GatewayErrorNative.rules(policy).isEmpty() || policy.statuses().size() > 32 ||
            policy.statuses().stream().anyMatch(status -> status == null || status < 400 || status > 599))
            throw invalid("须选择1至32个400至599错误状态码");
        if (limit(policy) < 1024 || limit(policy) > 16777216) throw invalid("响应处理上限须1KiB至16MiB");
        if (policy.body() != null && encode(policy.body()).getBytes(StandardCharsets.UTF_8).length > 65536)
            throw invalid("自定义JSON错误正文超过64KiB");
        if (transform != null && MessageTransformNative.responseBody(transform))
            throw invalid("同一接口首期不能同时启用响应正文转换和错误正文格式");
    }
    static Map<String,Object> config(ErrorResponse policy) {
        var config = new LinkedHashMap<String,Object>();
        config.put("statuses", policy.statuses()); config.put("max_response_bytes", limit(policy));
        if (policy.body() != null) config.put("body", encode(policy.body()));
        return config;
    }
    void verifyArtifact() {
        if (!nativeApi.captureFourViewsEnabled) throw new ApiException(503, "ERROR_RESPONSE_CAPTURE_REQUIRED", "错误正文处理需要四视角原文采集");
        try { new TrialPluginArtifact().verify(nativeApi.errorResponsePluginUrl, "response-body-format-v1"); }
        catch (ApiException e) { throw new ApiException(503, "ERROR_RESPONSE_ARTIFACT_INVALID", "错误响应固定WASM产物尚未验证"); }
    }
    void verifyConfiguration(ErrorResponse policy){if(policy.statuses()!=null&&!policy.statuses().isEmpty())verifyArtifact();if(!GatewayErrorNative.rules(policy).isEmpty())new GatewayErrorNative(nativeApi).verify();}
    String name(Interface definition) { return "platform-error-" + nativeApi.hashing.digest(definition.interfaceId()).substring(0,32); }
    void apply(Map<String,Object> job, Interface definition, Runnable lease) {
        new GatewayErrorNative(nativeApi).apply(job,definition,lease);
        if (definition.errorResponse() == null || definition.errorResponse().statuses().isEmpty()) { removeUpstream(job, definition, lease); return; }
        var spec = Map.<String,Object>of("url", nativeApi.errorResponsePluginUrl, "phase", "AUTHN", "priority", 200,
            "failStrategy", "FAIL_OPEN", "defaultConfigDisable", true, "matchRules",
            List.of(Map.of("ingress", nativeApi.formalNames(definition), "configDisable", false, "config", config(definition.errorResponse()))));
        nativeApi.step(job, "error-response:"+definition.interfaceId(), nativeApi.wasm+name(definition),
            current -> nativeApi.resource("extensions.higress.io/v1alpha1", "WasmPlugin", name(definition), (String)job.get("capability_id"), spec, Map.of()), false, lease);
    }
    void remove(Map<String,Object> job, Interface definition, Runnable lease) {new GatewayErrorNative(nativeApi).remove(job,definition,lease);removeUpstream(job,definition,lease);}
    void removeUpstream(Map<String,Object> job, Interface definition, Runnable lease) {
        boolean seen = definition.errorResponse() != null || nativeApi.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?", job.get("capability_id"))
            .stream().anyMatch(row -> decode(row.get("snapshot_json").toString()).interfaces().stream().anyMatch(old -> old.interfaceId().equals(definition.interfaceId()) && old.errorResponse() != null));
        if (seen) nativeApi.step(job, "error-response-remove:"+definition.interfaceId(), nativeApi.wasm+name(definition), current -> null, false, lease);
    }
}
