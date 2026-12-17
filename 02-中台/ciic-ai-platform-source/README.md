# AI 中台 · 2026-12-15 封版交付

本仓库交给集团行业云团队部署。市场前端与 Higress 官方控制台是两套独立应用；市场通过平台后端和受控接口管理网关，不修改官方控制台、控制器或网关源码。业务客户端直连 Higress，不经市场后端转发。

| 目录 | 内容 |
|---|---|
| `ai-platform-frontend/` | 市场 Vue/TypeScript 源码、测试和 Nginx 镜像模板 |
| `ai-platform-backend/` | Java 21 / Maven 源码和 Flyway 迁移、Python 3.12 采集器、WASM 插件源码、部署脚本及测试 |
| [`deploy/higress/`](deploy/higress/) | Higress 官方版本锁、镜像离线转运和集群部署渲染 |
| `deploy/wasm-index.json` | 封版插件路径与 SHA-256 清单 |
| [`artifacts/`](artifacts/) | 官方 Higress Helm 包和平台封版 WASM 制品的 SHA-256；WASM 二进制单独交接 |
| `docs/` | 集团接入、安装、上线验收和回退说明 |

**行业云未预装 Higress：先看 [Higress 私有化部署手册](docs/Higress私有化部署.md)，再按 [集团行业云部署手册](docs/集团行业云部署手册.md) 接入平台和依赖件。** [封版验证与未验证项](docs/封版验证.md)说明本次验证边界。正式放量前须完成集团数据库、Redis、OSS、证书、身份和网关链路的真实环境验收。会话亲和与自动降级、采集高可用都有单独的上线条件，不会因为三个应用 Pod Ready 就自动通过。

## 取件

以交付仓库的 `main` 为准。Git 包含平台源码、部署脚本与锁文件，不包含镜像、Higress 官方源码快照或重复的源码压缩包。平台部署使用已经验证过的 WASM 二进制，由交付方通过内部制品渠道单独提供 `ai-platform-wasm-2026-12-15.tar.gz`；校验值在 `artifacts/ai-platform-wasm-2026-12-15.tar.gz.sha256`。

同事在联网电脑上准备目标架构，运行 [`deploy/package-offline.py`](deploy/package-offline.py)，构建三个自研镜像、拉取五个锁定的原版 Higress 镜像，并打成同一个离线包。行业云只导入镜像和制品，从不在集群内重编。构建前提和导入步骤见[镜像构建与上云交接](docs/镜像构建与上云交接.md)。

## 构建与验证

同事要在本机逐架构构建、打包或推送三个平台镜像，使用 [`deploy/build-images.sh`](deploy/build-images.sh)；详细参数、Higress 转运和行业云已有 PaaS 配置见[镜像构建与上云交接](docs/镜像构建与上云交接.md)。另见 [r3 冷启动复验记录](docs/r3%20冷启动复验记录.md)，了解复验结果和上线前还需补验的项目。

```bash
(cd ai-platform-backend && mvn -B clean package)
(cd ai-platform-frontend && npm ci && npm test && npm run build)
python3.12 -m venv build/venv
build/venv/bin/python -m pip install -r ai-platform-backend/collector/requirements.txt
(cd ai-platform-backend && ../build/venv/bin/python -B -m unittest discover -s collector -t .)
(cd ai-platform-backend && python3.12 -B -m unittest discover -s scripts && python3.12 -B scripts/verify_group_native_boundary_render.py)
python3.12 -B ai-platform-backend/scripts/release.py contexts build/image-contexts
```

构建依赖从集团批准的 Maven/npm/PyPI/Go 代理取得，保持锁文件及版本约束。Go 模块彼此独立，在 `gateway-plugins/*` 含 `go.mod` 的各目录执行 `go test ./...`。不需要为首次部署在集群内重编 WASM。

Git 收录源码、文档、非敏感样例、锁文件和官方 Helm 包。现役凭据、用户和业务数据、调用正文、诊断记录、本机运行目录和临时构建产物均不随仓库交付。真实配置由集团 Secret 管理和发布流程注入。
