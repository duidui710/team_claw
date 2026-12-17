# 01-AI门户（agent 工作区）

本目录归"门户 agent"管理。核心是 `ciic-portal-source` 完整 Git 仓库（AI 门户 mateclaw），外加历史交付与发布资料。

## 内容清单

| 目录/文件 | 内容 |
| --- | --- |
| `ciic-portal-source/` | AI 门户源码仓库：`mateclaw-server`（后端）、`mateclaw-ui`（前端）、`mateclaw-desktop`、插件模块、**用户中心相关代码**（user-center-server / identity-client / identity-sample-app，另有软链视图在 `../03-用户中心/`） |
| `ciic-ai-mac-arm64-20261010/` | 2026-10-10 的 macOS arm64 交付包及说明文档 |
| `portal-upload-parts/` | 门户生产包上传分片（.part-*） |
| `release-20261112-r2/` | 2026-11-12 r2 发布包：mateclaw-server、user-center-server 及部署脚本 |

## 快速索引

- 总体架构与模块地图：`ciic-portal-source/代码文件地图.md`、`功能定位地图.md`、`CODE_WIKI.md`
- 生产部署记录：`ciic-portal-source/docs/deployment/`（测试与生产部署、主数据接入等）
- 用户中心认证细节：`ciic-portal-source/docs/user-center/`（也可从 `../03-用户中心/docs-user-center/` 进入）

## 边界提醒

1. 仓库内含用户中心代码，但用户中心相关任务优先在 `../03-用户中心/` 工作区操作（软链同一份文件）。
2. 生产环境信息（节点、K8s 命名空间 mateclaw、堡垒机）与网络策略见 `../00-总览/网络策略/` 及仓库内 deployment 文档；密钥不入 Git。
