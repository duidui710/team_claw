# 用户中心本地环境与交付说明

本目录对应根目录《用户中心微服务-开发实施方案.md》v1.1，验收状态见 `docs/user-center/验收记录.md`。

正式认证只有公司统一认证。默认公司模式不展示飞书、企业微信或其他登录来源；公司 OAuth 授权码适配器已经实现，未配置正式客户端参数时明确拒绝业务登录。个人飞书仅是历史实验，不能证明公司认证或员工对应关系已经接通。

公司认证由用户中心统一接入，门户和后续应用继续只信任用户中心。启用前在私有 `.runtime/user-center/.env` 中设置 `UC_COMPANY_ENABLED=true`、`UC_COMPANY_BASE_URL`、`UC_COMPANY_CLIENT_ID`、`UC_COMPANY_CLIENT_SECRET` 和已在统一认证平台登记的 `UC_COMPANY_REDIRECT_URI`。回调路径固定为 `/login/upstream/company/callback`；`UC_COMPANY_IDENTITY_DOMAIN` 通常留空，由认证主机名形成稳定身份域。上游 `uid` 作为外部身份主键，`getUserInfo.loginName` 用于关联 MDM 人员的 `username`。客户端密钥不得写入 Git、命令行或日志。

主数据入口已经迁到用户中心：组织使用 `items[].zzjgzsj`，人员使用 `items[].ryzsj`；组织 `management_unit` 按上级组织 `CODE` 保存。`configure.py` 默认生成独立的 `UC_MDM_API_KEY`，本地入口为 `POST /api/v1/integrations/mdm/organizations` 与 `/persons`；仅当 `UC_MDM_REQUIRE_API_KEY=true` 时请求头 `X-MDM-API-Key` 才生效，该开关默认关闭。门户的直接 MDM 入口在用户中心 profile 中保持关闭，门户通过目录快照和增量消费中心数据，再投影到本地用户、工作区和成员关系。

当前默认不启用应用层 API Key（`UC_MDM_REQUIRE_API_KEY` 默认 `false`），接收端依赖内网/SLB 网络边界隔离；如安全审计要求恢复应用层鉴权，设 `UC_MDM_REQUIRE_API_KEY=true` 并配置不少于 32 字符的 `UC_MDM_API_KEY` 即可，无需改代码。若对方最终要求 IP 白名单、双向 TLS 或签名验签，应在网关层叠加，业务报文字段和目录投影无需重写。`UC_MDM_REQUIRE_VERSION=false` 用于兼容联调报文；切到生产前，在确认每条组织和人员报文均带 `VERSION` 后改为 `true`。

## 1. 独立数据库和中心

需要 Java 21、Maven、Docker Compose。macOS 本次 Java 安装位置如下，其他系统设置自己的 Java 21 路径：

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
python3 deploy/user-center/configure.py
docker compose --env-file .runtime/user-center/.env -f deploy/user-center/compose.yaml up -d --wait
mvn -B -ntp -pl :user-center-server -am verify
python3 deploy/user-center/run.py center --detach
python3 deploy/user-center/check-center.py
```

`configure.py` 生成随机数据库、管理员、客户端和加密密钥，保存在 Git 忽略的 `.runtime/user-center/.env`（0600），重复执行保留已有值；默认 `UC_AUTHENTICATION_MODE=company`，不复制根 `.env` 的个人飞书凭据。公司模式也不会向中心进程传递已有的实验凭据。

中心使用 `http://localhost:19090`，PostgreSQL Compose 项目为 `ciic-user-center`，端口仅绑定 `127.0.0.1:55432`。中心和示例有独立数据库与非超级用户，跨应用数据库 CONNECT 被拒绝；现有门户数据库保持原位。Testcontainers 自动测试另建 PostgreSQL 容器，不使用开发库。

V5 新增持久化认证策略代际和来源绑定。升级前必须先停止所有不识别此机制的旧中心实例，不混跑旧中心代码；V4 及更早中心包不能作为安全回退目标。首次升级或认证来源／身份域／配置可用性变化会递增中心身份的 `credential_epoch` 并发布撤销事件，使历史实验应用凭据失效；人员启停状态不因此改变。相同配置重启保持代际、签名密钥和加密管理会话，不重复撤销。

V6 增加客户端唯一约束、启停状态及持久版本；所有中心授权必须匹配当前已启用客户端版本。升级前备份并停止全部旧中心实例；V5 及更早中心包不识别此撤销边界，不能混跑或用作安全回退。升级后无客户端版本的旧授权拒绝使用，两个接入进程需重启清除旧服务令牌缓存，旧业务凭据需要重新登录。客户端版本与人员 epoch 分别管理。已有重复 `client_id` 时迁移拒绝执行，不自动合并注册记录。

本机回环 HTTP 设置 `UC_COOKIE_SECURE=false`；部署到其他主机必须配置 HTTPS、Secure Cookie 与可信证书。管理员凭据只从私有环境文件读取，通过中心 `/login` 的管理员入口登录；管理身份不能用于业务应用登录。`/actuator/health` 提供不含详细信息的健康状态。

## 2. 第二应用

```sh
mvn -B -ntp -pl :identity-sample-app -am verify
python3 deploy/user-center/run.py sample --detach
```

入口为 `http://localhost:19091/login`。第二应用有自己的客户端、进程、数据库、加密密钥和业务角色；只调用用户中心，不调用门户。目录消费者自动建立固定快照并消费增量，提交结果与游标同事务，范围变化后清除旧副本再重建。

取得可信中心用户 ID 后，在本机测试环境明确授予本应用权限：

```sh
python3 deploy/user-center/set-sample-access.py <中心UUID> --role USER
```

此命令只修改第二应用本地授权，不授予中心或门户管理员。示例已有独立登录页、身份页、人员组织查询及管理同步状态接口；真实公司用户登录尚未验证。

### 全新本地安装演练

完成各模块构建后，可运行独立于现用数据的安装探针：

