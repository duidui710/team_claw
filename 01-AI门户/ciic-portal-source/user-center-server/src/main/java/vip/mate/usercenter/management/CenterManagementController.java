package vip.mate.usercenter.management;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;
import vip.mate.usercenter.identity.IdentityService;
import vip.mate.usercenter.organization.VersionedDirectoryService;
import vip.mate.usercenter.application.DirectoryAccess;

@RestController
public class CenterManagementController {
    private final JdbcTemplate jdbc;
    private final IdentityService identities;
    private final VersionedDirectoryService directory;
    private final DirectoryAccess access;
    private final vip.mate.usercenter.identity.PortalBindingMigration migration;
    private final vip.mate.usercenter.authentication.AuthenticationPolicy authenticationPolicy;
    public CenterManagementController(JdbcTemplate jdbc, IdentityService identities,
            VersionedDirectoryService directory, DirectoryAccess access,vip.mate.usercenter.identity.PortalBindingMigration migration,
            vip.mate.usercenter.authentication.AuthenticationPolicy authenticationPolicy) {
        this.jdbc = jdbc; this.identities = identities; this.directory=directory; this.access=access;this.migration=migration;
        this.authenticationPolicy=authenticationPolicy;
    }

    @GetMapping("/")
    Map<String, Object> home(Authentication auth, HttpServletRequest request) {
        CsrfToken csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        return Map.of("service", "user-center", "identity", auth.getName(),
                "authorities", auth.getAuthorities().stream().map(Object::toString).toList(),
                "csrfHeader", csrf.getHeaderName(), "csrfToken", csrf.getToken());
    }

