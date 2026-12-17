package vip.mate.mdm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MdmIngestionServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private JdbcTemplate jdbc;
    private MdmIngestionService service;
    @BeforeEach void setup() {
        // R keeps the application's I18nService in a static holder. Full-suite
        // Spring tests may leave a closed test-context service there, while
        // this focused JDBC test deliberately has no Spring application context.
        vip.mate.common.result.R.setI18n(null);
        var ds = new DriverManagerDataSource("jdbc:h2:mem:mdm_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var populator = new ResourceDatabasePopulator();
        // MDM snapshot tables
        populator.addScript(new ClassPathResource("db/migration/h2/V179__mdm_source_snapshots.sql"));
        // MDM batch receive log
        populator.addScript(new ClassPathResource("db/migration/h2/V188__mdm_batch_log.sql"));
        // Portal tables needed for business linkage (org_code columns included inline)
        populator.addScript(new org.springframework.core.io.ByteArrayResource("""
            CREATE TABLE mate_user (
                id BIGINT NOT NULL PRIMARY KEY,
                username VARCHAR(64) NOT NULL UNIQUE,
                password VARCHAR(200) NOT NULL,
                nickname VARCHAR(64),
                avatar VARCHAR(256),
                email VARCHAR(128),
                role VARCHAR(32) NOT NULL DEFAULT 'user',
                org_code VARCHAR(100),
                mdm_person_code VARCHAR(128) UNIQUE,
                must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
                token_version BIGINT NOT NULL DEFAULT 0,
                enabled BOOLEAN NOT NULL DEFAULT TRUE,
                create_time TIMESTAMP NOT NULL,
                update_time TIMESTAMP NOT NULL,
                deleted INT NOT NULL DEFAULT 0
            );
            CREATE TABLE mate_workspace (
                id BIGINT NOT NULL PRIMARY KEY,
                name VARCHAR(128) NOT NULL,
                slug VARCHAR(64) NOT NULL,
                description VARCHAR(256),
                owner_id BIGINT,
                org_code VARCHAR(100),
                settings_json TEXT,
                base_path VARCHAR(512),
                create_time TIMESTAMP NOT NULL,
                update_time TIMESTAMP NOT NULL,
                deleted INT NOT NULL DEFAULT 0
            );
            CREATE TABLE mate_workspace_member (
                id BIGINT NOT NULL PRIMARY KEY,
                workspace_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                role VARCHAR(32) NOT NULL,
                create_time TIMESTAMP NOT NULL,
                update_time TIMESTAMP NOT NULL,
                deleted INT NOT NULL DEFAULT 0,
                UNIQUE(workspace_id, user_id)
            );
            """.getBytes()));
        populator.execute(ds);
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE mate_auth_session(id VARCHAR(36) PRIMARY KEY,user_id BIGINT,expires_at BIGINT,revoked BOOLEAN)");
        service = new MdmIngestionService(jdbc, new DataSourceTransactionManager(ds), new vip.mate.auth.service.AuthSessionStore(jdbc));
    }
    private ObjectNode batch(String batch, String pk, int version, String name) {
        ObjectNode root = mapper.createObjectNode();
        root.put("batchId", batch);
        ObjectNode item = root.putArray("items").addObject();
        item.put("pkId", pk).put("opType", "unconfirmed-value");
        ObjectNode p = item.putObject("ryzsj");
        p.put("CODE", "000001").put("VERSION", version).put("username", "iam.zhang")
                .put("name", name).put("company", "000100").put("department", "000101")
                .put("emp_status", "0145100301").put("sys_delete", "00900");
        for (String f : new String[]{"emp_no", "email", "emp_category", "last_working_day"}) p.putNull(f);
        return root;
    }
    @Test void retryWithDifferentCorrelationIdsAndOlderVersionCannotOverwrite() {
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON, batch("a", "1", 2, "new")).overallStatus());
        assertEquals("Already processed version", service.receive(MdmIngestionService.Kind.PERSON,
                batch("b", "2", 2, "new")).items().getFirst().message());
        service.receive(MdmIngestionService.Kind.PERSON, batch("c", "3", 1, "old"));
        assertEquals("new", jdbc.queryForObject("SELECT name FROM mate_mdm_person WHERE code='000001'", String.class));
        assertEquals("00900", jdbc.queryForObject("SELECT sys_delete FROM mate_mdm_person", String.class));
        service.receive(MdmIngestionService.Kind.PERSON, batch("d", "4", 3, "latest"));
        assertEquals("latest", jdbc.queryForObject("SELECT name FROM mate_mdm_person", String.class));
    }
    @Test void oneInvalidRecordDoesNotRollbackSuccessfulRecords() {
        ObjectNode b = batch("a", "1", 1, "ok");
        ObjectNode bad = batch("a", "2", 1, "bad");
        // Remove required field "name" to make the second record invalid.
        ((ObjectNode) bad.at("/items/0/ryzsj")).remove("name");
        ((com.fasterxml.jackson.databind.node.ArrayNode)b.get("items")).add(bad.at("/items/0"));
        var result = service.receive(MdmIngestionService.Kind.PERSON, b);
        assertEquals("0", result.overallStatus());
        assertEquals("1", result.items().get(0).status());
        assertEquals("0", result.items().get(1).status());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person", Integer.class));
    }
    @Test void duplicateCorrelationIdsRejectedBeforeWrites() {
        ObjectNode b = batch("a", "1", 1, "ok");
        ((com.fasterxml.jackson.databind.node.ArrayNode)b.get("items")).add(b.at("/items/0").deepCopy());
        assertThrows(ResponseStatusException.class, () -> service.receive(MdmIngestionService.Kind.PERSON, b));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person", Integer.class));
    }
    @Test void acceptsOrganizationBeforeItsParentAndIgnoresUnknownFields() throws Exception {
        var b = mapper.readTree("""
            {"batchId":"a","items":[{"pkId":"1","zzjgzsj":{
              "CODE":"000101","VERSION":1,"name":"部门","management_unit":"000100",
              "org_dimensions":"管理","sys_status":"QYZT-QY","cn_simple_name":null,
              "management_order":"1","virtual_institution":null,"company":"000100","unknown":"ignored"
            }}]}
            """);
        assertEquals("1", service.receive(MdmIngestionService.Kind.ORGANIZATION, b).overallStatus());
        assertEquals("000100", jdbc.queryForObject("SELECT management_unit FROM mate_mdm_organization", String.class));
    }
    @Test void missingOptionalSnapshotFieldIsAcceptedAndCleared() {
        service.receive(MdmIngestionService.Kind.PERSON, batch("a", "1", 1, "existing"));
        ObjectNode b = batch("b", "2", 2, "changed");
        ((ObjectNode)b.at("/items/0/ryzsj")).remove("email");
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON, b).overallStatus());
        assertEquals("changed", jdbc.queryForObject("SELECT name FROM mate_mdm_person", String.class));
        assertNull(jdbc.queryForObject("SELECT email FROM mate_mdm_person", String.class));
    }
    @Test void missingVersionIsAcceptedInCompatibilityMode() {
        ObjectNode b = batch("a", "1", 1, "person");
        ((ObjectNode)b.at("/items/0/ryzsj")).remove("VERSION");
        var result = service.receive(MdmIngestionService.Kind.PERSON, b);
        assertEquals("1", result.overallStatus());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class));
    }
    @Test void newPersonUsesCodeIdentityAndUsernameBasedInitialPassword() {
        service.receive(MdmIngestionService.Kind.PERSON, batch("a", "1", 1, "person"));
        var user = jdbc.queryForMap("SELECT username, password, mdm_person_code, must_change_password FROM mate_user");
        assertEquals("iam.zhang", user.get("username"));
        assertEquals("000001", user.get("mdm_person_code"));
        assertEquals(Boolean.TRUE, user.get("must_change_password"));
        assertTrue(new BCryptPasswordEncoder().matches("iam.zhang@123", String.valueOf(user.get("password"))));

        ObjectNode renamed = batch("b", "2", 2, "person");
        ((ObjectNode) renamed.at("/items/0/ryzsj")).put("username", "iam.renamed");
        var renameResult = service.receive(MdmIngestionService.Kind.PERSON, renamed);
        assertEquals("0", renameResult.overallStatus());
        var updated = jdbc.queryForMap("SELECT username, password FROM mate_user WHERE mdm_person_code='000001'");
        assertEquals("iam.zhang", updated.get("username"));
        assertTrue(new BCryptPasswordEncoder().matches("iam.zhang@123", String.valueOf(updated.get("password"))));
        assertEquals("iam.zhang", jdbc.queryForObject("SELECT username FROM mate_mdm_person WHERE code='000001'", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class));
    }
    @Test void duplicateUsernameForDifferentCodesFailsInsteadOfRenamingOrMerging() {
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON,
                batch("a", "1", 1, "first")).overallStatus());
        ObjectNode duplicate = batch("b", "2", 1, "second");
        ((ObjectNode) duplicate.at("/items/0/ryzsj")).put("CODE", "000002");
        var result = service.receive(MdmIngestionService.Kind.PERSON, duplicate);
        assertEquals("0", result.overallStatus());
        assertEquals("0", result.items().getFirst().status());
        assertEquals("Duplicate username: iam.zhang", result.items().getFirst().message());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person", Integer.class));
    }
    @Test void missingVersionIsRejectedInStrictModeWithoutWriting() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "requireVersion", true);
        ObjectNode b = batch("a", "1", 1, "person");
        ((ObjectNode)b.at("/items/0/ryzsj")).remove("VERSION");
        var result = service.receive(MdmIngestionService.Kind.PERSON, b);
        assertEquals("0", result.overallStatus());
        assertEquals("Missing VERSION", result.items().getFirst().message());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class));
    }
    @Test void personIsBackfilledWhenOrganizationArrivesAndTransferMovesMembership() throws Exception {
        ObjectNode person = batch("person-a", "p-1", 1, "person");
        ((ObjectNode) person.at("/items/0/ryzsj")).put("company", "ORG-A");
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON, person).overallStatus());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace_member WHERE deleted=0", Integer.class));

        service.receive(MdmIngestionService.Kind.ORGANIZATION, organization("org-a", "o-1", "ORG-A", "Organization A"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace_member WHERE deleted=0", Integer.class));

        service.receive(MdmIngestionService.Kind.ORGANIZATION, organization("org-b", "o-2", "ORG-B", "Organization B"));
        ObjectNode transfer = batch("person-b", "p-2", 2, "person");
        ((ObjectNode) transfer.at("/items/0/ryzsj")).put("company", "ORG-B");
        service.receive(MdmIngestionService.Kind.PERSON, transfer);

        assertEquals("ORG-B", jdbc.queryForObject("SELECT org_code FROM mate_user WHERE username='iam.zhang'", String.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM mate_workspace_member m JOIN mate_workspace w ON w.id=m.workspace_id
                WHERE w.org_code='ORG-A' AND m.deleted=1
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM mate_workspace_member m JOIN mate_workspace w ON w.id=m.workspace_id
                WHERE w.org_code='ORG-B' AND m.deleted=0
                """, Integer.class));
    }
    private com.fasterxml.jackson.databind.JsonNode organization(String batch, String pk, String code, String name) throws Exception {
        return organization(batch, pk, code, name, 1, "QYZT-QY");
    }
    private com.fasterxml.jackson.databind.JsonNode organization(String batch, String pk, String code, String name,
                                                                  int version, String status) throws Exception {
        return mapper.readTree("""
                {"batchId":"%s","items":[{"pkId":"%s","zzjgzsj":{
                  "CODE":"%s","VERSION":%d,"name":"%s","management_unit":null,
                  "org_dimensions":"1","sys_status":"%s","cn_simple_name":null,
                  "management_order":null,"virtual_institution":null,"company":null
                }}]}
                """.formatted(batch, pk, code, version, name, status));
    }
    @Test void confirmedStatusCodesDisableAndReactivateTheSameAccountAndWorkspace() throws Exception {
        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-1", "o-1", "000100", "公司", 1, "QYZT-QY"));
        service.receive(MdmIngestionService.Kind.PERSON, batch("person-1", "p-1", 1, "人员"));
        long workspaceId = jdbc.queryForObject(
                "SELECT id FROM mate_workspace WHERE org_code='000100'", Long.class);
        assertTrue(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE username='iam.zhang'", Boolean.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace_member WHERE deleted=0", Integer.class));

        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-2", "o-2", "000100", "公司", 2, "QYZT-TY"));
        ObjectNode deleted = batch("person-2", "p-2", 2, "人员");
        ((ObjectNode) deleted.at("/items/0/ryzsj")).put("sys_delete", "00901");
        service.receive(MdmIngestionService.Kind.PERSON, deleted);
        assertEquals(1, jdbc.queryForObject("SELECT deleted FROM mate_workspace WHERE id=?", Integer.class, workspaceId));
        assertFalse(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE username='iam.zhang'", Boolean.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace_member WHERE deleted=0", Integer.class));

        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-3", "o-3", "000100", "公司恢复", 3, "QYZT-QY"));
        ObjectNode restored = batch("person-3", "p-3", 3, "人员");
        service.receive(MdmIngestionService.Kind.PERSON, restored);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace WHERE org_code='000100'", Integer.class));
        assertEquals(workspaceId, jdbc.queryForObject(
                "SELECT id FROM mate_workspace WHERE org_code='000100' AND deleted=0", Long.class));
        assertTrue(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE username='iam.zhang'", Boolean.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace_member WHERE deleted=0", Integer.class));
    }
    @Test void dashboardStatsUseConfirmedMdmStatusCodes() throws Exception {
        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-1", "o-1", "ORG-A", "启用组织", 1, "QYZT-QY"));
        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-2", "o-2", "ORG-B", "停用组织", 1, "QYZT-TY"));
        ObjectNode active = batch("person-1", "p-1", 1, "有效人员");
        service.receive(MdmIngestionService.Kind.PERSON, active);
        ObjectNode deleted = batch("person-2", "p-2", 1, "删除人员");
        ((ObjectNode) deleted.at("/items/0/ryzsj")).put("CODE", "000002")
                .put("username", "iam.deleted").put("sys_delete", "00901");
        service.receive(MdmIngestionService.Kind.PERSON, deleted);

        var stats = new MdmQueryController(jdbc).stats().getData();
        assertEquals(2L, stats.get("organizations"));
        assertEquals(1L, stats.get("organizationsActive"));
        assertEquals(2L, stats.get("persons"));
        assertEquals(1L, stats.get("personsActive"));
    }
    @Test void apiKeyRequiredAndValidKeyPasses() throws Exception {
        var filter = new MdmSecurityConfiguration.ApiKeyFilter("test-key");
        for (String supplied : new String[]{"", "wrong", "test-key"}) {
            var req = new MockHttpServletRequest("POST", "/api/v1/integrations/mdm/persons");
            if (!supplied.isEmpty()) req.addHeader("X-MDM-API-Key", supplied);
            var res = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(req, res, chain);
            assertEquals(supplied.equals("test-key") ? 200 : 401, res.getStatus());
            assertEquals(supplied.equals("test-key"), chain.getRequest() != null);
        }
    }
    @Test void chineseDeleteCodeMarksAccountDeletedAndRestoreRecovers() {
        service.receive(MdmIngestionService.Kind.PERSON, batch("a", "1", 1, "人员"));
        assertEquals(0, jdbc.queryForObject("SELECT deleted FROM mate_user WHERE username='iam.zhang'", Integer.class));

        // 中文码值 sys_delete=是：账号 deleted=1 且停用（与用户中心语义一致）
        ObjectNode removed = batch("b", "2", 2, "人员");
        ((ObjectNode) removed.at("/items/0/ryzsj")).put("sys_delete", "是");
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON, removed).overallStatus());
        assertEquals(1, jdbc.queryForObject("SELECT deleted FROM mate_user WHERE username='iam.zhang'", Integer.class));
        assertFalse(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE username='iam.zhang'", Boolean.class));

        // sys_delete=否 复职：deleted 恢复 0，账号重新启用（查询不过滤已删账号是前提）
        ObjectNode restored = batch("c", "3", 3, "人员");
        ((ObjectNode) restored.at("/items/0/ryzsj")).put("sys_delete", "否");
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON, restored).overallStatus());
        assertEquals(0, jdbc.queryForObject("SELECT deleted FROM mate_user WHERE username='iam.zhang'", Integer.class));
        assertTrue(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE username='iam.zhang'", Boolean.class));
    }
    @Test void inactiveEmploymentStatusDisablesAccountWithoutDeleting() {
        // 离职 OA 码：账号停用但 deleted 仍为 0（未走删除通道）
        ObjectNode resigned = batch("a", "1", 1, "离职人员");
        ((ObjectNode) resigned.at("/items/0/ryzsj")).put("emp_status", "0145000001");
        assertEquals("1", service.receive(MdmIngestionService.Kind.PERSON, resigned).overallStatus());
        assertEquals(0, jdbc.queryForObject("SELECT deleted FROM mate_user", Integer.class));
        assertFalse(jdbc.queryForObject("SELECT enabled FROM mate_user", Boolean.class));
    }
    @Test void unknownEmploymentStatusFailsTheItemOnly() {
        ObjectNode unknown = batch("a", "1", 1, "人员");
        ((ObjectNode) unknown.at("/items/0/ryzsj")).put("emp_status", "0145999999");
        var result = service.receive(MdmIngestionService.Kind.PERSON, unknown);
        assertEquals("0", result.overallStatus());
        assertTrue(result.items().getFirst().message().contains("emp_status"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class));
    }
    @Test void unknownOrgStatusFailsTheItemOnly() {
        ObjectNode unknown = mapper.createObjectNode();
        unknown.put("batchId", "a");
        ObjectNode item = unknown.putArray("items").addObject();
        item.put("pkId", "1").put("opType", "unconfirmed-value");
        ObjectNode org = item.putObject("zzjgzsj");
        org.put("CODE", "000100").put("VERSION", 1).put("name", "组织")
                .put("management_unit", (String) null).put("org_dimensions", "管理").put("sys_status", "启用中");
        var result = service.receive(MdmIngestionService.Kind.ORGANIZATION, unknown);
        assertEquals("0", result.overallStatus());
        assertTrue(result.items().getFirst().message().contains("sys_status"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_organization", Integer.class));
    }
    @Test void organizationDeleteOpTypeArchivesWorkspaceDespiteActiveStatus() throws Exception {
        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-1", "o-1", "000100", "公司", 1, "QYZT-QY"));
        assertEquals(0, jdbc.queryForObject("SELECT deleted FROM mate_workspace WHERE org_code='000100'", Integer.class));

        // opType 命中删除码（默认 3/delete/删除）：即使 sys_status 仍为启用也归档工作空间
        var deleted = mapper.readTree("""
                {"batchId":"org-2","items":[{"pkId":"o-2","opType":"3","zzjgzsj":{
                  "CODE":"000100","VERSION":2,"name":"公司","management_unit":null,
                  "org_dimensions":"1","sys_status":"QYZT-QY","cn_simple_name":null,
                  "management_order":null,"virtual_institution":null,"company":null
                }}]}
                """);
        assertEquals("1", service.receive(MdmIngestionService.Kind.ORGANIZATION, deleted).overallStatus());
        assertEquals(1, jdbc.queryForObject("SELECT deleted FROM mate_workspace WHERE org_code='000100'", Integer.class));

        // 后续无 opType 的正常推送可恢复
        service.receive(MdmIngestionService.Kind.ORGANIZATION,
                organization("org-3", "o-3", "000100", "公司恢复", 3, "QYZT-QY"));
        assertEquals(0, jdbc.queryForObject("SELECT deleted FROM mate_workspace WHERE org_code='000100'", Integer.class));
    }
    @Test void organizationDeleteOpTypesAreConfigurable() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "organizationDeleteOpTypes", "D,delete");
        var deleted = mapper.createObjectNode();
        deleted.put("batchId", "org-x");
        ObjectNode item = deleted.putArray("items").addObject();
        item.put("pkId", "1").put("opType", "D");
        ObjectNode org = item.putObject("zzjgzsj");
        org.put("CODE", "000100").put("VERSION", 1).put("name", "公司")
                .put("management_unit", (String) null).put("org_dimensions", "管理").put("sys_status", "QYZT-QY");
        assertEquals("1", service.receive(MdmIngestionService.Kind.ORGANIZATION, deleted).overallStatus());
        // opType=D 已归档：工作空间未创建（首个推送即删除不建工作空间）
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace", Integer.class));
    }
    @Test void versionLongerThanNineteenDigitsIsRejected() {
        ObjectNode tooLong = batch("a", "1", 1, "人员");
        ((ObjectNode) tooLong.at("/items/0/ryzsj")).put("VERSION", "12345678901234567890");
        var result = service.receive(MdmIngestionService.Kind.PERSON, tooLong);
        assertEquals("0", result.overallStatus());
        assertTrue(result.items().getFirst().message().contains("VERSION"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mate_mdm_person", Integer.class));
    }
    @Test void batchLogRecordsCountsPerReceive() {
        ObjectNode good = batch("a", "1", 1, "人员");
        ObjectNode bad = batch("a", "2", 1, "坏数据");
        ((ObjectNode) bad.at("/items/0/ryzsj")).remove("name");
        ((com.fasterxml.jackson.databind.node.ArrayNode) good.get("items")).add(bad.at("/items/0"));
        var result = service.receive(MdmIngestionService.Kind.PERSON, good);
        assertEquals("0", result.overallStatus());

        var log = jdbc.queryForMap("SELECT batch_id, entity_kind, total_count, success_count, failure_count "
                + "FROM mate_mdm_batch_log");
        assertEquals("a", log.get("batch_id"));
        assertEquals("PERSON", log.get("entity_kind"));
        assertEquals(2, ((Number) log.get("total_count")).intValue());
        assertEquals(1, ((Number) log.get("success_count")).intValue());
        assertEquals(1, ((Number) log.get("failure_count")).intValue());
    }
}