```sh
python3 deploy/user-center/verify-clean-install.py
```

需要 55433、19104、19105、19106 端口空闲。脚本为每轮生成独立配置、管理员／客户端／数据库密码、加密密钥、应用主目录和工作目录，以独立 Compose 项目创建新的 PostgreSQL 容器、卷、数据库及非超级用户角色；不读取现用门户业务数据，不恢复门户备份，不加载协议替身。中心与示例先启动并消费一条明确标记的测试人员，再从空 H2 初始化门户。公司上游保持未配置，两应用必须显示明确的未配置页面；不得假造公司登录或员工对应关系。

结果保存在私有 `clean-install-<随机值>/evidence.json`，包括实际产物和镜像摘要、初始空表计数、迁移版本、门户初始数据／映射、12 项入口保护和清理状态。脚本停止自己创建的三个 Java 进程并关闭自己的 Compose 项目，保留数据库卷、配置、H2 及日志供检查；不会停止现用中心、示例或门户。标准 Compose 端口默认仍为 55432，只有新环境配置设置 `UC_POSTGRES_PORT=55433`。

这项演练使用本机已构建的产物及已安装的 Java／Docker／Maven 依赖，证明新基础设施和空库启动，不证明全新机器从源码构建、真实公司登录、正式员工迁移或生产发布。L03 和 L12 的其余关口继续保留。

## 3. 门户测试副本

以下准备脚本仅适用于仓库现有 H2 `AUTO_SERVER=TRUE` 部署，不能直接用于 MySQL 或生产库。原门户保持运行，测试后端使用 18089，测试 UI 使用 5175；5174 不属于本环境。

```sh
python3 deploy/user-center/portal-inventory.py
python3 deploy/user-center/prepare-portal-copy.py
pnpm --dir mateclaw-ui install --frozen-lockfile
VITE_IDENTITY_MODE=user-center pnpm --dir mateclaw-ui exec vite build --outDir ../.runtime/user-center/portal-ui-build
mvn -B -ntp -pl :mateclaw-server -am -Puser-center-development -DskipTests package
python3 deploy/user-center/run.py portal --detach
python3 deploy/user-center/check-portal.py
```

盘点只读；副本使用 H2 在线 `BACKUP TO`，不复制正在使用的 `.mv.db` 文件。准备脚本自动关闭复制的渠道、定时任务和模型提供方，清除复制的提供方 API Key，将工作目录迁入私有目录；隔离失败不生成可启动标记。已有副本拒绝覆盖，启动器要求成功隔离记录。准备脚本还把原技能工作目录复制到测试门户自己的 `skills/`，逐文件核对哈希；启动器要求这项隔离标记，不再复用原用户主目录。已有旧测试副本需先完全停止，再运行 `python3 deploy/user-center/isolate-portal-skills.py` 补齐隔离。原技能路径按仓库 `.env` 的 `MATECLAW_SKILL_WORKSPACE_ROOT` 或当前默认用户主目录确定；其他部署必须先核对实际路径。

UI 构建进入独立目录，门户 Maven 专用 profile 使用 `.runtime/user-center/portal-build/`，不覆盖现用门户静态资源与原 `mateclaw-server/target` 产物。开发 UI 如需单独运行：

```sh
VITE_IDENTITY_MODE=user-center MATECLAW_DEV_PORT=5175 MATECLAW_DEV_API_TARGET=http://localhost:18089 pnpm --dir mateclaw-ui exec vite --strictPort
```

原 5173／18088 实例不切换。公司认证未接通前，测试门户不能完成真实公司业务登录。

门户保留旧用户 ID、用户名、角色、空间和成员归属；中心用户与旧账号的映射必须有可信依据。`migrate-portal.py` 只支持显式 `feishu-lab` 模式下的历史实验迁移，公司模式提前拒绝执行。公司映射已有下述只读输入预检；逐人公司绑定证据、正式审批依据及带审计的写入流程仍未交付。个人飞书资料、姓名和邮箱不能自动认领公司员工。

### 公司映射输入预检

```sh
python3 deploy/user-center/company-mapping-readiness.py
python3 deploy/user-center/company-mapping-readiness.py --review <已填写复核文档的本地路径>
python3 -m unittest discover -s deploy/user-center -p test_company_mapping_readiness.py -v
```

工具只连接 `.runtime/user-center/portal` 或受限恢复／预检副本，以可重复读事务读取用户、空间、成员和已有中心映射，不读取密码、令牌、个人飞书标识，也不提供 `--apply`。结果进入私有 `company-mapping-preflight-<随机值>/`（目录 0700、文件 0600）：

- `portal-identity-snapshot.json`：本次身份与权限基线。
- `review-template.json`：显式填写原门户 ID 对应的中心 UUID、公司对应证据引用、复核人和审批引用；未取得的值为 null，不生成或猜测公司身份。
- `report.json`：源实例及快照摘要、冲突、公司认证配置状态和未通过关口。提交文档另保存为 `submitted-review.json`。

复核输入按完整快照和逐人摘要绑定原 ID、用户名、角色、启停、空间／成员及已有映射；任何变化须重新盘点。重复 ID、跨实例复用、按姓名／邮箱输入、旧映射改绑、已停用本地账号要求放行、失去有效空间成员关系均报告冲突，不自动修复。本地停用限制不会被提升为启用。

`structuralReviewValid:true` 仅表示输入结构及本地对应没有发现冲突，不能证明复核人的审批权限、逐人公司认证来源或员工对应关系。工具始终保留 `formalMappingReady:false`、`mappingApplied:false`、`companyLoginVerified:false`；只有后续取得可信来源和逐人绑定证据，完成受保护的审批、原子写入及审计流程，才能执行正式迁移。不要把中心用户存在、全局公司模式已配置或一条文字证据引用当作身份已经核验。当前真实公司绑定和正式迁移仍未完成。

PAT 权限沿用本地用户角色。当前 `scopes` 字段尚未实施细粒度限制，填写 `chat:read` 不形成只读保证；中心目录服务客户端的 scope 则独立校验。

