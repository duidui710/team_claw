package vip.mate.usercenter.organization;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.application.DirectoryAccess;
import vip.mate.usercenter.configuration.SqlDialect;

@Service
public class DirectoryQueryService {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final DirectoryAccess access;
    private final ObjectMapper mapper;
    private final SqlDialect dialect;
    public DirectoryQueryService(JdbcTemplate jdbc, DirectoryAccess access, ObjectMapper mapper, SqlDialect dialect) {
        this.jdbc = jdbc; this.named = new NamedParameterJdbcTemplate(jdbc); this.access = access; this.mapper = mapper;
        this.dialect = dialect;
    }

    public List<Map<String,Object>> users(String client, List<String> ids, int limit, String after) {
        return users(access.policy(client), ids, limit, after);
    }
    private List<Map<String,Object>> users(DirectoryAccess.Policy policy, List<String> ids, int limit, String after) {
        if (policy.sources().isEmpty() || (ids != null && ids.isEmpty())) return List.of();
        var args = new java.util.HashMap<String,Object>(); args.put("sources", policy.sources());
        args.put("limit", limit); args.put("after", after); if (ids != null) args.put("ids", ids);
        String condition = ids == null ? "" : " AND u.id IN (:ids)";
        var rows = named.queryForList("""
                SELECT u.id,u.source_system AS "sourceSystem",u.person_code AS "personCode",u.login_name AS "loginName",
                u.display_name AS "displayName",u.email,u.category,u.active,u.deleted,
                (u.active AND NOT u.deleted AND NOT u.locked) AS effective,
                u.state_version AS "stateVersion",u.credential_epoch AS "credentialEpoch",
                m.company_code AS "companyCode",m.department_code AS "departmentCode",
                ((m.company_code IS NOT NULL AND company.id IS NULL) OR (m.department_code IS NOT NULL AND department.id IS NULL)) AS "organizationPending"
                FROM uc_user u LEFT JOIN uc_user_org m ON m.user_id=u.id
                LEFT JOIN uc_org company ON company.source_system=m.source_system AND company.code=m.company_code
                LEFT JOIN uc_org department ON department.source_system=m.source_system AND department.code=m.department_code
                WHERE u.source_system IN (:sources) AND u.id > :after
                """ + condition + " ORDER BY u.id LIMIT :limit", args);
        return rows.stream().map(row -> {
            Map<String,Object> filtered = new LinkedHashMap<>();
            row.forEach((k,v) -> { if (policy.fields().contains(k)) filtered.put(k, booleanValue(k,v)); });
            return filtered;
        }).toList();
    }
    /** MySQL boolean expressions come back as BIGINT 0/1; normalize to the PostgreSQL contract. */
    private static Object booleanValue(String column, Object value) {
        if (("effective".equals(column) || "organizationPending".equals(column)) && value instanceof Number number) {
            return number.intValue() != 0;
        }
        return value;
    }
    public List<Map<String,Object>> organizations(String client, int limit, String after) {
        return organizations(access.policy(client), limit, after);
    }
    private List<Map<String,Object>> organizations(DirectoryAccess.Policy policy, int limit, String after) {
        if (policy.sources().isEmpty()) return List.of();
        return named.queryForList("""
                SELECT id,source_system AS "sourceSystem",code,name,parent_code AS "parentCode",dimension,org_category AS "orgCategory",active,deleted,source_version AS "version"
                FROM uc_org WHERE source_system IN (:sources) AND id > :after ORDER BY id LIMIT :limit
                """, Map.of("sources",policy.sources(),"limit",limit,"after",after));
    }
    public List<Map<String,Object>> states(String client, List<String> ids) {
        var policy = access.policy(client);
        if (policy.sources().isEmpty() || ids.isEmpty()) return List.of();
        var rows = named.queryForList("""
                SELECT id,(active AND NOT deleted AND NOT locked) AS effective,
                state_version AS "stateVersion",credential_epoch AS "credentialEpoch"
                FROM uc_user WHERE source_system IN (:sources) AND id IN (:ids) ORDER BY id
                """, Map.of("sources",policy.sources(),"ids",ids));
        rows.forEach(row -> row.replaceAll((k,v) -> booleanValue(k,v)));
        return rows;
    }

