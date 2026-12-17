package vip.mate.auth.center;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/** Projects the center directory into the portal's existing business tables. */
@Service
@ConditionalOnProperty(name = "mateclaw.identity.mode", havingValue = "user-center")
public class PortalDirectoryProjector {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    public PortalDirectoryProjector(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    /** Rebuild is idempotent and deliberately orders organizations before people. */
    public void projectAll() {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT kind,payload FROM mate_center_directory ORDER BY CASE WHEN kind='ORG' THEN 0 ELSE 1 END,id");
        var accountCounts = new java.util.HashMap<String, Integer>();
        for (var row : rows) {
            if (!"USER".equals(row.get("kind"))) continue;
            try {
                JsonNode data = json.readTree(row.get("payload").toString());
                String login = text(data, "loginName");
                if ("mdm:ciic".equals(text(data, "sourceSystem")) && login != null)
                    accountCounts.merge(login.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Invalid cached directory payload", e); }
        }
        for (var row : rows) {
            try {
                JsonNode data = json.readTree(row.get("payload").toString());
                if ("ORG".equals(row.get("kind"))) organization(data);
                else if ("USER".equals(row.get("kind"))) person(data, accountCounts);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Invalid cached directory payload", e); }
        }
    }

    private void organization(JsonNode data) {
        if (!"mdm:ciic".equals(text(data,"sourceSystem"))) return;
        String code=text(data,"code"), name=text(data,"name");
        if (code==null || name==null) return;
        boolean active=data.path("active").asBoolean(false) && !data.path("deleted").asBoolean(false);
        var existing=jdbc.queryForList("SELECT id,deleted FROM mate_workspace WHERE org_code=? ORDER BY deleted,id",code);
        if(existing.isEmpty()) {
            if(!active)return;
            jdbc.update("INSERT INTO mate_workspace(id,name,slug,org_code,org_category,owner_id,create_time,update_time,deleted) VALUES (?,?,?,?,?,NULL,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,0)",
                    IdWorker.getId(),name,"org-"+code,code,text(data,"orgCategory"));
        } else {
            long id=((Number)existing.getFirst().get("id")).longValue();
            jdbc.update("UPDATE mate_workspace SET name=?,deleted=?,org_category=COALESCE(?,org_category),update_time=CURRENT_TIMESTAMP WHERE id=?",
                    name,active?0:1,text(data,"orgCategory"),id);
        }
        if(active) backfill(code);
    }

    private void person(JsonNode data, Map<String, Integer> accountCounts) {
        if (!"mdm:ciic".equals(text(data,"sourceSystem"))) return;
        String centerId=text(data,"id"), username=text(data,"loginName"), name=text(data,"displayName"), company=text(data,"companyCode");
        if(centerId==null) return;
        UUID.fromString(centerId);
        boolean enabled=data.path("effective").asBoolean(data.path("active").asBoolean(false)) && !data.path("deleted").asBoolean(false);
        var mappings=jdbc.queryForList("SELECT user_id,admitted FROM mate_center_identity WHERE center_user_id=? FOR UPDATE",centerId);
        // An explicit denial survives both the next event and a full directory rebuild.
        if (!mappings.isEmpty() && mappings.getFirst().get("user_id")==null
                && !Boolean.TRUE.equals(mappings.getFirst().get("admitted"))) return;
        Long userId=mappings.isEmpty() || mappings.getFirst().get("user_id")==null ? null : ((Number)mappings.getFirst().get("user_id")).longValue();
        if (username == null || name == null) {
            if (userId != null && !enabled) {
                jdbc.update("UPDATE mate_user SET enabled=false,update_time=CURRENT_TIMESTAMP WHERE id=?",userId);
                membership(userId,null,false);
            }
            return;
        }
        if(userId==null) {
            // A historical username can be adopted only when it identifies one directory person
            // and is still unbound. Reused names get a distinct internal portal account.
            var users = accountCounts.getOrDefault(username.toLowerCase(java.util.Locale.ROOT),0) == 1
                    ? jdbc.queryForList("SELECT u.id FROM mate_user u WHERE u.username=? AND u.deleted=0 AND NOT EXISTS (SELECT 1 FROM mate_center_identity i WHERE i.user_id=u.id)",username)
                    : List.<Map<String,Object>>of();
            if(!users.isEmpty()) userId=((Number)users.getFirst().get("id")).longValue();
            else if(enabled) {
                userId=IdWorker.getId();
                String portalUsername = "center_" + centerId.replace("-","");
                jdbc.update("INSERT INTO mate_user(id,username,password,nickname,email,role,org_code,enabled,create_time,update_time,deleted) VALUES (?,?,?,?,?,'user',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,0)",
                        userId,portalUsername,passwords.encode(UUID.randomUUID().toString()),name,text(data,"email"),company,true);
            }
            if(userId!=null) bind(centerId,userId);
        }
        if(userId==null)return;
        jdbc.update("UPDATE mate_user SET nickname=?,email=?,org_code=?,enabled=?,update_time=CURRENT_TIMESTAMP WHERE id=? AND deleted=0",
                name,text(data,"email"),company,enabled,userId);
        membership(userId,company,enabled);
    }

    private void bind(String centerId,long userId) {
        var already=jdbc.queryForList("SELECT center_user_id FROM mate_center_identity WHERE user_id=?",String.class,userId);
        if(!already.isEmpty() && !already.getFirst().equals(centerId)) throw new IllegalStateException("Portal user is already bound to another center identity");
        int updated=jdbc.update("UPDATE mate_center_identity SET user_id=?,initialized=true WHERE center_user_id=? AND admitted=true",userId,centerId);
        if(updated==0)jdbc.update("INSERT INTO mate_center_identity(center_user_id,user_id,admitted,initialized) VALUES (?,?,true,true)",centerId,userId);
    }

    private void membership(long userId,String company,boolean enabled) {
        var links=jdbc.queryForList("SELECT m.id,w.org_code FROM mate_workspace_member m JOIN mate_workspace w ON w.id=m.workspace_id WHERE m.user_id=? AND m.deleted=0 AND w.org_code IS NOT NULL",userId);
        for(var link:links)if(!enabled || company==null || !company.equals(link.get("org_code")))
            jdbc.update("UPDATE mate_workspace_member SET deleted=1,update_time=CURRENT_TIMESTAMP WHERE id=?",link.get("id"));
        if(!enabled || company==null)return;
        var workspaces=jdbc.queryForList("SELECT id FROM mate_workspace WHERE org_code=? AND deleted=0",Long.class,company);
        if(!workspaces.isEmpty()) ensureMember(workspaces.getFirst(),userId);
    }

    private void backfill(String company) {
        var workspaces=jdbc.queryForList("SELECT id FROM mate_workspace WHERE org_code=? AND deleted=0",Long.class,company);
        if(workspaces.isEmpty())return;
        for(Long user:jdbc.queryForList("SELECT id FROM mate_user WHERE org_code=? AND enabled=true AND deleted=0",Long.class,company))ensureMember(workspaces.getFirst(),user);
    }

    private void ensureMember(long workspace,long user) {
        var rows=jdbc.queryForList("SELECT id,deleted FROM mate_workspace_member WHERE workspace_id=? AND user_id=?",workspace,user);
        if(rows.isEmpty())jdbc.update("INSERT INTO mate_workspace_member(id,workspace_id,user_id,role,create_time,update_time,deleted) VALUES (?,?,?,'member',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,0)",IdWorker.getId(),workspace,user);
        else if(((Number)rows.getFirst().get("deleted")).intValue()!=0)jdbc.update("UPDATE mate_workspace_member SET deleted=0,role='member',update_time=CURRENT_TIMESTAMP WHERE id=?",rows.getFirst().get("id"));
    }
    private static String text(JsonNode node,String field){return node.path(field).isTextual()&&!node.path(field).asText().isBlank()?node.path(field).asText():null;}
}