中心模式使用 HttpOnly 会话、后端加密凭证和 CSRF，不接受旧 JWT 或 URL 登录令牌。生成文件也要求有效会话或 PAT，复制文件链接到未登录浏览器不会公开放行；匿名分享需另行定义范围和失效策略。Talk／Desktop 使用用途隔离、短时、单次票据；截图使用与原用户绑定的只读会话，没有 admin 回退。实际聊天调用 ScreenshotTool 已生成并逐张核对门户、身份、只读拒绝和全局管理拒绝四张图片；实际 Electron renderer 取票、Java 本地读取及停用后的旧任务拒绝见下文联合验证。截图期间停用、真实公司身份、完整桌面主程序和 Talk 音频仍待验证。

### 截图浏览器依赖

当前门户固定使用 Playwright Java 1.59.0，其 Chromium headless shell 版本为 1217；其他版本的浏览器缓存不能代替它。先完成门户构建，再在部署机器预装匹配版本：

```sh
export PLAYWRIGHT_BROWSERS_PATH="$PWD/.runtime/user-center/playwright-browsers"
PLAYWRIGHT_SKIP_BROWSER_GC=1 PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=0 \
  "$JAVA_HOME/bin/java" -Dloader.main=com.microsoft.playwright.CLI \
  -cp .runtime/user-center/portal-build/mateclaw-server-1.8.0.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher install chromium --only-shell
```

将同一绝对目录配置为私有 `.runtime/user-center/.env` 的 `PLAYWRIGHT_BROWSERS_PATH`；协议探针读取进程环境中的同名变量。启动器与探针设置 `PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1`，请求期间不自动下载浏览器；缺少浏览器时截图明确失败。Linux 还须按 Playwright CLI 的 `install-deps chromium` 准备系统依赖。本机已用上述 CLI 安装匹配的 headless shell 到既有用户缓存，安装日志保存在 `playwright-chromium-install.log`，没有删除其他版本缓存。

### Electron 桌面隧道生命周期验证

先安装桌面工程依赖；若仓库已解析的 Electron 包缺少可执行文件，运行该包的安装脚本，再执行组件验证和桌面构建：

```sh
node mateclaw-desktop/node_modules/electron/install.js
python3 deploy/user-center/verify-electron-bridge.py
pnpm --dir mateclaw-desktop run build
```

本机实际运行 Electron 39.8.10。探针将真实 LocalBridge、文件执行器和审批模块打包到私有 `electron-bridge-<随机值>/`，使用独立 userData、主目录和文件白名单，只操作该轮测试文件。本地 WebSocket 对端模拟服务端，审批 API 返回由探针控制；不启动完整桌面主窗口、不连接 Java 后端、不弹出真实审批对话框。结果明确记录这些边界，不能替代完整桌面与用户中心联合验收。

九项检查覆盖：停止期间的迟到取票、旧取票覆盖新连接、取票异常后的重试、实际白名单读取及越界拒绝、票据／Cookie／Origin 传输、本地停止或服务端 1008 关闭后的待审批写入拒绝，以及迟到审批不进入重连后的缓存。连接启动、停止和断开均使旧异步工作失效；旧 socket 事件不能清理新连接，旧调用结果不会发到新连接，审批返回后执行前仍检查原连接。已经开始的系统调用或子进程不保证被撤销，本轮没有测试 shell 或实际审批 UI。

2026-10-18 的最终 `electron-bridge-1efae35e52/evidence.json` 九项通过，完整桌面构建通过；红色轮次与源码／构建摘要另存 `electron-bridge-runtime-20261018.json`。后端产物和常驻进程未切换。此组件命令不覆盖 renderer／Java 联合链路，后者见下一节；完整桌面登录及上游再认证仍需验收。

### Electron 与 Java 联合验证

```sh
python3 deploy/user-center/verify-app-login.py --with-electron
python3 deploy/user-center/verify-app-login.py --portal-candidate <兼容包SHA256> --with-electron
```

该选项在协议测试的私有门户副本中启动实际 Electron 隐藏页面，加载真实 `/chat`，调用主窗口共用的 `rendererIdentity.ts` 取票逻辑，以真实 Cookie／CSRF 向 Java 请求一次性票据，并建立桌面隧道。初始 Cookie 来自本轮合法的测试上游授权码登录，经 0600 私有文件转入独立 Electron profile；不是在 Electron 界面中完成上游登录，也不代表公司认证通过。凭据不进入命令行、日志摘要或仓库。

真实聊天和 Java `local_read_file` 将读取请求转发给实际 LocalBridge 和文件执行器，模型替身核对桌面私有标记，Electron 同时观测实际 RPC。中心停用时先观察空闲桌面 1008 关闭，再发身份 API；旧 Cookie 必须 401。复职后以新 Cookie、新票据重新接入，相同中心 ID／原门户 ID 保持不变，新读取仍成功；随后释放停用前的旧模型请求，必须明确拒绝或在工具交付前取消，不能读到新桌面，不能以超时算作撤销。

不带选项仍执行核心协议检查，不能据此宣称已覆盖实际 Electron。兼容包登记实际联合证据后，较旧的核心记录不能降低这一资格。此测试加载真实 renderer 和生产桥接模块，但不启动完整桌面主程序、菜单／连接选择器或真实公司上游；测试模型也不等于真实 LLM。原生审批对话框、写工具／shell、已经运行的系统操作和生产 TLS／网络仍需分别验收。

2026-10-18 当前 V179 的 `protocol-efc5536fae/evidence.json` 与兼容 V178 的 `protocol-460ab72231/evidence.json` 各自通过 55 项。实际 Electron 空闲连接分别约 20.306／18.985 秒以 1008 关闭；每轮两次正常读取成功，旧任务被明确拒绝且未发往新桌面。两轮四张截图分别审查，源码／夹具快照、进程退出及常驻服务未变记录见 `electron-joint-runtime-20261018.json`。兼容索引登记自己的 55 项结果，保留同一不可变二进制先前的实际数据库回退证据；这两类证据不能互相替代。

