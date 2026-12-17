# MateClaw（太一）Code Wiki

> 企业级 AI Agent 平台 · Spring Boot 3.5 内核 · 单 JAR 交付
> 版本：1.8.0　｜　文档基于当前仓库源码（`vip.mate` 根包，1288 个 Java 文件）整理

---

## 目录

1. [项目概览](#1-项目概览)
2. [仓库结构与构建模块](#2-仓库结构与构建模块)
3. [整体架构](#3-整体架构)
4. [后端模块职责（vip.mate 包地图）](#4-后端模块职责vipmate-包地图)
5. [核心运行时：一次对话的完整链路](#5-核心运行时一次对话的完整链路)
6. [关键类与函数说明](#6-关键类与函数说明)
7. [数据库与迁移机制](#7-数据库与迁移机制)
8. [前端架构（mateclaw-ui）](#8-前端架构mateclaw-ui)
9. [桌面端（mateclaw-desktop）](#9-桌面端mateclaw-desktop)
10. [插件 SDK](#10-插件-sdk)
11. [依赖关系总览](#11-依赖关系总览)
12. [项目运行方式](#12-项目运行方式)
13. [部署与 CIIC 定制说明](#13-部署与-ciic-定制说明)
14. [附录：REST API 与配置速查](#14-附录rest-api-与配置速查)

---

## 1. 项目概览

**MateClaw（太一）** 是面向企业私有化部署的多用户 AI Agent（数字员工）平台。与个人 AI 助手的核心差异：

- **真 Agent Harness**：ReAct + Plan-and-Execute 跑在 Spring AI Alibaba 的 **StateGraph** 工作流引擎上，而非单次 RAG 调用。
- **多厂商故障转移**：14+ 模型供应商（DashScope/OpenAI/Anthropic/Gemini/DeepSeek/Kimi/Ollama 等）组成优先级链，Provider 健康追踪 + 冷却窗口，主模型故障自动切换。
- **企业治理**：RBAC 工作空间、JWT/PAT 认证、敏感工具审批闸门、审计事件流、ShedLock 分布式锁。
- **五种入口**：Web 控制台、Electron 桌面端、嵌入式 WebChat、8 种 IM 渠道（钉钉/飞书/企微/微信/QQ/Telegram/Discord/Slack）、Java 插件 SDK。
- **知识与记忆**：LLM Wiki（原始资料 → 带 `[[链接]]` 和引用溯源的结构化页面 + 加工器流水线）、工作区记忆（AGENTS/SOUL/PROFILE/MEMORY.md）与 Dreaming 整理工作流。
- **业务编排**：Workflow（7 种 step）+ Trigger（6 种 pattern）+ Wiki 加工器。

### 技术栈

| 层 | 技术 |
|---|---|
| 语言/运行时 | Java 21（虚拟线程）、TypeScript 5.7 |
| 后端 | Spring Boot 3.5.16、Spring AI 1.1.8、Spring AI Alibaba 1.1.2.3（DashScope + Graph Core） |
| 持久层 | MyBatis Plus 3.5.16、Flyway、HikariCP |
| 数据库 | H2（开发，文件模式）、PostgreSQL 16（Docker 默认）、MySQL 8 / PolarDB-X、人大金仓 KingbaseES（可选 profile） |
| 安全 | Spring Security、JJWT 0.12.6、BCrypt |
| 前端 | Vue 3.5、Vite 7、Pinia 3、Vue Router 4、Element Plus 2.9、TailwindCSS 4 |
| 桌面端 | Electron 39、electron-builder、electron-updater、内嵌 JRE 21 |
| 关键库 | Playwright（浏览器）、Apache POI/Flying Saucer/commonmark/Tika/Batik（文档生成）、Pebble（工作流表达式）、JGraphT（Wiki 图算法）、Caffeine、ShedLock、ZXing、Hutool |

---

## 2. 仓库结构与构建模块

```
ciic-portal-source/
├── pom.xml                     # Maven reactor 父 POM（版本统一管理，${revision}=1.8.0）
├── mateclaw-server/            # 主后端：Spring Boot 可执行 JAR（含全部业务代码）
├── mateclaw-ui/                # Web 管理控制台：Vue3 SPA，构建产物输出到后端 resources/static
├── mateclaw-desktop/           # Electron 桌面端（独立 Node 工程，不在 Maven reactor 内）
├── mateclaw-plugin-api/        # 第三方插件 Java SDK
├── mateclaw-plugin-sample/     # 插件示例（HelloPlugin）
├── mateclaw-plugin-search-sample/  # 搜索 Provider 插件示例
├── docker-compose.yml          # PostgreSQL16 + SearXNG + mateclaw-server 三件套
├── docker/                     # postgres 初始化脚本、searxng 定制镜像
├── deploy/                     # k8s / k8s-local(kind) / macOS-arm64 桌面部署
├── assets/                     # 业务/技术架构 SVG
├── .env.example                # 全部环境变量样例（生产必填项说明）
├── INTRANET_DEPLOYMENT.md      # 公司内网部署指南
└── README_zh.md / README.md
```

**Maven reactor（根 [pom.xml](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/pom.xml)）**：`mateclaw-plugin-api → mateclaw-server → mateclaw-plugin-sample / mateclaw-plugin-search-sample`。父 POM 通过 `dependencyManagement` 导入 Spring Boot / Spring AI / SpringDoc 三个 BOM，统一锁定全部版本；`flatten-maven-plugin` 负责把 CI 友好的 `${revision}` 解析成实际版本。

后端关键产物：`mateclaw-server` 经 `spring-boot-maven-plugin:repackage` 打成单个可执行 fat JAR；前端 `pnpm build` 直接输出到 [mateclaw-server/src/main/resources/static](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/resources)，由后端同源提供 SPA。

---

## 3. 整体架构

### 3.1 分层视图

```
┌──────────────────────────────────────────────────────────────────────┐
│  入口层  Web SPA │ Electron │ 嵌入式 WebChat │ 8 种 IM 渠道 │ Open API │
│         (Vue3)   │ (内嵌JRE)│  (JS snippet)  │ (长连接/Webhook)│(API-Key)│
├──────────────────────────────────────────────────────────────────────┤
│  接入层  Controller（/api/v1/**）  SSE(chat/stream)  WebSocket(talk/ws)│
│         Spring Security 过滤链：KbOpenApiAuthFilter → JwtAuthFilter   │
├──────────────────────────────────────────────────────────────────────┤
│  业务层  agent │ workflow │ trigger │ wiki │ memory │ cron │ channel │
│         approval │ audit │ goal │ skill │ mcp │ acp │ plugin │ hook  │
├──────────────────────────────────────────────────────────────────────┤
│ Agent 运行时  StateGraph 引擎                                         │
│   ReAct: Reasoning → Action(Tool/MCP/Skill) → Observation → Final    │
│   Plan-Execute: PlanGeneration → StepExecution(可委派子Agent) → ...  │
│   上下文窗口管理 · 工具循环护栏 · 审批闸门 · 多模态旁路 · failover 链  │
├──────────────────────────────────────────────────────────────────────┤
│ 能力层  ToolRegistry（内置@Tool）· Skill 运行时 · MCP 客户端 · ACP 桥  │
│         LLM ChatModel 工厂（14+ 协议）· Embedding · TTS/STT · 浏览器 │
├──────────────────────────────────────────────────────────────────────┤
│ 数据层  MyBatis Plus Mapper → HikariCP → H2 / PostgreSQL / MySQL      │
│         Flyway 迁移 · DatabaseBootstrapRunner 种子数据                │
└──────────────────────────────────────────────────────────────────────┘
```

### 3.2 横切基础设施

- **统一响应**：[R.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/common/result/R.java) `{code,msg,data}` + `RHttpStatusAdvice`；全局异常 [GlobalExceptionHandler.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/exception/GlobalExceptionHandler.java)。
- **安全**：无状态 JWT（[JwtAuthFilter.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/config/JwtAuthFilter.java)）、登录限流 `LoginRateLimitFilter`、工作空间权限拦截器 `WorkspaceAccessInterceptor`、方法级注解 `@RequireGlobalAdmin` / `@RequireWorkspaceRole`。
- **观测**：Actuator 健康检查、Spring AI observation（gen_ai.* 指标）、`HikariPoolMonitor`、审计事件流（`mate_audit_event`）。
- **调度**：`@EnableScheduling` + ShedLock JDBC 分布式锁（cron 多实例不重复触发），全部跑在虚拟线程上。
- **SSRF 防护**：`common/net/SsrfAllowlist`、浏览器工具的 `UrlSafetyChecker` / `BrowserPrivacyGuard`。

---

## 4. 后端模块职责（vip.mate 包地图）

后端根包 `vip.mate`，启动类 [MateClawApplication.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/MateClawApplication.java)（`@SpringBootApplication` + `@EnableScheduling` + `@MapperScan("vip.mate.**.repository")`）。启动时还会：硬化 JDK HttpClient 参数、探测数据库方言注册分页插件、就绪后打印 READY 横幅。

### 4.1 Agent 智能体域 `agent`

| 子包/类 | 职责 |
|---|---|
| `AgentService` | 智能体业务门面：CRUD、运行时实例缓存（按模型变体隔离）、对话入口 `chat/chatStream/chatStructuredStream/chatWithReplayStream/execute`、状态查询 |
| `AgentGraphBuilder` | 纯构建器：装配 ChatModel、收集工具集、增强 prompt、编译 ReAct 图与 Plan-Execute 图（依赖 40+ 协作 Bean） |
| `BaseAgent` | Agent 抽象基类：系统 prompt、工具集、多模态路由、对话历史构建、流式增量 `StreamDelta` 契约 |
| `AgentState` | 运行状态枚举：IDLE/PLANNING/EXECUTING/RUNNING/WAITING_USER_INPUT/DONE/FAILED/ERROR |
| `AgentToolSet` | 统一工具集合：内置 `@Tool` Bean + `ToolCallbackProvider` + MCP 工具回调，含别名索引与去重 |
| `graph/StateGraphReActAgent` | **核心**：基于 StateGraph v2 的 Thought→Action→Observation 循环实现 |
| `graph/node/` | `ReasoningNode`（推理/决策）、`ActionNode`（工具执行，含 ToolGuard 拦截）、`ObservationNode`（观察处理）、`FinalAnswerNode`、`SummarizingNode`（超长上下文摘要） |
| `graph/edge/` | `ReasoningDispatcher`、`ObservationDispatcher` 条件路由 |
| `graph/guard/ToolLoopGuard` | 工具调用循环护栏（防死循环） |
| `graph/executor/` | `ToolExecutionExecutor`（工具实际执行）、`ToolResultStorage`（大结果溢写磁盘）、`ToolResultRetentionScheduler` |
| `graph/plan/` | Plan-and-Execute 图：`PlanGenerationNode`、`StepExecutionNode`、`DirectAnswerNode`、`PlanSummaryNode` 及对应 edge/state |
| `graph/observation/` | `ObservationProcessor`：观察结果截断/摘要（预算见 `mate.agent.graph.observation`） |
| `context/` | 上下文工程：`ConversationWindowManager`、`PrefixBudgetPlanner`、`StructuredTruncator`、`TokenEstimator`、`LoopMessageBudgeter`、`ChatOrigin(Holder)` |
| `binding/` | 每员工独立绑定 Skill/MCP/工具（`AgentBindingService` + `AgentBindingController`） |
| `delegation/` | 子员工委派：`SubagentRegistry`、`DelegateAgentTool`、委派树（最多 3 层，同步/并行/异步）、成本向上滚加 |
| `runtime/` | 管理运行时控制台：`AgentRuntimeController`、`RunningConversationRegistry`（实时查看/一键回收） |
| `progress/` | `ProgressLedger` 阶段进度账本（思考/工具/回答） |
| `AgentAuthoringTool` | 让 LLM 自己创建/修改员工的工具 |

### 4.2 模型与推理域 `llm`

| 子包 | 职责 |
|---|---|
| `chatmodel/` | `ChatModelBuilder` 契约与各协议实现：`OpenAiCompatibleChatModelBuilder`、`DashScopeChatModelBuilder`、`ProviderChatModelFactory`；`ChatGPTChatModel`、`gemini/GeminiChatModel` 等定制模型 |
| `service/` | `ModelProviderService`（供应商 CRUD、密钥 AES-GCM 加密热加载）、`ModelConfigService`（模型槽位配置）、`ModelDiscoveryService`（拉取供应商模型列表）、`ModelCapabilityService` |
| `failover/` | 故障转移：`ProviderInitProbe`（启动并行探测）、`AvailableProviderPool`（健康池）、`ProviderHealthTracker`（连续失败计数 + 冷却，配置 `mateclaw.llm.failover.health`） |
| `routing/` | `ProviderRouter`（按优先级链行走）、`MultimodalRouter`（多模态旁路：纯文本主模型 + 视觉模型转描述）、`MediaCaptionService` |
| `cache/` | Prompt 缓存策略：Anthropic `cache_control` 断点、自适应降级（连续 miss 短路 NoOp） |
| `probe/` | 本地模型上下文窗口探测：`OllamaContextProbe`、`LocalContextProbe` |
| `oauth/` + `controller/` | OpenAI ChatGPT OAuth（PKCE 本地回调 / Device Code 远程授权） |
| `model/` | 实体与枚举：`ModelProviderEntity`、`ModelConfigEntity`、`ModelProtocol`、`ModelFamily`、`EmbeddingProtocol`、`ModelSlotConfig` |

### 4.3 工具体系 `tool`

- `ToolRegistry`（位于 tool 根包）：内置工具注册中心。
- **内置工具 `tool/builtin/`（30+）**，按类划分：
  - 文件/执行：`ReadFileTool`、`WriteFileTool`、`EditFileTool`、`ShellExecuteTool`、`CodeExecuteTool`（沙箱）、`WorkspaceMemoryTool`
  - 网络/浏览器：`WebSearchTool`/`WebSearchService`（Serper/Tavily/SearXNG/插件 SPI）、`BrowserUseTool`（Playwright，无障碍树 ref 交互）、`ScreenshotTool`
  - 文档：`DocumentExtractTool`（多链路提取）、`TikaExtractor`（最后兜底）、`DocxRenderTool`、`XlsxRenderTool`、`PptxRenderTool`、`PdfRenderTool`、`HtmlImageRenderTool`、`MateClawDocTool`
  - 多模态：`ImageGenerateTool`、`ImageAnalyzeTool`、`VideoGenerateTool`
  - 协作：`DelegateAgentTool`、`SessionListTool`、`SessionSendTool`、`CronJobTool`、`GoalManagementTool`、`DateTimeTool`
  - 技能：`SkillLoadTool`、`SkillManageTool`、`SkillFileTool`、`SkillScriptTool`
  - 数据：`SqlQueryTool`、`DatasourceTool`、`FileTypeDetectorTool`
  - 其他：`EnableExtensionTool`（渐进式披露）、`ProgressLedgerTool`、`SendFileTool`、`ChatUploadResolver`
- `tool/mcp/`：MCP 子系统。`McpClientManager` 自管 stdio/SSE/Streamable HTTP 客户端生命周期（Spring AI MCP 自动配置在启动类中被显式排除）；`McpServerService`（配置 CRUD + 连通测试）；`McpToolCallbackProvider`、`ProgressAwareMcpToolCallback`（进度通知）、`IdentityForwardingToolCallback`（身份透传）、`PrefixedNameToolCallback`（命名空间防冲突）、`McpHashCollisionDetector`。
- `tool/guard/`：**Tool Guard 安全闸门**——`ToolGuardService`（规则匹配 + 审批判定）、`ToolGuardRuleService`、`ToolGuardConfigService`、`ToolGuardAuditService`，RBAC + 路径保护 + 审批流。
- `tool/disclosure/`：渐进式工具披露（`progressive` 模式隐藏重型/扩展工具，模型调用 `enable_tool` 后才出现）。
- `tool/browser/`：`BrowserLauncher`、`BrowserPrivacyGuard`、`UrlSafetyChecker`（SSRF）、`PageSnapshotScript`、诊断服务。
- `tool/document/`：`GeneratedFileCache`（UUID 不可猜链接，TTL 7 天）、`GeneratedFileController`、`MarkdownDocxRenderer`。
- `tool/image|video|music|model3d|tts|stt/`：多模态生成 Provider 抽象；`stt` 为独立顶层包（DashScope/OpenAI 兼容 STT + WAV/PCM 提取）。
- `tool/search`、`tool/security`、`tool/local`（桌面端本地工具隧道 `DesktopBridgeController`）。

### 4.4 知识库 Wiki `wiki`

- **摄取与消化**：`WikiProcessingService`（原料去重→分块→LLM 消化→生成页面的主流水线）、`DocumentPreprocessService`、`WikiContentNormalizer`（jsoup 清洗网页）、`WikiChunkService`、`PdfImageExtractor`。
- **页面与链接**：`WikiPageService`、`WikiLinkService`/`WikiLinkEnrichmentService`（`[[wikilink]]`）、`WikiRelationService`（JGraphT 图算法：社区发现/最短路径/中心性）、`WikiEntityGraphService`/`WikiEntityExtractionService`（实体图谱）。
- **检索**：`HybridRetriever`（向量+关键词混合）、`WikiEmbeddingService`、`WikiCitationService`（chunk 级引用溯源）、`WikiContextService`（注入 system prompt 的热点摘要）、`WikiResearchService`（Deep Research）。
- **热点缓存 `hotcache/`**：自动把高频内容编译进 Agent 系统提示，`HotCacheUpdateScheduler` 定时重建。
- **加工器 `WikiTransformation*`**：用户自定义模板对原料/页面做 map-reduce 加工，支持 JSON Schema 输出、反向引用绑定、每模板独立选模型。
- **异步任务 `job/`**：`WikiJobDispatcher` + 处理模板（Heavy/Light/LocalRepair）+ 分步选模型策略 + 失败回退处理器。
- **目录扫描/同步**：`WikiDirectoryScanService`、`WikiSourceWatcherService`（白名单 `MATE_WIKI_ALLOWED_SOURCE_ROOTS`）、`WikiSourcePathValidator`。
- 7 个 Controller：Wiki/Admin/Entity/HotCache/Relation/Research/Transformation。

### 4.5 记忆体系 `memory`

- 工作区文件记忆：`AGENTS.md / SOUL.md / PROFILE.md / MEMORY.md / 每日笔记`，带硬上限（`profile-max-chars` 等）。
- 生命周期：`MemoryLifecycleMediator` + `MemoryLifecycleEventListener`（对话后自动提取）。
- Dreaming：`service/Dream*`（`MemoryEmergenceService` 涌现、`MemorySummarizationService` 整理）、`scheduler/DreamingScheduler`、`archive/MemoryArchiveService`。
- 事实层 `fact/`：`FactProjectionBuilder`（定时投影）、Llm/Pattern 实体抽取、`ContradictionDetector`（矛盾检测）、半衰期遗忘、`FactQueryTool`。
- 召回：`MemoryRecallService`、`SessionSearchService`、`BuiltinMemoryProvider`、`StructuredMemoryProvider`（SPI：`memory/spi/MemoryManager`，插件可扩展）。
- 身份隔离：`MemoryOwnerResolver`、`MemoryScope`（owner_key + 可见域 + endUserId）。

### 4.6 业务编排

- **workflow（工作流）**：
  - `compiler/`：`WorkflowCompiler`（DSL→IR）、`WorkflowParser`、`WorkflowSchemaValidator`、`WorkflowAclValidator`、`PebbleSubsetEvaluator`（受限表达式沙箱）。
  - `compiler/ir/`：`WorkflowGraph`、`WorkflowStep`、`StepMode`（7 种：`sequential/fan_out/collect/conditional/await_approval/dispatch_channel/write_memory`）。
  - `runtime/`：`WorkflowRunner`、`WorkflowResumer`、`StepAdapterRegistry` + `runtime/mode/*StepAdapter`（每种 step 一个适配器）、`AgentInvoker`、`ChannelDispatcher`、`MemoryWriter`、`ApprovalResumeBridge`、`PayloadStore`。
  - `draftgen/`：一句话生成工作流草稿（模板库 + LLM）。
  - 模型：Workflow/Revision/Run/RunStep/RunPause/Payload 六张表。
- **trigger（触发器）**：6 种 pattern——cron/webhook/channel_message/agent_lifecycle/content_match/workflow_completion。
  - `ingest/TriggerPatternMatcher`、`TriggerEventIngestService`、`TriggerRateLimiter`（限速）、`BotSelfFilter`（bot 自循环过滤）；
  - `dispatch/TriggerDispatcher` + 各 EventBridge（渠道消息、Agent 生命周期、工作流完成）；`scheduler/TriggerScheduler`。
- **cron（定时任务）**：`CronJobService`（注册/tick/并发上限 8）、`CronJobRunner`（注意不能加 `@Transactional`，ArchUnit 测试守护）、`ShedLockConfig`（JDBC 锁）、`delivery/`（结果投递到渠道 + 过期清理）。
- **goal（目标）**：Goal 实体/检查清单/评估（本 CIIC 发行版中 `mateclaw.goal.enabled=false`，对话轮次不再自动评估）。

### 4.7 渠道 `channel`

- 抽象：`ChannelAdapter` / `StreamingChannelAdapter` / `AbstractChannelAdapter`；`ChannelManager`（注册/启停/健康）、`ChannelMessageRouter`（入站消息→Agent）、`ChannelHealthMonitor`（单渠道故障隔离）、`ChannelLeaderElection`（多实例只选一个 Leader 维持长连接）、`ExponentialBackoff`。
- Web：`web/ChatController`（`/api/v1/chat/stream` SSE 主入口 + `/approve`/`/deny` 命令拦截 + 断线重连）、`webchat/WebChatController`（嵌入式，API-Key + 按 endUserId 隔离记忆）。
- IM 适配器：`dingtalk/`（Stream WebSocket + AI 卡片）、`feishu/`（长连接 + 交互/审批/流式卡片 + 渠道原生工具）、`wecom/`（企业微信卡片）、`weixin/`（公众号，AES 加解密）、`qq/`、`discord/`（JDA）、`slack/`（Socket Mode）、Telegram。
- 媒体处理 `media/`：上传/下载/压缩/类型嗅探/尺寸策略、`MediaPathGuard`；`verifier/` 各渠道 Webhook 签名校验。

### 4.8 安全与治理

- `auth`：`AuthController`（登录）、`AuthService`（BCrypt 校验、签发 JWT）、`PasswordPolicy`、`UserProvisioningService`、`pat/PersonalAccessTokenService`（无人值守 API Token）、`sso/`（飞书 SSO，可配置仅绑定/自动建号）。
- `approval`：工具审批闸门。`ApprovalService`/`ApprovalWorkflowService`（创建待审批、`resolve/resolveAndConsume`）、`ApprovalController`；`grant/` 自动批准授权（规则 + 安全地板 + 审计 + 会话生命周期监听）。
- `audit`：`AuditEventService` 写 `mate_audit_event`，`AuditEventController` 查询。
- `hook`：声明式 Hook 系统（事件 → HTTP/Shell/渠道消息/内置动作），含注册表、限流器、匹配器、执行审计（`mate_hook_run`）。
- `workspace`：多租户工作空间。`core/WorkspaceService`、成员与角色（Owner/Admin/Member/Viewer）、`Capability` + `RoleCapabilities`（前端能力门同源）；`conversation/`（会话与消息持久化、`TokenUsageService`）、`document/`（工作区文件 + 记忆归档）。

### 4.9 其余支撑包

| 包 | 职责 |
|---|---|
| `skill` | SKILL.md 技能包全生命周期：清单解析、ZIP/Git/Hub 安装、运行时目录扫描、脚本包装工具、MCP/ACP/Wiki 桥接、LESSONS.md 经验沉淀、Curator 定时清理、密钥管理 |
| `acp` | ACP 端点（接入 Claude Code/Codex 等编码 Agent）：stdio 客户端、连通测试、委派服务、桥接为技能卡 |
| `plugin` | 插件运行时：`PluginManager` 热加载、三个 Bridge（Channel/Memory/Search）、DB 实体 |
| `system` | 系统设置（`SystemSettingService` + AES 加密 `SettingCrypto`）、Setup 初始化向导、代理 `ProxyManager`、健康服务、Feature Flag |
| `kbopen` | 知识库开放 API：独立 API-Key 过滤器、Scope 鉴权、限流、Deep Research 开放端点 |
| `dashboard` / `operational` | 用量日报、9 表 Excel 导出（`OperationalDataExportService`） |
| `datasource` | 外部数据源（供 SQL 工具） |
| `notification` | 站内通知 |
| `activity` | 活动 Feed |
| `tts` / `stt` | 语音合成 / 语音识别（OpenAI 兼容传输，DashScope 实现） |
| `i18n` | 后端国际化 + `LocaleAwareToolCallback`（把 ChatOrigin 透传给工具装饰器，ArchUnit 强制所有 ToolCallback 覆写 call 方法） |
| `config` | 全部 Spring 配置类（见下章） |
| `cli` | 命令行入口 `MateClawCli`（离线数据导出等） |
| `common` | `R` 响应体、SSRF 配置、常量时间比较 `SecretEquals`、Markdown 归一化 |
| `doc` | 内置文档服务 |

---

## 5. 核心运行时：一次对话的完整链路

以 Web 控制台发送消息为例（`POST /api/v1/chat/stream`，SSE）：

```
浏览器 useChat → fetch /api/v1/chat/stream (Accept: text/event-stream)
   │  JwtAuthFilter 鉴权 → @RequireWorkspaceRole("viewer") 工作空间校验
   ▼
ChatController.chatStream()
   ├─ reconnect=true 分支：ChatStreamTracker.attach() 回放缓冲事件（按 Last-Event-ID 安全重连）
   ├─ /approve|/deny 命令：ApprovalWorkflowService.resolve() → chatWithReplayStream 重放
   └─ 正常分支：
        1. 保存用户消息（ConversationService → mate_message）
        2. AgentService.chatStructuredStream(agentId, message, conversationId, origin)
             ├─ getAgent() 取配置（缓存，模型变体隔离）
             ├─ AgentGraphBuilder 构建/取出编译好的 StateGraphReActAgent
             └─ StateGraphReActAgent.chatStructuredStream()
                  ├─ buildInitialState()
                  │    ├─ buildConversationHistory() 加载历史
                  │    ├─ ConversationWindowManager.fitToWindow() 按 context window 裁剪
                  │    │    （PrefixBudgetPlanner 统一 token 预算 + 工具 schema 计入）
                  │    ├─ 多模态路由：图片附件 → MultimodalRouter 决定视觉旁路
                  │    ├─ 注入 Wiki 热点摘要 / 工作区记忆 / 活跃 Goal / ChatOrigin
                  │    └─ 初始化迭代计数、token 计数、MAX_ITERATIONS（深度思考 +5）
                  │
                  └─ compiledGraph.stream(inputs, 全新 threadId) 驱动 ReAct 循环：
                       ReasoningNode  ──需要工具?──▶ ActionNode
                            ▲                              │
                            │                         ToolExecutionExecutor
                            │                    ┌─────────┼─────────┐
                            │              ToolGuard 审批闸门  内置Tool  MCP/Skill
                            │                    └─────────┼─────────┘
                            ◀── ObservationNode（截断/溢写/摘要）┘
                            │
                       达到收尾条件 ▶ FinalAnswerNode（证据闸门/Markdown 归一化）
                       超预算       ▶ SummarizingNode 压缩后继续
                       超限         ▶ LIMIT_EXCEEDED 友好终止
        3. 每个节点通过 GraphEventPublisher + NodeStreamingChatHelper 产出 StreamDelta：
           content_delta / thinking_delta / tool_call / phase / approval / _usage_final
           → ChatStreamTracker 广播给 SseEmitter（UTF-8），同时 Accumulator 持久化
        4. failover：ProviderRouter 沿健康链取模型，ProviderHealthTracker 标记冷却，
           Spring AI 层对 429/503/529 快速重试（max-attempts=2）
        5. 子 Agent 委派成本经 DelegatedUsageAccumulator 向上滚加，流末 _usage_final 汇总
   ▼
前端 useStream 解析 SSE → useMessages 增量合并（segments 时间线）→ MessageBubble 渲染
   （思考段、工具卡、引用抽屉、上下文占用面板、停止生成、中断恢复由 useMessageQueue 管理）
```

**Plan-and-Execute 模式**：复杂任务走 `StateGraphPlanExecuteAgent`——`PlanGenerationNode` 生成计划，`StepExecutionNode` 逐步执行（每步可委派子员工），`StepProgressTracker` 推进，最后 `PlanSummaryNode` 汇总；前端对应 `PlanBoard` / `PlanStepsPanel` 组件。

---

## 6. 关键类与函数说明

### 6.1 启动与配置

| 类 | 关键内容 |
|---|---|
| `MateClawApplication` | `main()` 先 `configureHttpClientDefaults()`（keepalive=15s、放行 Connection 头）再启动；`@PostConstruct detectDbType()` 探测 H2/MySQL/PG/Kingbase 方言；`mybatisPlusInterceptor()` Bean；`onReady()` READY 横幅 |
| `config/SecurityConfig` | `filterChain()`：无状态会话、关闭 CSRF、同源 frame；白名单 `/api/v1/auth/login`、`/setup/**`、`/channels/webhook/**`、`/open/kb/**`、`/talk/ws` 等；`/api/**` 全部认证；Swagger 由 `mateclaw.openapi.expose-ui` 决定公开还是仅 ADMIN；注册 KbOpenApiAuthFilter、JwtAuthFilter |
| `config/JwtAuthFilter` | Header 或 query token（SSE 场景，限定路径白名单）解析 JWT 放入 SecurityContext |
| `config/DatabaseBootstrapRunner` | `ApplicationRunner(@Order(1))`：Flyway 之后按数据库类型与语言装载种子 SQL（`data-zh.sql`/`data-mysql-zh.sql`/`data-kingbase-zh.sql`），桌面模式等 `/setup/init` 选语言 |
| `config/AdminCredentialInitializer` | 首启用 `MATECLAW_BOOTSTRAP_ADMIN_PASSWORD` 写入管理员（仅出厂密码时） |
| 其余配置 | `WebMvcConfig`（静态资源/skill-assets/CORS）、`WebSocketConfig`（Talk 模式）、`AsyncSecurityConfig`（虚拟线程异步池透传安全上下文）、`MybatisPlusConfig`、`OpenApiConfig`、`SchedulingConfig`、`SpaForwardController`（SPA history 路由转发）、`FlywayRepairConfig` |

### 6.2 Agent 门面关键方法（`AgentService`）

```java
List<AgentEntity> listAgentsByWorkspace(Long workspaceId, Boolean enabled)
AgentEntity getAgent(Long id)
void invalidateAgentCache(Long agentId)          // 配置变更后失效运行时实例

String chat(Long agentId, String message, String conversationId, ChatOrigin origin)
Flux<String> chatStream(...)                      // 纯文本流（IM 渠道用）
Flux<StreamDelta> chatStructuredStream(          // Web 主用：结构化分段事件
        Long agentId, String message, String conversationId,
        ChatOrigin origin, /* knowledgeBaseIds, modelSlot... */)
String chatWithReplay(...)                        // 审批通过后重放被挂起的工具调用
Flux<StreamDelta> chatWithReplayStream(...)
String execute(Long agentId, String goal, String conversationId, ChatOrigin origin)
AgentState getAgentState(Long agentId)            // 运行时控制台用
```

`StreamDelta` 是内部统一事件类型，支持 `event(type,data)` / `persistOnly` / `segmentOnly` 等语义，区分"发给前端展示"与"仅持久化"。

### 6.3 StateGraphReActAgent 要点

- `chat/chatStream/chatStructuredStream/chatWithReplay(Stream)` 四个入口，均以**随机 UUID threadId** 执行 `compiledGraph.invoke/stream`，防止连续任务串状态。
- `buildInitialState()` 集中组装全部 state key（见 `graph/state/MateClawStateKeys`）：消息、迭代计数、token 五项（prompt/completion/cacheRead/cacheWrite/reasoning）、运行时模型/供应商、审批标志、多模态路由决策等。
- 流处理用 `AtomicBoolean finalAnswerEmitted` 防 FINAL_ANSWER 被多节点重复下发；`sawLegitimateExit` 静默终止护栏；`doFinally` 清理委派累计器。

### 6.4 对外 API 控制器（节选，完整清单约 60 个 Controller）

| Controller | 路径前缀 | 功能 |
|---|---|---|
| `AuthController` | `/api/v1/auth` | 登录、当前用户、改密 |
| `ChatController` | `/api/v1/chat` | SSE 对话、审批重放、上传 |
| `AgentController` / `AgentBindingController` / `AgentRuntimeController` | `/api/v1/agents` 等 | 员工 CRUD、绑定、运行时管控 |
| `ModelConfigController` / `ProviderPoolController` | `/api/v1/...` | 模型/供应商配置、健康池排序 |
| `McpServerController` | `/api/v1/mcp-servers` | MCP 服务器管理与测试 |
| `WikiController` 等 7 个 | `/api/v1/wiki`、`/api/v1/admin/wiki` | 知识库全功能 |
| `WorkflowController` / `WorkflowResumeController` | `/api/v1/workflows` | 编译/发布/运行/审批恢复 |
| `TriggerController` / `CronJobController` | `/api/v1/triggers`、`/api/v1/cron-jobs` | 编排 |
| `ChannelController` / `ChannelWebhookController` | `/api/v1/channels` | 渠道管理与 Webhook 入口 |
| `SecurityController` | Tool Guard | 工具规则/文件保护 |
| `ConversationController` / `TokenUsageController` | `/api/v1/conversations` | 会话、消息、token 用量 |
| `KbOpenApiController` / `KbOpenResearchController` | `/api/v1/open/kb` | API-Key 开放接口（独立过滤器） |

---

## 7. 数据库与迁移机制

- **ORM**：MyBatis Plus，Mapper 统一位于各模块的 `repository/` 包（启动类 `@MapperScan("vip.mate.**.repository")`），实体在 `model/`，开启下划线转驼峰。
- **Schema 管理**：Flyway。迁移脚本按数据库方言分目录：`resources/db/migration/{h2,mysql,postgres,kingbase}`，当前 H2 目录已有 **169+ 个 V 脚本**（如内置工具注册走 `Vxx__register_xxx_tool.sql`）。配置 `baseline-on-migrate=true`、`clean-disabled=true`、关闭占位符替换（MCP header 要存 `${ENV}` 字面量）。
- **种子数据**：`resources/db/` 下 `schema.sql`/`data-zh.sql`（H2）、`schema-mysql.sql`/`data-mysql-{zh,en}.sql`（PostgreSQL 系复用 kingbase 脚本），由 `DatabaseBootstrapRunner` 在库为空时执行；默认中文（`mateclaw.setup.default-locale=zh-CN`）。
- **核心表（33+）**：`mate_user`、`mate_workspace`、`mate_workspace_member`、`mate_agent`、`mate_model_provider`、`mate_model_config`、`mate_conversation`、`mate_message`、`mate_plan`/`mate_sub_plan`、`mate_skill`、`mate_mcp_server`、`mate_channel(_session)`、`mate_cron_job(_run)`、`mate_tool(_approval/_guard_rule/_guard_config/_guard_audit_log)`、`mate_wiki_knowledge_base/_raw_material/_page`、`mate_workspace_file`、`mate_datasource`、`mate_audit_event`、`mate_usage_daily`、`mate_agent_skill`、`mate_agent_tool`、`mate_memory_recall`、`mate_system_setting`、`mate_hook(_run)`、workflow 六表、trigger 两表等。
- **连接池**：HikariCP `maximum-pool-size=30`（支撑整点 cron 并发 + SSE 长连接 + 渠道扫描）。
- **开发库**：H2 文件模式 `./data/mateclaw`（MySQL 兼容模式），零外部依赖；可通过 `H2_CONSOLE_ENABLED=true` 开启 `/h2-console`。

---

## 8. 前端架构（mateclaw-ui）

### 8.1 工程与构建

- 入口 [index.html](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/index.html)（标题"中智AI门户"）→ [src/main.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/main.ts)：挂载 Pinia、Router、i18n（zh-CN/en-US）。
- [vite.config.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/vite.config.ts)：
  - `base` 由构建参数 `MATECLAW_PUBLIC_BASE` 决定（默认 `/`，CIIC 门户用 `/portal/`）；
  - 开发服务器 **5173**，`/api` 与 `/skill-assets` 代理到 `http://localhost:18088`（`ws:true` 转发 Talk WebSocket）；
  - Element Plus 自定义按需解析（按子路径 import，避免全量打包）；
  - 构建产物直接输出到 `../mateclaw-server/src/main/resources/static`，monaco/vue-flow/mermaid/echarts/element 等独立分包；
  - 构建前强制 `vue-tsc --noEmit` 类型检查与 snowflake 精度检查脚本。
- 关键依赖：axios、marked + highlight.js + katex + mermaid + dompurify（Markdown 渲染链）、Monaco（JSON 编辑器）、Vue Flow（工作流画布）、ECharts、TipTap（Canvas 文档）、cytoscape（实体图）、vue-office（Office 预览）、model-viewer（3D）。

### 8.2 路由与权限

[router/index.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/router/index.ts) 使用 history 模式，主路由懒加载 `views/layout/MainLayout.vue`，默认重定向 `/chat`。路由 meta 支持三级门：`requireAdmin` + `requiredCapability`（如 `chat`、`manage:agents`、`view:wiki`，与后端 `RoleCapabilities` 对应）。

全局前置守卫：无 token → `/login`；首次进入加载工作空间与能力集（default-deny，未加载完不放行）；能力不足 → `/chat` 或 `/forbidden`。可用 `VITE_SKIP_AUTH=true` 跳过。

主要页面：`ChatConsole`（聊天主界面，keepAlive）、`Dashboard`、`Agents`、`Wiki/index`、`Memory/index`、`Sessions`、`Docs`、`HelpTutorial`，以及 Settings 布局下的 Models/System/Channels/Skills/McpServers/Workflows/Scheduler/Tools/AcpEndpoints/Security（ToolGuard/FileGuard/AuditLogs/AutoApprove）/Users/Workspaces/TokenUsage/FeatureFlags 等约 40 个视图。

### 8.3 状态管理（Pinia stores）

| Store | 职责 |
|---|---|
| `useWorkspaceStore` | 工作空间列表、当前工作空间、当前用户、角色与**能力集（can()）**、accessLoaded |
| `useAgentStore` | 员工列表与 CRUD |
| `useSystemSettingsStore` | 系统设置、模型供应商目录等 |
| `useThemeStore` | 主题/外观 |
| `useWikiStore` | 知识库、页面、目录状态 |
| `useMemoryStore` | 记忆文件与事实 |
| `useCronJobStore` | 定时任务 |

### 8.4 API 层与聊天 composables

- [api/index.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/api/index.ts)：axios 实例 `baseURL=/api/v1`；请求拦截器注入 `Authorization: Bearer`、`X-Workspace-Id`、`Accept-Language`；响应拦截器适配后端 `R<T>`（code 200 解包，401 登出，响应头滑动续期 token）；SSE 用原生 `fetch` + `text/event-stream`（`/chat/stream`），另有上传、停止生成、审批等接口。
- `composables/chat/`：
  - `useChat`：顶层编排（中断、排队、恢复），组合下面三者；
  - `useStream`：SSE 解析（事件类型/重连/Last-Event-ID）；
  - `useMessages`：消息增量合并、segments 时间线、协调（`messageReconcile.ts`）；
  - `useMessageQueue`：发送队列；`useTyping`、`useStickToBottom`：输入与滚动体验。
- 渲染与富交互：`useMarkdownRenderer`/`useStreamingMarkdown`、`useMermaidRenderer`、`useKatexRenderer`、`useEChartsRenderer`、`useLiveAgent`（运行时面板）、`useMcpServers`、`useWorkflowGraph/useWorkflowDraft`、`useWikiJobPoller`、`useNotificationCenter` 等。
- 组件亮点：`components/chat/`（MessageBubble、ThinkingSegment、ToolCallSegment、PlanBoard、BrowserTimeline、CanvasEditor、ContextUsagePanel、SkillSlashMenu、TalkMode）、`components/live/`（运行时实时面板）、`components/workflow/`（Vue Flow 画布）、`components/wiki/SourcePreviewDrawer`（引用抽屉）。

---

## 9. 桌面端（mateclaw-desktop）

独立 Node 工程（[package.json](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-desktop/package.json)，Electron 39 + Vite 6 + electron-builder），不在 Maven reactor 内。

- **双模式**（`electron/main/index.ts`）：按打包资源中是否存在 `app.jar` 区分——
  - `local`：启动时挑选可用端口，用**内嵌 JRE 21** 拉起后端 JAR（`BACKEND_URL=http://localhost:<port>`），渲染进程加载本地后端；
  - `remote`：不起后端，引导用户填写远程服务地址。
- `electron/main/config.ts`：路径与模式配置；`localBridge.ts`：渲染进程↔主进程桥；`localToolsExecutor.ts`/`localToolsApproval.ts`/`localToolsConfig.ts`：桌面独占的本地工具执行通道（经 `/api/v1/desktop/ws` WebSocket 与后端通信，带审批）。
- `preload/index.ts`：通过 contextBridge 暴露安全 IPC API。
- 构建脚本：`scripts/build.sh`（产出 JAR）、`download-jre.sh`（下载内嵌 JRE）、`build-all-platforms.sh`、`branding.cjs`（品牌化）；`electron-builder.cjs` 产出 macOS/Windows 安装包，支持代码签名与 GitHub Releases 自动更新。

---

## 10. 插件 SDK

`mateclaw-plugin-api` 提供 SPI（[MateClawPlugin.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-plugin-api/src/main/java/vip/mate/plugin/api/MateClawPlugin.java)）：

- `PluginManifest`（清单）、`PluginContext`（宿主能力入口）、`PluginType`、`PluginException`；
- 扩展点：`channel/PluginChannelAdapter`（自定义渠道）、`memory/PluginMemoryProvider`（记忆后端）、`search/PluginSearchProvider`（搜索 Provider，含 Query/Result 模型）。
- 宿主侧在 `vip.mate.plugin` 包用 `PluginManager` 从 `~/.mateclaw/plugins` 加载，并经 `PluginChannelBridge`/`PluginMemoryBridge`/`PluginSearchBridge` 接入主系统。示例见 `mateclaw-plugin-sample`（HelloPlugin）与 `mateclaw-plugin-search-sample`。

---

## 11. 依赖关系总览

### 11.1 模块依赖

```
mateclaw-plugin-sample ──┐
mateclaw-plugin-search-sample ──┤
                                 ├──▶ mateclaw-plugin-api（SDK，无 Spring 依赖）
mateclaw-server ─────────────────┘            ▲
        │ 打包时纳入 mateclaw-ui 的 static 产物 │
        └─ 运行时可选加载 ~/.mateclaw/plugins 下的第三方插件 ┘

mateclaw-desktop（Node 独立工程）── 内嵌/连接 mateclaw-server 的 JAR
```

### 11.2 后端内部依赖方向（编译期）

```
controller → service → (runtime: graph/executor) → tool / skill / mcp / llm
     │            │                                          │
     └────────────┴────────▶ repository (MyBatis Mapper) ──▶ DB
横切：common(R/异常/SSRF) · config(Security/拦截器) · audit · i18n · workspace(身份/工作空间)
```

`AgentGraphBuilder` 是依赖汇聚点（注入 40+ Bean：工具、技能、MCP、模型、审批、Wiki、记忆、工作空间、failover、多模态、Goal 等）；为打破构造循环，部分协作方（审计、Plan 委派）采用 setter 可选注入。

### 11.3 关键第三方依赖（版本由父 POM 锁定）

Spring AI（openai/anthropic/mcp-client）、Spring AI Alibaba（dashscope starter、graph-core）、Playwright 1.59、POI 5.5.1、Tika 3.3、Flying Saucer 10.2、commonmark 0.28、Batik、jsoup、JGraphT、Pebble、ShedLock 7.7、Caffeine、JJWT 0.12.6、Hutool、ZXing、钉钉 Stream SDK、Lark OAPI SDK、JDA(Discord)、Slack SDK、MySQL/PostgreSQL/H2 Driver（Kingbase 驱动走可选 `kingbase` Maven profile）。

---

## 12. 项目运行方式

### 12.1 环境要求

| 工具 | 版本 | 说明 |
|---|---|---|
| JDK | **21+**（必须，17 无法编译） | 本项目验证用 `openjdk@21`（Homebrew） |
| Maven | 3.9+ | |
| Node.js | 22.x（建议 ≥20） | |
| pnpm | 10+ | `npm i -g pnpm` |
| Docker（可选） | 24+ / Compose v2 | 一键生产形态部署 |

### 12.2 本地开发（H2 内嵌库，无需 Docker/数据库）

```bash
# ① 后端（首次会下载大量依赖，约数分钟）
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home   # macOS+brew 示例
cd mateclaw-server
mvn spring-boot:run
# → http://localhost:18088 （Swagger: /swagger-ui.html）

# ② 前端（新终端）
cd mateclaw-ui
pnpm install
pnpm dev
# → http://localhost:5173 （/api 自动代理到 18088）
```

**默认登录：`admin / admin123`**（仅本地 H2；生产必须用 `MATECLAW_ADMIN_PASSWORD`）。

也可从根 reactor 一次构建：`mvn -DskipTests -pl mateclaw-plugin-api,mateclaw-server -am install`，产物在 `mateclaw-server/target/mateclaw-server-1.8.0.jar`，可直接 `java -jar`。

### 12.3 前后端一体化（前端打进 JAR）

```bash
cd mateclaw-ui && pnpm install && pnpm build     # 输出到 mateclaw-server/.../resources/static
cd ../mateclaw-server && mvn package -DskipTests
java -jar target/mateclaw-server-1.8.0.jar        # 单端口 18088 同时提供页面与 API
```

### 12.4 Docker Compose（PostgreSQL 16 生产形态）

```bash
cp .env.example .env          # 必填 DB_PASSWORD / DB_ADMIN_PASSWORD / JWT_SECRET /
                              # MATECLAW_ADMIN_PASSWORD / MATECLAW_SETTING_KEY /
                              # MATECLAW_CORS_ALLOWED_ORIGINS / MATECLAW_PUBLIC_BASE_URL / SEARXNG_SECRET
docker compose up -d --build
# → http://localhost:18080 （容器内仍监听 18088；含 postgres + searxng + server）
```

健康检查：`GET /actuator/health`。数据卷 `postgres_data`、`server_data`（Wiki 上传 + Skill 工作区）。LLM 的 API Key 不通过环境变量配置，启动后在 **设置 → 模型** 中添加（密钥加密入库、热加载）。

### 12.5 Profile 与关键环境变量

| Profile | 数据库 |
|---|---|
| `dev`（默认） | H2 文件库 |
| `mysql` | MySQL 8 / PolarDB-X（`application-mysql.yml`/`application-polardbx.yml`） |
| `postgres` | PostgreSQL 16（Docker 默认） |
| `kingbase` | 人大金仓（需 `-Pkingbase` 构建并本地安装驱动） |

常用变量：`JWT_SECRET`、`MATECLAW_SETTING_KEY`（敏感配置 AES-GCM 密钥）、`MATECLAW_ADMIN_PASSWORD`、`MATECLAW_CORS_ALLOWED_ORIGINS`、`MATECLAW_PUBLIC_BASE_URL`、`DB_*`、`DASHSCOPE_API_KEY`（仅启动兜底，真相源在数据库）、`PLAYWRIGHT_ALLOW_PRIVATE_NETWORK`（内网 SSRF 放行）、`MATE_WIKI_ALLOWED_SOURCE_ROOTS`、`MATECLAW_SKILL_WORKSPACE_ROOT`、`H2_CONSOLE_ENABLED`。完整说明见 [.env.example](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/.env.example)。

### 12.6 测试与质量门

- 后端：`mvn test`（JUnit5 + Mockito + ArchUnit 架构约束，如"工具必须覆写 call(String,ToolContext)"、"CronJobRunner 禁止事务"）；`-Pmedia-gen` 只跑多媒体生成测试。
- 前端：`pnpm test`（Vitest）、`pnpm lint`（ESLint + snowflake 精度检查）、构建内置 `vue-tsc` 类型检查。
- CI：`.github/workflows/ci.yml`。

### 12.7 桌面端

```bash
cd mateclaw-desktop
pnpm install
pnpm setup          # build.sh 产出 app.jar + download-jre.sh 下载内嵌 JRE
pnpm dev            # 开发
pnpm package:mac:local   # 打 local（含后端）macOS 包；:remote 为纯远程客户端
```

---

## 13. 部署与 CIIC 定制说明

- **统一门户前缀 `/portal/`**：见 [mateclaw-ui/PORTAL_PREFIX.md](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/PORTAL_PREFIX.md)。前端前缀是**构建期**参数 `MATECLAW_PUBLIC_BASE=/portal/`（非运行期），需重新构建镜像；后端配套设置 `SERVER_SERVLET_CONTEXT_PATH=/portal`，K8s 健康检查改为 `/portal/actuator/health`，网关需保留前缀、支持 SSE 与 WebSocket Upgrade。
- **品牌**：UI 使用 `public/logo/ciic-logo-transparent.png`，页面标题"中智AI门户"；桌面端另有 `branding.config.json` 与 branding 脚本。
- **发行版裁剪**：本发行版在 [application.yml](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/resources/application.yml) 中设置 `mateclaw.goal.enabled=false`，停用持续目标的自动评估/跟进（表保留兼容）。
- **K8s**：`deploy/k8s/`（namespace/configmap/secret 示例/deployment/service/ingress/pvc + searxng），`deploy/k8s-local/` 提供 kind 本地集群（自带 MySQL Dockerfile 与补丁），`deploy/macos-arm64/` 提供 Apple Silicon 的 compose/脚本。
- **内网部署**：见 [INTRANET_DEPLOYMENT.md](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/INTRANET_DEPLOYMENT.md)；Maven 加速可用 `-Paliyun-first` 或 `MAVEN_FLAGS=-Paliyun-first`；skill Python 依赖可配 `PIP_INDEX_URL`。
- **升级**：Flyway 自愈迁移；升级注意见 [UPGRADING.md](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/UPGRADING.md)（注意：Docker 栈已从 MySQL 切换到 PostgreSQL 16，属于破坏性变更，旧卷不自动迁移）。

---

## 14. 附录：REST API 与配置速查

### 14.1 路由约定

- 统一前缀 `/api/v1`；统一响应体 `{ "code":200, "msg":"...", "data":... }`。
- 认证：`Authorization: Bearer <JWT>`（开放接口用 `X-API-Key` 类头，经 KbOpenApiAuthFilter）；多租户用 `X-Workspace-Id` 头。
- 流式：`POST /api/v1/chat/stream` 产出 SSE，事件含 content_delta/thinking_delta/tool/phase/approval/usage/done/error，支持 `reconnect=true&lastEventId=`。
- Swagger UI：`/swagger-ui.html`（生产 profile 默认仅 ADMIN 可见，`MATECLAW_OPENAPI_EXPOSE_UI=true` 放开）。

### 14.2 端口

| 服务 | 端口 |
|---|---|
| 后端（本地/JAR/容器内） | 18088 |
| 前端 Vite dev | 5173（代理 18088） |
| Docker 宿主机映射 | 18080 → 18088 |
| OpenAI OAuth 本地回调 | 1455 |
| PostgreSQL（compose 内网络，不暴露宿主） | 5432 |
| SearXNG（内网络） | 8080 |

### 14.3 常用配置分组（application.yml）

- `mate.agent.graph.observation.*`：观察结果字符预算与摘要阈值；
- `mate.agent.tool.timeout.*`：工具超时（默认 300s，shell 120s，web 30s）；
- `mate.agent.tool-result.*`：工具结果溢写（8000 字符阈值、read_file 禁止溢写防递归）；
- `mate.agent.conversation.window.*`：上下文窗口（默认 128k、压缩触发比 0.75）；
- `mate.wiki.*`：分块大小、页面上限、并行度、上传目录、扫描限制；
- `mate.memory.*`：Dreaming、事实投影、记忆文件硬上限；
- `mateclaw.llm.failover.health.*`：故障阈值 3 次 / 冷却 5 分钟；
- `mateclaw.workspace.sandbox.*`：文件工具沙箱根（默认 fail-closed）；
- `mateclaw.skill.*`：上传限额、工作区、Curator、Hub 地址；
- `mateclaw.hooks.*`：Hook 全局限流/并发/审计保留期。

### 14.4 入门阅读顺序建议

1. [MateClawApplication.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/MateClawApplication.java) → [application.yml](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/resources/application.yml)
2. [SecurityConfig.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/config/SecurityConfig.java) → [ChatController.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/channel/web/ChatController.java)
3. [AgentService.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/agent/AgentService.java) → [AgentGraphBuilder.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/agent/AgentGraphBuilder.java) → [StateGraphReActAgent.java](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-server/src/main/java/vip/mate/agent/graph/StateGraphReActAgent.java)
4. `graph/node/`（Reasoning/Action/Observation/FinalAnswer）→ `graph/executor/ToolExecutionExecutor` → `tool/guard`
5. `llm/routing`（failover/多模态）→ `tool/mcp/runtime/McpClientManager`
6. `wiki/service/WikiProcessingService` → `workflow/runtime/WorkflowRunner` → `trigger/dispatch/TriggerDispatcher`
7. 前端：[main.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/main.ts) → [router/index.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/router/index.ts) → [api/index.ts](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/api/index.ts) → `composables/chat/` → [ChatConsole.vue](file:///Users/wanglei/Projects/work/中智/team_claw/ciic-portal-source/mateclaw-ui/src/views/ChatConsole.vue)
