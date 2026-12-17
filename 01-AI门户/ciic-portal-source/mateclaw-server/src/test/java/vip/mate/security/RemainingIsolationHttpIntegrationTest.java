package vip.mate.security;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.workspace.core.service.PersonalWorkspaceService;
import vip.mate.workspace.core.service.WorkspaceService;
import vip.mate.planning.service.PlanningService;
import vip.mate.wiki.model.*;
import vip.mate.wiki.repository.*;
import vip.mate.wiki.service.*;
import vip.mate.wiki.pipeline.*;
import vip.mate.agent.delegation.SubagentRegistry;
import vip.mate.skill.model.SkillEntity;
import vip.mate.skill.repository.SkillMapper;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Actual HTTP/JWT/workspace filters + real H2 queries; only synthetic accounts/content. No company APIs. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:remaining_isolation;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.flyway.locations=classpath:db/migration/h2",
        "mateclaw.workspace.personal-default-enabled=true",
        "mateclaw.jwt.secret=synthetic-remaining-isolation-secret-2026-test-only",
        "mateclaw.mdm.enabled=false"
})
class RemainingIsolationHttpIntegrationTest {
    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired PersonalWorkspaceService personal;
    @Autowired WorkspaceService workspaces;
    @Autowired PlanningService plans;
    @Autowired WikiKnowledgeBaseMapper kbMapper;
    @Autowired WikiRawMaterialMapper rawMapper;
    @Autowired WikiPageMapper pageMapper;
    @Autowired WikiTransformationMapper templateMapper;
    @Autowired WikiTransformationService transformations;
    @Autowired WikiTransformationExecutor transformationExecutor;
    @Autowired WikiPipelineService pipelines;
    @Autowired SkillMapper skillMapper;
    @Autowired SubagentRegistry subagents;

    record Account(String username, String token, long ws, long agent, long kb, long raw, long page) {}
    Account a, b, admin;

    @BeforeEach void setup() {
        a = account("user"); b = account("user"); admin = account("admin");
    }

    private Account account(String role) {
        String name = "isolation-" + UUID.randomUUID().toString().substring(0, 12);
        var user = new UserEntity(); user.setUsername(name); user.setPassword("Synthetic-Password-2026!"); user.setRole(role);
        user = auth.createUser(user);
        long ws = personal.getOrCreate(user).getId();
        long agent = workspaces.ensureDefaultAgent(ws).getId();
        var kb = new WikiKnowledgeBaseEntity(); kb.setName(name); kb.setWorkspaceId(ws); kb.setAgentId(agent); kb.setStatus("active");
        kbMapper.insert(kb);
        var raw = new WikiRawMaterialEntity(); raw.setKbId(kb.getId()); raw.setTitle("synthetic"); raw.setSourceType("text");
        raw.setOriginalContent("private-" + name); raw.setProcessingStatus("completed"); rawMapper.insert(raw);
        var page = new WikiPageEntity(); page.setKbId(kb.getId()); page.setSlug(name); page.setTitle("synthetic");
        page.setContent("private-page-" + name); page.setPageType("synthesis"); pageMapper.insert(page);
        return new Account(name, auth.generateToken(auth.findByUsername(name)), ws, agent, kb.getId(), raw.getId(), page.getId());
    }

    private ResponseEntity<JsonNode> call(Account user, HttpMethod method, String path, Object body) {
        var headers = new HttpHeaders(); headers.setBearerAuth(user.token()); headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/api/v1" + path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
    private ResponseEntity<JsonNode> get(Account user, String path) { return call(user, HttpMethod.GET, path, null); }
    private long plan(Account owner, String marker) {
        String conv = "isolation-conv-" + UUID.randomUUID();
        jdbc.update("INSERT INTO mate_conversation(id,conversation_id,agent_id,username,workspace_id,create_time,update_time) "
                + "VALUES(?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", nextId(), conv, owner.agent(), owner.username(), owner.ws());
        return plans.createPlan(Long.toString(owner.agent()), conv, marker, List.of(marker + "-step")).getId();
    }
    private long nextId() { return java.util.concurrent.ThreadLocalRandom.current().nextLong(4_000_000_000_000_000L, 8_000_000_000_000_000L); }
    private WikiTransformationEntity template(Account owner, boolean global) {
        var t = new WikiTransformationEntity(); t.setName("synthetic-" + UUID.randomUUID().toString().substring(0,8));
        t.setTitle("synthetic"); t.setWorkspaceId(global ? null : owner.ws()); t.setEnabled(false); t.setPromptTemplate("{input_text}");
        templateMapper.insert(t);
        if (global) jdbc.update("UPDATE mate_wiki_transformation SET workspace_id=NULL WHERE id=?", t.getId());
        return t;
    }
    private void assertDenied(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode().value()).isIn(403, 404);
        assertThat(response.getBody().toString()).doesNotContain("private-", "foreign-secret");
    }