### 完整桌面主程序的入口检查

先按前文启动测试门户后端 18089、公开前端 5175 和公司模式中心 19090，并完成桌面构建，然后运行：

```sh
python3 deploy/user-center/verify-desktop-main.py
```

脚本复制现有桌面构建到独立私有目录，加载实际 main、preload 和 splash，不替换业务窗口、IPC 或菜单处理器；仅隐藏该轮窗口、关闭开发工具并用观察器驱动 DOM／菜单。轻量远程版首次直接显示服务器表单，不要求出现本地运行选择。它通过实际表单连接公开门户地址 `http://localhost:5175`，检查“通过用户中心登录”、公司认证未配置页面，再调用实际菜单的“切换服务器”处理器并检查返回表单和隧道离线。公司管理员折叠表单独立保留，不能把它误认作业务密码登录。

当前开发环境的允许来源和授权回调按 5175 配置，18089 是后端地址。桌面连接应填写公开前端地址；直接连接 18089 时，带该来源的模块请求会被来源校验以 403 拒绝。不要为通过测试放宽允许来源。生产需使用实际登记的公开 HTTPS 门户地址，本脚本不覆盖生产配置。

`desktop-main-aa55353b77/evidence.json` 五项 DOM／IPC／菜单检查通过，与前述 55 项联合协议检查分别登记。隐藏 macOS 窗口的两张 splash 图片未显示中间表单，另三张未取得显示表面，因此像素与可见交互验收仍未通过；不能把 DOM 条件或 PNG 文件存在算作视觉通过。本轮没有完成公司认证、登录后的完整主程序工具链、原生审批、内嵌本地 JVM 或安装包验收，`electronFullApplicationVerified` 继续为 false。

### 门户准入管理

门户管理员可以通过以下 API 管理本应用访问资格，写请求必须携带门户会话及 CSRF：

- `GET /api/v1/identity/admissions?limit=100&after=<中心UUID>`：分页列出本地准入映射，返回 `items` 和 `nextAfter`，本地用户 ID 按字符串返回。
- `PUT /api/v1/identity/admissions/{中心UUID}`，请求 `{"admitted":true}`：实时确认目标中心身份有效且在门户授权目录范围内，然后记录准入；此时不创建本地用户或空间，首次真实登录再幂等初始化为普通用户。
- 同一 PUT 提交 `{"admitted":false}`：不依赖中心网络即可撤销本地资格，清理对应会话和后端凭证、禁用 PAT，记录操作者与结果。重新准入不会恢复旧凭据。

准入接口不能指定已有本地用户 ID、不能授予角色、不能代替公司账号与旧门户账号的正式映射。角色以门户本地记录为准，不能撤销当前管理员自己的准入；普通用户和缺 CSRF 的写请求被拒绝。重复或并发相同操作只记录一次实际变化，审计写入失败时不提交新增准入。此处已实现 API，尚未交付专用可视化管理页面，也未使用真实公司账号完成操作。

## 4. 独立镜像与 HTTPS 验证

先完成中心与示例构建，然后执行：

```sh
python3 deploy/user-center/build-images.py
python3 deploy/user-center/verify-images.py
```

镜像使用固定摘要的 Java 21 JRE。构建上下文只有 Dockerfile 和单个 JAR，不发送仓库、环境文件或运行资料。镜像分别为 `ciic-user-center-server:1.8.0-local` 与 `ciic-identity-sample-app:1.8.0-local`，运行 UID/GID 为 10001。

验证脚本新建测试数据库、两天有效的本地 CA 和独立服务端证书，临时占用 19096／19097；不修改系统信任库。两容器通过校验证书及主机名的 HTTPS 调用，文件系统只读，只有 `/tmp` 可写。验证公司模式及认证策略状态、匿名 UserInfo 拒绝、目录消费、错误信任拒绝、跨库拒绝，以及独立门户测试实例停机期间目录仍能更新；最后恢复测试门户、停止并删除自己创建的临时容器，保留私有证据与测试数据库。

该命令用于重复容器验收，不是生产发布脚本。镜像可独立发布，生产编排、DNS、可信证书、密钥注入和公司网络仍待验收；容器测试不证明真实员工已完成两应用登录。

## 5. 备份、恢复与回退

```sh
python3 deploy/user-center/backup.py
python3 deploy/user-center/verify-recovery.py
```

备份使用中心与示例各自的 PostgreSQL 一致快照；两个库之间不是同一原子时点。清单记录归档摘要和密钥指纹，不包含加密密钥。原密钥必须在备份之外保留，重生成随机密钥不能解密旧记录。

恢复演练将归档恢复到新数据库，拒绝覆盖正在使用的库；模拟备份后的停用／复职，核对并重放可解释的撤销记录，再在 19092／19093 启动恢复进程。已验证最新凭证失效版本、持久签名密钥、加密管理会话、目录恢复消费和跨库隔离。遇到无法解释的业务变化会拒绝自动重放，不执行恢复库提升。正式公司会话恢复与生产 RPO/RTO 尚未验收。

门户 H2 与文件恢复使用：

```sh
python3 deploy/user-center/verify-portal-recovery.py
```

此脚本短暂停止并完整等待独立测试门户退出，将 H2、`data/`、`workspaces/`、`skills/` 作为静止状态备份，然后恢复源测试门户；原 18088 实例不停止。恢复到新目录和 19094 进程，逐一核对业务表和文件哈希，工作路径只做已声明的目录迁移，JSON 对象键顺序规范化但保留字段值和数组顺序。更改恢复副本中的角色必须触发业务差异拒绝；不会把恢复库覆盖或提升到正在使用的库。

恢复副本会清除旧会话、后端 OAuth 凭证和连接票据、禁用全部旧 PAT，并强制重建授权目录。业务记录保留，用户需重新认证及重新签发 PAT。已实际恢复 86 张非凭据业务表及 472 个文件，其中包括验证二进制文件恢复的临时测试文件；不会据此声称已有真实公司用户完成恢复登录。原身份加密密钥仍需另行保管。

