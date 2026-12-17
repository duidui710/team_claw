package vip.mate.usercenter;

import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class MdmNoKeyIntegrationTest {
    static final TestDatabaseSupport.Handle DB = TestDatabaseSupport.database("mdm_no_key");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::url);
        r.add("spring.datasource.username", DB::username);
        r.add("spring.datasource.password", DB::password);
        r.add("spring.flyway.locations", TestDatabaseSupport::migrationLocation);
        r.add("user-center.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("user-center.bootstrap-admin", () -> "fixture-admin");
        r.add("user-center.bootstrap-password", () -> "fixture-password-" + UUID.randomUUID());
        r.add("user-center.mdm.enabled", () -> "true");
        r.add("user-center.mdm.require-api-key", () -> "false");
        r.add("user-center.mdm.require-version", () -> "false");
        r.add("user-center.company.enabled", () -> "false");
        for (String key : new String[]{"UC_PORTAL_CLIENT_SECRET", "UC_PORTAL_DIRECTORY_SECRET", "UC_SAMPLE_CLIENT_SECRET", "UC_SAMPLE_DIRECTORY_SECRET"})
            r.add(key, () -> "fixture-client-secret-with-sufficient-length");
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @Test void keylessHttpRequestsPersistReplayUpdateAndRejectConflicts() throws Exception {
        String suffix = UUID.randomUUID().toString();
        String company = "C-" + suffix;
        String department = "D-" + suffix;
        for (String code : new String[]{company, department}) {
            String parent = code.equals(company) ? "" : company;
            String body = """
                {"batchId":"org","items":[{"pkId":"o","zzjgzsj":{"CODE":"%s","name":"联调组织","management_unit":"%s","org_dimensions":"1","sys_status":"QYZT-QY","VERSION":1}}]}
                """.formatted(code, parent);
            mvc.perform(post("/api/v1/integrations/mdm/organizations").contentType("application/json").content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.overallStatus").value("1"));
        }
        String person = """
            {"batchId":"person","items":[{"pkId":"p","ryzsj":{"CODE":"P-%s","username":"iam.%s","name":"联调人员","company":"%s","department":"%s","emp_status":"0145100301","sys_delete":"00900"}}]}
            """.formatted(suffix, suffix, company, department);
        send(person, "1", "CREATED");
        send(person, "1", "DUPLICATE");
        send(person.replace("联调人员", "修改姓名"), "0", "Different content for the same source version");
        String updated = person.replace("联调人员", "修改姓名").replace("\"sys_delete\":\"00900\"", "\"sys_delete\":\"00900\",\"VERSION\":1");
        send(updated, "1", "UPDATED");
        send(updated.replace("0145100301", "unknown"), "0", "Unknown emp_status");
        String disabled = updated.replace("0145100301", "0145000001").replace("\"VERSION\":1", "\"VERSION\":2");
        send(disabled, "1", "UPDATED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_user WHERE person_code=?", Integer.class, "P-" + suffix)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT active FROM uc_user WHERE person_code=?", Boolean.class, "P-" + suffix)).isFalse();
    }

    @Autowired vip.mate.usercenter.identity.IdentityService identities;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    @Test void personnelCanReceiveLoginNameInLaterVersion() throws Exception {
        String code = "pending-" + UUID.randomUUID();
        var body = json.createObjectNode();
        body.put("batchId", code);
        var item = body.putArray("items").addObject();
        item.put("pkId", code);
        var person = item.putObject("ryzsj");
        person.put("CODE", code).put("name", "待分配账号人员")
                .put("company", "10004574").put("department", "10004723")
                .put("emp_status", "0145100301").put("VERSION", 1);
        send(body.toString(), "1", "CREATED");
        String id = jdbc.queryForObject("SELECT id FROM uc_user WHERE person_code=?", String.class, code);
        assertThat(jdbc.queryForObject("SELECT login_name FROM uc_user WHERE id=?", String.class, id)).isNull();
        assertThat(jdbc.queryForObject("SELECT deleted FROM uc_user WHERE id=?", Boolean.class, id)).isFalse();
        for (String value : new String[]{"", "  "}) {
            person.put("username", value).put("sys_delete", value);
            send(body.toString(), "1", "DUPLICATE");
        }
        person.putNull("username").putNull("sys_delete");
        send(body.toString(), "1", "DUPLICATE");
        String login = "iam-" + code;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> identities.verifiedExternal(
                "company", "fixture", code, null, "人员", null, login))
                .isInstanceOf(IllegalStateException.class);
        person.put("username", login).put("VERSION", 2);
        send(body.toString(), "1", "UPDATED");
        send(body.toString(), "1", "DUPLICATE");
        assertThat(identities.verifiedExternal("company", "fixture", code, null, "人员", null, login).id()).isEqualTo(id);
        person.putNull("username").put("VERSION", 1);
        send(body.toString(), "1", "OLDER_IGNORED");
        assertThat(jdbc.queryForObject("SELECT login_name FROM uc_user WHERE id=?", String.class, id)).isEqualTo(login);
        person.put("username", login).put("VERSION", 3).put("sys_delete", "00901");
        send(body.toString(), "1", "UPDATED");
        assertThat(jdbc.queryForObject("SELECT active FROM uc_user WHERE id=?", Boolean.class, id)).isFalse();
        person.put("VERSION", 4).putNull("sys_delete");
        send(body.toString(), "1", "UPDATED");
        assertThat(jdbc.queryForObject("SELECT deleted FROM uc_user WHERE id=?", Boolean.class, id)).isFalse();
        person.put("sys_delete", "unknown");
        send(body.toString(), "0", "Unknown sys_delete");
        person.putNull("sys_delete").put("emp_status", "");
        send(body.toString(), "0", "Missing emp_status");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_user WHERE person_code=?", Integer.class, code)).isEqualTo(1);
    }

    private void send(String body, String result, String message) throws Exception {
        mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallStatus").value(result))
                .andExpect(jsonPath("$.items[0].status").value(result))
                .andExpect(jsonPath("$.items[0].message").value(org.hamcrest.Matchers.containsString(message)));
    }

    @Test void batchErrorsAndReceiptsAreActionableAndAdminOnly() throws Exception {
        String batch="receipt-"+UUID.randomUUID();
        mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json")
                .content("{\"batchId\":\""+batch+"\",\"items\":[{\"ryzsj\":{}}]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.batchId").value(batch))
                .andExpect(jsonPath("$.message").value("items[0].pkId: Missing pkId"));
        mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json").content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("body: malformed JSON or missing request body"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_mdm_receipt WHERE batch_id=?",Integer.class,batch)).isEqualTo(1);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/admin/mdm-receipts")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("admin").roles("CENTER_ADMIN"))
                .param("batchId",batch)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Missing pkId")));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/admin/mdm-receipts")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("user").roles("USER")))
                .andExpect(status().isForbidden());
    }

    @Test void actualRetryShapeReturnsUniqueFeedbackAndPersistsOnlyValidPerson() throws Exception {
        String code="retry-"+UUID.randomUUID();
        var body=json.createObjectNode().put("batchId",code);
        var items=body.putArray("items");
        var invalid=json.createObjectNode().put("pkId","failed");
        invalid.putObject("ryzsj").put("CODE",code+"-bad").put("emp_status","").put("VERSION",3);
        var good=json.createObjectNode().put("pkId","good");
        good.putObject("ryzsj").put("CODE",code).put("name","Private name")
                .put("username","").put("company","C").put("department","D")
                .put("emp_status","0145100301").put("VERSION",1);
        items.add(invalid).add(good).add(invalid.deepCopy()).add(invalid.deepCopy());
        for(String expected:new String[]{"CREATED","DUPLICATE"}) {
            mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].pkId").value("failed"))
                .andExpect(jsonPath("$.items[0].message").value("Missing emp_status"))
                .andExpect(jsonPath("$.items[1].pkId").value("good"))
                .andExpect(jsonPath("$.items[1].message").value(expected));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_user WHERE person_code=?",Integer.class,code)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_user WHERE person_code=?",Integer.class,code+"-bad")).isZero();
        var receipts=jdbc.queryForList("SELECT results_json FROM uc_mdm_receipt WHERE batch_id=?",String.class,code);
        assertThat(receipts).hasSize(2).allSatisfy(r->assertThat(r).doesNotContain("Private name"));
        // A conflicting repeat must never update the original item, even when encountered last.
        var changed=good.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)changed.get("ryzsj")).put("name","Changed").put("VERSION",2);
        items.removeAll();items.add(good).add(changed);
        mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json").content(body.toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].message").value("Conflicting content for duplicate pkId in batch"));
        assertThat(jdbc.queryForObject("SELECT source_version FROM uc_user WHERE person_code=?",Long.class,code)).isEqualTo(1);
    }

    @Test void laterBlankAccountPreservesAssignedLoginAndReplayIsStable() throws Exception {
        String code="retain-"+UUID.randomUUID();
        var body=json.createObjectNode().put("batchId",code);
        var person=body.putArray("items").addObject().put("pkId","p").putObject("ryzsj");
        person.put("CODE",code).put("name","Test").put("company","C").put("department","D")
            .put("emp_status","0145100301").put("username",code).put("VERSION",1);
        send(body.toString(),"1","CREATED");
        String id=jdbc.queryForObject("SELECT id FROM uc_user WHERE person_code=?",String.class,code);
        for(int version=2;version<=5;version++) {
            person.put("VERSION",version);
            if(version==2)person.remove("username");
            if(version==3)person.putNull("username");
            if(version==4)person.put("username","");
            if(version==5)person.put("username","  ");
            send(body.toString(),"1","UPDATED");
            send(body.toString(),"1","DUPLICATE");
            assertThat(jdbc.queryForObject("SELECT login_name FROM uc_user WHERE id=?",String.class,id)).isEqualTo(code);
        }
        person.put("VERSION",6).put("username",code+"-new");
        send(body.toString(),"1","UPDATED");
        assertThat(jdbc.queryForObject("SELECT login_name FROM uc_user WHERE id=?",String.class,id)).isEqualTo(code+"-new");
        person.put("VERSION",1).put("username",code);
        send(body.toString(),"1","OLDER_IGNORED");
        assertThat(jdbc.queryForObject("SELECT login_name FROM uc_user WHERE id=?",String.class,id)).isEqualTo(code+"-new");
    }

    @Autowired vip.mate.usercenter.organization.VersionedDirectoryService directory;
    @Autowired vip.mate.usercenter.organization.DirectoryQueryService queries;
    @Autowired vip.mate.usercenter.application.DirectoryAccess access;

    @Test void organizationCategoryPreservesLegacyReplayAndSupportsTypeChanges() throws Exception {
        String code = "category-" + UUID.randomUUID();
        var body = json.createObjectNode().put("batchId", code);
        var org = body.putArray("items").addObject().put("pkId", code).putObject("zzjgzsj");
        org.put("CODE", code).put("name", "类别测试").put("org_dimensions", "1")
                .put("sys_status", "QYZT-QY").put("VERSION", 1);
        sendOrg(body, "1", "CREATED");
        String id = jdbc.queryForObject("SELECT id FROM uc_org WHERE code=?", String.class, code);
        // Compare against the exact old DTO JSON, before the new nullable field existed.
        record LegacyOrganization(String source, String code, String name, String parentCode,
                                  String dimension, boolean active, boolean deleted, Long version) {}
        var legacy = new LegacyOrganization("mdm:ciic", code, "类别测试", null, "1", true, false, 1L);
        assertThat(jdbc.queryForObject("SELECT source_digest FROM uc_org WHERE id=?", String.class, id))
                .isEqualTo(vip.mate.usercenter.authentication.SecretCipher.hash(json.writeValueAsString(legacy)));
        sendOrg(body, "1", "DUPLICATE");
        org.put("org_category", "01");
        org.put("name", "同版本变更名称");
        sendOrg(body, "0", "Different content for the same source version");
        assertThat(jdbc.queryForObject("SELECT org_category FROM uc_org WHERE id=?", String.class, id)).isNull();
        org.put("name", "类别测试");
        org.put("management_unit", "another-parent");
        sendOrg(body, "0", "Different content for the same source version");
        org.remove("management_unit");
        org.put("sys_status", "QYZT-TY");
        sendOrg(body, "0", "Different content for the same source version");
        org.put("sys_status", "QYZT-QY");
        org.put("org_dimensions", "1,3");
        sendOrg(body, "0", "Different content for the same source version");
        org.put("org_dimensions", "1");
        sendOrg(body, "1", "UPDATED");
        sendOrg(body, "1", "DUPLICATE");
        assertThat(jdbc.queryForObject("SELECT org_category FROM uc_org WHERE id=?", String.class, id)).isEqualTo("01");
        assertThat(jdbc.queryForObject("SELECT source_version FROM uc_org WHERE id=?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_audit WHERE target=? AND action='directory.organization.category_backfilled'", Integer.class, id)).isEqualTo(1);
        org.put("org_category", "02");
        sendOrg(body, "0", "Different content for the same source version");
        org.put("org_category", "01");
        org.put("VERSION", 2);
        sendOrg(body, "1", "UPDATED");
        org.put("VERSION", 3).put("org_category", "02");
        sendOrg(body, "1", "UPDATED");
        sendOrg(body, "1", "DUPLICATE");
        assertThat(jdbc.queryForObject("SELECT org_category FROM uc_org WHERE id=?", String.class, id)).isEqualTo("02");
        access.update("sample-directory", java.util.List.of("mdm:ciic"), java.util.Set.of("id"), "fixture");
        assertThat(queries.organizations("sample-directory", 500, "").stream().filter(r -> code.equals(r.get("code"))).findFirst().orElseThrow())
                .containsEntry("orgCategory", "02");
        org.put("VERSION", 4).remove("org_category");
        sendOrg(body, "1", "UPDATED");
        sendOrg(body, "1", "DUPLICATE");
        assertThat(jdbc.queryForObject("SELECT org_category FROM uc_org WHERE id=?", String.class, id)).isEqualTo("02");
        org.put("VERSION", 5).put("org_category", "03");
        sendOrg(body, "0", "Unknown org_category");
        assertThat(jdbc.queryForObject("SELECT source_version FROM uc_org WHERE id=?", Long.class, id)).isEqualTo(4);
    }

    @Test void categoryOmissionAndExplicitRetainedValueAreEquivalentOnReplay() throws Exception {
        String code = "optional-category-" + UUID.randomUUID();
        var body = organizationBody(code, null, 6);
        var org = (com.fasterxml.jackson.databind.node.ObjectNode) body.path("items").get(0).path("zzjgzsj");
        sendOrg(body, "1", "CREATED");
        org.put("org_category", "01");
        sendOrg(body, "1", "UPDATED");
        String id = jdbc.queryForObject("SELECT id FROM uc_org WHERE code=?", String.class, code);
        for (int variant = 0; variant < 3; variant++) {
            if (variant == 0) org.remove("org_category");
            if (variant == 1) org.putNull("org_category");
            if (variant == 2) org.put("org_category", " ");
            sendOrg(body, "1", "DUPLICATE");
        }
        org.put("VERSION", 7);
        sendOrg(body, "1", "UPDATED");
        org.put("org_category", "01").put("VERSION", "7");
        sendOrg(body, "1", "DUPLICATE");
        org.put("org_category", "02");
        sendOrg(body, "0", "Different content for the same source version");
        assertThat(jdbc.queryForObject("SELECT org_category FROM uc_org WHERE id=?", String.class, id)).isEqualTo("01");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_change WHERE entity_id=? AND entity_version=6 AND change_type='UPDATED'", Integer.class, id)).isEqualTo(1);
    }

    @Test void delayedOldHierarchyIsIgnoredButNewCycleIsRejected() throws Exception {
        String a = "hierarchy-a-" + UUID.randomUUID(), b = "hierarchy-b-" + UUID.randomUUID();
        var oldA = organizationBody(a, b, 1);
        sendOrg(oldA, "1", "CREATED");
        sendOrg(organizationBody(a, null, 2), "1", "UPDATED");
        sendOrg(organizationBody(b, a, 1), "1", "CREATED");
        sendOrg(oldA, "1", "OLDER_IGNORED");
        sendOrg(organizationBody(a, b, 3), "0", "Organization hierarchy contains a cycle");
        assertThat(jdbc.queryForObject("SELECT parent_code FROM uc_org WHERE code=?", String.class, a)).isNull();
        assertThat(jdbc.queryForObject("SELECT source_version FROM uc_org WHERE code=?", Long.class, a)).isEqualTo(2);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode organizationBody(String code, String parent, long version) {
        var body = json.createObjectNode().put("batchId", code);
        var org = body.putArray("items").addObject().put("pkId", code).putObject("zzjgzsj");
        org.put("CODE", code).put("name", "Organization").put("org_dimensions", "1,3,6,7")
                .put("management_unit", parent).put("sys_status", "QYZT-QY").put("VERSION", version);
        return body;
    }

    @Test void concurrentCategoryBackfillPublishesExactlyOneUpdate() throws Exception {
        String code = "concurrent-category-" + UUID.randomUUID();
        var legacy = new vip.mate.usercenter.organization.VersionedDirectoryService.Organization(
                "mdm:ciic", code, "Organization", null, "1", true, false, 6L);
        String id = directory.mdmOrganization(legacy, "fixture").id();
        var filled = new vip.mate.usercenter.organization.VersionedDirectoryService.Organization(
                "mdm:ciic", code, "Organization", null, "1", true, false, 6L, "01");
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var results = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (int i = 0; i < 2; i++) results.add(executor.submit(() -> {
                start.await(); return directory.mdmOrganization(filled, "fixture").outcome();
            }));
            start.countDown();
            assertThat(java.util.List.of(results.get(0).get(10, java.util.concurrent.TimeUnit.SECONDS),
                    results.get(1).get(10, java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("UPDATED", "DUPLICATE");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_change WHERE entity_id=? AND change_type='UPDATED'", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_audit WHERE target=? AND action='directory.organization.category_backfilled'", Integer.class, id)).isEqualTo(1);
    }

    @Test void disabledParentAndOrganizationChangesDoNotDisableChildrenOrPeople() throws Exception {
        String parent = "parent-" + UUID.randomUUID(), child = "child-" + UUID.randomUUID();
        var parentBody = organizationBody(parent, null, 1);
        sendOrg(parentBody, "1", "CREATED");
        var childBody = organizationBody(child, parent, 1);
        var childData = (com.fasterxml.jackson.databind.node.ObjectNode) childBody.path("items").get(0).path("zzjgzsj");
        childData.put("org_category", "02");
        sendOrg(childBody, "1", "CREATED");
        String orgId = jdbc.queryForObject("SELECT id FROM uc_org WHERE code=?", String.class, child);
        var person = directory.mdmPerson(new vip.mate.usercenter.organization.VersionedDirectoryService.Person(
                "mdm:ciic", child, child, "Person", null, parent, child, true, false, 1L), "fixture");
        ((com.fasterxml.jackson.databind.node.ObjectNode) parentBody.path("items").get(0).path("zzjgzsj"))
                .put("VERSION", 2).put("sys_status", "QYZT-TY");
        sendOrg(parentBody, "1", "UPDATED");
        assertThat(jdbc.queryForObject("SELECT active FROM uc_org WHERE code=?", Boolean.class, child)).isTrue();
        assertThat(jdbc.queryForObject("SELECT active FROM uc_user WHERE id=?", Boolean.class, person.id())).isTrue();
        childData.put("VERSION", 2).put("org_category", "01").put("management_unit", "pending-parent");
        sendOrg(childBody, "1", "UPDATED");
        assertThat(jdbc.queryForObject("SELECT id FROM uc_org WHERE code=?", String.class, child)).isEqualTo(orgId);
        assertThat(jdbc.queryForObject("SELECT parent_code FROM uc_org WHERE id=?", String.class, orgId)).isEqualTo("pending-parent");
        childData.put("VERSION", 3).put("sys_status", "QYZT-TY");
        sendOrg(childBody, "1", "UPDATED");
        assertThat(jdbc.queryForObject("SELECT active FROM uc_user WHERE id=?", Boolean.class, person.id())).isTrue();
        assertThat(jdbc.queryForObject("SELECT department_code FROM uc_user_org WHERE user_id=?", String.class, person.id())).isEqualTo(child);
    }

    @Test void receiptsRetainCodeAndVersionWithoutChangingResponseOrStoringPayload() throws Exception {
        String code = "receipt-code-" + UUID.randomUUID();
        var body = organizationBody(code, null, 6);
        var item = (com.fasterxml.jackson.databind.node.ObjectNode) body.path("items").get(0);
        var org = (com.fasterxml.jackson.databind.node.ObjectNode) item.path("zzjgzsj");
        org.put("name", "Private organization name").put("legal_phone", "private-phone");
        mvc.perform(post("/api/v1/integrations/mdm/organizations").contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].sourceRecords").doesNotExist());
        String saved = jdbc.queryForObject("SELECT results_json FROM uc_mdm_receipt WHERE batch_id=?", String.class, code);
        assertThat(saved).doesNotContain("Private organization name", "private-phone");
        assertThat(json.readTree(saved).get(0).path("sourceRecords").get(0).path("CODE").asText()).isEqualTo(code);
        assertThat(json.readTree(saved).get(0).path("sourceRecords").get(0).path("VERSION").asText()).isEqualTo("6");
        var other = item.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) other.path("zzjgzsj")).put("CODE", code + "-other");
        ((com.fasterxml.jackson.databind.node.ArrayNode) body.path("items")).add(other);
        body.put("batchId", code + "-conflict");
        sendOrg(body, "0", "Conflicting content for duplicate pkId");
        saved = jdbc.queryForObject("SELECT results_json FROM uc_mdm_receipt WHERE batch_id=?", String.class, code + "-conflict");
        assertThat(json.readTree(saved).get(0).path("sourceRecords").size()).isEqualTo(2);
    }

    private void sendOrg(com.fasterxml.jackson.databind.JsonNode body, String result, String message) throws Exception {
        mvc.perform(post("/api/v1/integrations/mdm/organizations").contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallStatus").value(result))
                .andExpect(jsonPath("$.items[0].message").value(org.hamcrest.Matchers.containsString(message)));
    }

    private vip.mate.usercenter.organization.VersionedDirectoryService.Result importEmployee(
            String code, String login, boolean active, boolean deleted, long version) {
        return directory.mdmPerson(new vip.mate.usercenter.organization.VersionedDirectoryService.Person(
                "mdm:ciic", code, login, code, null, "C", "D", active, deleted, version), "fixture-reuse");
    }

    @Test void releasedAccountWithNewIamUidLinksOnlyToNewActivePerson() {
        String login = "reuse-" + UUID.randomUUID();
        var old = importEmployee(login + "-old", login, true, false, 1);
        identities.verifiedExternal("company", "fixture", login + "-uid-old", null, "Old", null, login);
        importEmployee(login + "-new", login, true, false, 1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                identities.verifiedExternal("company", "fixture", login + "-uid-old", null, "Old", null, login))
                .hasMessageContaining("multiple active MDM people");
        importEmployee(login + "-old", login, false, true, 2);
        var current = identities.verifiedExternal("company", "fixture", login + "-uid-new", null, "New", null, login);
        assertThat(current.personCode()).isEqualTo(login + "-new");
        assertThat(current.id()).isNotEqualTo(old.id());
        assertThat(identities.verifiedExternal("company", "fixture", login + "-uid-new", null, "New", null, login).id())
                .isEqualTo(current.id());
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                identities.verifiedExternal("company", "fixture", login + "-uid-old", null, "New", null, login))
                .hasMessageContaining("binding review");
        assertThat(jdbc.queryForObject("SELECT user_id FROM uc_external_identity WHERE external_id=?", String.class, login + "-uid-old"))
                .isEqualTo(old.id());
        assertThat(jdbc.queryForObject("SELECT credential_epoch FROM uc_user WHERE id=?", Long.class, old.id())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT login_name FROM uc_user WHERE id=?", String.class, old.id())).isEqualTo(login);
    }

    @Test void inactiveAndDeletedAccountHoldersAreExcludedButLockedActivePeopleRemainAmbiguous() {
        String login = "active-" + UUID.randomUUID();
        importEmployee(login + "-retired", login, false, false, 1);
        importEmployee(login + "-deleted", login, true, true, 1);
        var current = importEmployee(login + "-current", login, true, false, 1);
        assertThat(identities.verifiedExternal("company", "fixture", login, null, "New", null, login).id()).isEqualTo(current.id());
        var locked = importEmployee(login + "-locked", login, true, false, 1);
        jdbc.update("UPDATE uc_user SET locked=true WHERE id=?", locked.id());
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                identities.verifiedExternal("company", "fixture", login, null, "New", null, login))
                .hasMessageContaining("multiple active MDM people");
        importEmployee(login + "-locked", login, false, false, 2);
        importEmployee(login + "-current", login, false, false, 2);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                identities.verifiedExternal("company", "fixture", login, null, "New", null, login))
                .hasMessageContaining("未找到有效");
    }

    @Test void receiptPageEscapesUntrustedIdentifiersAndFormatsCounts() throws Exception {
        String batch="escape-"+UUID.randomUUID();
        var body=json.createObjectNode().put("batchId",batch);
        body.putArray("items").addObject().put("pkId","<script>alert(1)</script>").putObject("ryzsj");
        mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json").content(body.toString())).andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/admin/mdm-receipts")
            .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("admin").roles("CENTER_ADMIN"))
            .param("batchId",batch)).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("失败 1")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<script>"))));
    }
}