    @GetMapping(value = "/admin", produces = MediaType.TEXT_HTML_VALUE)
    String adminPage(Authentication auth, HttpServletRequest request,
            @RequestParam(defaultValue = "") String orgQuery,
            @RequestParam(defaultValue = "1") long orgPage) {
        CsrfToken csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        String csrfInput = "<input type=\"hidden\" name=\"" + esc(csrf.getParameterName())
                + "\" value=\"" + esc(csrf.getToken()) + "\">";
        long userCount = count("SELECT count(*) FROM uc_user WHERE deleted = false");
        long clientCount = count("SELECT count(*) FROM oauth2_registered_client");
        long sessionCount = count("SELECT count(*) FROM UC_SESSION");
        List<Map<String, Object>> clients = jdbc.queryForList("""
                SELECT client_id,client_name,authorization_grant_types,redirect_uris,scopes
                FROM oauth2_registered_client ORDER BY client_id
                """);
        List<Map<String, Object>> users = jdbc.queryForList("""
                SELECT login_name,display_name,source_system,category,active
                FROM uc_user WHERE deleted = false ORDER BY id DESC LIMIT 20
                """);
        String search = orgQuery.strip();
        String pattern = "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        String orgFilter = " WHERE deleted = false AND (code LIKE ? ESCAPE '!' OR name LIKE ? ESCAPE '!')";
        Long orgCount = jdbc.queryForObject("SELECT count(*) FROM uc_org" + orgFilter,
                Long.class, pattern, pattern);
        long pages = Math.max(1, (orgCount + 49) / 50);
        long page = Math.max(1, Math.min(orgPage, pages));
        List<Map<String, Object>> organizations = jdbc.queryForList("""
                SELECT code,name,parent_code,dimension,source_version,
                    CASE org_category WHEN '01' THEN '公司 (01)' WHEN '02' THEN '部门 (02)' ELSE '未提供' END AS category_text,
                    CASE WHEN active THEN '启用' ELSE '停用' END AS status_text
                FROM uc_org
                """ + orgFilter + " ORDER BY code,source_system,id LIMIT 50 OFFSET ?",
                pattern, pattern, (page - 1) * 50);
        StringBuilder html = new StringBuilder("""
                <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>用户中心 · 管理中心</title><style>
                *{box-sizing:border-box}
                body{margin:0;background:#f1f5f9;color:#0f172a;
                font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif}
                header{display:flex;align-items:center;justify-content:space-between;gap:16px;
                padding:18px 28px;background:linear-gradient(135deg,#0b2545,#1d6fa5);color:#fff}
                header h1{font-size:17px;margin:0;font-weight:600;letter-spacing:.4px}
                .who{font-size:12px;color:rgba(255,255,255,.78)}
                .logout{margin:0}
                .logout button{padding:7px 14px;font-size:13px;color:#fff;cursor:pointer;
                background:rgba(255,255,255,.14);border:1px solid rgba(255,255,255,.45);border-radius:8px}
                .logout button:hover{background:rgba(255,255,255,.24)}
                main{max-width:1040px;margin:0 auto;padding:24px 28px 48px}
                .stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:14px}
                .stat{background:#fff;border:1px solid #e2e8f0;border-radius:12px;padding:16px 18px}
                .stat .n{font-size:26px;font-weight:600;margin:0}
                .stat .k{font-size:12px;color:#64748b;margin:6px 0 0}
                h2{font-size:14px;color:#334155;margin:28px 0 10px}
                table{width:100%;border-collapse:collapse;background:#fff;border:1px solid #e2e8f0;border-radius:12px}
                th,td{padding:9px 12px;text-align:left;font-size:12px;border-bottom:1px solid #f1f5f9;vertical-align:top}
                th{background:#f8fafc;color:#64748b;font-weight:600;white-space:nowrap}
                tbody tr:last-child td{border-bottom:0}
                code{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:11px;word-break:break-all}
                .empty{color:#94a3b8}
                .org-search,.pagination{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin:12px 0}
                .org-search input{padding:8px;border:1px solid #cbd5e1;border-radius:6px;max-width:100%}
                .org-search button{padding:8px 14px;cursor:pointer}
                a{color:#1d6fa5}
                .table-scroll{overflow-x:auto}
                </style></head><body><header><h1>用户中心 · 管理中心</h1>
                """);
        html.append("<div style=\"display:flex;align-items:center;gap:14px\"><span class=\"who\">")
                .append(esc(auth.getName())).append(" · ")
                .append(esc(auth.getAuthorities().stream().map(Object::toString).findFirst().orElse("")))
                .append("</span><form class=\"logout\" method=\"post\" action=\"").append(request.getContextPath()).append("/logout\">").append(csrfInput)
                .append("<button>退出登录</button></form></div></header><main><div class=\"stats\">")
                .append(stat(userCount, "用户数")).append(stat(clientCount, "已注册客户端"))
                .append(stat(sessionCount, "会话数")).append("</div>");
        html.append("<h2>已注册客户端</h2><table><thead><tr><th>client_id</th><th>名称</th>")
                .append("<th>授权方式</th><th>回调地址</th><th>scope</th></tr></thead><tbody>");
        if (clients.isEmpty()) html.append("<tr><td class=\"empty\" colspan=\"5\">暂无客户端</td></tr>");
        for (Map<String, Object> c : clients) html.append("<tr><td><code>").append(esc(text(c, "client_id")))
                .append("</code></td><td>").append(esc(text(c, "client_name")))
                .append("</td><td><code>").append(esc(text(c, "authorization_grant_types")))
                .append("</code></td><td><code>").append(esc(text(c, "redirect_uris")))
                .append("</code></td><td><code>").append(esc(text(c, "scopes"))).append("</code></td></tr>");
        html.append("</tbody></table><h2>用户（最新 20 条）</h2><table><thead><tr><th>登录名</th><th>姓名</th>")
                .append("<th>来源系统</th><th>类别</th><th>启用</th></tr></thead><tbody>");
        if (users.isEmpty()) html.append("<tr><td class=\"empty\" colspan=\"5\">暂无用户</td></tr>");
        for (Map<String, Object> u : users) html.append("<tr><td><code>").append(esc(text(u, "login_name")))
                .append("</code></td><td>").append(esc(text(u, "display_name")))
                .append("</td><td>").append(esc(text(u, "source_system")))
                .append("</td><td>").append(esc(text(u, "category")))
                .append("</td><td>").append(Boolean.TRUE.equals(u.get("active")) ? "是" : "否").append("</td></tr>");
        html.append("</tbody></table><h2>组织</h2><form class=\"org-search\" method=\"get\" action=\"")
                .append(esc(request.getContextPath() + "/admin")).append("\"><label for=\"org-query\">组织编码或名称</label>")
                .append("<input id=\"org-query\" name=\"orgQuery\" value=\"").append(esc(search))
                .append("\"><button type=\"submit\">查询</button><a href=\"")
                .append(esc(request.getContextPath() + "/admin")).append("\">重置</a></form>")
                .append("<p>共 ").append(orgCount).append(" 条</p><div class=\"table-scroll\"><table><thead><tr>")
                .append("<th>组织编码</th><th>名称</th><th>上级组织编码</th><th>维度</th><th>组织类别</th><th>启用状态</th><th>主数据版本</th>")
                .append("</tr></thead><tbody>");
        if (organizations.isEmpty()) {
            html.append("<tr><td class=\"empty\" colspan=\"7\">暂无符合条件的组织</td></tr>");
        }
        for (Map<String, Object> org : organizations) {
            html.append("<tr><td><code>").append(esc(text(org, "code"))).append("</code></td><td>")
                    .append(esc(text(org, "name"))).append("</td><td><code>")
                    .append(esc(text(org, "parent_code"))).append("</code></td><td>")
                    .append(esc(text(org, "dimension"))).append("</td><td>")
                    .append(esc(text(org, "category_text"))).append("</td><td>")
                    .append(esc(text(org, "status_text"))).append("</td><td>")
                    .append(esc(text(org, "source_version"))).append("</td></tr>");
        }
        html.append("</tbody></table></div>");
        if (pages > 1) {
            String pageUrl = esc(request.getContextPath() + "/admin?orgQuery="
                    + java.net.URLEncoder.encode(search, java.nio.charset.StandardCharsets.UTF_8) + "&orgPage=");
            html.append("<nav class=\"pagination\" aria-label=\"组织分页\">");
            if (page > 1) html.append("<a href=\"").append(pageUrl).append(page - 1).append("\">上一页</a>");
            html.append("<span>第 ").append(page).append(" / ").append(pages).append(" 页</span>");
            if (page < pages) html.append("<a href=\"").append(pageUrl).append(page + 1).append("\">下一页</a>");
            html.append("</nav>");
        }
        html.append("<h2>主数据接收记录</h2><a href=\"").append(esc(request.getContextPath())).append("/api/v1/admin/mdm-receipts\">按批次查询接收与处理结果</a>");
        html.append("</main></body></html>");
        return html.toString();
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private static String stat(long value, String label) {
        return "<div class=\"stat\"><p class=\"n\">" + value + "</p><p class=\"k\">" + label + "</p></div>";
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static String esc(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value);
    }

    @GetMapping("/api/v1/admin/users")
    List<Map<String, Object>> users() {
        return jdbc.queryForList("""
                SELECT id,source_system,person_code,login_name,display_name,category,active,deleted,locked,
                state_version,credential_epoch FROM uc_user ORDER BY id LIMIT 500
                """);
    }

    @PatchMapping("/api/v1/admin/users/{id}/status")
    Object status(@PathVariable String id, @Valid @RequestBody Status request, Principal actor) {
        return identities.setActive(id, request.active(), actor.getName());
    }

    @GetMapping("/api/v1/admin/audit")
    List<Map<String, Object>> audit() { return jdbc.queryForList("SELECT * FROM uc_audit ORDER BY id DESC LIMIT 100"); }

    @GetMapping("/api/v1/admin/authentication-policy")
    Map<String,Object> authenticationPolicy(){return authenticationPolicy.status();}

    @PostMapping("/api/v1/admin/test-directory/users")
    Object person(@Valid @RequestBody VersionedDirectoryService.Person person,Principal actor) {
        return directory.person(person,actor.getName());
    }
    @PostMapping("/api/v1/admin/test-directory/orgs")
    Object org(@Valid @RequestBody VersionedDirectoryService.Organization org,Principal actor) {
        return directory.organization(org,actor.getName());
    }
    @PutMapping("/api/v1/admin/applications/{client}/directory-policy")
    Object policy(@PathVariable String client,@RequestBody DirectoryAccess.Policy policy,Principal actor) {
        return access.update(client,policy.sources(),policy.fields(),actor.getName());
    }

    @PostMapping("/api/v1/admin/migration/portal-bindings")
    Object migrate(@Valid @RequestBody vip.mate.usercenter.identity.PortalBindingMigration.Import request,Principal actor) {
        return migration.apply(request,actor.getName());
    }

    public record Status(@NotNull Boolean active) {}
}