    @Test void planListAndDetailsArePrivateIncludingForPlatformAdmin() {
        long own = plan(a, "own-marker"), other = plan(b, "foreign-secret");
        plans.createPlan(Long.toString(a.agent()), "unowned-secret", List.of("unowned-secret"));
        var list = get(a, "/plans?limit=500");
        assertThat(list.getStatusCode().value()).isEqualTo(200);
        assertThat(list.getBody().toString()).contains("own-marker").doesNotContain("foreign-secret", "unowned-secret");
        assertThat(get(a, "/plans/" + own).getBody().toString()).contains("own-marker-step");
        assertDenied(get(a, "/plans/" + other));
        assertDenied(get(admin, "/plans/" + other));
        assertThat(get(admin, "/plans").getBody().toString()).doesNotContain("own-marker", "foreign-secret");
        var narrowed = get(a, "/plans?agentId=" + b.agent());
        assertThat(narrowed.getStatusCode().value()).isEqualTo(200);
        assertThat(narrowed.getBody().path("data").isEmpty()).isTrue();
    }

    @Test void auditAndApprovalFeedsScopeRecordsAndTotalsBeforePagination() {
        long ownPlan = plan(a, "own-audit"), otherPlan = plan(b, "foreign-secret");
        String ownConv = jdbc.queryForObject("SELECT conversation_id FROM mate_plan WHERE id=?", String.class, ownPlan);
        String otherConv = jdbc.queryForObject("SELECT conversation_id FROM mate_plan WHERE id=?", String.class, otherPlan);
        for (Account owner : List.of(a, b)) {
            String marker = owner == a ? "own-audit" : "foreign-secret";
            jdbc.update("INSERT INTO mate_audit_event(id,workspace_id,user_id,username,action,resource_type,detail_json,create_time) "
                    + "VALUES(?,?,?,?,'CREATE','TEST',?,CURRENT_TIMESTAMP)", nextId(), owner.ws(), auth.findByUsername(owner.username()).getId(), owner.username(), marker);
            jdbc.update("INSERT INTO mate_tool_approval(id,pending_id,conversation_id,tool_name,tool_arguments,status,created_at,create_time,update_time) "
                    + "VALUES(?,?,?,'synthetic',?,'PENDING',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                    nextId(), UUID.randomUUID().toString().replace("-", ""), owner == a ? ownConv : otherConv, marker);
        }
        // Same workspace still does not entitle a caller to another account's private event.
        jdbc.update("INSERT INTO mate_audit_event(id,workspace_id,user_id,username,action,resource_type,detail_json,create_time) "
                + "VALUES(?,?,?,?,'CREATE','TEST','foreign-secret',CURRENT_TIMESTAMP)", nextId(), a.ws(), auth.findByUsername(b.username()).getId(), b.username());
        for (String source : List.of("audit", "approval", "")) {
            var response = get(a, "/activity/feed?source=" + source);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody().toString()).contains("own-audit").doesNotContain("foreign-secret");
            long expected = source.isBlank() ? 2 : 1;
            assertThat(response.getBody().path("data").path("total").asLong()).isEqualTo(expected);
            assertThat(get(admin, "/activity/feed?source=" + source).getBody().toString()).doesNotContain("own-audit", "foreign-secret");
        }
        assertDenied(get(a, "/activity/feed?workspaceId=" + b.ws()));
    }

