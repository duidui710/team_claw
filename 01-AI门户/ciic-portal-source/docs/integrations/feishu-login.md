# 飞书网页登录接入

当前功能为门户的飞书授权登录入口。登录后仍使用门户自己的 JWT 和本地权限，不包含主数据同步、跨产品认证中心或飞书人员停用事件处理。

## 飞书应用配置

1. 使用企业自建应用，取得 App ID、App Secret，并让测试人员具备应用使用权限。
2. 在应用的安全设置中添加前端登录页为重定向 URL。将实际地址与后端的 `SSO_FEISHU_REDIRECT_URI` 保持一致：
   - 本机 Vite：`http://localhost:5173/login?sso=callback&provider=feishu`
   - 根路径部署：`https://portal.example.com/login?sso=callback&provider=feishu`
   - `/portal/` 部署：`https://portal.example.com/portal/login?sso=callback&provider=feishu`
3. 按飞书后台要求配置网页能力、权限及应用版本发布。首次联调使用测试人员。

回调必须包含 `sso=callback` 和 `provider=feishu`。前端接收飞书追加的 `code`、`state` 后，再调用门户后端的回调 API。不要将重定向 URL 配成后端 `POST /api/v1/auth/sso/feishu/callback`。

参考：[飞书官方接入说明](https://open.feishu.cn/solutions/detail/qrcode?lang=zh-CN)。现有 provider 使用 `/authen/v1/authorize` 和 `/authen/v1/oidc/access_token`，需以实际应用联调结果确认可用性。

## 后端环境变量

```dotenv
SSO_ENABLED=true
SSO_LINK_ONLY=true
SSO_DEFAULT_ROLE=user
SSO_FEISHU_ENABLED=true
SSO_FEISHU_APP_ID=替换为实际AppID
SSO_FEISHU_APP_SECRET=替换为实际AppSecret
SSO_FEISHU_DOMAIN=feishu
SSO_FEISHU_REDIRECT_URI="http://localhost:5173/login?sso=callback&provider=feishu"
```

将密钥保存在部署环境文件，不能提交到 Git。示例 URL 外的双引号兼容 dotenv 和 shell，URL 本身不包含双引号。

`SSO_LINK_ONLY=true` 时，首次飞书登录需要输入**现有门户**用户名、密码完成一次绑定，继续使用原有用户 ID、权限及空间。后续登录复用绑定。`false` 会自动创建新的门户用户，不能自动认领旧账号；自动建号路径目前也未调用个人空间初始化服务，不作为已有用户的默认接入方式。

## 启动与验证

- 本机 Java 启动不会自动加载根目录 `.env`，启动进程必须显式注入其中的变量。
- 根 Compose 已传递 SSO 变量；环境改变后需重建对应服务容器，单纯 `restart` 不会更新容器环境。使用 `docker compose up -d --no-deps mateclaw-server`，不要删除数据库卷。
- Apple Silicon 包使用 `deploy/macos-arm64/.env` 和该目录的 `compose.yaml`；环境变量不会自动从仓库根目录继承。该目录内执行 `docker compose up -d --no-deps server`。
- 后端需能够访问飞书 OpenAPI；浏览器需能够访问门户回调地址。

检查 `GET /api/v1/auth/sso/providers`，响应的 `data` 中应包含 `{"id":"feishu","displayName":"飞书"}`。部署前缀为 `/portal` 时在 API 前添加相同前缀。

打开门户登录页，点击“飞书 登录”，完成授权，首次绑定原门户账号。核对进入后的身份、空间及权限与原账号一致。用实际账号完成前，凭据验证和授权 URL 生成仅属于阶段验证。

## 常见问题

| 现象 | 检查项 |
| --- | --- |
| 无飞书按钮 | 两个开关是否开启、环境是否进入运行进程、providers API 是否正常 |
| 飞书拒绝重定向 | 后台重定向配置、主机名、端口、部署前缀及查询参数是否正确 |
| 授权后仍停在登录页 | 回调是否有 `sso=callback`、`provider=feishu`、`code`、`state` |
| state 过期或已使用 | 重新从登录按钮发起，不要刷新或重放旧回调地址 |
| 首次提示绑定 | 当前为仅绑定模式，输入已有门户账号密码 |
| 更改 `.env` 后无变化 | 本机重新注入环境并启动；Docker 重新创建对应服务容器 |

飞书登录凭据与聊天渠道配置分别管理。门户目前仍保留本地密码登录；启用此入口不会自动实现企业离职的全链路凭证撤销。
