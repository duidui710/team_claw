package vip.mate.auth.center;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import vip.mate.common.result.R;
import vip.mate.identityclient.IdentityClient;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

@RestController
@RequestMapping("/api/v1/identity/mdm")
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalMdmController {
    private final IdentityClient audit;
    private final JdbcTemplate jdbc;

    public PortalMdmController(PortalIdentityProperties props, JdbcTemplate jdbc,
                               @Value("${PORTAL_MDM_AUDIT_SECRET:}") String secret) {
        this.jdbc = jdbc;
        audit = secret.length()<32 || secret.length()>72 ? null :
                new IdentityClient(URI.create(props.issuer()),"portal-mdm-audit",secret);
    }

    @GetMapping("/{resource:summary|organizations|persons|receipts}") @RequireGlobalAdmin
    public R<?> page(@PathVariable String resource,@RequestParam Map<String,String> params) {
        JsonNode result = read(resource,params);
        if (resource.equals("persons") || resource.equals("organizations")) enrich(result.path("rows"),resource.equals("persons"));
        return R.ok(result);
    }

    @GetMapping("/receipts/{id}") @RequireGlobalAdmin
    public R<?> receipt(@PathVariable UUID id) {
        return R.ok(read("receipts/"+id,Map.of()));
    }

    @GetMapping("/gaps") @RequireGlobalAdmin
    public R<?> gaps(@RequestParam(defaultValue="1") int page,@RequestParam String issue) {
        if (page<1 || page>1000000) throw new IllegalArgumentException();
        String from = " FROM mate_center_identity i LEFT JOIN mate_user u ON u.id=i.user_id "
                + "LEFT JOIN mate_center_directory d ON d.kind='USER' AND d.id=i.center_user_id WHERE "
                + switch (issue) {
                    case "directory" -> "d.id IS NULL";
                    case "admission" -> "i.admitted=false OR i.initialized=false OR u.id IS NULL OR u.deleted=1 OR u.enabled=false";
                    default -> throw new IllegalArgumentException();
                };
        var total=jdbc.queryForObject("SELECT count(*)"+from,Long.class);
        var rows=jdbc.queryForList("SELECT i.center_user_id,i.admitted,i.initialized,u.nickname,u.username,"
                +"u.enabled,u.deleted,d.id AS directory_id"+from+" ORDER BY i.center_user_id LIMIT 20 OFFSET ?",(page-1)*20);
        return R.ok(Map.of("rows",rows,"page",page,"size",20,"total",total));
    }

    private JsonNode read(String path,Map<String,String> params) {
        if (audit == null) throw new IdentityClient.Unavailable("audit_disabled");
        JsonNode value = audit.mdmAudit(path,params);
        if (value == null || !value.isObject() || (!path.equals("summary") && !value.path("rows").isArray()))
            throw new IdentityClient.Unavailable("audit_invalid");
        return value;
    }

    // Two bounded queries per page. A missing cache row is independent of portal admission.
    void enrich(JsonNode rows,boolean persons) {
        if (rows.isEmpty()) return;
        var byId = new HashMap<String,ObjectNode>();
        var byCode = new HashMap<String,ObjectNode>();
        for (var node : rows) {
            var row = (ObjectNode) node;
            byId.put(row.path("id").asText(),row);
            if (!persons) byCode.put(row.path("code").asText(),row);
            row.put("cached",false);
        }
        var ids = String.join(",",Collections.nCopies(byId.size(),"?"));
        jdbc.query("SELECT id,version FROM mate_center_directory WHERE kind='"+(persons?"USER":"ORG")+"' AND id IN ("+ids+")",
                rs -> {
                    var row = byId.get(rs.getString("id"));
                    if (row!=null) row.put("cached",true).put("cached_version",rs.getString("version"));
                }, byId.keySet().toArray());
        if (persons) {
            jdbc.query("""
                    SELECT i.center_user_id,i.user_id,i.admitted,i.initialized,u.username,u.role,u.enabled,u.deleted
                    FROM mate_center_identity i LEFT JOIN mate_user u ON u.id=i.user_id
                    WHERE i.center_user_id IN (
                    """+ids+")",rs -> {
                var row = byId.get(rs.getString(1));
                if (row==null) return;
                row.put("user_id",rs.getString(2)).put("admitted",rs.getBoolean(3)).put("initialized",rs.getBoolean(4))
                        .put("username",rs.getString(5)).put("role",rs.getString(6))
                        .put("portal_enabled",rs.getBoolean(7) && !rs.getBoolean(8));
            },byId.keySet().toArray());
        } else {
            var codes = String.join(",",Collections.nCopies(byCode.size(),"?"));
            jdbc.query("SELECT org_code,name,id,deleted FROM mate_workspace WHERE org_code IN ("+codes+") ORDER BY deleted,id",
                    rs -> {
                        var row = byCode.get(rs.getString(1));
                        if (row!=null && !row.has("workspace"))
                            row.put("workspace",rs.getString(2)).put("workspace_id",rs.getString(3)).put("workspace_deleted",rs.getBoolean(4));
                    },byCode.keySet().toArray());
        }
    }

    @ExceptionHandler({IdentityClient.Unavailable.class,IllegalArgumentException.class})
    public ResponseEntity<?> unavailable(RuntimeException error) {
        int status = 503;
        String message = switch (String.valueOf(error.getMessage())) {
            case "audit_disabled" -> "尚未开通主数据只读查询，请检查门户只读配置";
            case "identity_http_401","identity_http_403","identity_service_authentication_failed" -> "用户中心只读授权未生效，请核对服务凭证和授权范围";
            case "identity_http_404" -> "用户中心查询接口或回执不存在，请核对版本和请求编号";
            default -> "用户中心查询暂时不可用，请稍后重试";
        };
        if (error instanceof IllegalArgumentException || "identity_http_400".equals(error.getMessage())) {
            status = 400;
            message = "查询条件无效，请检查输入";
        }
        return ResponseEntity.status(status).body(R.fail(status,message));
    }
}
