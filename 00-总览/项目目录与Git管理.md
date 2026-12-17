# 项目目录与 Git 管理

本目录下有两个独立的源码仓库，包含 AI 门户、用户中心、AI 中台三个服务。上层目录仅用于统一归档，不初始化为 Git 仓库。

2026-12-17 起本地目录按"一分区 = 一服务关注域"组织，便于多 agent 分工：每个 agent 管理一个分区，主 agent 在根目录 `README.md` 协调。

```text
team_claw/
├── README.md                     # 主 agent 索引与分区说明
├── 00-总览/                      # 共享资料（本文件、协作指南、网络策略）
├── 01-AI门户/                    # 门户 agent 工作区
│   ├── ciic-portal-source/       # 仓库一：AI 门户和用户中心
│   │   ├── mateclaw-server/      # 门户后端
│   │   ├── mateclaw-ui/          # 门户前端
│   │   ├── user-center-server/   # 独立运行的用户中心
│   │   ├── identity-client/      # 身份/目录 HTTP 客户端
│   │   ├── identity-sample-app/  # 独立应用接入示例
│   │   └── deploy/user-center/   # 用户中心本地运行及交付工具
│   ├── ciic-ai-mac-arm64-20261010/  # 已有交付目录
│   ├── portal-upload-parts/         # 已有上传分片
│   └── release-20261112-r2/         # 已有发布目录
├── 02-中台/                      # 中台 agent 工作区
│   └── ciic-ai-platform-source/  # 仓库二：AI 中台
│       ├── ai-platform-backend/ # Java 后端、Python 采集器、网关插件源码
│       ├── ai-platform-frontend/ # 中台前端
│       ├── deploy/              # 构建、离线打包及 Higress 转运
│       └── docs/                # 交接、部署及本机复现记录
└── 03-用户中心/                  # 用户中心 agent 工作区（软链接视图）
    ├── README.md                # 职责与边界说明
    ├── user-center-server/ → ../01-AI门户/ciic-portal-source/user-center-server
    ├── identity-client/ → …     # 其余链接见 README
    └── docs-user-center/ → …
```

注意：`03-用户中心/` 下的链接指向仓库一内的真实文件，Git 提交仍走 `ciic-portal-source`，不要在链接目录内另建仓库。

## 公司 Git 仓库

| 公司仓库 | 内容 | 交付分支与提交 |
| --- | --- | --- |
| [ai--](https://ai.ciic.com/pantheon/ciic-portal/ai--) | 门户、用户中心、父 POM、共享客户端及部署资料 | `codex/portal-user-center`，`56fe802` |
| [ai-platform](https://ai.ciic.com/pantheon/ciic-portal/ai-platform) | 中台源码、部署脚本、制品版本锁及验收记录 | `codex/local-reproduction`，`04dd392` |

门户与用户中心可独立部署。现阶段把用户中心拆到第三个仓库，需要另外解决 Maven 父工程、`identity-client` 版本发布以及现有构建脚本兼容，不是进入 Git 管理的前置条件。

## 本次推送

1. 门户交付分支基于公司 `main` 的 `88c1a13`，用一个提交收录原本地 `feature/user-center` 在 `52f7015` 的完整文件内容。原分支历史中的 17 个本地提交包含旧测试密钥记录。单提交整理保留当前文件内容，远程分支适合按公司流程审查。
2. 中台分支基于公司 `main` 的 `b30c002`，提交本机复现实施记录与验收结果。文档记录用户中心待接入和原生 AI 发布阻塞。
3. Git 管理源码、版本锁、部署脚本和选定文档。实际 `.env`、运行凭据、数据库与业务导出、Kubeconfig、私钥和构建输出保存在本机运行目录。封版 WASM 与离线镜像包通过制品渠道交付。门户已跟踪的三份 `.runtime/tessdata` 为 OCR 资源。

## 早期本地草稿

转向公司 Git 之前制作的隔离快照位于 `ciic-ai-platform-source/build/github-prep-20261217/`。以下两个初始提交仅作为本地草稿保存。正式交付使用上表的公司 Git 分支。

| 发布草稿 | 初始提交 | 文件数 |
| --- | --- | --- |
| `ciic-portal` | `db93a3602383` | 4,050 |
| `ciic-ai-platform` | `50024eb74519` | 963（含两份本机复现文档） |

初筛未在两个快照中匹配到已知历史测试密钥。检查范围见同目录的 `preflight.json`。
