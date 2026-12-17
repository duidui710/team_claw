package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/** Three-way merge for a single, UID-verified Ingress. Kubernetes owns the object identity. */
final class NativeRoutePublicationMerge {
    private record Field(boolean present, Object value) {
        static Field from(Map<?, ?> map, Object key) { return new Field(map.containsKey(key), map.get(key)); }
        void write(Map<String, Object> target, String key) {
            if (present) target.put(key, value);
            else target.remove(key);
        }
    }

    private static final Map<String,String> SPEC_LABELS = Map.of(
            "rules", "域名、路径或转发目标", "defaultBackend", "默认转发目标",
            "ingressClassName", "网关入口类型", "tls", "TLS 配置");

    private NativeRoutePublicationMerge() {}

    static Map<String, Object> merge(Map<String, Object> previous, Map<String, Object> live,
                                     Map<String, Object> desired, String errorCode) {
        var result = new LinkedHashMap<>(live);
        // Ingress rules, backend and TLS are structural; never merge their lists by position.
        choose(Field.from(previous, "spec"), Field.from(live, "spec"), Field.from(desired, "spec"), errorCode, "路由匹配、转发或 TLS")
                .write(result, "spec");
        var oldMeta = GatewayInventory.map(previous.get("metadata"));
        var liveMeta = GatewayInventory.map(live.get("metadata"));
        var desiredMeta = GatewayInventory.map(desired.get("metadata"));
        var metadata = new LinkedHashMap<>(liveMeta);
        for (var group : new String[]{"annotations", "labels"}) {
            var oldFields = GatewayInventory.map(oldMeta.get(group));
            var liveFields = GatewayInventory.map(liveMeta.get(group));
            var desiredFields = GatewayInventory.map(desiredMeta.get(group));
            var keys = new LinkedHashSet<>(oldFields.keySet());
            keys.addAll(liveFields.keySet());
            keys.addAll(desiredFields.keySet());
            var merged = new LinkedHashMap<String, Object>();
            for (String key : keys) {
                choose(Field.from(oldFields, key), Field.from(liveFields, key), Field.from(desiredFields, key), errorCode, metadataLabel(group, key))
                        .write(merged, key);
            }
            // An empty metadata map is omitted by the Kubernetes read response.
            if (merged.isEmpty()) metadata.remove(group);
            else metadata.put(group, merged);
        }
        result.put("metadata", metadata);
        result.remove("status");
        return result;
    }

    static List<String> differences(Map<String,Object> expected, Map<String,Object> live) {
        var result = new LinkedHashSet<String>();
        var expectedMeta = GatewayInventory.map(expected.get("metadata"));
        var liveMeta = GatewayInventory.map(live.get("metadata"));
        for (String key : changedKeys(GatewayInventory.map(expected.get("spec")), GatewayInventory.map(live.get("spec")))) {
            result.add(SPEC_LABELS.getOrDefault(key, "其他路由字段"));
        }
        for (String section : List.of("annotations", "labels")) {
            for (String key : changedKeys(GatewayInventory.map(expectedMeta.get(section)), GatewayInventory.map(liveMeta.get(section)))) {
                result.add(metadataLabel(section, key));
            }
        }
        return List.copyOf(result);
    }

    private static List<String> changedKeys(Map<String,Object> expected, Map<String,Object> live) {
        var keys = new TreeSet<>(expected.keySet());
        keys.addAll(live.keySet());
        return keys.stream().filter(key -> !Field.from(expected, key).equals(Field.from(live, key))).toList();
    }

    // Only fixed business labels may leave this module, never annotation keys (which can
    // contain custom header names), values or arbitrary administrator-provided metadata.
    private static String metadataLabel(String section, String key) {
        if (section.equals("labels")) return "网关资源标签";
        if (key.startsWith("higress.io/cors-") || key.equals("higress.io/enable-cors")) return "跨域访问（CORS）";
        if (key.startsWith("higress.io/request-header-control-")) return "请求头处理";
        if (key.startsWith("higress.io/response-header-control-")) return "响应头处理";
        if (key.startsWith("higress.io/proxy-next-upstream") || key.equals("higress.io/enable-proxy-next-upstream")) return "上游重试";
        if (key.startsWith("higress.io/") && key.contains("-match-query-")) return "查询参数匹配";
        if (key.startsWith("higress.io/") && (key.contains("-match-header-") || key.contains("-match-pseudo-header-"))) return "请求头匹配";
        return switch (key) {
            case "higress.io/rewrite-path", "higress.io/enable-rewrite", "nginx.ingress.kubernetes.io/rewrite-target" -> "转发路径改写";
            case "higress.io/destination" -> "转发目标与权重";
            case "higress.io/backend-protocol", "higress.io/upstream-vhost" -> "上游协议与主机名";
            case "higress.io/enable-header-control" -> "请求头与响应头处理开关";
            case "higress.io/use-regex", "higress.io/ignore-path-case" -> "路径匹配方式";
            case "higress.io/match-method" -> "请求方法匹配";
            case "higress.io/comment" -> "网关备注";
            default -> "其他网关路由设置";
        };
    }

    private static Field choose(Field previous, Field live, Field desired, String errorCode, String label) {
        if (Objects.equals(desired, previous)) return live;
        if (Objects.equals(live, previous) || Objects.equals(live, desired)) return desired;
        // No resource values (including credential-bearing annotations) in diagnostics.
        throw new ApiException(409, errorCode, "网关与市场同时修改了「" + label + "」，请核对后重试");
    }
}
