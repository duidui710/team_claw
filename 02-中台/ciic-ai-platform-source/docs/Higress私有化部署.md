# Higress 2.2.5 私有化部署（行业云没有预装 Higress）

交付的是 **原版 Higress**：Gateway（数据面）、Controller/Pilot（控制面）、官方 Console、官方 Plugin Server。平台通过原生 API 和 K8s 资源接入，**不修改官方前后端、数据面、Chart 或内置插件源码**。行业云生产集群只拉集团内网镜像、只取内网插件，不需要访问 GitHub、官方 Helm 仓或公网镜像仓。

## 1. Git 里拿什么

| 交付内容 | 位置 | 用途 |
|---|---|---|
| 官方 Helm 包（含 core、console 子 Chart 和 Higress CRD） | [`artifacts/higress/higress-2.2.5.tgz`](../artifacts/higress/higress-2.2.5.tgz) | 用于初装和生成升级声明，无需 `helm repo add` 或在线更新依赖 |
| 版本锁、部署参数与工具 | [`deploy/higress/`](../deploy/higress/) | `chart.lock.json` 固定 Helm 包和 SHA-256；`images.lock.json` 固定 5 个镜像的索引与 amd64/arm64 摘要；另含镜像转运和部署渲染脚本 |
| 平台构建、WASM 制品和 PaaS 接入 | [镜像构建与上云交接](镜像构建与上云交接.md) | 在联网电脑生成含三个平台镜像及五个原版 Higress 镜像的离线交付包 |

本流程不构建 Higress，也不读取官方源码。部署渲染脚本会自动校验 Chart SHA-256。

## 2. 把镜像送到集团内网

镜像层不放普通 Git。整包交付时 `higress-oci/` 已有五个镜像，直接执行下方 `import` 和 `verify-private`；独立维护 Higress 时也可以使用下方 `mirror` 或 `export`。部署前由镜像仓团队同步五个镜像（`higress`、`pilot`、`gateway`、`console`、`plugin-server`），扫描并批准镜像，保留多架构索引、按 digest 拉取；不得用本地 `docker pull/tag/push` 把多架构索引改成单架构。确保目标仓支持上游 OCI 索引及其附带证明清单。

```bash
# 并非公网地址：替换为集团实际的镜像仓主机和项目，不能带 https://。
export REGISTRY=registry.group.example/infra

# 中转机既能访问官方源也能访问集团仓时：
python3.12 -B deploy/higress/mirror_images.py mirror "$REGISTRY"

# 或者：允许访问官方源的中转机导出完整 OCI 目录，经集团批准的介质转运；
# 进内网后从转运目录导入。不要修改目录或单独取其中某个分片。
python3.12 -B deploy/higress/mirror_images.py export build/higress-oci
python3.12 -B deploy/higress/mirror_images.py import "$REGISTRY" build/higress-oci

# 在内网检查 5 个 tag 的索引及 amd64/arm64 子 manifest 均与交付锁匹配：
python3.12 -B deploy/higress/mirror_images.py verify-private "$REGISTRY"
```

工具为 Python 3.12、Skopeo；用集团批准的认证文件/`skopeo login` 与 CA，不关闭 TLS 校验。镜像仓启用保留策略，不回收正在部署的五个索引或子镜像。节点须信任内网镜像仓证书，拉镜像账号只读，集群无须公共镜像仓凭据。K8s 初装还需要 Helm、带 Kustomize v5 的 `kubectl`，以及有权安装 CRD 和集群 RBAC 的运维/GitOps 身份；市场运行身份仍用最小权限。

## 3. 从空集群安装

固定 `KUBE_CONTEXT` 为行业云目标集群，向平台管理员确认 K8s 版本、目标节点架构、默认 DNS 后缀 `cluster.local`、专用命名空间和唯一 ingress class；若行业云自定义集群 DNS 后缀，先适配平台里依赖 `cluster.local` 的路径再上线。以下示例与 `group.settings.example.json` 对齐。将 `KUBE_VERSION` 改为目标服务器版本。启用了镜像认证才传 `--pull-secret`，对应 Secret 先由集团密钥系统创建。部署前准备平台采集密钥；也可以先验证不带采集的基础网关（省略 `--capture-intent`），之后按下一节接入。

```bash
export KUBE_CONTEXT=REPLACE_WITH_APPROVED_KUBE_CONTEXT
export KUBE_VERSION=REPLACE_WITH_SERVER_VERSION
export GW_NS=ai-platform-gateway
export INGRESS_CLASS=ai-platform-higress
export PULL_SECRET=group-registry-pull

# 先按集团手册生成 build/group-rendered；此步骤只渲染，不安装市场。
python3.12 -B deploy/higress/render.py --registry "$REGISTRY" --namespace "$GW_NS" \
  --ingress-class "$INGRESS_CLASS" --pull-secret "$PULL_SECRET" --kube-version "$KUBE_VERSION" \
  --capture-intent build/group-rendered/gateway-merge-intent.json build/higress-rendered
```

`render.py` 只读取官方 Chart，本地渲染后用 Kustomize 固定内网镜像 `@sha256`、设置原生 Console 的默认首页初始化标志（不生成把 `/` 指向 Console 的示例路由），可选地给 gateway 挂采集 Secret（`0440`，`fsGroup: 1337`，与锁定版本 gateway 的运行组一致）、在首次创建的 `McpBridge/default` 中预填采集 DNS。它不写集群、无公网入口，不启用另装 Redis/Prometheus/Grafana/cert-manager。输出默认是 ClusterIP，网关与 Plugin Server 各两副本；集团仍要验证节点/可用区分布、资源和策略。禁止业务网络访问 Console、Controller、Plugin Server、Envoy 管理口；Console 只通过运维入口或明确授权的端口转发访问。

