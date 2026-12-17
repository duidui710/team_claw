package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.GatewayInventory.map;

/** One Market service, multiple stock AI upstream slots. The data plane is entirely native. */
final class NativeModelSplit {
    private static final String API = "/v1/ai/providers";
    private static final String SOURCE = "platformModelSplitSource";
    private static final String WEIGHTED_NAME = "ai-split-";
    private static final int MAX_TARGETS = 8;

    private NativeModelSplit() {}

    static List<NativeModelTarget> validate(InterfaceInput input, OperationScope operation, String provider) {
        var targets = input.nativeModelTargets();
        if (targets == null) return null;
        if (provider == null || input.protocol() != CapturePlans.Protocol.MODEL || input.aiRouting() != null
                || !MarketNativeAiRoute.supportsNativeModel(input.protocol(), input.path())
                || operation == null || operation.source() != null || !"model".equals(operation.jsonField()))
            throw invalid("上游模型分流只适用于按对外模型名授权的原生 AI 对话接口");
        if (input.upstreamModel() != null)
            throw invalid("上游模型分流和单模型映射不能同时配置");
        if (targets.size() < 2 || targets.size() > MAX_TARGETS)
            throw invalid("请配置 2–8 个上游模型");
        var models = new HashSet<String>();
        int total = 0;
        for (var target : targets) {
            if (target == null || target.model() == null || !target.model().matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")
                    || !models.add(target.model())) throw invalid("上游模型名无效或重复");
            if (target.weight() == null || target.weight() < 1 || target.weight() >= 100)
                throw invalid("每个上游模型的权重须为 1–99 的整数百分比");
            total += target.weight();
        }
        if (total != 100) throw invalid("上游模型权重之和须为 100%");
        return List.copyOf(targets);
    }

    record Destination(String provider, int weight, String model) {
        String service() { return "llm-" + provider + ".internal.dns"; }
    }

    static List<Destination> destinations(Interface iface) {
        if (iface.nativeModelTargets() == null) return List.of();
        var destinations = new ArrayList<Destination>();
        var targets = iface.nativeModelTargets();
        for (int index = 0; index < targets.size(); index++) {
            var target = targets.get(index);
            destinations.add(new Destination(provider(iface.nativeAiProvider(), index), target.weight(), target.model()));
        }
        return List.copyOf(destinations);
    }

    static List<Map<String,Object>> upstreams(Interface iface) {
        if (iface.nativeModelTargets() == null) return List.of(Map.of("provider", iface.nativeAiProvider(), "weight", 100));
        return destinations(iface).stream().map(destination -> Map.<String,Object>of("provider", destination.provider(),
                "weight",destination.weight(),"modelMapping",Map.of(iface.operation().jsonValue(), destination.model()))).toList();
    }

    static String provider(String source, int index) {
        if (index == 0) return source;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return WEIGHTED_NAME + HexFormat.of().formatHex(hash,0,12) + "-" + (index+1);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    // Aliases belong to the source, not to a release or a route. They can be reused by later
    // revisions or other routes using the same upstream, and never appear in the Market service picker.
    static void ensure(NativeConsoleClient console, Interface iface, Map<String,Object> source, Runnable lease) {
        if (iface.nativeModelTargets() == null) return;
        for (int i = 1; i < iface.nativeModelTargets().size(); i++) {
            String name = provider(iface.nativeAiProvider(), i);
            String path = API + "/" + name;
            var desired = alias(source, name, i+1);
            lease.run();
            var actual = read(console, path);
            if (actual == null) {
                try { console.call("POST", API, desired); }
                catch (ApiException e) {
                    // Resolve an ambiguous creation by reading exactly this alias; do not replay it.
                    if (!equivalent(read(console,path), desired)) throw e;
                }
            } else if (!equivalent(actual, desired)) {
                // An existing slot can be used by another published route; never mutate it here.
                throw conflict();
            }
            lease.run();
            if (!equivalent(read(console,path), desired)) throw conflict();
        }
    }

    static Map<String,Object> alias(Map<String,Object> source, String name, int slot) {
        var result = new LinkedHashMap<>(source);
        var raw = new LinkedHashMap<>(map(source.get("rawConfigs")));
        if (!(source.get("name") instanceof String sourceName) || raw.containsKey(SOURCE)
                || !sourceName.equals(raw.get("id")) || !(raw.get("openaiCustomUrl") instanceof String)
                || !Objects.equals(source.get("tokens"), raw.get("apiTokens"))) throw conflict();
        raw.put("id", name);
        raw.put(SOURCE, sourceName);
        raw.put(NativeAiProviderAccess.DISPLAY_NAME,
                Objects.toString(raw.get(NativeAiProviderAccess.DISPLAY_NAME), sourceName) + " · 分流目标 " + slot);
        result.put("rawConfigs",raw);
        result.put("name",name);
        result.remove("version");
        return result;
    }

    private static Map<String,Object> read(NativeConsoleClient console, String path) {
        try {
            var reply = console.call("GET",path,null);
            return map(reply.document().get("data"));
        } catch (ApiException e) { if (e.status == 404) return null; throw e; }
    }
    static boolean equivalent(Map<String,Object> actual, Map<String,Object> want) {
        return actual != null && MarketNativeAiRoute.normalized(actual).equals(MarketNativeAiRoute.normalized(want));
    }
    private static ApiException conflict() {
        return new ApiException(409,"NATIVE_AI_SPLIT_PROVIDER_CONFLICT","无法确认 AI 分流目标与所选上游服务一致，请核对 Higress 中对应的 AI 服务");
    }
}
