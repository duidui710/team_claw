# 主数据组织类别与离职账号复用：现状核定与改造方案

状态：方案待评审，代码未修改
范围：user-center-server、mateclaw-server、identity-client
基线：门户 1.8.0-prod-20261210-portalbase，用户中心 1.8.0-prod-20261210-https，用户中心迁移历史至 V8

## 一、代码核对结论

已逐文件核对，与需求描述一致，补充几条描述里没提到但会影响方案的事实。

组织侧：`MdmDirectoryIngestionService.persist()` 只从 `zzjgzsj` 读 `CODE / name / management_unit / org_dimensions / sys_status / VERSION`，`org_dimensions` 写入 `uc_org.dimension`，`management_unit` 写入 `parent_code`。`org_category`、`institution_type` 确实没有任何读取点，全仓库检索为零命中。

组织更新按 `(source_system, code)` 定位，保留内部 ID，按 source 加咨询锁串行化，父子关系有环检测，状态不向下级联。这些行为可以保留。

人员侧：`VersionedDirectoryService.personInternal()` 中，已存在人员且新报文 `loginName` 为空时沿用旧值（这条是正确的、要保留）；但**非空的改名是静默执行的**，既不校验是否与他人冲突，也没有单独审计，而门户旧版同步 `mateclaw-server/.../mdm/MdmIngestionService.java` 对同样场景是直接拒绝（"Login name change requires administrator handling"）。两侧行为不一致。

登录侧：`IdentityService.verifiedExternal()` 首次绑定用 `SELECT id FROM uc_user WHERE source_system='mdm:ciic' AND login_name=? FOR UPDATE`，无 `active / deleted / locked` 过滤，多于一条直接拒绝。已有绑定命中时只校验 `effective()`，不比对本次 IAM 返回的 `loginName`。

外部标识来源：`CompanyIdentityProvider.resolve()` 取 token 响应里的 `uid` 作为 `external_id`，取 `getUserInfo` 的 `loginName` 作为账号。**`uid` 与账号还是与人绑定，是这套方案的第一决定因素。**

门户侧有三条比描述更严重的发现：

1. `PortalDirectoryProjector.person()` 以 `mate_user.username` 匹配并 `bind()`，而 `bind()` 在门户用户已绑其他中心身份时抛 `IllegalStateException`。`projectAll()` 是在 `PortalDirectoryConsumer` 的同一个事务里调用的，**这条异常会让整轮目录同步回滚、游标不前进，15 秒后重试再失败**，即一条脏数据可以永久卡死门户目录同步。
2. `mate_user.username` 是 `NOT NULL UNIQUE`（`V1__baseline_schema.sql`），软删的行也占着用户名。
3. `mate_user.mdm_person_code` 字段和唯一索引在 V181 已经建好，但 `PortalDirectoryProjector` **一次都没写过**——现成的人员级锚点闲置，反而用账号这种可复用属性当匹配键。

用户中心 `uc_user.login_name` 自 V7 起允许 NULL，从未建过唯一约束，因此两名人员同账号在库层面是合法状态，这正是首次绑定歧义的根因。

## 二、必须先确认的业务事实

以下五项不确认，改代码就是猜。前两项是阻塞项。

### 向主数据确认

1. ~~`org_category` 的码值与基数。~~ **已确认（2026-12-10，主数据表结构截图）：** 字段名 `org_category`，类型文本下拉，附表仅两条取值——`01` 公司、`02` 部门。单值。字段是否必填、历史数据是否回补仍待确认，但已按"缺省保留原值"处理，不阻塞开发。
2. **离职"释放"的报文形态。** 三种可能：离职时 `username` 置空；离职时保留 `username`、另发一条释放事件；离职保留、新人入职时携带同一 `username`。这三种对应三套完全不同的实现，不能靠推测。
3. 离职后到复用前，`username` 是否仍保留在离职人员记录上（影响我们能否把"字段保留"和"账号占用"分开处理）。
4. 组织类别变更时，`VERSION` 是否一定递增。这决定同版本内容变更要不要放行。

