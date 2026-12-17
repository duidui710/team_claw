# 生产 V74 初始化恢复

## 2026-12-10 升级处理更新

本次生产已提供175条成功迁移记录，最新V181。已核对的shedlock实际表结构有正确默认值。
新版兼容镜像恢复原V74（校验和86875020），新增V190承载默认值修复；已执行的175条迁移全部匹配。
此次升级不需要修改数据库历史、删除记录或全量repair。
见 [生产迁移兼容与管理员跳转修复](deployment/20261210-生产迁移兼容与管理员跳转修复.md)。
以下10月恢复经过保留供复盘，不作为当前升级的执行步骤。

## 2026-10-27 现场完成记录

用户已通过生产变更流程创建 shedlock，SHOW CREATE TABLE 确认两列均有明确默认值；
随后清理该条 V74 失败记录并查询确认不存在，恢复副本数后 rollout 成功。
Service 创建后，从 213 请求 214:30080/portal/actuator/health 返回 HTTP 200 / UP。
下文恢复步骤保留供复盘，当前生产不应重复执行；源码修改尚未部署为新镜像。

## 已核对的证据

2026-09-17 测试 ECS 的原始错误为 V74 / 1067 / Invalid default value for locked_at。
测试库当时通过人工创建 shedlock、为两个 TIMESTAMP(3) 字段明确设置
DEFAULT CURRENT_TIMESTAMP(3)，随后重启应用恢复，Pod Running 且 HTTP 200。
该处理仅作用于测试库；生产候选镜像仍包含未声明默认值的 V74。

2026-10-26 生产首次初始化在 V74 失败，历史记录 success=0，shedlock 不存在；
生产首次执行的完整 SQL 原始报错尚未取得，因此相同根因目前是有历史依据的判断，
不是已经在生产重新复现的结论。生产 DMS 禁止控制台直接执行 DDL，要求工单。

MySQL 对默认值行为的说明：
https://dev.mysql.com/doc/refman/8.0/en/server-system-variables.html#sysvar_explicit_defaults_for_timestamp

## 当前生产最小恢复路径（保留现有镜像）

1. 确认 mateclaw-server 副本数为 0，保存现有迁移历史和结构快照供审核。
2. 将 deploy/production-ecs/v74-recovery/01-create-shedlock-approved.sql 提交批准的
   DDL 工单。不要改用其他客户端或脚本来规避已明确的审批要求。
3. 工单执行完成后，用 02-verify-read-only.sql 核对完整结构：四列、name 主键、
   两个时间字段毫秒精度且默认值明确，没有 ON UPDATE；检查失败记录仍为 V74。
4. 经批准后，由有权限的运维/DBA执行针对 V74 失败记录的恢复。
   不能把 success=0 直接改为 1，不能删除整张历史表，不能全局重置所有校验和。
   本文不提供可直接执行的历史删除语句；需以现场结构和审批范围确定恢复操作。
5. 确认失败历史恢复完毕后，将原 Deployment 副本恢复为 1。
   原镜像 V74 使用 CREATE TABLE IF NOT EXISTS，会跳过已核对的现有表并继续迁移。
6. 若后续版本失败，保留新的错误与结构，不自动 repair 或重试删除历史。

SQL 文件只有审批后的建表和只读核验，没有修改密钥、网络、SQL模式、其他表或迁移历史。
表默认值不会产生 ON UPDATE 行为；ShedLock JDBC 正常流程仍显式写入锁时间。

## 本地执行验证（2026-10-27）

通过本机已有 mysql:8.0 镜像，在 --network none、临时数据文件系统、无公司凭据的
一次性容器中运行 validate-local-mysql.py；完成后删除测试容器。
原始 SQL 在严格模式 + explicit_defaults_for_timestamp=OFF 时复现 1067 / locked_at。
修复 SQL 在该参数 OFF 和 ON 两种模式下均成功，重复执行成功；明确写入的毫秒值
得以保留，更新 locked_by 不会隐式改变 lock_until/locked_at。
该验证是实际 MySQL 执行结果，不能替代公司 PolarDB-X 的获批生产执行核验。

## 代码修复与后续发布注意

本地 V74 已补两个明确默认值，但服务器现有候选镜像未被修改或重建。
上述生产恢复不要求现在传输一个新的大镜像。

修改已发布的 V74 会改变 Flyway 校验和。已经成功应用旧 V74 的测试/其他实例，
升级到包含修改后 V74 的新镜像前，必须审核实际表结构及该单个版本的校验和协调方案。
不能直接对所有历史版本执行 repair 来掩盖差异。
如坚持历史迁移永久不变，应在正式合入前采用维护者认可的兼容迁移设计；当前本地修改
是供评审的新库兼容修复，尚未提交、构建或对既有环境部署。

## 可复制的工单背景

中智AI门户生产首次初始化在 V74（shedlock）失败，当前无该表。测试 ECS 曾出现
相同位置的 TIMESTAMP 默认值兼容错误，明确默认值后恢复。申请创建定时任务锁表，
为 lock_until 和 locked_at 明确 CURRENT_TIMESTAMP(3) 默认值；完成后核对结构及
单独审批 V74 失败迁移历史恢复，不修改其他业务表或迁移成功记录。
