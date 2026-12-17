package com.ciic.platform;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController
public class ProductFeaturesController {
 private final CapabilityNativeAdapter nativeApi;private final ResourceAccess access;
 ProductFeaturesController(CapabilityNativeAdapter nativeApi,ResourceAccess access){this.nativeApi=nativeApi;this.access=access;}
 @GetMapping("/api/v1/platform/features") ResponseEntity<?> features(Authentication actor){if(!access.isAdmin(actor.getName()))throw new ApiException(403,"FORBIDDEN","需要管理员权限");var features=new ArrayList<Map<String,Object>>();features.add(feature("网关发布适配",nativeApi.enabled(),"市场发布接口前，需要连接网关并验证发布结果。"));features.add(feature("分布式速率、配额和缓存",!nativeApi.limitRedisHost.isBlank()&&!nativeApi.limitRedisPassword.isBlank(),"依赖集团 Redis 保存跨网关实例的限流、配额和缓存数据。Redis 不可用时，授权检查不会跳过。"));features.add(feature("完整原文采集",nativeApi.captureFourViewsEnabled,"请求和响应原文异步保存，可能晚于用量数据。可在用量详情中查看哪些原文还未收到。"));features.add(Map.of("name","原生上游并发保护","configured",false,"state","DEPLOYMENT_MANAGED","boundary","各网关实例分别限制每个上游服务的并发，不是整个应用的总上限。由部署人员统一设置，不能在这里修改。"));features.add(feature("模型代理",!nativeApi.aiProxyPluginUrl.isBlank(),"配置完成后，请实际调用模型接口，确认该模型协议可以使用。"));features.add(feature("请求文本脱敏",!nativeApi.dataMaskingPluginUrl.isBlank(),"仅处理发给模型的文本输入，不处理模型回复。不能同时开启缓存或正文转换。"));features.add(Map.of("name","内容安全 / MCP聚合","configured",false,"state","DEFERRED","boundary","这里不能开启内容安全或多服务 MCP 聚合；单个 MCP 接口的发布和使用不在这里设置。"));features.add(Map.of("name","页面缓存 / 灰度 / 机器人防护","configured",false,"state","FRONTEND_ACCEPTANCE_PENDING","boundary","这些功能需要在正式发布的网页上分别验证。"));return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",Map.of("features",features,"productionReady",false,"allRetainedPluginsAccepted",false)));}
 private Map<String,Object> feature(String name,boolean configured,String boundary){return Map.of("name",name,"configured",configured,"state",configured?"CONFIGURED_NOT_RUNTIME_VERIFIED":"UNCONFIGURED","boundary",boundary);}
}
