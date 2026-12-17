# 生产 ECS 首次安装准备

> 2026-12-10 更新：生产门户和用户中心统一使用 `https://ai-prod.ciic.com`。本页下方旧域名属于历史记录；当前上线以 [生产首次接入用户中心](../../docs/deployment/20261204-生产首次接入用户中心.md) 为准，不重跑历史初始化步骤。

## 当前现场状态（2026-10-27）

本节覆盖后文历史准备记录中的旧状态；历史记录不作为从头重跑初始化的指令。

- 三台生产节点 Ready、跨节点网络检查通过。应用使用已导入的
  `1.8.0-polardbx-ciic-ai-20261023-isolation` 镜像，当前 Pod 为 1/1 Running。
- 生产库 `mateclaw_prod` 的 CA/域名校验及专用账号访问已验证，密码仅保存在服务器 Secret。
- V74 锁表通过获批变更补齐时间默认值，并清除该条失败记录，随后 rollout 成功。
- Service 已创建（NodePort 30080）。用户从 213 请求
  `http://10.13.7.214:30080/portal/actuator/health` 返回 HTTP 200 / UP。
- 办公电脑访问内网入口未通；正式 `https://ai.ciic.com/portal/` 转发待运维配置，
  必须保留 `/portal/` 前缀及 SSE，不改同域 `/pantheon/` Git 路由。
- 浏览器登录、模型/搜索、上传、双账号隔离及备份恢复验收尚未完成。
- 当前源码 V74 默认值修复未包含在上述运行镜像；已应用旧 V74/V181 的环境升级前，
  必须审核单版本校验和差异，不盲目替换镜像或全局 repair。见 `docs/production-v74-recovery.md`。

以下为各阶段历史准备与交付记录。

本目录与历史测试安装包分开。仅用于已确认的三台全新 Alibaba Cloud Linux 3 / x86_64：

| IP | 节点名 | 角色 |
| --- | --- | --- |
| 10.13.7.213 | mateclaw-prod-control | 单控制节点 |
| 10.13.7.214 | mateclaw-prod-worker1 | 工作节点 |
| 10.13.7.215 | mateclaw-prod-worker2 | 工作节点 |

三台均已由用户确认数据盘挂载到 `/data`、8 CPU、时间同步正常；完整内存结果仅在 213 确认过约 16 GiB。单控制节点不等于高可用集群；应用首次保持单副本，不能依靠增加副本解决本地文件存储迁移问题。

## 当前可执行阶段：主机准备

将 `prepare-node.sh` 上传三台各自的 `/data` 目录，分别执行：

```bash
bash /data/prepare-node.sh
```

脚本先检查实际 IP、架构、挂载、Swap、时间和已有运行环境。通过后备份相关原配置，加载 overlay/br_netfilter，持久化开启 IPv4 转发和网桥过滤，并设置对应生产主机名。

不格式化磁盘，不关闭防火墙或 SELinux，不修改 SSH，不重启服务器，不安装组件，不初始化或加入集群。会改动主机名和三项内核网络参数。此脚本允许在组件安装前再次执行，但不替代现场验证。

## 2026-10-26：离线安装包已生成

用户已确认三台 cgroup v2 切换及重启后 `/data` 挂载均正常。生产服务器尚未安装集群。

交付：`.deploy/production-k8s-20261026/k8s-production-1.36.5-linux-amd64.tar.gz`，616534192 字节。
SHA256：`9c1cbc4a20f2eae02dbd3ecac1c38ed6d199211594824d672cce8aafe06524f5`。

包含 Kubernetes 1.36.5、containerd 2.2.8 官方静态构建、runc 1.5.2、CNI 1.9.1、Calico 3.33.0，及带签名的本地 RPM 仓库。常规 containerd 二进制曾在本地验证中报缺少 GLIBC_2.34，因此最终包改用静态构建；没有通过升级服务器 glibc 解决。

本地验证：RPM 签名、空 installroot 断网事务检查、断网临时容器实际安装和版本命令、运行时二进制及配置加载、kubeadm 配置格式、镜像清单和归档逐文件摘要通过。

