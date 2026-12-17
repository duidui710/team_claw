package vip.mate.mdm;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.auth.service.AuthSessionStore;
import vip.mate.identityclient.mdm.MdmFieldNormalizer;

import java.math.BigDecimal;
import java.util.*;

@Service
public class MdmIngestionService {
    private static final Logger log = LoggerFactory.getLogger(MdmIngestionService.class);
    /** opType 删除码的默认值；正式码值确认后通过 mateclaw.mdm.organization-delete-op-types 覆盖，无需改代码。 */
    private static final String DEFAULT_ORG_DELETE_OP_TYPES = "3,delete,删除";
    enum Kind {
        ORGANIZATION("mate_mdm_organization", "zzjgzsj",
                List.of("name", "management_unit", "org_dimensions", "sys_status", "cn_simple_name",
                        "management_order", "virtual_institution", "company"),
                Set.of("name", "org_dimensions", "sys_status")),
        PERSON("mate_mdm_person", "ryzsj",
                List.of("username", "name", "company", "department", "emp_status", "sys_delete", "emp_no",
                        "email", "emp_category", "last_working_day"),
                Set.of("username", "name", "company", "department", "emp_status", "sys_delete"));
        final String table, entity;
        final List<String> fields;
        final Set<String> required;
        Kind(String table, String entity, List<String> fields, Set<String> required) {
            this.table = table; this.entity = entity; this.fields = fields; this.required = required;
        }
    }
    public record ItemResult(String pkId, String status, String message) {}
    public record BatchResult(String batchId, String overallStatus, List<ItemResult> items) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final AuthSessionStore sessions;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    @Value("${mateclaw.mdm.require-version:false}")
    private boolean requireVersion;
    /** MDM opType 中表达“组织删除/停用”的码值集合（逗号分隔，大小写不敏感）。 */
    @Value("${mateclaw.mdm.organization-delete-op-types:" + DEFAULT_ORG_DELETE_OP_TYPES + "}")
    private String organizationDeleteOpTypes;
    public MdmIngestionService(JdbcTemplate jdbc, PlatformTransactionManager manager, AuthSessionStore sessions) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public BatchResult receive(Kind kind, JsonNode body) {
        String batchId;
        try { batchId = text(body, "batchId", true, 128); }
        catch (IllegalArgumentException e) { throw badRequest(e.getMessage()); }
        JsonNode items = body.get("items");
        if (items == null || !items.isArray() || items.isEmpty() || items.size() > 500) {
            throw badRequest("items must contain 1 to 500 records");
        }
        List<ItemResult> results = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        // Validate correlation IDs before any writes: every result must identify exactly one item.
        for (JsonNode item : items) {
            try {
                String pk = text(item, "pkId", true, 128);
                if (!ids.add(pk)) throw new IllegalArgumentException("Duplicate pkId in batch");
            } catch (IllegalArgumentException e) { throw badRequest(e.getMessage()); }
        }
        for (JsonNode item : items) {
            String pk = item.get("pkId").textValue();
            try {
                String message = transaction.execute(s -> persist(kind, item, batchId, pk));
                results.add(new ItemResult(pk, "1", message));
            } catch (IllegalArgumentException e) {
                results.add(new ItemResult(pk, "0", e.getMessage()));
            } catch (DataAccessException e) {
                // Includes a concurrent first insert. Sender may safely retry the failed item.
                results.add(new ItemResult(pk, "0", "Storage conflict or failure; retry this item"));
            }
        }
        recordBatchLog(kind, batchId, results);
        return new BatchResult(batchId, results.stream().allMatch(r -> "1".equals(r.status())) ? "1" : "0", results);
    }

