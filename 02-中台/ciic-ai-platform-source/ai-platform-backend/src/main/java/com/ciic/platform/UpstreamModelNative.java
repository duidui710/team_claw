package com.ciic.platform;

import java.net.URI;
import java.util.List;
import java.util.Map;
import static com.ciic.platform.CapabilityModels.*;

/** A published single-upstream model binding leaves the public selector intact. */
final class UpstreamModelNative {
    private static final String TYPE = "upstream-model";
    private static final int PRIORITY = 201;
    private final CapabilityNativeAdapter gateway;
    private final PinnedRoutePlugin plugins;

    UpstreamModelNative(CapabilityNativeAdapter gateway) {
        this.gateway = gateway;
        this.plugins = new PinnedRoutePlugin(gateway);
    }

    static void validate(InterfaceInput input, OperationScope scope) {
        String model = input.upstreamModel();
        if (model == null) return;
        if (input.protocol() != CapturePlans.Protocol.MODEL || input.aiRouting() != null
                || scope == null || !"model".equals(scope.jsonField()) || scope.source() != null)
            throw invalid("上游模型名适用于按 model 授权的单上游 Chat Completions 接口");
        if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}"))
            throw invalid("上游模型名应以字母或数字开头，可用字母、数字、点、下划线、冒号、斜线和连字符，最多 128 个字符");
    }

    static boolean supports(Interface iface) {
        return iface.protocol() == CapturePlans.Protocol.MODEL && iface.aiRouting() == null && iface.nativeModelTargets() == null &&
                iface.operation() != null && "model".equals(iface.operation().jsonField()) && iface.operation().source() == null;
    }

    static boolean enabled(Interface iface) {
        return iface.upstreamModel() != null && !iface.upstreamModel().equals(iface.operation().jsonValue());
    }

    void verifyConfiguration() {
        try {
            new TrialPluginArtifact().verify(gateway.upstreamModelPluginUrl, "upstream-model-v1");
        } catch (ApiException e) {
            throw new ApiException(503,"UPSTREAM_MODEL_ARTIFACT_UNAVAILABLE","网关的上游模型映射组件尚未就绪");
        }
        var auth = gateway.request(gateway.wasm + gateway.connection.authPlugin, "GET", null);
        var spec = gateway.map(auth == null ? null : auth.get("spec"));
        if (!"AUTHN".equals(spec.get("phase")) || !(spec.get("priority") instanceof Number priority)
                || priority.intValue() <= PRIORITY)
            throw new ApiException(503,"UPSTREAM_MODEL_AUTH_ORDER","上游模型映射须在网关 Key 验权之后执行");
    }

    void apply(Map<String,Object> job, Interface iface, Runnable lease) {
        if (enabled(iface)) write(job, iface, iface.interfaceId(), gateway.stable(iface), lease);
        else remove(job, iface, lease);
    }

    void preview(Map<String,Object> job, Interface iface, Runnable lease) {
        String route = gateway.hidden(job, iface);
        if (enabled(iface)) write(job, iface, route, route, lease);
    }

    void cleanPreview(Map<String,Object> job, Interface iface, Runnable lease) {
        if (enabled(iface)) plugins.remove(job, TYPE, gateway.hidden(job, iface), lease);
    }

    void remove(Map<String,Object> job, Interface iface, Runnable lease) {
        if (plugins.seen(job, iface, UpstreamModelNative::enabled)) plugins.remove(job, TYPE, iface.interfaceId(), lease);
    }

    void trial(Map<String,Object> job, Interface iface, String route, Runnable lease) {
        if (enabled(iface)) {
            verifyConfiguration();
            write(job, iface, route, route, lease);
        } else if (gateway.request(gateway.wasm + trialPlugin(route), "GET", null) != null) {
            plugins.remove(job, TYPE, route, lease);
        }
    }

    String trialPlugin(String route) {
        return plugins.name(TYPE, route);
    }

    private void write(Map<String,Object> job, Interface iface, String id, String route, Runnable lease) {
        String url = gateway.upstreamModelPluginUrl;
        String path = URI.create(url).getPath();
        String sha = path.substring(path.length()-69, path.length()-5);
        plugins.write(job, TYPE, id, url, sha, "AUTHN", PRIORITY, List.of(route),
                Map.of("field","model","value",iface.operation().jsonValue(),"upstreamModel",iface.upstreamModel()), lease);
    }
}
