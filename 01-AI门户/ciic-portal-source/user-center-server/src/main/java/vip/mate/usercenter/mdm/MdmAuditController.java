package vip.mate.usercenter.mdm;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.application.DirectoryAccess;

/** Separate read model. No payloads, credentials or upstream identifiers leave the center. */
@RestController
@RequestMapping("/api/v1/directory/mdm")
public class MdmAuditController {
    private final JdbcTemplate jdbc;
    private final DirectoryAccess access;
    private final MdmAuditReceipts receipts;
    private final boolean enabled;

    public MdmAuditController(JdbcTemplate jdbc, DirectoryAccess access, MdmAuditReceipts receipts,
                              @Value("${PORTAL_MDM_AUDIT_SECRET:}") String secret) {
        this.jdbc = jdbc;
        this.access = access;
        this.receipts = receipts;
        this.enabled = secret.length() >= 32 && secret.length() <= 72;
    }

    @ModelAttribute
    void check(Authentication auth) {
        if (!enabled || auth == null || !"portal-mdm-audit".equals(auth.getName())
                || !access.policy("portal-directory").sources().contains("mdm:ciic"))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @GetMapping("/summary")
    public Map<String,Object> summary() {
        var result = jdbc.queryForMap("""
                SELECT count(*) AS employees,
                  count(CASE WHEN active AND NOT locked AND nullif(trim(login_name),'') IS NOT NULL THEN 1 END) AS effective
                FROM uc_user WHERE source_system='mdm:ciic' AND category='EMPLOYEE' AND NOT deleted
                """);
        result.put("tests", jdbc.queryForObject("SELECT count(*) FROM uc_user WHERE source_system='mdm:ciic' AND category='TEST' AND NOT deleted", Long.class));
        result.put("organizations", jdbc.queryForObject("SELECT count(*) FROM uc_org WHERE source_system='mdm:ciic' AND NOT deleted", Long.class));
        var latest = jdbc.queryForObject("SELECT max(received_at) FROM uc_mdm_receipt", Timestamp.class);
        result.put("received", latest == null ? null : latest.toInstant());
        return result;
    }

    private static final String MISSING = " (nullif(o.parent_code,'') IS NOT NULL AND p.id IS NULL) ";

    @GetMapping("/organizations")
    public Object organizations(@RequestParam Map<String,String> params) {
        var q = new Query(params, """
                FROM uc_org o LEFT JOIN uc_org p ON p.source_system=o.source_system AND p.code=o.parent_code
                WHERE o.source_system='mdm:ciic'
                """);
        q.search("o.code","o.name");
        q.status("o");
        q.exact("category","o.org_category");
        q.exact("parent","o.parent_code");
        q.exact("code","o.code");
        switch (q.param("group")) {
            case "roots" -> q.add("nullif(o.parent_code,'') IS NULL");
            case "missing" -> q.add(MISSING);
            case "" -> {}
            default -> throw bad();
        }
        return q.page("""
                o.id,o.code,o.name,o.parent_code,o.dimension,o.org_category,o.source_version,o.active,o.deleted,
                p.name AS parent_name,p.active AS parent_active,p.deleted AS parent_deleted,
                EXISTS(SELECT 1 FROM uc_org ch WHERE ch.source_system=o.source_system AND ch.parent_code=o.code) AS children
                ""","o.code,o.id");
    }

    private static final String UNRESOLVED = """
            ((nullif(m.company_code,'') IS NOT NULL AND c.id IS NULL)
            OR (nullif(m.department_code,'') IS NOT NULL AND d.id IS NULL))
            """;
    private static final String ACTIVE = "u.active AND NOT u.deleted AND nullif(trim(u.login_name),'') IS NOT NULL";
    @GetMapping("/persons")
    public Object persons(@RequestParam Map<String,String> params) {
        var q = new Query(params, """
                FROM uc_user u
                LEFT JOIN uc_user_org m ON m.user_id=u.id AND m.source_system=u.source_system
                LEFT JOIN uc_org c ON c.source_system=u.source_system AND c.code=m.company_code
                LEFT JOIN uc_org d ON d.source_system=u.source_system AND d.code=m.department_code
                WHERE u.source_system='mdm:ciic' AND u.category IN ('TEST','EMPLOYEE')
                """);
        q.search("u.login_name","u.display_name","u.person_code");
        q.exact("category","u.category");
        q.status("u");
        if (!q.param("org").isEmpty()) q.add("(m.company_code=? OR m.department_code=?)",q.param("org"),q.param("org"));
        switch (q.param("issue")) {
            case "missing" -> q.add(UNRESOLVED);
            case "conflict" -> q.add(ACTIVE + " " + """
                    AND lower(trim(u.login_name)) IN (
                      SELECT dup.account FROM (SELECT lower(trim(login_name)) AS account, count(*) AS occurrences FROM uc_user WHERE source_system='mdm:ciic'
                      AND active AND NOT deleted AND category IN ('TEST','EMPLOYEE')
                      GROUP BY lower(trim(login_name))) dup WHERE dup.occurrences>1)
                    """);
            case "" -> {}
            default -> throw bad();
        }
        String order = "u.person_code,u.id";
        if (!q.param("q").isEmpty()) {
            order = "CASE WHEN lower(u.login_name)=lower(?) THEN 0 ELSE 1 END," + order;
        }
        return q.page("""
                u.id,u.person_code,u.login_name,u.display_name,u.category,u.active,u.deleted,u.locked,
                u.source_version,u.state_version,m.company_code,m.department_code,c.name AS company_name,d.name AS department_name,
                EXISTS(SELECT 1 FROM uc_external_identity x WHERE x.user_id=u.id AND x.provider='company') AS iam_bound
                """, order);
    }

    @GetMapping("/receipts")
    public Object receipts(@RequestParam Map<String,String> params) {
        var q = new Query(params,"FROM uc_mdm_receipt WHERE 1=1");
        q.exact("batch","batch_id");
        q.exact("kind","kind");
        q.exact("result","overall_status");
        try {
            var zone = ZoneId.of("Asia/Shanghai");
            if (!q.param("from").isEmpty()) q.add("received_at>=?",Timestamp.from(LocalDate.parse(q.param("from")).atStartOfDay(zone).toInstant()));
            if (!q.param("to").isEmpty()) q.add("received_at<?",Timestamp.from(LocalDate.parse(q.param("to")).plusDays(1).atStartOfDay(zone).toInstant()));
        } catch (DateTimeException e) { throw bad(); }
        return q.page("request_id,batch_id,received_at,kind,item_count,http_status,overall_status","received_at DESC,request_id DESC");
    }

    @GetMapping("/receipts/{id}")
    public Object details(@PathVariable String id) {
        return receipts.detail(id);
    }

    private static ResponseStatusException bad() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }

    private class Query {
        final Map<String,String> params;
        final List<Object> args = new ArrayList<>();
        final StringBuilder sql;
        Query(Map<String,String> params, String from) {
            this.params = params;
            sql = new StringBuilder(from);
        }
        String param(String key) {
            var val = params.getOrDefault(key,"").trim();
            if (val.length()>128) throw bad();
            return val;
        }
        void add(String clause,Object... values) {
            sql.append(" AND (").append(clause).append(")");
            Collections.addAll(args, values);
        }
        void exact(String key,String column) {
            if (!param(key).isEmpty()) add(column+"=?",param(key));
        }
        void status(String alias) {
            switch (param("status")) {
                case "live" -> add("NOT "+alias+".deleted");
                case "active" -> add(alias+".active AND NOT "+alias+".deleted");
                case "inactive" -> add("NOT "+alias+".active AND NOT "+alias+".deleted");
                case "deleted" -> add(alias+".deleted");
                case "locked" -> { if (!alias.equals("u")) throw bad(); add("u.locked"); }
                case "" -> {}
                default -> throw bad();
            }
        }
        void search(String... columns) {
            var value = param("q");
            if (value.isEmpty()) return;
            String like = "%"+value.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            var parts = new StringJoiner(" OR ");
            for (String column: columns) {
                parts.add("lower("+column+") LIKE lower(?) ESCAPE '!'");
                args.add(like);
            }
            add(parts.toString());
        }
        Object page(String fields,String order) {
            int page, size;
            try {
                page = Integer.parseInt(params.getOrDefault("page","1"));
                size = Integer.parseInt(params.getOrDefault("size","20"));
            } catch (NumberFormatException e) { throw bad(); }
            if (page<1 || page>1000000 || size<1 || size>100) throw bad();
            var total = jdbc.queryForObject("SELECT count(*) "+sql,Long.class,args.toArray());
            if (order.contains("?")) args.add(param("q"));
            args.add(size);
            args.add((page-1)*size);
            var rows = jdbc.queryForList("SELECT "+fields+" "+sql+" ORDER BY "+order+" LIMIT ? OFFSET ?",args.toArray());
            for (var row : rows) {
                for (var key: List.of("source_version","state_version"))
                    if (row.get(key)!=null) row.put(key,row.get(key).toString());
                if (row.get("received_at") instanceof Timestamp t) row.put("received_at",t.toInstant());
            }
            return Map.of("rows",rows,"total",total,"page",page,"size",size);
        }
    }
}
