生产凭据与数据库只读登录验证包

仅在213使用。上传解压后运行 bash configure-production.sh。
输入数据库账号（目前用户确认为root）、数据库密码，以及新的门户admin密码。
数据库密码不是服务器SSH密码，也不是门户admin密码。输入密码不回显。
admin密码至少12位，至少包含大小写字母、数字、特殊字符中的三类。
root仅按用户要求用于内部初始化验证；正式开放前应使用限定mateclaw_prod的专用账号。

本阶段：创建mateclaw namespace、生产独立Secret、配置及临时只读JDBC Job。
不会启动Spring/Flyway，不建表、不修改数据库，不建门户Deployment/Service/PV，
不修改公司网关、Git路径或DNS。尚未启用主数据。

数据库固定为已确认的生产FQDN:3306/mateclaw_prod；TLS使用VERIFY_IDENTITY，
既要求加密也验证证书链和主机名。私有CA不受信时会失败，须补充获批CA，
不能把“服务器声明支持SSL”误当成TLS验证通过，不自动降级为不验证证书。

JWT和设置加密密钥只生成一次，保存在Kubernetes Secret，不写进交付包或聊天。
Kubernetes Secret不是默认加密备份方案，需由运维配置静态加密和安全备份。
脚本临时文件位于root专用/dev/shm目录，退出时删除；密码不作为kubectl参数传入。
若中途失败，先看日志，不重跑初始化、不删除Secret，以免丢失加密密钥。

成功标记：DB_LOGIN_PREFLIGHT_OK，以及PRODUCTION_CREDENTIAL_STAGE_READY。
成功仅说明账号登录、TLS及空库检查通过，尚不代表DDL/应用启动/生产业务验收通过。

后续仍需：挂载PV/PVC、公司搜索凭据、应用首次迁移和健康验收、网关仅转发/portal/、
普通账号隔离验收、模型和Embedding配置、专用数据库账号、备份与正式开放审批。
公司全网CIDR冲突仍未全面排除。测试数据、旧恢复脚本与测试密钥均不复制。