### 向 IAM 确认

5. **`uid` 是否随账号复用而变化。** 如果 `uid` 是账号维度且复用后不变，`uc_external_identity` 里的旧绑定会让新账号登录成离职人员，这是阻断级缺陷；如果 `uid` 是人员维度或每次分配都变，问题降级为"门户侧映射"。顺带确认释放窗口内旧账号能否登录。
6. 门户 `client_id=aiportal` 的 `getUserInfo` 是否稳定返回 `loginName`（当前代码 `required(user,"loginName")`，缺失即登录失败）。

## 三、现有实现缺口

### 组织类别

- `org_category` 未接收、未存储、未下发，接口返回成功但变更丢失，属于静默失败，验收时最容易漏。
- 门户组织投影完全不区分公司与部门：任何组织都建 `mate_workspace`，成员只按人员 `company` 回填。结果是部门也会生成一个空工作区；组织由公司改部门后，工作区与成员仍按旧语义存在。
- 人员 `company` 指向一个"部门"编码时，当前没有任何告警，直接生成/保留一个部门工作区成员关系。`DirectoryQueryService` 已有 `organizationPending` 标记，但目前只表达"组织还没入库"，没有表达"编码存在但类别不符"。
- `digest()` 是对整个 record 序列化后取散列，用户中心配置了 `spring.jackson.default-property-inclusion: non_null`，所以新增可空字段在"报文不带该字段"时序列化结果不变、摘要不变，历史记录的同版本重发仍然命中 `DUPLICATE`，不会批量失败。但若同一组织时而带类别、时而不带，摘要就会变，同版本会被判为"内容不同"。因此类别必须按"缺省即沿用库中已有值"处理，不能把缺省写成 NULL。

### 账号释放复用

- 首次绑定查询不过滤离职人员（第三节已述），在职与离职共用账号即阻断。
- 已有 `uc_external_identity` 绑定时不校验账号一致性，`uid` 若随账号复用而稳定，旧绑定会直接接管。
- 绑定表没有释放/归档概念，无法区分"从未绑定"与"绑定已失效"，也无法审计账号转移。
- `uc_user.login_name` 无唯一约束，两人同账号合法。
- 已存在人员的静默改名：主数据若在新人记录里写旧人账号，会直接把新人 `login_name` 改成旧人账号，旧人仍保留该账号，形成双占。这一条在真实数据里很可能已经发生过。
- 门户以账号为匹配键：新人接旧账号会被绑到旧 `mate_user`，继承历史会话、工作区成员关系和管理员角色；若旧门户用户已绑另一中心身份，则抛异常卡死整轮同步。
- 人员无账号时 `PortalDirectoryProjector.person()` 直接 return，不建门户用户。这条本身可接受（账号是后置的），但需要确认目录事件确实会把后续 `loginName` 变化推到门户。

## 四、组织类别方案

### 存储

`uc_org` 增加 `org_category varchar(32) NULL`，用户中心新增 V9（mysql / postgresql 两套）。`unit_type`（单位类型）本次不入库：门户不消费它，先不扩大面积。

码值已确认，直接按严格校验实现，不需要"先存不判"的过渡：

| 报文值 | 归一化结果（入库存这个） | 门户语义 |
| --- | --- | --- |
| `01` | `COMPANY` | 公司，承载工作区与成员 |
| `02` | `DEPARTMENT` | 部门，不独立成工作区 |
| 缺省 / 空白 | 沿用库中已有值；无库值时保持 NULL | 按现状处理（等同 `COMPANY`）+ 告警 |
| 其他 | 单条失败 `Unknown org_category` | 不写入 |

库里存归一化后的 `COMPANY / DEPARTMENT`，而不是原始 `01 / 02`。理由：门户和后续查询不该各自背一份码值；主数据将来加 `03` 时，归一化层必须显式处理，不会因为"多了一个数字"被静默当成公司。这与 `sys_status` 归一化成布尔、`dimension` 保留原始值是同一个取向——需要语义的归一化，纯展示的保留原始。