    private String persist(Kind kind, JsonNode item, String batchId, String pk) {
        JsonNode data = item.get(kind.entity);
        if (data == null || !data.isObject()) throw new IllegalArgumentException("Missing " + kind.entity);
        String code = text(data, "CODE", true, 100);
        JsonNode versionNode = data.get("VERSION");
        boolean hasVersion = versionNode != null && !versionNode.isNull() && !versionNode.asText().isBlank();
        if (!hasVersion && requireVersion) {
            throw new IllegalArgumentException("Missing VERSION");
        }
        String rawVersion = hasVersion ? versionNode.asText() : "0";
        // 统一契约：1–19 位非负整数（与用户中心共用 MdmFieldNormalizer）。
        if (hasVersion) {
            MdmFieldNormalizer.parseVersion(rawVersion);
        }
        BigDecimal version = new BigDecimal(rawVersion);
        Map<String, String> values = new LinkedHashMap<>();
        // Required fields still reject empty/missing; non-contract fields are stored as null
        // instead of rejecting the whole item (lenient: sender may omit optional fields).
        for (String field : kind.fields) {
            values.put(field, text(data, field, kind.required.contains(field), 255));
        }
        String opType = text(item, "opType", false, 64);
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT version_number FROM " + kind.table + " WHERE code = ? FOR UPDATE", code);
        if (!existing.isEmpty() && hasVersion) {
            BigDecimal stored = new BigDecimal(existing.getFirst().values().iterator().next().toString());
            int comparison = version.compareTo(stored);
            if (comparison < 0) return "Ignored older version";
            if (comparison == 0) return "Already processed version";
        }
        List<Object> args = new ArrayList<>(values.values());
        args.add(version);
        args.add(batchId); args.add(pk); args.add(opType);
        String resultMsg;
        if (existing.isEmpty()) {
            args.add(code);
            List<String> columns = new ArrayList<>(kind.fields);
            columns.addAll(List.of("version_number", "last_batch_id", "last_pk_id", "last_op_type", "code"));
            jdbc.update("INSERT INTO " + kind.table + " (" + String.join(",", columns) + ") VALUES ("
                    + String.join(",", Collections.nCopies(columns.size(), "?")) + ")", args.toArray());
            resultMsg = "Created";
        } else {
            List<String> assignments = new ArrayList<>();
            for (String field : kind.fields) assignments.add(field + " = ?");
            assignments.addAll(List.of("version_number = ?", "last_batch_id = ?", "last_pk_id = ?", "last_op_type = ?",
                    "received_at = CURRENT_TIMESTAMP"));
            args.add(code);
            jdbc.update("UPDATE " + kind.table + " SET " + String.join(",", assignments) + " WHERE code = ?", args.toArray());
            resultMsg = "Updated";
        }
        // Business linkage: sync MDM snapshot into portal's own user/workspace tables.
        if (kind == Kind.ORGANIZATION) {
            boolean opDeletes = isOrganizationDeleteOperation(opType);
            syncWorkspace(data, code, !opDeletes);
        } else {
            syncUser(data, code);
        }
        return resultMsg;
    }

