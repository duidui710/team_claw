# 统一认证退出联调

正常链路：门户 POST /portal/logout 清除 PORTAL_SESSION → UC /logout/continue 自动提交受 CSRF 保护的 POST /ucenter/logout → UC 清除 UC_SESSION → 浏览器访问 IAM GLO → IAM iframe 调用 UC callback → IAM 将顶层浏览器返回 redirctToUrl → callback 顶层访问跳转 portal/login → 正常 OAuth 链路进入智家认证。

UC 在访问 GLO 前主动退出，避免跨站 iframe 不发送 SameSite=Lax Cookie 时遗留本次 UC 会话。callback 有 Cookie 时重复清理，无 Cookie 时正常完成。callback 不会清除其他设备会话，也不能代替门户退出入口；用户应从门户退出按钮发起。

## 配置

UC_COMPANY_LOGOUT_ENABLED=true
UC_COMPANY_LOGOUT_ENTITY_ID 默认使用 UC_COMPANY_CLIENT_ID，无需重复配置（已确认 entityId 等于 client_id）
UC_COMPANY_LOGOUT_CALLBACK=https://test-ai.ciic.com/ucenter/logout/company/callback
UC_PORTAL_LOGOUT_REDIRECT=https://test-ai.ciic.com/portal/login

IAM 基址继续使用 UC_COMPANY_BASE_URL。开关默认 true；显式设置 false 时使用门户/UC 本地退出；启用时校验 client_id 派生的 entityId 和 HTTPS 地址。

GLO 请求使用文档原样参数名 redirctToUrl、redirectToLogin=true、entityId。redirctToUrl 设为上面的 callback，使顶层返回时由本系统继续导航。IAM 若另登记应用本地退出 URL，也使用该 callback；其响应在 iframe 中不触发登录。

仅 callback 专用安全链允许 IAM 来源嵌入，其他页面仍禁止 iframe。浏览器/管理页面 CSRF 保持开启。

## 外部待确认

- entityId 已确认等于 client_id，不再是联调卡点。
- 对方已登记 callback 的位置：应用本地退出 URL 和/或 redirctToUrl 允许地址；按文档两者职责不同。
- 文档中回收授权接口缺少具体定义，本次没有猜测或调用该接口；不能据此宣称上游 token 已回收。

## 验收

1. 保留网络请求日志，登录后点击门户退出。
2. 确认门户 logout、UC logout、IAM GLO、callback、正常登录授权链依次出现；不是 fetch 在后台跟随 GLO。
3. 检查 GLO 参数和 iframe 请求；无 Cookie 的 iframe callback 也应成功。
4. 清理后、重新认证前，门户 auth/me 应返回 401，旧 UC 会话不可用于自动授权。
5. 顶层最终显示智家认证页，无门户登录按钮中间页，无 iframe 内登录、无限跳转。
6. 用已有其他公司系统的页面验证实际影响；不能仅凭 GLO 名称断言其他应用的本地会话立即退出。

本地验证：UC mvn compile；CompanyLogoutTest 3 项以及 AuthenticationProvenanceIntegrationTest 的门户退出回归 1 项通过。尚未做真实 IAM/浏览器联调。
