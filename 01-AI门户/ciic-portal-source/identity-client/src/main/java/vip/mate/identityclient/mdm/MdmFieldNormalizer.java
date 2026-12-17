package vip.mate.identityclient.mdm;

import java.util.Locale;
import java.util.Set;

/**
 * MDM 报文字段码值的统一归一化。
 *
 * <p>门户（mateclaw-server 的 MdmIngestionService）与用户中心（user-center-server 的
 * MdmDirectoryIngestionService）共用本类，保证同一份 MDM 报文在两侧的解析结果完全一致。
 * 未知码值一律抛出 {@link IllegalArgumentException}，由调用方转为单条失败结果
 * （逐条独立事务，不整批拒绝），避免未知状态被静默当作启用处理。
 *
 * <p>字典取值为两侧历史实现的并集：
 * <ul>
 *   <li>{@code sys_status}：QYZT-QY / QYZT-TY（已确认码）+ 中文、数字等历史宽松值，大小写不敏感</li>
 *   <li>{@code sys_delete}：00900 / 00901（已确认码）+ 中文"是/否"等历史宽松值</li>
 *   <li>{@code emp_status}：用户中心已确认的 OA 码值表</li>
 *   <li>{@code VERSION}：统一契约 1–19 位非负整数（long 可表示）</li>
 * </ul>
 */
public final class MdmFieldNormalizer {

    private MdmFieldNormalizer() {
    }

    /** 组织 sys_status 启用码（已归一化：小写、去空白）。 */
    private static final Set<String> ORG_ACTIVE =
            Set.of("qyzt-qy", "启用", "1", "qy", "active", "enabled");
    /** 组织 sys_status 停用码。 */
    private static final Set<String> ORG_INACTIVE =
            Set.of("qyzt-ty", "停用", "0", "zt", "2", "disabled", "inactive");
    /** 人员 sys_delete 删除码。 */
    private static final Set<String> PERSON_DELETED =
            Set.of("00901", "是", "1", "y", "true", "deleted", "yes");
    /** 人员 sys_delete 未删除码。 */
    private static final Set<String> PERSON_NOT_DELETED =
            Set.of("00900", "否", "0", "n", "false", "no");
    /** 人员 emp_status 在职码（已确认的 OA 码值）。 */
    public static final Set<String> PERSON_EMP_ACTIVE =
            Set.of("0145100301", "0145100303", "0145100314", "0145100372");
    /** 人员 emp_status 离职/停用码（已确认的 OA 码值）。 */
    public static final Set<String> PERSON_EMP_INACTIVE =
            Set.of("0145000001", "0145000002", "0145100308", "0145100310");

    /** 判断组织 sys_status 是否启用；未知码值抛出 {@link IllegalArgumentException}。 */
    public static boolean orgActive(String sysStatus) {
        String value = normalize(sysStatus);
        if (ORG_ACTIVE.contains(value)) {
            return true;
        }
        if (ORG_INACTIVE.contains(value)) {
            return false;
        }
        throw new IllegalArgumentException("Unknown sys_status: " + sysStatus);
    }

    /** 判断人员 sys_delete 是否删除；未知码值抛出 {@link IllegalArgumentException}。 */
    public static boolean personDeleted(String sysDelete) {
        String value = normalize(sysDelete);
        if (PERSON_DELETED.contains(value)) {
            return true;
        }
        if (PERSON_NOT_DELETED.contains(value)) {
            return false;
        }
        throw new IllegalArgumentException("Unknown sys_delete: " + sysDelete);
    }

    /** 判断人员 emp_status 是否在职；未知码值抛出 {@link IllegalArgumentException}。 */
    public static boolean personEmployed(String empStatus) {
        String value = normalize(empStatus);
        if (PERSON_EMP_ACTIVE.contains(value)) {
            return true;
        }
        if (PERSON_EMP_INACTIVE.contains(value)) {
            return false;
        }
        throw new IllegalArgumentException("Unknown emp_status: " + empStatus);
    }

    /**
     * 解析 VERSION 字段。统一契约：1–19 位非负整数（long 可表示），
     * 门户与用户中心共用同一输入校验，超长或非数字一律拒绝。
     */
    public static long parseVersion(String raw) {
        if (raw == null || !raw.matches("[0-9]{1,19}")) {
            throw new IllegalArgumentException("Invalid VERSION: " + raw);
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("VERSION exceeds 64-bit range: " + raw);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
