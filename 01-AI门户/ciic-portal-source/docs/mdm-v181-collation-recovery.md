# V181 排序规则冲突修复（2026-10-22）

## 已确认的现场

- 测试集群新 Pod CrashLoopBackOff，Flyway 检测到 version=181、installed_rank=175、success=0。
- V179、V180 成功。`mate_user.must_change_password` 和 `mdm_person_code` 已创建；唯一索引尚未创建。
- `mate_user.username`/`mdm_person_code` 是 utf8mb4_unicode_ci；`mate_mdm_person.username`/`code` 是 utf8mb4_0900_ai_ci。
- EXPLAIN 原始 UPDATE JOIN 已复现 Illegal mix of collations。用户表 3 行、人员快照 0 行、关联及首次改密标记均为 0。
- 本地 H2 成功不证明 MySQL/PolarDB-X 迁移通过。

## 修复范围

仅修正 MySQL/PolarDB-X 的 V181：用户名 SELECT、GROUP BY 与 JOIN 均明确使用 utf8mb4_unicode_ci，与现有门户用户名唯一规则一致；对字段与索引创建增加 INFORMATION_SCHEMA 检查以支持部分执行后重试。

不修改已成功的 V179、V180，不转换整库或原表字符集，不删除用户或重置密码，不关闭验证，不自动 repair，不把失败记录伪装为成功。没有修改其他数据库的 V181。

**V181 文件已变更：本恢复方案仅针对已确认的失败 V181。** 对任何已经 success=1 的 MySQL/PolarDB-X 数据库，校验和会变化，不应直接部署或全局 repair。须单独核对已执行内容并制订受控校验和迁移方案；本包并非任意数据库通用升级包。H2/PostgreSQL/Kingbase 文件未改。

## 测试与限制

资源契约测试检查比较、分组与重试保护；原 H2 MDM 与账号安全测试继续回归。新增真实 MySQL 执行用例覆盖混合排序规则、空表、部分新增字段、已有索引、目标排序规则下有歧义的用户名。

真实 MySQL 测试必须显式配置 MDM_MYSQL_TEST_URL/USER/PASSWORD，仅允许 localhost/127.0.0.1，并创建、删除独立随机 mdm_v181_test_ 前缀库；不连接公司数据库。未配置时跳过，不能计为真实数据库验证通过。PolarDB-X 仍须现场验证。

本次已通过 WSL 上隔离的 MySQL 8.0.46 实际执行全部 5 项用例（0 失败、0 跳过），包含真实 Flyway：原始脚本复现排序规则错误、遗留字段及失败历史；修正版不会绕过失败校验，定点清除失败记录后可完成 V181 并再次 validate 成功。另有本地资源/账号安全/MDM 回归 30 项通过。MySQL 通过不等于 PolarDB-X 已现场验收。

## 恢复顺序（人工执行，不由导入脚本自动执行）

1. 确认 DMS 数据库确实是测试门户使用的 mateclaw。页面有“生产”标签，不能仅凭备注决定修改范围。
2. control 节点保存 Deployment 配置和副本数；将 mateclaw-server 副本数降到 0，等待所有该应用 Pod 终止，避免迁移与人工处理并发。不要停数据库或其他服务。
3. 即使无历史备份，现在也先通过 DMS 导出当前数据库的结构和数据，至少保存 flyway_schema_history、mate_user、mate_mdm_person；这是当前故障态备份，不是升级前备份。备份含敏感信息，妥善保管，不上传 Git。
4. 两台节点校验、导入带 collation-fix 新标签镜像；不要继续使用 20261022-mdm 旧标签。将 Deployment 镜像更新为新标签，副本保持 0。
5. 执行部署包 recovery-precheck.sql（只读），复核数据库、字段类型/默认值、索引、记录和人数与上述现场一致。若出现新数据、额外失败迁移或 success=1，停止，本说明不适用。
6. 确认新修正版 UPDATE 的 EXPLAIN 通过，再按审核过的定点恢复语句，仅移除 installed_rank=175 AND version='181' AND success=0 的那一条失败历史记录，使修正版 V181 可以重新执行。绝不修改其他历史或标 success=1。先前已创建的字段保留，由修正版跳过。
7. 恢复原副本数；观察应用启动日志，预期 V181 由 Flyway 真正执行成功。验证索引为 mdm_person_code 单列、NON_UNIQUE=0，V181 success=1，原有 3 个用户未被改动，健康检查 UP，再进行页面和账号验收。

每一步必须确认成功再继续。若 SQL 或唯一索引再次失败，保留完整首次日志并停止，不循环清除历史。导入镜像本身不等于完成恢复。数据库已变化时，切回旧镜像不一定能恢复服务。

## 参考

- MySQL 显式 COLLATE 比较规则：https://dev.mysql.com/doc/refman/8.0/en/charset-collation-coercibility.html
- Flyway repair 不会回滚已遗留的用户对象：https://documentation.red-gate.com/flyway/reference/commands/repair
