# 02-中台（agent 工作区）

本目录归"中台 agent"管理。核心是 `ciic-ai-platform-source` 完整 Git 仓库（AI 中台：AI 能力市场 + Higress 网关治理平台，2026-12-15 封版交付）。

## 模块速览

| 模块 | 内容 |
| --- | --- |
| `ai-platform-backend/` | Java 21 / Spring Boot 后端（能力市场、试用、凭据、调用观察、网关适配、REST-MCP）+ Python 3.12 采集器 + 14 个 Go WASM 网关插件 |
| `ai-platform-frontend/` | Vue 3 市场前端（Nginx 镜像模板） |
| `deploy/` | Higress 2.2.5 官方版本锁、镜像离线转运、集群部署渲染 |
| `docs/` | 集团行业云部署手册、封版验证、本机复现与用户中心接入记录 |

## 快速索引

- 仓库总说明与构建验证命令：仓库根 `README.md`
- 部署与依赖接入：`docs/集团行业云部署手册.md`、`docs/Higress私有化部署.md`
- 用户中心接入进展（OIDC 客户端登记表、配置参数）：`docs/本机复现与用户中心接入实施记录.md`
- 已知上线阻塞（官方 2.2.5 下 AI 路由发布未通过）：`docs/r3 冷启动复验记录.md`

## 边界提醒

1. WASM 制品按 SHA-256 锁定在 `deploy/wasm-index.json`，不使用本机重编件替代封版制品。
2. 本机复现证据在 Git 忽略的 `build/handoff/`（含密钥目录的私有文件，不提交）。
3. 中台身份接入用户中心：与 `../03-用户中心/` 工作区协作；网关业务 API 鉴权走中台自己的 Key 体系，与用户中心无关。