未知码值按现有风格单条失败（与 `sys_status`、`emp_status` 一致），回执 message 带原始值，便于主数据定位。

不要用 `org_dimensions` 当类别。它现在映射到 `dimension`，与类别是两个维度，混用会让后续无法纠正。

### 变更与幂等

`Organization` record 增加 `orgCategory` 字段并纳入 digest，这样同版本类别变更会被识别为冲突而不是被静默接受——方向是对的。

已核对 `spring.jackson.default-property-inclusion: non_null`：报文不带该字段时序列化结果与现在完全一致，摘要不变，历史记录的同版本重发仍是 `DUPLICATE`，不需要双摘要兼容，也不必加 `digest_version`。

需要一条规则配合：**类别缺省（字段缺失或空白）时沿用库中已有值，然后按生效值算摘要**，与人员 `loginName` 空值保留的既有规则同构。这样"带类别"和"不带类别"的两次同版本推送得到同一摘要，不会互相判冲突；只有类别真的变了、且 `VERSION` 未递增时才会冲突——这正是我们要的拦截。

落到 `organizationInternal()` 的实现顺序（现有代码已经先查 existing 再算 digest，位置正好）：

1. 查 existing，拿到库中的 `org_category`。
2. 报文值归一化：有值取归一化结果，缺省取库中值（新建时缺省则为 NULL）。
3. 用生效类别构造 `Organization`，再 `digest()`。
4. 比较版本、判 `OLDER_IGNORED / DUPLICATE / UPDATED`，与原逻辑一致。
5. UPDATE 写入生效类别。

注意两点：摘要必须用生效值算，不能先用原始入参算再改值，否则缺省推送会与带值推送摘要不同；INSERT 路径下 existing 为空，缺省即 NULL，门户按现状处理。

组织更新本已按 source 加咨询锁串行，类别变更不需要额外并发控制。

### 门户映射

`PortalDirectoryProjector.organization()` 按 `orgCategory` 分支：

- `COMPANY`：维持现状，建/启用工作区，成员回填。
- `DEPARTMENT`：不建独立工作区；已有工作区则软删并清掉其组织成员关系，保留记录用于审计。
- 类别未知（NULL 或未识别）：按现状处理，保持兼容，同时记一条告警日志，不要静默当成公司。
- 公司改部门：软删工作区（`deleted=1`）+ 删除该工作区的 `mate_workspace_member`；部门改公司：恢复工作区并回填成员。两者都要幂等，`projectAll()` 会反复执行。
- 人员 `company` 指向非 `COMPANY` 组织时：向上沿 `parent_code` 找最近的公司级组织作为归属，找不到则沿用现状并标记，不阻断人员入库。

这两条（公司/部门对应的工作区语义、跨级归属）是产品决策，不是纯技术问题，需要你和业务确认后再定稿。方案里我先按"部门不独立成工作区"写。

`DirectoryQueryService.organizations()` 的 SELECT 是显式列清单，必须同步加 `org_category AS "orgCategory"`，否则字段存了也到不了门户。注意该查询不受 `USER_FIELDS` 白名单限制，组织字段是全量下发的，**因此类别会自动下发到门户，不需要改应用策略**，但反过来说也不能靠策略做灰度。

## 五、账号释放复用方案

### 核心原则

账号是登录标识，人员是身份主体。身份锚点永远是 `(source_system='mdm:ciic', person_code)`；`login_name` 只是该人员"当前占用的登录标识"，可被释放。

### 账号占用唯一性

推荐用生成列 + 唯一索引，与 V1 里 `uc_signing_key.active_guard` 的既有做法一致，PolarDB-X 可用：

    active_login_name = IF(active = 1 AND deleted = 0, login_name, NULL)
    UNIQUE KEY uk_uc_user_active_login_name (active_login_name)

效果：离职（`active=0`）即自动让出账号，字段值仍保留，满足"已有人员收到空账号时保留原账号"的既有规则——释放的是唯一性占用，不是字段。注意 `locked` 也应纳入判断，被锁定账号不应继续占用或可继续占用，需业务定，我建议锁定仍占用（避免锁定期间被他人接管）。