    @Test void transformationsRejectForeignRawAndPageBeforeSyncOrAsyncWork() {
        var t = template(a, false);
        for (boolean sync : List.of(true, false)) {
            for (String key : List.of("rawId", "pageId")) {
                long foreign = key.equals("rawId") ? b.raw() : b.page();
                assertDenied(call(a, HttpMethod.POST, "/wiki/transformations/" + t.getId() + "/apply?sync=" + sync, Map.of(key, foreign)));
            }
        }
        assertDenied(get(a, "/wiki/transformations/runs?rawId=" + b.raw()));
        assertThat(call(a, HttpMethod.POST, "/wiki/transformations/" + t.getId() + "/apply?sync=true", Map.of("rawId", a.raw()))
                .getStatusCode().value()).isEqualTo(200);
        assertThat(get(a, "/wiki/transformations/runs?rawId=" + a.raw()).getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mate_wiki_transformation_run WHERE transformation_id=?", Integer.class, t.getId())).isZero();
        assertThatThrownBy(() -> transformationExecutor.runOnRawSync(t, b.raw(), "synthetic")).hasMessageContaining("access denied");
        assertThatThrownBy(() -> transformationExecutor.runOnPageAsync(t, b.page(), "synthetic")).hasMessageContaining("access denied");
    }

    @Test void sharedTemplatesDoNotShareRunHistoryAndPinnedTemplatesStayInTheirKb() {
        var shared = template(a, true);
        for (Account owner : List.of(a, b)) {
            var r = new WikiTransformationRunEntity(); r.setTransformationId(shared.getId()); r.setKbId(owner.kb());
            r.setWorkspaceId(owner.ws()); r.setRawId(owner.raw()); r.setInputKind("raw"); r.setStatus("completed");
            r.setOutput(owner == a ? "own-output" : "foreign-secret"); transformations.insertRun(r);
        }
        var response = get(a, "/wiki/transformations/runs?transformationId=" + shared.getId());
        assertThat(response.getBody().toString()).contains("own-output").doesNotContain("foreign-secret");
        shared.setWorkspaceId(a.ws()); shared.setKbId(a.kb()); templateMapper.updateById(shared);
        var second = new WikiKnowledgeBaseEntity(); second.setName("own-second"); second.setWorkspaceId(a.ws()); second.setStatus("active"); kbMapper.insert(second);
        assertDenied(call(a, HttpMethod.POST, "/wiki/transformations/" + shared.getId() + "/aggregate?kbId=" + second.getId(), null));
    }

    private SkillEntity skill(Account owner, String name, boolean builtin) {
        var skill = new SkillEntity(); skill.setName(name); skill.setWorkspaceId(owner.ws()); skill.setBuiltin(builtin);
        skill.setEnabled(true); skill.setSkillType(builtin ? "builtin" : "custom"); skill.setSkillContent("private-skill-" + owner.username());
        skillMapper.insert(skill); return skill;
    }
    private Map<String, Object> pipeline(Account owner, String name, long ownerAgent) {
        return Map.of("name", "pipeline-" + UUID.randomUUID(), "owner_agent", Long.toString(ownerAgent),
                "trigger", Map.of("type", "page_created"), "steps", List.of(Map.of("id", "s", "executor", "skill", "config", Map.of("skill", name))));
    }
    private Map<String, String> body(Map<String, Object> pipeline) throws Exception {
        return Map.of("format", "json", "config", new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(pipeline));
    }

    @Test void pipelineRejectsForeignSkillAndForgedOwnerAtSaveAndValidation() throws Exception {
        String name = "secret-" + UUID.randomUUID(); skill(b, name, false);
        for (long owner : List.of(a.agent(), b.agent())) {
            var body = body(pipeline(a, name, owner));
            assertDenied(call(a, HttpMethod.POST, "/wiki/knowledge-bases/" + a.kb() + "/pipelines", body));
            assertDenied(call(a, HttpMethod.POST, "/wiki/knowledge-bases/" + a.kb() + "/pipelines/validate", body));
        }
    }

    @Test void ownAndBuiltinPipelineSkillsWorkButRuntimeRechecksAgentBindings() throws Exception {
        for (boolean builtin : List.of(false, true)) {
            String name = "allowed-" + UUID.randomUUID(); SkillEntity s = skill(builtin ? b : a, name, builtin);
            jdbc.update("INSERT INTO mate_agent_skill(id,agent_id,skill_id,enabled,create_time,update_time) VALUES(?,?,?,TRUE,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                    nextId(), a.agent(), s.getId());
            var response = call(a, HttpMethod.POST, "/wiki/knowledge-bases/" + a.kb() + "/pipelines", body(pipeline(a, name, a.agent())));
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            long id = response.getBody().path("data").path("id").asLong();
            var def = new WikiPipelineDefinitionEntity(); def.setId(id); def.setKbId(a.kb()); def.setOwnerAgentId(a.agent());
            def.setEnabled(1); def.setTriggerType("page_created"); def.setStepsJson("[{\"id\":\"s\",\"executor\":\"skill\",\"config\":{\"skill\":\"" + name + "\"}}]");
            assertThat(pipelines.execute(def, "synthetic", UUID.randomUUID().toString(), null).run().getOutputJson())
                    .isEqualTo(s.getSkillContent());
            jdbc.update("UPDATE mate_agent SET skills_disabled=TRUE WHERE id=?", a.agent());
            assertThatThrownBy(() -> pipelines.execute(def, "synthetic", UUID.randomUUID().toString(), null)).hasMessageContaining("access denied");
            jdbc.update("UPDATE mate_agent SET skills_disabled=FALSE WHERE id=?", a.agent());
        }
    }

    @Test void administratorRuntimeMonitorNeverReturnsPrivateDelegationGoals() {
        String sid = subagents.register("synthetic-parent", "synthetic-child", b.agent(), "foreign-secret-goal", null);
        try {
            assertDenied(get(a, "/admin/agent-runtime/snapshot"));
            var response = get(admin, "/admin/agent-runtime/snapshot");
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody().toString()).contains(sid).doesNotContain("foreign-secret-goal");
        } finally { subagents.unregister(sid); }
    }
}