验证边界：临时容器不是完整 ECS 系统，测试事务出现过为满足旧基础仓库包版本而降级预装库的情况。生产安装脚本新增事务预演及降级/删除拦截，不允许照搬此类操作。若现场被拦截，应补齐与当前 ECS 匹配的依赖，不跳过保护。未宣称已完成真实集群启动、镜像厂商签名验证或完整漏洞扫描。

先仅在 213 上传包和校验文件并运行 `install-node.sh`，看到 `NODE_INSTALLATION_OK` 后再推进。`init-control.sh` 需要另外确认公司网段和安全组，不能现在直接初始化。

## 仍待现场完成

2026-10-26 用户回报：三台Ready，系统组件均Running，6条跨节点Pod和6条Service/DNS路径及3个API Service DNS检查通过；三台应用镜像均已导入。生产DB经214 Pod验证DNS=10.13.7.218、MySQL握手成功并声明支持SSL。DMS空库确认后，214的 `/data/mateclaw-prod` 已准备好（UID/GID10001、0750、剩余87G）。正式URL确认 `https://ai.ciic.com/portal/`。

下一阶段交付 `.deploy/portal-bootstrap-20261026.zip`：配置与独立Secret初始化、只读JDBC登录/VERIFY_IDENTITY/空库检查，不启动门户或Flyway，不建表/PV/Service/Deployment。Java21程序编译、自检（日志脱敏）、Bash语法、YAML及Job Python入口检查通过；尚未实机执行或验证数据库密码/证书。配置拒绝覆盖已有namespace，失败后保留Secret，避免重生成加密密钥。公司搜索生产凭据待独立配置，不能回退公共搜索或自动复制测试凭据。

生产数据库经用户DMS结果确认：`mateclaw_prod` 存在，`existing_tables=0`，默认 `utf8mb4/utf8mb4_0900_ai_ci`。不因此手工修改字符集或运行旧恢复脚本；已导入应用候选镜像包含 V181 显式 COLLATE 修复。应用文件计划独立放在214的 `/data/mateclaw-prod`，用 `prepare-app-storage.sh` 只创建空目录并设置镜像UID10001权限；不格式化、不递归改权限、不启动应用。

用户在不了解公司完整网段且不便询问的情况下明确要求先试。仅允许受控的暂定网段试运行，不将其表述为网络审批通过。可单独上传 `init-control-provisional.sh` 到213的 `/data`，通过 `ACCEPT_UNVERIFIED_CIDR_RISK=yes` 显式接受试运行风险。该文件不替换归档里的正式脚本，不修改原校验清单，保留节点身份/完整性/已有集群检查，记录 `/data/mateclaw-network-status.txt` 为未确认状态；不配置应用、生产数据库或对外开放。出现错误不自动reset。

- 真实 ECS 安装及集群验收尚未完成。旧测试包固定 Kubernetes 1.30.14，不直接用于生产。
- 本机已确认 WSL/Docker 可用。Windows 直连部分官方地址失败，已有代理下载线路和 WSL 阿里云 RPM 仓库可达；尚不能据此宣称所有组件下载成功。
- 新包系统依赖纳入本地 RPM 仓库，不使用旧脚本的在线 dnf 安装步骤。服务器现有包版本冲突需按上述保护处理。
- 尚未初始化任何生产集群，节点间安全组、公司路由范围与 Kubernetes 网络段仍需安装阶段落实；三台直连路由一致不证明公司全网无网段冲突。
- 数据库地址、正式域名/网关、TLS 和生产接口凭据需现场配置；不要上传到 Git 或聊天。保留 `/portal` 前缀并同步设置探针路径。
- 现成的 `.deploy/mateclaw-production-candidate-20261023` 是应用候选镜像包，不是集群安装包，且最新隔离修复尚未在 ECS 上运行验收。

不在此目录放入任何测试数据库恢复脚本、测试数据库副本或真实凭据。