上迁移前必须先在生产只读跑体检：

    SELECT login_name, COUNT(*) FROM uc_user
    WHERE source_system='mdm:ciic' AND active=1 AND deleted=0 AND login_name IS NOT NULL
    GROUP BY login_name HAVING COUNT(*)>1;

有结果就不能直接加索引，要先人工裁决，否则迁移失败。

副作用必须接受：离职人员复职、但账号已被新人占用时，唯一约束会报错。这应作为明确的单条失败 + 待办清单，而不是自动改账号名。

### 首次绑定收紧

`IdentityService.verifiedExternal()` 首次绑定查询改为过滤有效账号：

    SELECT id FROM uc_user
    WHERE source_system='mdm:ciic' AND login_name=? AND active=1 AND deleted=0 AND locked=0
    FOR UPDATE

`>1` 仍拒绝（有唯一索引后是防御性分支）。`=0` 时区分两种原因并给出可操作的错误：存在离职人员持有该账号 → 返回"账号尚未释放"，不存在 → 返回"未找到人员"。现在两种情况都返回同一句话，验收时无法判断是数据问题还是流程问题。

已有绑定命中时，增加一次 `loginName` 一致性校验（IAM 返回的账号与绑定人员的 `login_name` 比对）。不一致即拒绝并要求复核，不自动迁移绑定。如果确认 `uid` 会随账号变化，这段校验保留也无害，成本极低。

### 外部绑定生命周期

`uc_external_identity` 保留为"当前有效绑定"，新增 `uc_external_identity_revoked` 归档表（同结构 + `revoked_at / revoked_reason`）。释放时删当前行、写归档行；查询只认当前表。这样既不加部分唯一索引，又保留完整审计链。

**是否自动释放必须以第 5 项确认为前提。** 若 `uid` 随账号复用而保持不变，绝不能靠"检测到账号变化就解绑"自动处理——那等于把身份判定交给一个不可靠信号。此时必须以主数据的显式释放事件为准，否则宁可让新人绑定失败并进待办。

### 清单：`VersionedDirectoryService` 人员规则

- 已有人员，新 `loginName` 为空 → 保留旧值（现状，不动）。
- 已有人员，新 `loginName` 与旧值相同 → 正常更新。
- 已有人员，新 `loginName` 非空且不同 → 从静默改名改为单条失败 `LOGIN_NAME_CHANGE_REQUIRES_REVIEW` + 审计。等主数据确认释放报文后，再开一条受控路径（只有"旧账号已释放且新账号未被占用"才允许改名）。这一条与门户旧版行为对齐，风险最低。
- 新人员，`loginName` 为空 → 允许（现状）。
- 新人员，`loginName` 被在职人员占用 → 唯一约束报错，回执 message 明确写"账号被在职人员占用"，不要落到 `DataAccessException` 的笼统"Storage conflict or failure"。

### 清单：门户侧

匹配键从 `username` 换成 `mdm_person_code`（字段与唯一索引已就绪）：

- 先按 `center_user_id` 查 `mate_center_identity`（现状保留）。
- 未命中则按 `mdm_person_code = personCode` 查 `mate_user`，命中即绑定。
- 仍未见则仅在该人员有效且有账号时新建 `mate_user`，写入 `mdm_person_code`，用户名冲突时不以加后缀方式静默改名，而是标记待人工处理。
- `bind()` 冲突不再抛异常：`mate_center_identity` 置 `admitted=0`、记审计、跳过该条，让 `projectAll()` 继续。这条对生产可用性是硬要求，否则一条脏数据阻塞整个目录同步。
- 历史归属规则写死并进验收：会话归属 `mate_user.id`，账号转移不搬会话；离职人员 `mate_user` 保留（`enabled=0, deleted=0`），保证历史可查、会话不丢归属。
- 需要一次性校准：现有 `mate_user.mdm_person_code IS NULL` 但已通过账号绑定的行，先出只读差异清单（中心人员编码 ↔ 门户用户 ↔ 绑定关系），人工确认后再回填，不直接改库。

