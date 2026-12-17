package vip.mate.config;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.UserProvisioningService;
import vip.mate.workspace.core.service.PersonalWorkspaceService;
import vip.mate.workspace.core.service.WorkspaceService;
import vip.mate.workspace.conversation.ConversationService;
import vip.mate.skill.model.SkillEntity;
import vip.mate.skill.repository.SkillMapper;
import vip.mate.skill.secret.SkillSecretService;
import java.util.Map;
import java.util.UUID;
import java.util.List;
import java.util.Optional;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.mock.mockito.MockBean;
import vip.mate.tool.document.GeneratedFileCache;
import vip.mate.workspace.core.service.ChatUploadLocationResolver;
import vip.mate.wiki.model.*;
import vip.mate.wiki.repository.*;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP/JWT/filter/MVC/DB chain; all fixtures use an isolated in-memory H2 database. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:batch_one_isolation;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.flyway.enabled=true", "spring.flyway.locations=classpath:db/migration/h2",
        "mateclaw.workspace.personal-default-enabled=true", "mateclaw.openapi.expose-ui=false"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BatchOneIsolationIntegrationTest {
    @Autowired private TestRestTemplate rest;
    @Autowired private UserProvisioningService provisioning;
    @Autowired private PersonalWorkspaceService personal;
    @Autowired private WorkspaceService workspaces;
    @Autowired private ConversationService conversations;
    @Autowired private vip.mate.agent.service.ExternalAgentConversationService externalConversations;
    @Autowired private SkillMapper skills;
    @Autowired private SkillSecretService secrets;
    @Autowired private WikiKnowledgeBaseMapper knowledgeBases;
    @Autowired private WikiPipelineDefinitionMapper pipelineDefinitions;
    @Autowired private WikiPipelineRunMapper pipelineRuns;
    @Autowired private WikiPipelineStepRunMapper pipelineSteps;
    @Autowired private WikiAgentPageTypePermissionMapper pagePermissions;
    @MockBean private GeneratedFileCache generated;
    @MockBean private ChatUploadLocationResolver uploadLocations;
    @TempDir static Path uploadFixture;
    private record Account(UserEntity user, String token, long workspaceId, long agentId, String conversationId) {}
    private Account alice, bob, admin;
    private long bobSkillId, builtinSkillId;
    private long aliceKb, bobKb, aliceDefinition, bobDefinition, aliceRun, bobRun, mismatchedRun, bobPermission, alicePermission, wrongAgentPermission;

    @BeforeAll void fixtures() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        alice = create("audit-alice-" + suffix, "user");
        bob = create("audit-bob-" + suffix, "user");
        admin = create("audit-admin-" + suffix, "admin");
        bobSkillId = skill("audit-private-" + suffix, bob.workspaceId(), false);
        builtinSkillId = skill("audit-builtin-" + suffix, alice.workspaceId(), true);
        secrets.put(bobSkillId, "AUDIT_KEY", "synthetic-local-only");
        Files.writeString(uploadFixture.resolve("preview.html"), "<html>inert upload fixture</html>");
        aliceKb = knowledgeBase(alice); bobKb = knowledgeBase(bob);
        aliceDefinition = definition(aliceKb, alice.agentId()); bobDefinition = definition(bobKb, bob.agentId());
        aliceRun = run(aliceKb, aliceDefinition); bobRun = run(bobKb, bobDefinition);
        // Deliberately inconsistent fixture: listing must constrain both the definition and KB.
        mismatchedRun = run(bobKb, aliceDefinition);
        bobPermission = permission(bobKb, bob.agentId(), "episode");
        alicePermission = permission(aliceKb, alice.agentId(), "episode");
        wrongAgentPermission = permission(aliceKb, bob.agentId(), "pattern");
    }
    private long knowledgeBase(Account account) {
        var kb = new WikiKnowledgeBaseEntity(); kb.setName("audit-" + account.user().getUsername());
        kb.setWorkspaceId(account.workspaceId()); kb.setAgentId(account.agentId()); kb.setStatus("active"); kb.setDeleted(0);
        knowledgeBases.insert(kb); return kb.getId();
    }
    private long definition(long kbId, long agentId) {
        return definition(kbId, agentId, "audit-inert-pipeline");
    }
    private long definition(long kbId, long agentId, String name) {
        var def = new WikiPipelineDefinitionEntity(); def.setKbId(kbId); def.setName(name);
        def.setOwnerAgentId(agentId); def.setTriggerType("page_created"); def.setStepsJson("[]"); def.setEnabled(0);
        pipelineDefinitions.insert(def); return def.getId();
    }
    private long run(long kbId, long definitionId) {
        var run = new WikiPipelineRunEntity(); run.setKbId(kbId); run.setDefinitionId(definitionId);
        run.setStatus("succeeded"); run.setTriggerType("page_created"); run.setTriggerSubject("fixture");
        run.setTriggerBucket(UUID.randomUUID().toString()); run.setOutputJson("{\"sensitive\":\"fixture-only\"}");
        pipelineRuns.insert(run);
        var step = new WikiPipelineStepRunEntity(); step.setRunId(run.getId()); step.setStepId("audit");
        step.setExecutor("llm"); step.setStatus("succeeded"); step.setOutputJson("{\"private\":true}");
        pipelineSteps.insert(step); return run.getId();
    }
    private long permission(long kbId, long agentId, String type) {
        var permission = new WikiAgentPageTypePermissionEntity(); permission.setKbId(kbId); permission.setAgentId(agentId);
        permission.setPageType(type); permission.setCanRead(1); permission.setCanCreate(0);
        permission.setCanUpdate(0); permission.setCanDelete(0); permission.setWritePolicy("deny");
        pagePermissions.insert(permission); return permission.getId();
    }
    @BeforeEach void fileFixtures() {
        when(generated.get("audit-owned-file")).thenReturn(Optional.of(new GeneratedFileCache.Entry(
                "<html>inert fixture</html>".getBytes(), "preview.html", "text/html", Long.MAX_VALUE,
                new GeneratedFileCache.AccessScope(alice.conversationId(), alice.workspaceId()))));
        when(generated.get("audit-legacy-file")).thenReturn(Optional.of(new GeneratedFileCache.Entry(
                "old".getBytes(), "old.txt", "text/plain", Long.MAX_VALUE)));
        when(uploadLocations.resolveCandidateConversationDirs(alice.conversationId())).thenReturn(List.of(uploadFixture));
    }
    private Account create(String username, String role) {
        UserEntity user = new UserEntity(); user.setUsername(username); user.setNickname(username);
        user.setPassword("Test-only-2026-Account"); user.setRole(role);
        user = provisioning.createUserWithDefaultWorkspace(user);
        long ws = personal.getOrCreate(user).getId(); long agent = workspaces.ensureDefaultAgent(ws).getId();
        String conv = "audit-conv-" + UUID.randomUUID();
        conversations.getOrCreateConversation(conv, agent, username, ws);
        ResponseEntity<JsonNode> login = rest.postForEntity("/api/v1/auth/login",
                Map.of("username", username, "password", "Test-only-2026-Account"), JsonNode.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = login.getBody().path("data").path("token").asText(); assertThat(token).isNotBlank();
        return new Account(user, token, ws, agent, conv);
    }
    private long skill(String name, long workspaceId, boolean builtin) {
        SkillEntity skill = new SkillEntity(); skill.setName(name); skill.setSkillType(builtin ? "builtin" : "dynamic");
        skill.setWorkspaceId(workspaceId); skill.setBuiltin(builtin); skill.setEnabled(true);
        skills.insert(skill); return skill.getId();
    }
    private ResponseEntity<JsonNode> request(Account account, HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders(); headers.setBearerAuth(account.token()); headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
    @Test void ordinaryAccountCannotWriteAnyGlobalConfiguration() {
        assertThat(request(alice, HttpMethod.PUT, "/api/v1/settings", Map.of()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.PUT, "/api/v1/security/guard/config", Map.of("enabled", false)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // Disabled payload is a second safety net: no process even if this test ever regresses.
        assertThat(request(alice, HttpMethod.POST, "/api/v1/mcp/servers",
                Map.of("name", "never-executed", "transport", "stdio", "command", "not-executed", "enabled", false))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    @Test void legacyRuntimeRoutesRejectForeignConversationsBeforeAnyModelInvocation() {
        for (var account : List.of(alice, admin)) {
            String root = "/api/v1/agents/" + account.agentId();
            var body = Map.of("conversationId", bob.conversationId(), "message", "never invoke model");
            assertThat(request(account, HttpMethod.POST, root + "/chat", body).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(account, HttpMethod.POST, root + "/execute", body).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(request(account, HttpMethod.GET, root + "/chat/stream?message=test&conversationId=" + bob.conversationId(), null)
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        }
        assertThat(conversations.findByConversationId(bob.conversationId()).getUsername()).isEqualTo(bob.user().getUsername());
    }
    @Test void legacyRuntimeCannotMixTwoOwnAgentsConversationsEither() {
        var other = new vip.mate.agent.model.AgentEntity(); other.setName("audit-other-agent");
        other.setWorkspaceId(alice.workspaceId()); other.setEnabled(true);
        // Use the mapper so no model is created or invoked for this fixture.
        agentMapper.insert(other);
        assertThat(request(alice, HttpMethod.POST, "/api/v1/agents/" + other.getId() + "/chat",
                Map.of("conversationId", alice.conversationId(), "message", "never invoke model"))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    @Test void legacyDefaultConversationsAreCreatedAndReusedOnlyForTheirActualOwner() {
        var aliceIdentity = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(alice.user().getUsername(), "", List.of());
        var bobIdentity = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(bob.user().getUsername(), "", List.of());
        var aliceOrigin = externalConversations.prepare(agentMapper.selectById(alice.agentId()), "default", alice.workspaceId(), aliceIdentity);
        var bobOrigin = externalConversations.prepare(agentMapper.selectById(bob.agentId()), "default", bob.workspaceId(), bobIdentity);
        assertThat(aliceOrigin.conversationId()).isNotEqualTo(bobOrigin.conversationId());
        assertThat(conversations.findByConversationId(aliceOrigin.conversationId()).getUsername()).isEqualTo(alice.user().getUsername());
        assertThat(conversations.findByConversationId(bobOrigin.conversationId()).getWorkspaceId()).isEqualTo(bob.workspaceId());
        var reused = externalConversations.prepare(agentMapper.selectById(alice.agentId()), "default", alice.workspaceId(), aliceIdentity);
        assertThat(reused).isEqualTo(aliceOrigin);
    }
    @Test void legacyRuntimeAlsoChecksOwnerEvenWhenWorkspaceAndAgentMatch() {
        String id = "audit-owner-mismatch-" + UUID.randomUUID();
        conversations.getOrCreateConversation(id, alice.agentId(), bob.user().getUsername(), alice.workspaceId());
        String root = "/api/v1/agents/" + alice.agentId();
        for (String action : List.of("chat", "execute"))
            assertThat(request(alice, HttpMethod.POST, root + "/" + action, Map.of("conversationId", id, "message", "test"))
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.GET, root + "/chat/stream?message=test&conversationId=" + id, null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    @Autowired private vip.mate.agent.repository.AgentMapper agentMapper;
    @Test void wikiPipelineReadsCheckTheChildKnowledgeBaseAndHideForeignSteps() {
        String root = "/api/v1/wiki/knowledge-bases/" + aliceKb;
        var foreignRun = request(alice, HttpMethod.GET, root + "/pipeline-runs/" + bobRun, null);
        assertThat(foreignRun.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(foreignRun.getBody().toString()).doesNotContain("fixture-only", "\"private\"");
        assertThat(request(alice, HttpMethod.GET, root + "/pipelines/" + bobDefinition + "/runs", null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var own = request(alice, HttpMethod.GET, root + "/pipeline-runs/" + aliceRun, null);
        assertThat(own.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(own.getBody().path("data").path("steps").size()).isEqualTo(1);
        var listed = request(alice, HttpMethod.GET, root + "/pipelines/" + aliceDefinition + "/runs", null);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody().path("data").size()).isEqualTo(1);
        assertThat(listed.getBody().toString()).doesNotContain(String.valueOf(mismatchedRun));
        assertThat(request(alice, HttpMethod.GET, root + "/pipeline-runs/9223372036854775800", null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(request(alice, HttpMethod.GET, root + "/pipelines/9223372036854775800/runs", null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }
    @Test void wikiPipelineAndPermissionDeletionCannotUseForeignChildIds() {
        String root = "/api/v1/wiki/knowledge-bases/" + aliceKb;
        assertThat(request(alice, HttpMethod.DELETE, root + "/pipelines/" + bobDefinition, null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(pipelineDefinitions.selectById(bobDefinition)).isNotNull();
        String permissions = root + "/agents/" + alice.agentId() + "/page-type-permissions/";
        assertThat(request(alice, HttpMethod.DELETE, permissions + bobPermission, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.DELETE, permissions + wrongAgentPermission, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(pagePermissions.selectById(bobPermission)).isNotNull();
        assertThat(pagePermissions.selectById(wrongAgentPermission)).isNotNull();
        assertThat(request(alice, HttpMethod.DELETE, permissions + alicePermission, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pagePermissions.selectById(alicePermission)).isNull();
        long ownDelete = definition(aliceKb, alice.agentId(), "audit-delete-only");
        assertThat(request(alice, HttpMethod.DELETE, root + "/pipelines/" + ownDelete, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pipelineDefinitions.selectById(ownDelete)).isNull();
        assertThat(request(alice, HttpMethod.DELETE, permissions + "9223372036854775800", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(request(alice, HttpMethod.DELETE, root + "/pipelines/9223372036854775800", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
    @Test void ordinaryRuntimeReadWorksButAdminConfigurationReadRemainsRestricted() {
        var response = request(alice, HttpMethod.GET, "/api/v1/settings/runtime", null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("data").size()).isEqualTo(3);
        assertThat(request(alice, HttpMethod.GET, "/api/v1/settings", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(admin, HttpMethod.GET, "/api/v1/settings", null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    @Test void foreignConversationCannotBeExtractedIntoPersonalMemory() {
        assertThat(request(alice, HttpMethod.POST, "/api/v1/memory/" + alice.agentId() + "/summarize/" + bob.conversationId(), null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(admin, HttpMethod.POST, "/api/v1/memory/" + admin.agentId() + "/summarize/" + bob.conversationId(), null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    @Test void secretReadWriteAndDeleteCannotReachAnotherAccountOrBuiltin() {
        String path = "/api/v1/skills/" + bobSkillId + "/secrets";
        assertThat(request(alice, HttpMethod.GET, path, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.POST, path, Map.of("key", "AUDIT_KEY", "value", "forbidden-change")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.DELETE, path + "/AUDIT_KEY", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(secrets.getDecrypted(bobSkillId)).containsEntry("AUDIT_KEY", "synthetic-local-only");
        assertThat(request(alice, HttpMethod.GET, "/api/v1/skills/" + builtinSkillId + "/secrets", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(bob, HttpMethod.GET, path, null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    @Test void cronStatusCannotPollAnotherConversationButOwnNewChatRemainsUsable() {
        assertThat(request(alice, HttpMethod.GET, "/api/v1/cron-jobs/active-runs?conversationId=" + bob.conversationId(), null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.GET, "/api/v1/cron-jobs/active-runs?conversationId=" + alice.conversationId(), null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(request(alice, HttpMethod.GET, "/api/v1/cron-jobs/active-runs?conversationId=audit-new-not-created", null)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    @Test void forgedWorkspaceHeaderIsRejectedAndOwnKnowledgeBaseListWorks() {
        HttpHeaders headers = new HttpHeaders(); headers.setBearerAuth(alice.token()); headers.set("X-Workspace-Id", String.valueOf(bob.workspaceId()));
        assertThat(rest.exchange("/api/v1/wiki/knowledge-bases", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(request(alice, HttpMethod.GET, "/api/v1/wiki/knowledge-bases", null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<byte[]> download(Account account, String path) {
        HttpHeaders headers = new HttpHeaders(); headers.setBearerAuth(account.token());
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
    }
    @Test void generatedFileRequiresLoginAndExactOwnerAcrossTheFullFilterChain() {
        String path = "/api/v1/files/generated/audit-owned-file";
        assertThat(rest.getForEntity(path, String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(download(bob, path).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(download(admin, path).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        var response = download(alice, path);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentDisposition().isAttachment()).isTrue();
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
        assertThat(response.getHeaders().getFirst("Content-Security-Policy")).contains("sandbox");
    }
    @Test void legacyFileIsNotClaimedByWhoeverKnowsTheLink() {
        assertThat(download(alice, "/api/v1/files/generated/audit-legacy-file").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(download(admin, "/api/v1/files/generated/audit-legacy-file").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    @Test void uploadedHtmlIsForcedToDownloadAndCannotBeReadByAnotherOrdinaryAccount() {
        String path = "/api/v1/chat/files/" + alice.conversationId() + "/preview.html";
        assertThat(download(bob, path).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(download(admin, path).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        var response = download(alice, path);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentDisposition().isAttachment()).isTrue();
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
    }

    @Test void adminCannotReadAnotherAccountsMessagesOrPersonalMemoryThroughTheirAgent() {
        var response = request(admin, HttpMethod.GET, "/api/v1/conversations/" + alice.conversationId() + "/messages", null);
        // Existing conversation APIs use R.fail business codes rather than HTTP error status.
        assertThat(response.getBody().path("code").asInt()).isEqualTo(403);
        assertThat(response.getBody().path("data").isNull()).isTrue();
        assertThat(request(admin, HttpMethod.GET, "/api/v1/agents/" + alice.agentId() + "/workspace/personal-memory/files", null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
