package com.ciic.platform;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** One owned WasmPlugin through the native Kubernetes API; candidate writes are review-only. */
@Component
public final class NativeCaptureConfiguration {
    private final boolean enabled;
    private final String base;
    private final JsonMapper json=JsonMapper.builder().build();
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2))
        .proxy(new ProxySelector() {
            public List<Proxy> select(URI uri){return List.of(Proxy.NO_PROXY);}
            public void connectFailed(URI uri,SocketAddress address,java.io.IOException e){}
        }).build();
    public record Observation(String version,String uid,Map<String,Object> spec,String digest) {}
    NativeCaptureConfiguration(@Value("${platform.capture-review.enabled:false}") boolean enabled,
                               @Value("${platform.capture-review.api-url:}") String base) {
        this.enabled=enabled;this.base=base;
        if(enabled && !"http://127.0.0.1:18874".equals(base))
            throw new IllegalArgumentException("Isolated native API proxy required");
    }
    public boolean enabled(){return enabled;}
    private String path(){return "/apis/extensions.higress.io/v1alpha1/namespaces/himarket-review/wasmplugins/platform-call-recorder-review";}
    @SuppressWarnings("unchecked")
    public Observation read() {
        var resource=request("GET",null);var meta=(Map<String,Object>)resource.get("metadata");
        var labels=(Map<String,Object>)meta.getOrDefault("labels",Map.of());
        if(!"ai-platform-review".equals(labels.get("platform.ciic.com/managed-by")))
            throw new ApiException(409,"NATIVE_OWNERSHIP_CONFLICT","原生资源不属于本平台隔离验证");
        var spec=(Map<String,Object>)resource.get("spec");
        var config=(Map<String,Object>)spec.getOrDefault("defaultConfig",Map.of());
        if(!Boolean.TRUE.equals(config.get("synthetic_probe")) || !Boolean.FALSE.equals(spec.get("defaultConfigDisable")))
            throw new ApiException(409,"NATIVE_SCOPE_CONFLICT","仅允许合成采集候选配置");
        String version=(String)meta.get("resourceVersion"),uid=(String)meta.get("uid");
        if(version==null||uid==null)throw new ApiException(503,"INVALID_NATIVE_RESPONSE","缺少原生资源版本");
        return new Observation(version,uid,spec,digest(Map.of("uid",uid,"version",version,"spec",spec,"labels",labels)));
    }
    @SuppressWarnings("unchecked")
    Map<String,Object> desired(Observation observed,CapturePlans.Plan plan,String revision) {
        var spec=new LinkedHashMap<>(observed.spec());
        var config=new LinkedHashMap<>((Map<String,Object>)spec.get("defaultConfig"));
        var routes=new TreeMap<String,String>();var mcp=new TreeMap<String,Boolean>();
        for(var route:plan.routes()) {routes.put(route.path(),route.interfaceId());if(route.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP)mcp.put(route.path(),true);}
        config.put("routes",routes);config.put("mcp_routes",mcp);
        // Persisted intent marker lives in the owned spec and is ignored by the candidate plugin.
        config.put("platform_revision",revision);spec.put("defaultConfig",config);return spec;
    }
    void replace(Observation observed,Map<String,Object> desired) {
        var patch=List.of(Map.of("op","test","path","/metadata/resourceVersion","value",observed.version()),
            Map.of("op","test","path","/metadata/uid","value",observed.uid()),
            Map.of("op","test","path","/metadata/labels/platform.ciic.com~1managed-by","value","ai-platform-review"),
            Map.of("op","replace","path","/spec","value",desired));
        request("PATCH",patch);
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> request(String method,Object payload) {
        if(!enabled)throw new ApiException(503,"CAPTURE_ADAPTER_UNAVAILABLE","原生采集适配器未启用");
        try {
            var request=HttpRequest.newBuilder(URI.create(base+path())).timeout(Duration.ofSeconds(5));
            if(payload==null)request.GET();else request.header("Content-Type","application/json-patch+json").method(method,HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
            var response=http.send(request.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()==409||response.statusCode()==422)
                throw new ApiException(409,"NATIVE_VERSION_CONFLICT","原生配置版本已变化，禁止覆盖");
            if(response.statusCode()!=200)throw new ApiException(503,"NATIVE_CAPTURE_UNAVAILABLE","原生采集资源不可读写");
            return json.readValue(response.body(),Map.class);
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_CAPTURE_INTERRUPTED","原生请求中断");}
        catch(ApiException e){throw e;}
        catch(Exception e){throw new ApiException(503,"NATIVE_CAPTURE_UNAVAILABLE","原生采集接口不可用");}
    }
    String digest(Object value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(canonical(value)).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("Configuration digest failed");}
    }
    boolean matches(Observation observation,String uid,String specDigest) {
        return observation.uid().equals(uid)&&digest(observation.spec()).equals(specDigest);
    }
    private Object canonical(Object value) {
        if(value instanceof Map<?,?> map){var sorted=new TreeMap<String,Object>();map.forEach((key,item)->sorted.put(key.toString(),canonical(item)));return sorted;}
        if(value instanceof List<?> list)return list.stream().map(this::canonical).toList();return value;
    }
}