### 顺序、重发、并发

- 同一批内人员：先处理 `active=false` 的记录，再处理 `active=true`，让"先停用后启用"在同一批里也能通过。这是个小改动，收益很大。
- 跨批次：新人先到、旧人仍持账号 → 新人失败并进待办，旧人离职推送到达后由主数据重发即可通过。不自动重试，但回执必须写清原因。
- 重发与同版本：现有 `VERSION / OLDER_IGNORED / DUPLICATE` 语义不变；释放动作随 `active` 变化，天然幂等。
- 并发：人员入库有 `person:` 锁 + 唯一索引双保险；首次登录侧 `FOR UPDATE` 兜底；两者不会互相死锁（锁对象不同，且登录侧不写 `uc_user` 除了 `uc_external_identity`）。

## 六、修改范围与顺序

阶段 0（不改代码，阻塞）
账号侧等第二节第 2、5 项确认；组织侧码值已确认，只剩"部门是否独立成工作区"的产品决策。生产只读跑账号重复体检与 `uc_org` 现状统计。

阶段 1（组织类别，低风险，可独立上线）
- `identity-client`：`MdmFieldNormalizer` 增加 `orgCategory()`，`01/02` → `COMPANY/DEPARTMENT`，未知码值抛 `IllegalArgumentException`。
- 用户中心 V9：`uc_org.org_category varchar(32) NULL`（仅一列，不动摘要算法）。
- `MdmDirectoryIngestionService`：读取 `org_category`（可选）。
- `VersionedDirectoryService`：`Organization` 加可空字段；按"缺省沿用库中值"解析生效类别后再算摘要；insert/update 写入。
- `DirectoryQueryService`：SELECT 加 `org_category AS "orgCategory"`。
- 门户 `PortalDirectoryProjector.organization()`：按类别分支。
- 测试：`01/02` 归一化、未知码值单条失败、同版本类别变更冲突、缺省类别不改变摘要、公司改部门后的工作区与成员回收、部门改公司回填。

阶段 2（账号唯一性 + 首次绑定，中风险）
- 用户中心 V10：`active_login_name` 生成列 + 唯一索引（前置体检）。
- `IdentityService`：首次绑定过滤、错误分流、绑定一致性校验。
- `VersionedDirectoryService`：改名需复核、冲突错误码。
- `MdmDirectoryIngestionService`：批内人员排序。

阶段 3（绑定生命周期 + 门户锚点）
- 用户中心 V11：`uc_external_identity_revoked`。
- `IdentityService`：释放归档、一致性校验。
- 门户：`PortalDirectoryProjector` 换锚点、`bind()` 不抛异常、`mate_center_identity` 增加冲突标记。
- 一次性校准脚本（只读清单 → 人工确认 → 回填）。

阶段 1 与阶段 2 无耦合，可以并行开发、分别上线。阶段 3 依赖第二节第 5 项结论。

## 七、验收要点

- 组织：公司→部门后，门户工作区软删、成员清空；部门→公司后恢复并回填；同版本重发仍为 `DUPLICATE`，不出现"内容不同"批量失败。
- 账号：在职 A 持账号 u，新人 B 同账号 → B 入库失败且 message 明确；A 转离职后再推 B → 成功；B 首次登录不继承 A 的会话、工作区、管理员角色。
- 门户：构造一条"门户用户已绑其他中心身份"的脏数据，`projectAll()` 仍能推进游标，只有该条被跳过并留审计。
- 幂等：连续两次全量 `projectAll()` 结果一致。

## 八、明确不做

- 不改 `org_dimensions` 语义，不复用为类别。
- 不把 `01/02` 原值存库，库里只存归一化后的 `COMPANY/DEPARTMENT`。
- 不引入 `unit_type`。
- 不自动迁移外部身份绑定，不自动改名，不自动搬历史会话。
- 不在本次处理人员调动的组织历史（`uc_user_org` 仍是覆盖式单行）。