    /** opType 是否表达组织删除/停用（码值可配置，默认 3/delete/删除）。 */
    private boolean isOrganizationDeleteOperation(String opType) {
        if (opType == null || opType.isBlank()) return false;
        String normalized = opType.trim().toLowerCase(Locale.ROOT);
        String raw = organizationDeleteOpTypes == null || organizationDeleteOpTypes.isBlank()
                ? DEFAULT_ORG_DELETE_OP_TYPES : organizationDeleteOpTypes;
        for (String candidate : raw.split(",")) {
            if (normalized.equals(candidate.trim().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /**
     * Organization → workspace linkage.
     * Each MDM organization maps to one portal workspace, identified by org_code.
     * An inactive sys_status archives the workspace (sets deleted=1); an opType marked
     * as organization-delete archives it as well regardless of sys_status.
     */
    private void syncWorkspace(JsonNode data, String code, boolean notDeletedByOpType) {
        String name = text(data, "name", true, 255);
        String sysStatus = text(data, "sys_status", true, 255);
        boolean active = notDeletedByOpType && MdmFieldNormalizer.orgActive(sysStatus);

        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, deleted FROM mate_workspace WHERE org_code = ? ORDER BY deleted LIMIT 1", code);

        if (existing.isEmpty()) {
            if (!active) return; // don't create a workspace for an already-disabled org
            long id = IdWorker.getId();
            String slug = "org-" + code;
            jdbc.update("INSERT INTO mate_workspace (id, name, slug, org_code, owner_id, create_time, update_time, deleted) "
                    + "VALUES (?, ?, ?, ?, NULL, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                    id, name, slug, code);
            // Backfill: persons may have arrived before their organization.
            backfillMembers(id, code);
        } else {
            long wsId = ((Number) existing.get(0).get("id")).longValue();
            if (active) {
                jdbc.update("UPDATE mate_workspace SET name = ?, deleted = 0, update_time = CURRENT_TIMESTAMP "
                        + "WHERE id = ?", name, wsId);
                backfillMembers(wsId, code);
            } else {
                jdbc.update("UPDATE mate_workspace SET deleted = 1, update_time = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND deleted = 0", wsId);
            }
        }
    }

    /** Add every active user whose org_code matches this organization as a workspace member. */
    private void backfillMembers(long workspaceId, String orgCode) {
        List<Map<String, Object>> users = jdbc.queryForList(
                "SELECT id FROM mate_user WHERE org_code = ? AND deleted = 0 AND enabled = true", orgCode);
        for (Map<String, Object> u : users) {
            ensureMember(workspaceId, ((Number) u.get("id")).longValue(), "member");
        }
    }

    /**
     * Person → user account linkage.
     * Each MDM person maps to one portal user, identified by MDM CODE.
     * sys_delete=是 sets deleted=1 and enabled=false (account disappears from the active
     * directory and can no longer log in); a later push with sys_delete=否 restores it.
     * emp_status outside the confirmed active OA codes disables the account as well.
     * New local accounts use the business-required username + "@123" password.
     * The server restricts their session until the password is replaced.
     */
    private void syncUser(JsonNode data, String code) {
        String username = text(data, "username", true, 64);
        String name = text(data, "name", true, 255);
        String email = text(data, "email", false, 255);
        String company = text(data, "company", true, 255); // org CODE the person belongs to
        String sysDelete = text(data, "sys_delete", true, 255);
        String empStatus = text(data, "emp_status", true, 255);
        boolean deleted = MdmFieldNormalizer.personDeleted(sysDelete);
        boolean enabled = !deleted && MdmFieldNormalizer.personEmployed(empStatus);

        // Query without the deleted filter: a previously deleted person must be found again
        // on re-push (restore) instead of colliding with a fresh INSERT on username.
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, username, enabled FROM mate_user WHERE mdm_person_code = ? FOR UPDATE", code);

        long userId;
        if (existing.isEmpty()) {
            rejectUsernameConflict(username, null);
            userId = IdWorker.getId();
            String encodedPassword = passwordEncoder.encode(username + "@123");
            jdbc.update("INSERT INTO mate_user (id, username, password, nickname, email, role, org_code, "
                            + "mdm_person_code, must_change_password, enabled, create_time, update_time, deleted) "
                            + "VALUES (?, ?, ?, ?, ?, 'user', ?, ?, true, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)",
                    userId, username, encodedPassword, name, email, company, code, enabled, deleted ? 1 : 0);
        } else {
            userId = ((Number) existing.get(0).get("id")).longValue();
            if (!username.equals(existing.get(0).get("username"))) {
                throw new IllegalArgumentException("Login name change requires administrator handling; existing account was not renamed");
            }
            rejectUsernameConflict(username, userId);
            // Directory updates never write credentials or rename an established login.
            jdbc.update("UPDATE mate_user SET nickname = ?, email = ?, org_code = ?, deleted = ?, "
                            + "update_time = CURRENT_TIMESTAMP WHERE id = ?",
                    name, email, company, deleted ? 1 : 0, userId);
            Object oldEnabled = existing.get(0).get("enabled");
            boolean wasEnabled = oldEnabled instanceof Boolean b ? b
                    : oldEnabled instanceof Number n && n.intValue() != 0;
            if (wasEnabled != enabled) {
                jdbc.update("UPDATE mate_user SET enabled = ?, token_version = token_version + 1, "
                                + "update_time = CURRENT_TIMESTAMP WHERE id = ?", enabled, userId);
                sessions.revokeAll(userId);
            }
        }
        // Auto-group: join the workspace of their company; revoke prior org memberships on transfer/leave.
        reconcileOrgMembership(userId, company, enabled);
    }

    private void rejectUsernameConflict(String username, Long currentUserId) {
        String sql = "SELECT COUNT(*) FROM mate_user WHERE username = ? AND deleted = 0"
                + (currentUserId == null ? "" : " AND id <> ?");
        Integer count = currentUserId == null
                ? jdbc.queryForObject(sql, Integer.class, username)
                : jdbc.queryForObject(sql, Integer.class, username, currentUserId);
        if (count != null && count > 0) {
            throw new IllegalArgumentException("Duplicate username: " + username);
        }
    }

    /**
     * Person → org workspace membership. Joins the workspace matching the company CODE,
     * and soft-deletes any prior org-linked membership (transfer or leave). Only
     * org_code-linked workspaces are touched; Default/manual memberships are never affected.
     */
    private void reconcileOrgMembership(long userId, String company, boolean enabled) {
        List<Map<String, Object>> links = jdbc.queryForList(
                "SELECT m.id AS mid, w.org_code AS org_code FROM mate_workspace_member m "
                + "JOIN mate_workspace w ON w.id = m.workspace_id "
                + "WHERE m.user_id = ? AND m.deleted = 0 AND w.org_code IS NOT NULL", userId);
        for (Map<String, Object> row : links) {
            long memberId = ((Number) row.get("mid")).longValue();
            String orgCode = String.valueOf(row.get("org_code"));
            if (!enabled || !orgCode.equals(company)) {
                jdbc.update("UPDATE mate_workspace_member SET deleted = 1, update_time = CURRENT_TIMESTAMP WHERE id = ?",
                        memberId);
            }
        }
        if (!enabled) return;
        List<Map<String, Object>> ws = jdbc.queryForList(
                "SELECT id FROM mate_workspace WHERE org_code = ? AND deleted = 0", company);
        if (!ws.isEmpty()) {
            ensureMember(((Number) ws.get(0).get("id")).longValue(), userId, "member");
        }
        // If the workspace is missing (org not pushed yet), backfillMembers() adds them when it arrives.
    }

    /** Idempotently create or restore a workspace membership (role preserved when already active). */
    private void ensureMember(long workspaceId, long userId, String role) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, deleted FROM mate_workspace_member WHERE workspace_id = ? AND user_id = ?",
                workspaceId, userId);
        if (rows.isEmpty()) {
            jdbc.update("INSERT INTO mate_workspace_member (id, workspace_id, user_id, role, create_time, update_time, deleted) "
                    + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                    IdWorker.getId(), workspaceId, userId, role);
        } else {
            long memberId = ((Number) rows.get(0).get("id")).longValue();
            boolean isDeleted = ((Number) rows.get(0).get("deleted")).intValue() != 0;
            if (isDeleted) {
                jdbc.update("UPDATE mate_workspace_member SET deleted = 0, role = ?, update_time = CURRENT_TIMESTAMP WHERE id = ?",
                        role, memberId);
            }
        }
    }

    /** 每批接收完成后落一条批次统计；失败仅告警，不影响接收结果。 */
    private void recordBatchLog(Kind kind, String batchId, List<ItemResult> results) {
        try {
            int success = (int) results.stream().filter(r -> "1".equals(r.status())).count();
            jdbc.update("INSERT INTO mate_mdm_batch_log (id, batch_id, entity_kind, total_count, success_count, failure_count, received_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                    IdWorker.getId(), batchId, kind.name(), results.size(), success, results.size() - success);
        } catch (DataAccessException e) {
            log.warn("Failed to record MDM batch log for batch {}", batchId, e);
        }
    }

    private static String text(JsonNode node, String field, boolean required, int max) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            if (required) throw new IllegalArgumentException("Missing " + field);
            return null;
        }
        if (!value.isTextual() || value.textValue().length() > max || (required && value.textValue().isBlank())) {
            throw new IllegalArgumentException("Invalid text field: " + field);
        }
        return value.textValue();
    }
    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
