# 独立完整响应缓存扩展

原生Key鉴权后运行（AUTHN优先级10，Key-auth为310），必须保持Key鉴权及可信消费者映射；配置routes按精确路径显式声明发布revision与TTL，consumers映射原生消费者到应用ID，默认关闭。应用/发布版本/完整请求body/业务头共同确定键，Key和追踪头不入键。不同头或JSON字节可能造成额外未命中，避免错误复用。仅非流式POST JSON，已知Content-Length为1-32KiB；未知长度/chunked或更大请求直接跳过缓存，256KiB响应，错误/no-store/Set-Cookie不缓存；TTL1-86400秒。缓存候选在鉴权后的请求头阶段暂缓后续过滤器，完整请求到达后查询；未命中/绕过即恢复，避免Token限流先拒绝可用缓存。请求次数/并发插件应放在缓存前（AUTHN，优先级高于10且低于原生Key鉴权310），模型Token/累计配额放在缓存后；组合行为须实际验证。Redis读需要一次受限查询，timeout_ms为1-100ms；写入4MiB/64项/8在途有界后台队列，故障跳过缓存，业务继续。缓存正文会存入Redis，只有明确允许缓存的模型路由才启用，使用集团受控Redis及容量/TTL策略。

插件直接使用原生Redis调用，不使用会打印Redis内容的debug封装。响应body逐字节保存，公开x-platform-response-cache只是提示。日志费用仅依赖预先声明的精确内部response.code_details：via_wasm::命名空间.插件名::platform.response-cache.hit。未声明的缓存生产者保持待核算，也不会复用其响应里的旧Token。记录为GATEWAY_RESPONSE_CACHE_V1 / MODEL_NOT_CALLED，Token为null，费用CACHE_HIT=0，与模型KV缓存拆分和费用独立。

本地候选验证记录在docs/capture-verification/response-cache-owned-results.json；数据库/HTTP验证为response-cache-delivery-results.json，原生mTLS/OSS整链路为response-cache-pricing-native-results.json。只有报告verificationPassed及清理标志为true才代表相应范围通过；本文件不代表集团部署或性能已验。唯一任务索引在研究项目task_plan.md。

HTTP mode is explicit per route (`protocol: HTTP`). Only opt-in bodyless GET / bounded non-streaming 200 JSON is cached. POST, cookies, conditional/range/compressed requests and unsafe responses bypass. HTTP entries use a separate v2 namespace and preserve business response headers; platform call/revision identifiers are recreated, not replayed. Origin no-store/no-cache/private, Set-Cookie, Vary:* and content-encoding bypass; max-age can shorten configured TTL. This is not generic binary/streaming/write-operation caching. MODEL (including legacy omitted protocol) retains its existing v1 behavior.

Build `scripts/build_http_response_cache.py` produces a separate HTTP-capable reactor with a fixed capability declaration. Use its SHA-named URL for the existing `PLATFORM_RESPONSE_CACHE_PLUGIN_URL`; HTTP publication rejects a legacy artifact without that declaration. Old artifacts and business deployments are preserved. Native acceptance is separate from build and unit checks.