    @Transactional
    public SnapshotPage createSnapshot(String client, int limit) {
        var policy = access.snapshotPolicy(client);
        // Fixed committed baseline. Writers cannot publish/commit across this boundary.
        Long position = jdbc.queryForObject("SELECT value FROM uc_change_clock WHERE id=1 FOR UPDATE", Long.class);
        var records = new ArrayList<Map<String,Object>>();
        String after = "";
        while (true) {
            var page = users(policy, null, 500, after);
            if (page.isEmpty()) break;
            page.forEach(row -> records.add(Map.of("kind","USER","data",row)));
            after = page.getLast().get("id").toString();
        }
        after = "";
        while (true) {
            var page = organizations(policy, 500, after);
            if (page.isEmpty()) break;
            page.forEach(row -> records.add(Map.of("kind","ORG","data",row)));
            after = page.getLast().get("id").toString();
        }
        String id = UUID.randomUUID().toString();
        try {
            String payload = mapper.writeValueAsString(records);
            // Expiry is computed in Java so both dialects share one code path
            // (PostgreSQL INTERVAL literals are not valid MySQL syntax).
            java.sql.Timestamp expires = java.sql.Timestamp.from(java.time.Instant.now().plus(java.time.Duration.ofMinutes(10)));
            if (dialect.mysql()) jdbc.update("INSERT INTO uc_snapshot(id,client_id,policy_version,baseline_cursor,payload,expires_at) VALUES (?,?,?,?,?,?)",
                    id, client, policy.version(), position, payload, expires);
            else jdbc.update("INSERT INTO uc_snapshot(id,client_id,policy_version,baseline_cursor,payload,expires_at) VALUES (?,?,?,?,?::jsonb,?)",
                    id, client, policy.version(), position, payload, expires);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
        return page(id,records,0,limit,policy.version()+":"+position);
    }

    public SnapshotPage snapshotPage(String client, String id, int offset, int limit) {
        var policy = access.policy(client);
        var snapshots = jdbc.queryForList("SELECT * FROM uc_snapshot WHERE id=? AND client_id=? AND expires_at>CURRENT_TIMESTAMP",id,client);
        if (snapshots.isEmpty()) throw rebase();
        var saved = snapshots.getFirst();
        if (((Number)saved.get("policy_version")).longValue()!=policy.version()) throw rebase();
        try {
            List<Map<String,Object>> records = mapper.readValue(saved.get("payload").toString(),new TypeReference<>(){});
            if (offset<0 || offset>records.size()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid snapshot offset");
            return page(id,records,offset,limit,policy.version()+":"+saved.get("baseline_cursor"));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    public Changes changes(String client, String cursor, int limit) {
        var policy = access.policy(client);
        String[] parts = cursor.split(":",-1);
        long position;
        try {
            if (parts.length!=2 || Long.parseLong(parts[0])!=policy.version()) throw rebase();
            position=Long.parseLong(parts[1]); if (position<0) throw rebase();
        } catch (NumberFormatException e) { throw rebase(); }
        long head = jdbc.queryForObject("SELECT value FROM uc_change_clock WHERE id=1",Long.class);
        if (position>head) throw rebase();
        // "cursor" is a reserved word on MySQL, hence the dialect-qualified column.
        var rows = policy.sources().isEmpty() ? List.<Map<String,Object>>of() : named.queryForList(dialect.mysql() ? """
                SELECT `cursor`,event_id AS "eventId",entity_type AS "entityType",entity_id AS "entityId",
                entity_version AS "entityVersion",change_type AS "changeType" FROM uc_change
                WHERE `cursor`>:position AND `cursor`<=:head AND source_system IN (:sources) ORDER BY `cursor` LIMIT :limit
                """ : """
                SELECT cursor,event_id AS "eventId",entity_type AS "entityType",entity_id AS "entityId",
                entity_version AS "entityVersion",change_type AS "changeType" FROM uc_change
                WHERE cursor>:position AND cursor<=:head AND source_system IN (:sources) ORDER BY cursor LIMIT :limit
                """,Map.of("position",position,"head",head,"sources",policy.sources(),"limit",limit));
        long next = rows.isEmpty() ? head
                : ((Number)rows.getLast().get("cursor")).longValue();
        return new Changes(rows,policy.version()+":"+next);
    }
    private static SnapshotPage page(String id,List<Map<String,Object>> records,int offset,int limit,String cursor) {
        int end=Math.min(records.size(),offset+limit);
        return new SnapshotPage(id,end<records.size()?end:null,cursor,records.subList(offset,end));
    }
    private static ResponseStatusException rebase() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"directory_baseline_required: clear old visibility and rebuild snapshot");
    }
    public record SnapshotPage(String snapshotId,Integer nextOffset,String cursor,List<Map<String,Object>> records) {}
    public record Changes(List<Map<String,Object>> records,String nextCursor) {}
}
