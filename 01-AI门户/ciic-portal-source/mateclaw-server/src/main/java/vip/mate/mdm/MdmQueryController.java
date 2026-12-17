package vip.mate.mdm;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import vip.mate.common.result.R;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MDM 快照只读查询（门户侧管理查看用）。
 *
 * 与供应商推送通道（/api/v1/integrations/mdm/**，走 X-MDM-API-Key 专属鉴权链）隔离：
 * 本控制器挂在 /api/v1/mdm/**，走门户主安全链（登录后即可访问，GET 无 CSRF 要求），
 * 供门户界面的「主数据管理」页面查询已入库的组织/人员快照。
 *
 * @author MateClaw Team
 */
@RestController
@RequestMapping("/api/v1/mdm")
@ConditionalOnProperty(name = "mateclaw.mdm.enabled", havingValue = "true")
public class MdmQueryController {

    private static final String ORG_COLUMNS = """
            code,name,management_unit AS "managementUnit",org_dimensions AS "orgDimensions",sys_status AS "sysStatus",
            cn_simple_name AS "cnSimpleName",management_order AS "managementOrder",
            virtual_institution AS "virtualInstitution",company,version_number AS "versionNumber",
            last_batch_id AS "lastBatchId",last_pk_id AS "lastPkId",last_op_type AS "lastOpType",received_at AS "receivedAt"
            """;
    private static final String PERSON_COLUMNS = """
            code,username,name,company,department,emp_status AS "empStatus",sys_delete AS "sysDelete",
            emp_no AS "empNo",email,emp_category AS "empCategory",last_working_day AS "lastWorkingDay",
            version_number AS "versionNumber",last_batch_id AS "lastBatchId",last_pk_id AS "lastPkId",
            last_op_type AS "lastOpType",received_at AS "receivedAt"
            """;

    private final JdbcTemplate jdbc;

    public MdmQueryController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record PageResult(long total, List<Map<String, Object>> items) {}

    /** 组织快照分页查询；keyword 模糊匹配 code/name。 */
    @GetMapping("/organizations")
    public R<PageResult> organizations(@RequestParam(defaultValue = "") String keyword,
                                       @RequestParam(defaultValue = "0") int offset,
                                       @RequestParam(defaultValue = "20") int limit) {
        checkPaging(offset, limit);
        String kw = like(keyword);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder();
        if (kw != null) {
            where.append(" WHERE (code LIKE ? ESCAPE '\\' OR name LIKE ? ESCAPE '\\')");
            args.add(kw); args.add(kw);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_organization" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit); pageArgs.add(offset);
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT " + ORG_COLUMNS + " FROM mate_mdm_organization" + where
                        + " ORDER BY received_at DESC, code" + " LIMIT ? OFFSET ?", pageArgs.toArray());
        return R.ok(new PageResult(total, items));
    }

    /** 人员快照分页查询；keyword 模糊匹配 code/username/name/email。 */
    @GetMapping("/persons")
    public R<PageResult> persons(@RequestParam(defaultValue = "") String keyword,
                                 @RequestParam(defaultValue = "0") int offset,
                                 @RequestParam(defaultValue = "20") int limit) {
        checkPaging(offset, limit);
        String kw = like(keyword);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder();
        if (kw != null) {
            where.append(" WHERE (code LIKE ? ESCAPE '\\' OR username LIKE ? ESCAPE '\\'"
                    + " OR name LIKE ? ESCAPE '\\' OR email LIKE ? ESCAPE '\\')");
            for (int i = 0; i < 4; i++) args.add(kw);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit); pageArgs.add(offset);
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT " + PERSON_COLUMNS + " FROM mate_mdm_person" + where
                        + " ORDER BY received_at DESC, code" + " LIMIT ? OFFSET ?", pageArgs.toArray());
        return R.ok(new PageResult(total, items));
    }

    /** 概览统计：组织/人员总数与启用数、最近一次接收时间。 */
    @GetMapping("/stats")
    public R<Map<String, Object>> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("organizations", count("SELECT COUNT(*) FROM mate_mdm_organization"));
        result.put("organizationsActive", count("SELECT COUNT(*) FROM mate_mdm_organization "
                + "WHERE LOWER(TRIM(sys_status)) NOT IN ('qyzt-ty','停用','0','zt','2','disabled','inactive')"));
        result.put("persons", count("SELECT COUNT(*) FROM mate_mdm_person"));
        // 启用口径与 MdmFieldNormalizer 一致：未删除且 emp_status 为在职 OA 码。
        result.put("personsActive", count("SELECT COUNT(*) FROM mate_mdm_person "
                + "WHERE LOWER(TRIM(sys_delete)) NOT IN ('00901','是','1','y','true','deleted','yes')"
                + " AND LOWER(TRIM(emp_status)) IN ('0145100301','0145100303','0145100314','0145100372')"));
        result.put("batches", count("SELECT COUNT(*) FROM mate_mdm_batch_log"));
        result.put("batchesFailed", count("SELECT COUNT(*) FROM mate_mdm_batch_log WHERE failure_count > 0"));
        result.put("lastSyncAt", jdbc.queryForObject(
                "SELECT MAX(received_at) FROM (SELECT received_at FROM mate_mdm_organization"
                        + " UNION ALL SELECT received_at FROM mate_mdm_person) t", java.sql.Timestamp.class));
        return R.ok(result);
    }

    /** 批次接收日志分页查询（按接收时间倒序），用于对账与失败排查。 */
    @GetMapping("/batch-logs")
    public R<PageResult> batchLogs(@RequestParam(defaultValue = "0") int offset,
                                   @RequestParam(defaultValue = "20") int limit) {
        checkPaging(offset, limit);
        long total = count("SELECT COUNT(*) FROM mate_mdm_batch_log");
        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT batch_id AS \"batchId\", entity_kind AS \"entityKind\", total_count AS \"totalCount\", "
                        + "success_count AS \"successCount\", failure_count AS \"failureCount\", received_at AS \"receivedAt\" "
                        + "FROM mate_mdm_batch_log ORDER BY received_at DESC, id DESC LIMIT ? OFFSET ?", limit, offset);
        return R.ok(new PageResult(total, items));
    }

    private long count(String sql) {
        Number n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0L : n.longValue();
    }

    /** 转义 LIKE 通配符并包 %；keyword 为空返回 null（不过滤）。 */
    private static String like(String keyword) {
        if (keyword == null || keyword.isBlank()) return null;
        String escaped = keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static void checkPaging(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 200) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "offset must be >= 0 and limit must be 1..200");
        }
    }
}