首次演练因缺少原用户主目录技能文件，恢复进程把两条技能 manifest 清空，业务对账拒绝通过。补齐私有技能目录及备份后重跑通过，未通过的目录和诊断保留。既有测试数据若技能目录缺失，必须修复来源，不得从对账中排除整张技能表。

旧 V177 因匿名文件入口退役；原 V178 因 GET 撤销状态被吞掉而退役；13f973 单类补丁虽有历史通过记录，后又因用户名复用／本地停用的委托校验缺口退役。永久退役摘要不能用历史绿色记录重新启用。本轮新身份补丁 V178 为 `25b3ec364284f212ef442c6e4fe4ae223419a8d6514ca1462ac80fb415176703`，自身 `protocol-4480ac2951/evidence.json` 的 45 项检查及四张实际截图审查通过；当前 V179 为 `1ed28e0511ace2bfd9c568053d9ae0f633f23d68b0c0c89785079b0c3feef974`，另有 `protocol-c6bb884a66/evidence.json` 的独立 45 项证据。`portal-rollback-20261017-214722.json` 记录当前 V179 → 新补丁 V178 → 当前 V179 的实际切换，三阶段各 12 项入口检查通过，86 张非凭据业务表摘要一致。隔离常驻门户已返回当前修复产物；中心、示例和原门户未切换。回退不降级数据库，不重新开放旧认证或匿名文件入口；真实公司会话跨版本仍未验收。

```sh
python3 deploy/user-center/verify-portal-rollback.py
```

为下一次升级保存候选包时，先在当时已测试并运行的版本上执行 `capture-portal-baseline.py`，再构建、升级到不同的新版本，最后演练；该命令验证构建包与运行包一致、所需测试及 HTTP 检查存在后按摘要保留，原候选不覆盖。相同二进制或未升级的 schema 不计为版本回退证明。

针对已退役 V178，`patch-portal-baseline.py` 提供受限的二进制身份补丁流程。固定允许集合为 `GlobalExceptionHandler.class`、`AuthController.class`、`PortalConnectionCredentials.class`，仅替换其中内容发生变化的类；本轮在已修正异常处理器的 13f973 包上替换后两类。工具要求当前供体有真实 GET 撤销、Cookie／PAT 中心身份一致的通过记录及指定回归测试，两包全部依赖库和校验所列的应用依赖类型内容一致。其他条目内容不变，不引入 V179 迁移或新版准入 API。原包保留，补丁包按新摘要保存，附原包／供体／类／源码／构建脚本摘要及源码副本。此流程不重建旧版本完整源码；实际签名 JAR 或依赖变化会拒绝补丁。

仅在活动候选为已退役 V178 时制作补丁，构建不会自动启用它：

```sh
python3 deploy/user-center/patch-portal-baseline.py build
python3 deploy/user-center/verify-app-login.py --portal-candidate <补丁包SHA256>
# 逐张查看本轮四张 PNG，再登记与精确 evidence.json／图片摘要绑定的 screenshot-visual-audit.json。
python3 deploy/user-center/patch-portal-baseline.py select <补丁包SHA256> .runtime/user-center/protocol-<本轮编号>/evidence.json
python3 deploy/user-center/verify-portal-rollback.py
```

候选协议测试仍恢复独立门户副本、新建测试库，不切换常驻服务。选择步骤必须取得这个精确产物的双节点 GET 401、旧任务工具拒绝、PAT 单独传输和撤销、正常读取对照及自有进程退出证据。v2 身份补丁还须通过四张实际截图、普通用户身份／权限、匿名图片下载拒绝、临时会话清理及独立像素审查；脚本只检查 PNG 结构和摘要，不自动声称画面正确。另一产物的绿色记录拒绝使用，永久退役的摘要不能被历史绿色记录重新启用。新产物选择只允许进入下一步回退演练，不能据此标记 `rollbackVerified:true`；该标记由实际切换、业务对账及返回当前版本后设置。同一不可变产物补充更多协议检查时保留其既有实际回退结果；较旧记录不得擦除已取得的 PAT 资格。补丁包沿用 V178 功能边界，不提供 V179 的准入管理 API。正式公司会话跨版本和生产回退仍未验收。

启动器按 SHA-256 将 JAR 复制到私有不可写路径，避免 Maven 替换运行中的 Boot JAR。启动前还要求旧 PID 已结束，端口关闭而进程仍退出时拒绝重启。停止命令核验记录的 PID 与产物路径，不强杀进程、不停止其他项目、不删除数据库卷：

```sh
python3 deploy/user-center/stop.py portal
python3 deploy/user-center/stop.py sample
python3 deploy/user-center/stop.py center
```

## 6. 接口和状态规则

- OIDC：`/.well-known/openid-configuration`、`/oauth2/authorize`、`/oauth2/token`、`/oauth2/jwks`、`/oauth2/introspect`、`/oauth2/revoke`、`/userinfo`。
- 目录：`GET /api/v1/directory/users?limit=100&after=...`、`POST /api/v1/directory/users/batch`、`GET /api/v1/directory/orgs`；批量请求格式为 `{"ids":["中心UUID"]}`。
- 状态：`POST /api/v1/identity/states:batch`，请求同上；未知或不在应用范围的用户没有有效状态依据，调用方拒绝放行。
- 快照：`GET /api/v1/directory/snapshot`，随后按 `snapshotId`、`offset` 获取固定基线，保存完成基线的 `cursor`。
- 增量：`GET /api/v1/changes?cursor=策略版本:发布位置`；按事件 ID 幂等，结果和 `nextCursor` 同事务提交。删除保留墓碑。
- 目录范围变化或快照过期返回 409 `directory_baseline_required`；先清除旧范围可见副本，再重建。
- 认证配置状态：`GET /api/v1/admin/authentication-policy`，仅中心管理员读取；返回模式、上游是否配置、与数据库策略是否一致、业务登录是否启用及代际，不返回上游密钥或外部账号。
- 管理：`GET /api/v1/admin/users`、`PATCH /api/v1/admin/users/{id}/status`（如 `{"active":false}`）、`GET /api/v1/admin/applications`、`GET /api/v1/admin/audit`。
- 目录策略：`PUT /api/v1/admin/applications/{client}/directory-policy`，提交 `sources`、`fields`，需要中心管理员及 CSRF。
- 本地测试数据：`POST /api/v1/admin/test-directory/users`、`.../orgs`，仅接收以 `test:` 开头的版本化数据，不是公司 MDM 原始接口。

