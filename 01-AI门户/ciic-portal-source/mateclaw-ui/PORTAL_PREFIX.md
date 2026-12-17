# 通过统一域名的 `/portal/` 访问 MateClaw

默认构建仍使用根路径 `/`。要挂到领导分配的统一域名下，需要在**构建镜像时**指定前端公开前缀：

```sh
docker build --build-arg MATECLAW_PUBLIC_BASE=/portal/ -f mateclaw-server/Dockerfile -t mateclaw-server:portal .
```

这是构建参数，不是运行参数。现有镜像不能只改 SLB 就自动适配 `/portal/`；
需要重新构建离线镜像包、导入集群节点，再更新 Deployment。切换流量前先确认新 Pod Ready。

当前公司的网关会**保留** `/portal` 前缀。部署时设置
`SERVER_SERVLET_CONTEXT_PATH=/portal`，并将 Kubernetes 的健康检查路径改为
`/portal/actuator/health`。网关把**所有** `/portal/` 下的请求原样转发至测试集群的
NodePort `10.15.0.58:30080`。例如：

- 外部 `/portal/` → 后端 `/portal/`
- 外部 `/portal/api/v1/auth/login` → 后端 `/portal/api/v1/auth/login`
- 外部 `/portal/assets/...` → 后端 `/portal/assets/...`

`/portal` 应重定向到 `/portal/`。转发时保留查询参数，支持 WebSocket Upgrade
和长连接 SSE，不要只转发首页。健康检查可用 `/portal/actuator/health`。

域名、HTTPS 证书和家庭网络能否访问都由公司的 SLB/网络策略决定；加前缀本身不会让内网
地址变成公网可达。部署后从获准的外部网络检查 `/portal/` 能打开，浏览器网络面板中
JS/CSS/API 请求均为 `/portal/...`，再测试登录和聊天。