按渲染结果给资源：2.2.5 官方 Chart 的双副本基线约请求 **8.75 GiB 内存 / 5.65 vCPU**（仅 Higress，不含 K8s 系统组件、市场或其他依赖）；每个 Gateway 请求 2 GiB / 2 vCPU，Controller Pod 两个容器合计请求 4 GiB / 1 vCPU。容量以目标渲染和集群调度结果为准；正式环境为滚动升级留出额外资源，并验收双副本的节点分布。

```bash
# 先通过集团审批，创建网关命名空间和本次所用的 Secrets；确认没有旧网关归属冲突。
kubectl --context "$KUBE_CONTEXT" create namespace "$GW_NS"
kubectl --context "$KUBE_CONTEXT" apply --server-side --dry-run=server -f build/higress-rendered/01-crds.yaml
kubectl --context "$KUBE_CONTEXT" apply --server-side -f build/higress-rendered/01-crds.yaml
kubectl --context "$KUBE_CONTEXT" wait --for=condition=Established --timeout=90s \
  crd/wasmplugins.extensions.higress.io crd/http2rpcs.networking.higress.io \
  crd/mcpbridges.networking.higress.io crd/envoyfilters.networking.istio.io

# 仅第一次。create 不会覆盖既有对象；不放进周期同步、重建或自动 prune。
kubectl --context "$KUBE_CONTEXT" create --dry-run=server -f build/higress-rendered/02-create-only.json
kubectl --context "$KUBE_CONTEXT" create -f build/higress-rendered/02-create-only.json

# 复核声明后，由集团发布系统用同一 field manager 应用；不得 force-conflicts。
kubectl --context "$KUBE_CONTEXT" apply --server-side --dry-run=server \
  --field-manager=higress-release -f build/higress-rendered/03-higress.yaml
kubectl --context "$KUBE_CONTEXT" apply --server-side \
  --field-manager=higress-release -f build/higress-rendered/03-higress.yaml
(
  set -e
  for workload in higress-controller higress-plugin-server higress-gateway higress-console; do
    kubectl --context "$KUBE_CONTEXT" -n "$GW_NS" rollout status "deployment/$workload" --timeout=10m
  done
)
```

`02-create-only.json` 只创建空的 Console Secret、`McpBridge/default` 和官方 `key-auth.internal` 的初始配置，不含账号、真实 key 或路由权限。新装的专用 `McpBridge/default` 带 `platform.ciic.com/managed-by` 标签，值须与平台 `backend.managedBy` 一致（默认 `ai-platform`；自定义时用 `--managed-by`）。升级已有网关时不重建该对象：只有超管确认指定 Bridge 可由本市场管理上游来源后，才为它补这个标签，不能给其他网关或共享资源批量授权。Key Auth 不做全局拦截（`global_auth:false`），市场按路由赋权；初始鉴权 WASM 配置为 `FAIL_CLOSE`，官方 Console 2.2.5 的 SDK 写入逻辑可能把它恢复为 `FAIL_OPEN`；产品不改官方源码，集团若要求故障时也必须拒绝，需通过资源准入/原生 API 写入管控并复核故障验证，不满足不得放量。若初装只成功一部分，逐个核对对象，**只补缺项**，不要套用整份初装声明。共享集群若已有同名 CRD、入口类或角色，先由集群团队审查版本与归属；不覆盖既有安装。本流程以官方 Chart 渲染为输入、集团 GitOps/SSA 应用为发布方式，**同一套资源不再另走 `helm upgrade --install`**，否则会形成两套归属与变更路径。

## 4. 接平台前的检查与上线

1. 内网超管通过官方 Console 初始化账号，准备平台受控访问 Console 的凭据；验证普通市场用户无法访问管理入口。核对 `higress-config`、`McpBridge/default`、`key-auth.internal` 和 IngressClass 已存在，不导入本机消费者或业务路由。市场通用消费者由平台后端初始化创建，不由部署人员手工复制 key。
2. 从真实网关副本和平台网络验证内网 DNS、上游、证书、Redis 及制品可达。用 `python3.12 -B deploy/higress/check_plugin_server.py http://higress-plugin-server.<网关命名空间>.svc` 检查五个基线官方 WASM（也可以从经授权的本地 port-forward 检查）；核对 Console 创建的原生插件仍引用内网；在目标节点阻断公网后重跑。`key-auth/2.0.0` 是初装前必需项，另外按所启用的模型能力核对 `ai-proxy`、`ai-statistics`、`model-mapper`、`ai-load-balancer`。平台自有 WASM 由集团内网制品服务提供。
3. 已随初装部署采集挂载和 DNS registry 的，后续每次渲染都带同一份更新后的 `--capture-intent`。先装基础网关后加采集的，重新渲染 `03-higress.yaml` 并在**现有** `McpBridge/default` 里只追加 `mergeRegistries` 列出的缺项，不用 `02-create-only.json` 重建。再执行[集团行业云部署手册](集团行业云部署手册.md)的采集和市场安装流程。不要提前放量。
4. 用平台发布真实测试能力，验证有权调用、无权被拒、试用命中同一个业务路由，并观察插件拉取失败时鉴权不会绕过（包括变更后和滚动重启）。AI/HTTP/MCP 业务入口与 TLS 由集团入口团队批准后接通。原生多目标会话亲和/降级及采集 HA 按集团手册中的独立闸门验收。
5. 升级时保留同一管理器和渲染参数，审批新 Chart、镜像和 CRD 差异，先预演再滚动。只更新发布声明；Console Secret、McpBridge 和 `key-auth.internal` 不纳入模板持续接管。备份控制面配置与 Secret，回退到上一组兼容镜像/模板，**不靠删除 CRD 回退**。