目录、状态和增量使用各应用独立的服务凭据和 scope，浏览器管理会话不能代替服务凭据。浏览器写操作需要 CSRF，管理员登录后根路径 JSON 返回 `csrfHeader`、`csrfToken`。四个内置客户端只在缺失时由启动配置登记；并发初始化只创建一份，已有客户端的密钥、状态和配置不会被陈旧环境覆盖。新增、修改、启停及轮换见第 9 节。

用户会话及用户授权必须同时匹配来源、身份域、外部标识、策略代际及当前凭证版本；已启用身份本身不构成公司认证证据。历史无来源记录的会话／授权拒绝使用。UserInfo 通过独立的不透明 Bearer 认证链和框架 OIDC Provider 处理，匿名请求或拿 ID Token 当访问令牌都被拒绝。

上游没有可验证认证时间时，ID Token 不包含 `auth_time`；当前授权端点对 `max_age` 或 `prompt=login` 明确返回 400，不能据重新进入中心登录页就宣称完成公司再认证。敏感操作继续拒绝。

状态缓存最长 15 秒，命中不延期；网络状态查询初值 2 秒，连接最长 15 秒周期复核。中心状态过期且不可确认时返回 503；不可用不自动永久登出、不回退旧认证。停用递增 `credential_epoch`，复职不降低，旧会话和 PAT 不能因复职恢复。本地目标是 60 秒内拒绝访问，各真实认证通道的完整计时尚未验收。

## 7. 公司接入仍需提供

公司认证接入文档或入口、协议与应用登记方式、稳定账号标识、中心代理多应用规则、回调与网络配置、测试账号、退出和再认证能力。密钥通过私有配置注入，不发到聊天或提交仓库。还需明确公司账号、人员编码与门户旧用户的可信对应关系，以及真实主数据的版本或权威回查机制。

历史个人飞书代码只在显式 `feishu-lab` 模式加载，历史回调为 `http://localhost:19090/login/upstream/feishu/callback`；不需要为当前公司方案继续配置这个回调。

## 8. 两应用完整 HTTP 协议验证（测试替身上游）

先按前述步骤配置本地 PostgreSQL、构建中心／示例／门户，并完成一次门户副本备份恢复，生成 `latest-portal-recovery.json` 及其备份。然后执行：

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
mvn -B -ntp -pl :user-center-server -am verify
python3 deploy/user-center/verify-app-login.py
```

脚本要求 19098、19100、19101、19102、19103 端口空闲；新建 `uc_protocol_<随机值>`、`sample_protocol_<随机值>`，从已核验备份恢复新的门户目录。两个门户后端分别使用 19100、19102，共享这个 H2 副本、JDBC 会话和加密密钥，以同一逻辑来源 `http://localhost:19100` 运行；19103 仅供回环模型夹具使用。探针直接选择后端并保留逻辑 Host／Origin，不部署真实负载均衡。仅在这个副本中将显式指定的旧管理员 ID `1` 关联到 TEST 身份；不更改原门户或当前运行副本的映射、角色、空间及成员。当前验收夹具依赖备份中存在该管理员，条件不满足时拒绝执行，不自动选择其他用户。

中心通过 Boot 的额外类路径加载 `src/test` 中的 `ProtocolFixtureCenter`，只复制该夹具的类；它不进入生产 JAR，也不加载其他测试配置。夹具必须显式启用、绑定回环地址并使用本次专属数据库，页面标明“协议替身（非公司认证）”。它只为固定测试身份签发一次性短期测试码，不接收任意外部身份。

中心、两个门户后端和示例的真实服务进程会完成授权码、PKCE、UserInfo、门户原用户会话及示例独立会话，检查同一中心 UUID、应用角色隔离、双方目录查询、回调重放拒绝，以及停用后两应用 Cookie／门户 PAT 的拒绝计时、复职不恢复旧凭证和重新登录。脚本保存各产物与夹具类摘要、结果和自有进程退出证据到私有 `protocol-<随机值>/evidence.json`，保留测试数据库和私有日志供审阅，不执行生产提升。

两个门户使用同一个 Cookie／PAT 验证跨进程身份与权限；节点 A 签发的 WebSocket 票据由节点 B 消费，已消费票据在另一节点重放仍须拒绝。同步屏障让两个探针并发消费同一票据，必须只有一个 101、另一个 401。每个节点分别打开 Talk、Desktop 和 Cookie／PAT Wiki SSE，共八条长连接；停用后先观察全部关闭，再发应用 API 请求。中心故障、恢复和撤销后的测试同时检查两个节点。

并发刷新测试只在私有恢复副本中解密并调整客户端的访问令牌到期元数据，不修改实际中心令牌或身份依据。两个探针通过同步屏障并发访问不同节点；必须均返回原身份、中心真实刷新端点只收到一次请求，持久访问／刷新令牌的摘要均改变。请求计数器属于额外类路径上的测试夹具，无生产接口；令牌工具只输出摘要，不输出明文。该实验验证两个门户进程对同一客户端存储的锁协调，不代表中心多副本、其他数据库或跨主机环境已验证。

