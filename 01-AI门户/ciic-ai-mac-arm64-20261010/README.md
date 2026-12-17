# 中智 AI 门户 · M 系列 Mac 本地交接包

这是 2026-10-10 当前工作区重新构建的应用，包含未提交改动，不是官方 Git 发布版。
后端 JAR 已包含最新版前端。无需安装 Java、Node 或 Maven。

## 包的形式与限制

本包是 **预编译应用 + ARM64 镜像构建启动包**，不是已导出的离线 ARM64 镜像。
首次在 Mac 上启动会下载 Playwright 1.59.0 Noble、MySQL 8.4 LTS 和 Ubuntu 软件包，
然后在 Mac 原生构建 ARM64 运行时。需要互联网/公司允许的镜像仓库访问。
发送方的 Windows/x86 主机未完成 Mac 实机验收，不能声称所有功能已在 Mac 验证。
运行时版本与项目 Playwright 依赖保持一致：https://playwright.dev/java/docs/docker

交付前验证：前端构建通过，后端重新编译打包通过，21 项针对性测试通过。
在隔离的 amd64 临时运行时与全新 MySQL 8.4 下，已验证健康检查、门户静态资源、
管理员登录，以及设置接口实际返回公司搜索 provider=ciic、fallback=false。
这证明应用与数据库配置可启动，不替代 Mac ARM64 实机验收。

采用独立本地 MySQL（MySQL 协议，与公司 PolarDB-X 环境使用同类驱动，但不是 PolarDB-X）。
不读取或修改公司 ECS、公司数据库、现有本机数据库；首次为全新账户和空业务数据。
不含任何现有用户数据、API Key、搜索凭据或 Kubernetes Secret。
HTTP 服务只绑定本机 127.0.0.1，不向局域网公开；这不是生产部署配置。

## 首次启动

1. 安装并打开 Docker Desktop 的 Apple Silicon 版本。建议至少分配 8 GB 内存，
   为镜像、构建缓存及本地数据库留足磁盘空间。
2. 解压到个人目录，在终端进入解压目录。不要在压缩包内直接运行。
3. 执行 `bash configure.sh`。它只在首次生成独立随机密钥，不覆盖已有 `.env`。
4. 用文本编辑器打开 `.env`，填写获授权的 `CIIC_SEARCH_APP_ID`、
   `CIIC_SEARCH_API_KEY`、`CIIC_SEARCH_API_SECRET`。保留其余已生成值。
   不要把 `.env` 提交 Git 或发给别人。密钥包含 `$`/`#` 时请遵循 Compose .env
   单引号写法，勿把配置文件当作 shell 脚本执行。
5. 执行 `bash start.sh`。首次下载/构建耗时较长；健康检查成功后输出访问地址。
6. 打开 http://localhost:18080/portal/ 。用户名 `admin`，初始密码在 `.env`
   的 `MATECLAW_ADMIN_PASSWORD`。该值只负责首次初始化，不会重置之后修改的密码。

## 配置公司的模型

在模型管理中添加自定义 OpenAI 兼容提供商：

- Base URL：`http://test-ai.zb.ciic/llm/apis/ais-v2`，不要自行追加 `/v1`。
- API Key：由公司正式渠道获取完整 Key；不要把 `Authorization: Bearer` 一起填入。
- 协议：OpenAI 兼容（Chat Completions）。
- 对话模型：`deepseek-v4-flash-2`（须以公司当前授权为准）。
- Embedding：在同一提供商下添加 `qwen3-embedding-4b`，测试成功后设为系统默认。

当前构建包含 Embedding HTTP/1.1 请求修复与单次连通性测试，
以及公司联网搜索接入。搜索强制只走公司服务，无备用服务；未配搜索凭据将拒绝启动。
模型/Embedding Key 在登录后配置，不会预装发送方的凭据。
Mac 仍须拥有公司域名解析、网络路由及对应 API 权限；本地启动成功不等于公司 API 可用。

## 验收与日常操作

- `docker compose ps`：server 和 db 均应 healthy。
- `curl -f http://localhost:18080/portal/actuator/health`：应返回 `UP`。
- 新建对话、验证公司模型回复。
- 测试 qwen3-embedding-4b，再上传无敏感内容的小文档完成索引与检索验收。
- 发起需要联网的提问，确认日志出现 `搜索成功 (provider=ciic`。
- 停止：`docker compose stop`；继续启动：`docker compose up -d --wait`。
- 排查：`docker compose logs --tail=100 server`。日志可能含对话内容，不要直接外发。
- 检查架构：`docker image inspect ciic-ai-portal:1.8.0-mac-arm64-20261010 --format '{{.Architecture}}'`，应为 `arm64`。

数据库及上传文件分别保存在 Compose 的 `db_data` / `server_data` 卷中。
不要执行 `docker compose down -v`，它会删除本地数据；普通 `docker compose down` 保留卷。
不要丢失 `.env` 中的加密密钥，否则已有提供商凭据可能无法解密。

## 已知未完成事项

MateClaw 自我介绍残留尚未彻底修复。本包如实保留当前代码，未声称解决该问题。
需检查助手提示词、工作区文档和持久记忆；不是换 ARM64 或新建对话就一定消失。
SSO/公司主数据对接尚未在本包中完成，不会自动继承公司员工账户。
所有工具的端到端能力取决于独立配置与外部权限；此包不保证未验收的能力。
