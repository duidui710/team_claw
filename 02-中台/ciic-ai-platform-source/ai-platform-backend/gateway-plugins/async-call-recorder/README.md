# 有限异步交付实验

默认兼容隔离路径`/platform-capture-review`；新增显式`routes`路径→接口ID配置（最多64项）及`mcp_routes`协议声明，未声明路径不采集，查询参数不改变路由归属。仍要求`synthetic_probe=true`；不是生产日志实现。正式API、Higress核心源码未改。

请求回调只观察可信归属和结果、按64KiB有界复制；插件root每10ms批量交付，单批最多16片段/128KiB正文，每VM累计4MiB/1024个排队包/8个在途批次。无正文解析、脱敏、加密、摘要或Base64，禁止正文stdout。使用原生DispatchHttpCall，避开带UnsafeInfo正文输出的封装；root回调不依赖业务流存活。

测试使用单独日志服务进程和Envoy集群。二进制批消息只用于合成样本；HTTP明文、内存收集、202确认均不能当TLS/持久化生产验收。测试头X-Review-Capture用于固定配置A/B，对任何生产启用均禁止。日志服务停顿/失败、额度不足时业务继续，缺口显式标记，异步不等于CPU和复制零开销。

两个有界队列/数据复制检查，以及11项原生合成测试。性能以docs/capture-verification/async-overhead-results.json为准，不能把功能通过当性能通过。唯一任务清单在研究项目task_plan.md，不在此建立任务列表。

后续持久切片已经接入collector/raw_batches.py：先加密文件/目录fsync，再202，后台schema4/FULL_ORIGINAL重投；客户端正文不脱敏，读取权限沿用稳定API。新产物修复空结束回调误标缺口，原生21项持久/流/取消检查、6项mTLS检查通过。原性能报告对应修复前产物，用户明确性能暂缓，不能宣称新产物生产性能通过。合成脚本run_raw_capture_review.py默认禁止生产使用；生产日志服务部署、GroupOSS/CA/轮换/容量仍独立验收。

2026-10-09多路由候选：MCP请求可使用MCP-Session-Id关联后续调用，初始化首次请求无入站session不会强行关联；MCP流断开不会直接解释为协议取消。Go5项通过，新产物runtime/platform-call-recorder.multi-route.wasm单独保存，原有性能/原生证据不自动转移给它。当前原生协议验证结果独立记录protocol-route-results.json。

## 正式传输配置候选（2026-10-10）
新增collector_cluster（outbound|端口||DNS）和collector_authority（DNS或DNS:端口），正式synthetic_probe=false且有采集声明时必须显式填写；目标端口1..65535、DNS与authority禁止URL/注入/歧义。正式模式不响应x-review-capture:off且无隐式测试路由回退，只采集声明精确路径。旧synthetic_probe=true仅用于明确的本地测试兼容。Token仍由PLATFORM_CAPTURE_KEY的HOST环境提供；更换此网关环境需按原生流程重启/重载插件，不能将采集服务token文件热更新误解为网关环境自动更新。
新产物runtime/platform-call-recorder.formal.wasm；原capability-final产物保留回退。传输mTLS仍由原生集群TLS扩展/SNI/证书挂载承担，WASM不加密/编码正文。Go7项已通过、正式全链路30项原生检查已通过，详见formal-capture-artifact.json和formal-capture-results.json；不得只凭构建宣称生产可用，性能仍按用户决定暂缓。