随后只停止本次创建的中心进程两次，门户和示例持续运行。第一次身份未变化，检查三个凭证在固定缓存到期后返回 503、两应用 Cookie 保持不变；中心使用原数据库、密钥和认证配置重启后，原 Cookie／PAT 应恢复使用，中心 ID 和策略代际保持不变。第二次在停机前通过真实管理接口完成停用／复职，重启后旧 Cookie／PAT 必须继续拒绝，新登录应成功。每次中心启动有独立就绪标记，避免把前次遗留文件视为重启完成；重启夹具只核对测试身份，不重置用户状态、关联或目录权限。

故障实验覆盖单实例中心进程退出及相同数据库恢复，以及两个门户后端各自的拒绝／恢复；不覆盖数据库故障、请求超时／网络分区、证书失效或多中心实例分歧。客户端的“缓存到期后 503”与正常停用的“确认撤销后 401”分别记录，不把故障当成停用。

脚本还使用标准库探针打开实际 Talk／Desktop WebSocket：Talk 返回 `ready`，Desktop 完成 `hello-ack` 后不再发送业务消息，验证空闲连接的定期复核。票据分别尝试错误用途、错误 Origin、另一浏览器会话，均须拒绝；同一票据随后必须仍能正确使用，消费后的重放必须拒绝。另以 Cookie 和 PAT 各订阅一条真实 Wiki 进度 SSE，收到初始心跳后保持连接。停用后先等待两个节点的八条连接及下述两条聊天流关闭，再发应用 API 请求，分别记录时间；WebSocket 必须返回 1008，SSE 必须结束。此处的 WebSocket 探针不收发语音、不执行桌面工具，不代表 Electron 已实际运行。

`chat_probe.py` 另以原门户 Cookie／CSRF 调用真实 `POST /api/v1/chat/stream`。回环 OpenAI 模型夹具先通过实际提供方探测，再在正向对照中要求 Agent 的 `read_file` 读取隔离工作空间里的随机标记，并在后续模型请求中核对工具结果、返回最终文本。两个节点各自打开生成流，必须先收到模型文本，再保持上游请求等待；停用后分别在 60 秒内结束。复职及新登录成功后，才释放旧任务的工具调用：每个节点必须取消上游，或将身份拒绝结果返回模型，且不能返回文件标记。夹具超时不算取消证据。模型、标记文件、提供方配置及会话均限制在本次私有恢复副本，不调用外部模型或读取原工作空间。

这一检查区分前端连接关闭与后台任务停止。当前实现允许模型请求在前端关闭后继续等待；旧委托在工具执行前重新校验并拒绝。因此没有证明停用后立即停止模型计算、计费或所有内部处理。只读工具的跨线程拒绝也不能替代写工具、排队、审批续执行及进程重启后的专项验证。

同一模型夹具还通过实际 API 创建仅属于本次副本的 GET 测试 Agent。正常 `GET /api/v1/agents/{id}/chat/stream` 必须执行 read_file 并返回最终模型答案；随后每个节点各开一个等待模型完成的 GET 请求。这个旧接口只输出最终答案，不推送中间文本，因此以模型夹具收到实际请求作为等待状态证据。停用后两个待完成请求必须在 60 秒内返回 401，复职后旧 GET 任务的工具调用仍须拒绝或已取消。未发送响应内容时保留 401；已经发送的 POST SSE 仅结束流，不追加 JSON。四个旧任务按模型与工具调用 ID 分别核对，不能拿正向对照或另一个节点的结果代替。

PAT 聊天使用此前通过实际门户会话签发的 PAT，HTTP 连接只携带 `Authorization: Bearer`，不附 Cookie 或 CSRF 头。每个节点的 POST／GET 都先执行一次正常 read_file 对照并返回模型答案，再打开各自的待撤销任务。POST 必须先收到真实模型文本，GET 必须已实际请求模型；停用后检查 POST 结束、待完成 GET 返回 401，记录的传输证据不得含 Cookie／CSRF。复职及新登录后才释放八个旧任务（Cookie／PAT × POST／GET × 两节点），按各自工具调用 ID 验证拒绝，不能把 Cookie 撤销结果替代 PAT。测试 PAT 为副本管理员签发且 scope 为 `*`，不证明低权限角色、窄 scope、真实公司身份或 PAT 单独撤销的全部业务流程。

随后在同一有效中心身份下测试单独撤销 PAT。只在上一批模型响应完成后重置夹具，重新签发目标 PAT 和对照 PAT；目标 PAT 先在两个节点的 POST／GET 各完成一次正常 read_file。然后同时保持四个 Cookie 任务和四个目标 PAT 任务等待模型，经实际带 CSRF 的 DELETE 撤销目标 PAT。必须先观察目标 PAT 的 POST 结束、GET 返回 401，Cookie 四个任务仍打开，再检查原 Cookie／对照 PAT 为 200、目标 PAT 为 401，中心用户记录及原 Cookie 值不变。另签发替代 PAT 后，目标 PAT 仍须拒绝。最后释放模型调用，旧 PAT 四个工具调用必须拒绝，四个有效 Cookie 任务必须继续读取私有标记。

`pat_stream_probe.py` 另在两节点为目标 PAT 打开 Talk、Desktop 和 Wiki，共六条空闲连接；同时保留 Cookie 和另一枚 PAT 的 Talk／Wiki 共八条连接作对照。PAT 经 Bearer-only HTTP 签发一次性票据，WebSocket 升级只携带票据，不发送 Cookie 或原始 PAT；Wiki 只发送 Bearer。必须先看到目标六条连接在 60 秒内关闭（两个 WebSocket 使用 1008），且有效对照仍打开，再发身份 API 探查。撤销前预留的四张未用票据必须在原 30 秒有效期内返回 401；撤销后新票据请求返回认证或 CSRF 拒绝。失效 PAT 不再享有有效 PAT 的 CSRF 豁免，因此写请求可返回 403，不能把非 401 一律判为已签发票据。

