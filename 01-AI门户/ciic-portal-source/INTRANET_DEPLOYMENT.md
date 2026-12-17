# MateClaw 公司内网部署指南

本文适用于单节点 Docker Compose 部署，供公司员工通过内网域名或固定 IP 使用。

## 1. 上线前准备

1. 在一台安装了 Docker Engine 和 Docker Compose 的 Linux 主机上克隆发布版本。
2. 复制 `.env.example` 为 `.env`，填写所有空白必填项。
3. `MATECLAW_CORS_ALLOWED_ORIGINS` 与 `MATECLAW_PUBLIC_BASE_URL` 必须填写员工实际访问地址，例如 `http://mateclaw.intra.example.com`。
4. 设置强 `MATECLAW_ADMIN_PASSWORD`。系统仅在数据库仍为出厂密码时写入，之后不会覆盖管理员主动修改的新密码。
5. 若 AI 浏览器需要访问 `10.x`、`172.16-31.x` 或 `192.168.x` 内网页面，设置 `PLAYWRIGHT_ALLOW_PRIVATE_NETWORK=true`；否则保持 false。
6. 仅在前置反向代理覆盖转发头、并且应用端口不被用户直接访问时，设置 `MATECLAW_TRUST_FORWARDED_HEADERS=true`。

生成随机密钥可使用：

```bash
openssl rand -base64 48
```

`JWT_SECRET`、`MATECLAW_SETTING_KEY`、数据库密码和 SearXNG 密钥必须各不相同，并由公司密码管理系统保存。

## 2. 启动与验收

```bash
docker compose config
docker compose up -d --build
docker compose ps
```

验收至少包括：管理员登录、普通员工登录、模型调用、知识库文件跳转、联网开关、Canvas 连续编辑与 Word/PDF 导出、服务重启后的数据保留。

## 3. 备份与恢复

以下脚本可直接用 `sh` 执行；若要使用 `./scripts/...` 形式，请先为脚本添加可执行权限。

每天备份 PostgreSQL，并同时备份 Docker 卷 `server_data`。数据库备份命令：

```bash
sh scripts/backup-postgres.sh
```

恢复会替换现有数据库对象，必须先确认备份文件并执行：

```bash
sh scripts/restore-postgres.sh --confirm backups/mateclaw-YYYYMMDD-HHMMSS.dump
```

每次正式升级前，应在隔离环境实际恢复一次数据库备份和 `server_data`，确认文件、知识库、技能与加密配置均可读取。

## 4. 内网运维建议

- 推荐使用公司已有 Nginx、网关或负载均衡器提供内网域名与 TLS；若暂时直接使用 HTTP，确保仅可信办公网段可访问 18080 端口。
- PostgreSQL 和 SearXNG 默认不映射宿主机端口，不要为了调试长期开放。
- 收集容器日志并设置磁盘、数据库连接池、服务健康和 5xx 错误告警。
- 每次升级使用明确版本标签，不直接部署持续变化的 `master` 分支。
- 当前 SSE/流式状态存放在单个 JVM 内；多节点部署需会话粘滞或在后续改造为共享状态。
