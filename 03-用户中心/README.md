# 03-用户中心（agent 工作区）

本目录是用户中心的**软链接视图**，供"用户中心 agent"在此范围内操作。真实代码物理上位于 `../01-AI门户/ciic-portal-source` 内——那是一个完整的 Git 仓库，用户中心是它的一部分。

## 链接清单

| 链接 | 指向 | 内容 |
| --- | --- | --- |
| `user-center-server/` | 门户仓库 `user-center-server/` | 用户中心服务本体（独立运行，PostgreSQL） |
| `identity-client/` | 门户仓库 `identity-client/` | 薄 HTTP 身份/目录客户端（供应用后端调用中心） |
| `identity-sample-app/` | 门户仓库 `identity-sample-app/` | 第二应用接入示例 |
| `deploy-user-center/` | 门户仓库 `deploy/user-center/` | 本地运行、客户端管理脚本、验收工具 |
| `docs-user-center/` | 门户仓库 `docs/user-center/` | 认证入口与验收覆盖、联调对接清单、验收记录 |

## 本 agent 的职责范围

- 用户中心服务本身的开发、配置与部署（客户端登记、密钥轮换、目录策略）
- OIDC / MDM 主数据接入（组织 `zzjgzsj`、人员 `ryzsj` 推送入口）
- 目录快照 + 增量 + 游标消费机制
- 各应用（门户、中台）作为客户端的注册与联调

## 必须知道的边界

1. **Git 提交走门户仓库**：在此目录改动代码后，去 `../01-AI门户/ciic-portal-source` 执行 Git 操作；本目录内的链接不是独立仓库，不要在这里 `git init`。
2. 密钥和凭据不入 Git、不入命令行参数；`manage-client.py` 生成的密钥只写入 `client-credentials/`（0700）私有目录。
3. 公司 Git 正式分支见 `../00-总览/项目目录与Git管理.md`。
4. 门户和中台如何接入用户中心：见 `docs-user-center/认证入口与验收覆盖.md` 与中台仓库 `docs/本机复现与用户中心接入实施记录.md`。