Desktop 每个用户在每节点只保留一个注册连接，因此有效 PAT 与 Cookie 的 Desktop 正向对照依次在目标连接关闭后注册并收到 hello-ack；不同时打开同一用户的多个 Desktop，以免把正常替换算成撤销。这里只验证真实后端握手和空闲连接，不发送音频、桌面 RPC 或操作用户文件。`pat_stream_qualification.py` 验证各通道的状态、计时、传输和对照证据，已有此覆盖的候选不会被较旧证据降级。低权限角色／窄 scope、写工具和真实客户端仍需各自验收。

当前夹具还要求备份副本的默认工作空间具有可用 Agent 和知识库；缺失时拒绝执行；不自动创建知识库。`stream_probe.py`、`pat_stream_probe.py`、`chat_probe.py`、`ProtocolPortalTokens.java` 的摘要随主脚本摘要一起记入结果；长连接只指向本次门户的回环端口 19100、19102。

这是独立应用间协议和已列入口的撤销链路证据，不代表 L03 公司认证通过。低权限角色／窄 PAT scope、PAT 票据的中心停用及故障恢复、写工具与审批续执行、Talk 音频、实际 Electron／桌面工具、截图期间撤销及 PAT 截图、公司主数据和公司再认证仍需各自验收。结果固定保留 `companyLoginVerified:false`。

## 9. 客户端管理与本地密钥交接

管理接口只允许中心管理员并要求 CSRF。客户端 ID、LOGIN／SERVICE 类型创建后保持不变；配置和密钥只通过版本化操作变更。列表／详情及审计不返回密钥或密码哈希；创建／轮换只返回一次新密钥，响应带 `Cache-Control:no-store`。

| 操作 | 接口 | 请求 |
| --- | --- | --- |
| 列表／详情 | `GET /api/v1/admin/applications`、`/{clientId}` | 返回安全元数据、enabled、version |
| 创建 | `POST /api/v1/admin/applications` | 见 `examples/login-client.json`、`examples/service-client.json` |
| 修改 | `PUT /api/v1/admin/applications/{clientId}` | expectedVersion、name、redirectUris、scopes |
| 启停 | `PATCH /api/v1/admin/applications/{clientId}/status` | expectedVersion、enabled |
| 轮换 | `POST /api/v1/admin/applications/{clientId}/secret:rotate` | expectedVersion |

LOGIN 只接受 openid／profile（必须有 openid）和准确回调地址，使用授权码、PKCE 和轮换刷新令牌；SERVICE 只接受 directory.read／identity.state.read／changes.read，无登录回调。回调限 HTTPS 或回环 HTTP，拒绝通配符、fragment、userinfo、非法端口及不能由当前 JDBC 字段准确表示的逗号；回调集合总长度不超过 1000 字符。新建 SERVICE 的目录来源为空、字段只有 id，需另行配置目录策略才可读取人员。应用角色仍由接入方管理。

本地命令自动使用私有配置中的中心管理员登录和 CSRF，不打印密钥：

```sh
python3 deploy/user-center/manage-client.py list
python3 deploy/user-center/manage-client.py create --request deploy/user-center/examples/service-client.json
python3 deploy/user-center/manage-client.py get example-directory
```

示例 ID 已存在时返回 409；为其他接入方复制并修改元数据文件。创建／轮换的明文结果写入 `.runtime/user-center/client-credentials/<随机值>.json`（0600），终端只返回安全元数据和文件路径。没有找回明文的接口；响应或私有文件丢失时，先查询当前版本再轮换。

以下命令中的 `N` 替换为刚刚 get 返回的 version；并发修改导致版本变化时返回 409，不盲目重试旧版本：

```sh
python3 deploy/user-center/manage-client.py get sample-directory
python3 deploy/user-center/manage-client.py rotate sample-directory --version N
python3 deploy/user-center/apply-client-secret.py .runtime/user-center/client-credentials/本次返回的文件名.json
python3 deploy/user-center/stop.py sample
python3 deploy/user-center/run.py sample --detach
```

`apply-client-secret.py` 只接受私有目录中当前用户持有的 0600 文件；检查客户端状态和版本，并实际向中心认证新密钥后，备份私有配置、原子更新其对应的一项设置，不打印密钥。四个映射为 portal-web→UC_PORTAL_CLIENT_SECRET、portal-directory→UC_PORTAL_DIRECTORY_SECRET、identity-sample→UC_SAMPLE_CLIENT_SECRET、sample-directory→UC_SAMPLE_DIRECTORY_SECRET；前两项需重启测试门户，后两项需重启示例。其他应用自行安全接收并部署密钥，本工具不向外部系统发送凭据。陈旧文件拒绝应用。

轮换、配置变更、停用及再启用递增客户端版本；旧授权码、访问令牌和刷新令牌不能因重新启用而恢复。数据库共享锁在客户端认证前建立，与管理修改的独占锁协调，防止旧请求跨过轮换补发授权。管理操作、版本和审计同事务提交，审计失败整体回滚。

当前采用单密钥立即切换，操作时安排本地接入方重启窗口；尚未提供双密钥重叠轮换、集中分发或生产无停机切换。客户端停用阻止中心授权与服务凭据使用，不等于停用人员，也不修改其他应用的人员 epoch；接入方已有本地会话还依赖其刷新／资格守卫，不把客户端停用宣称为所有本地会话在 60 秒内退出。需要立即撤销某应用资格时使用接入方已有的准入／会话撤销机制。


2026-10-18 增量验收：当前 1ed28e 的 `protocol-3badd7eb7a/evidence.json` 与同一兼容包 25b3ec 的 `protocol-b22e63e65a/evidence.json` 各 50 项通过；新增单枚 PAT 撤销的双节点 Talk／Desktop／Wiki、有效凭据存活对照、未过期旧票据拒绝和有效 Desktop 重连。两轮重新审查了四张截图，匹配摘要的探针源码保存到各自 `probe-sources/`。兼容索引保留同一不可变产物原有实际回退结果，旧 45 项证据不能降低新资格。未修改生产 Java、未重启常驻服务；运行核对见 `pat-idle-stream-runtime-20261018.json`。此记录不证明真实公司登录或实际音频／Electron 工具。
