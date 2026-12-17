package vip.mate.usercenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.Principal;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import vip.mate.usercenter.authentication.EncryptedAuthorizationService;
import vip.mate.usercenter.authentication.PersistentSigningKeys;
import vip.mate.usercenter.authentication.SecretCipher;
import vip.mate.usercenter.identity.IdentityRepository;
import vip.mate.usercenter.identity.IdentityService;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class CenterPersistenceIntegrationTest {
    private static final String CLIENT_SECRET = "test-client-secret-" + UUID.randomUUID();
    private static final TestDatabaseSupport.Handle DB = TestDatabaseSupport.database("center_test");

    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::url);
        r.add("spring.datasource.username", DB::username);
        r.add("spring.datasource.password", DB::password);
        r.add("spring.flyway.locations", TestDatabaseSupport::migrationLocation);
        r.add("user-center.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("user-center.feishu.enabled",()->"true");
        r.add("user-center.feishu.app-id",()->"fixture-app");
        r.add("user-center.feishu.app-secret",()->"fixture-app-secret");
        r.add("user-center.bootstrap-admin", () -> "test-center-admin");
        r.add("user-center.bootstrap-password", () -> "test-administrator-" + UUID.randomUUID());
        for (String key : new String[]{"UC_PORTAL_CLIENT_SECRET", "UC_PORTAL_DIRECTORY_SECRET", "UC_SAMPLE_CLIENT_SECRET", "UC_SAMPLE_DIRECTORY_SECRET"}) {
            r.add(key, () -> CLIENT_SECRET);
        }
    }

    @Autowired vip.mate.usercenter.identity.PortalBindingMigration migration;
    @Autowired org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer<org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext> idTokenCustomizer;
    @Autowired IdentityService identities;
    @Autowired IdentityRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired PersistentSigningKeys keys;
    @Autowired SecretCipher cipher;
    @Autowired EncryptedAuthorizationService authorizations;
    @Autowired RegisteredClientRepository clients;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired SessionRepository<? extends Session> sessions;
    @Autowired vip.mate.usercenter.organization.VersionedDirectoryService imports;
    @Autowired vip.mate.usercenter.organization.DirectoryQueryService directory;
    @Autowired vip.mate.usercenter.application.DirectoryAccess access;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    @org.springframework.transaction.annotation.Transactional
    void organizationAdminSupportsLiteralSearchPaginationAndEscapedContent() throws Exception {
        String prefix = "org-page-" + UUID.randomUUID();
        for (int i = 0; i < 52; i++) {
            jdbc.update("""
                    INSERT INTO uc_org (id,source_system,code,name,parent_code,dimension,
                        active,deleted,source_version,source_digest)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, UUID.randomUUID().toString(), "mdm:ciic", prefix + String.format("-%02d", i),
                    i == 0 ? "<script>literal%_</script>" : "组织" + i, "10000001", "2,1",
                    i != 0, i == 51, 7, "fixture");
        }
        String first = mvc.perform(get("/admin").param("orgQuery", prefix)
                        .with(user("test-center-admin").roles("CENTER_ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(first).contains("共 51 条", "下一页", "&lt;script&gt;literal%_&lt;/script&gt;", "停用", "10000001")
                .doesNotContain("<script>", prefix + "-50", prefix + "-51");
        String second = mvc.perform(get("/admin").param("orgQuery", prefix).param("orgPage", "2")
                        .with(user("test-center-admin").roles("CENTER_ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(second).contains(prefix + "-50", "上一页").doesNotContain("下一页", prefix + "-51");
        String literal = mvc.perform(get("/admin").param("orgQuery", "%_")
                        .with(user("test-center-admin").roles("CENTER_ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(literal).contains("共 1 条", prefix + "-00").doesNotContain(prefix + "-01");
        mvc.perform(get("/admin").with(user("portal-admin").roles("ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test void defaultLoginOffersOnlyCompanyScopeAndClearlyReportsMissingCompanyAdapter() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("公司统一认证尚未配置")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("action=\"/login/upstream/feishu\""))));
        mvc.perform(post("/login/upstream/feishu").with(csrf())).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/admin/authentication-policy").with(user("test-center-admin").roles("CENTER_ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("company"))
                .andExpect(jsonPath("$.upstreamConfigured").value(false)).andExpect(jsonPath("$.businessLoginEnabled").value(false));
    }

    @Test void unconfiguredCompanyCannotMintIdTokenForSyntheticPrincipal() {
        var person=identities.verifiedExternal("test-idtoken","one-app",UUID.randomUUID().toString(),null,"Epoch User",null);
        var principal=User.withUsername(person.id()).password("").roles("PERSON").build();
        var authentication=UsernamePasswordAuthenticationToken.authenticated(principal,null,principal.getAuthorities());
        authentication.setDetails(Map.of(EncryptedAuthorizationService.EPOCH,person.credentialEpoch()));
        var client=clients.findByClientId("portal-web");
        var authorization=OAuth2Authorization.withRegisteredClient(client).principalName(person.id())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).attribute(EncryptedAuthorizationService.EPOCH,person.credentialEpoch()).build();
        var context=org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext.with(
                org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256),
                org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()).registeredClient(client).principal(authentication)
                .authorization(authorization).authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .tokenType(new OAuth2TokenType("id_token")).build();
        identities.setActive(person.id(),false,"fixture-reviewer");identities.setActive(person.id(),true,"fixture-reviewer");
        assertThatThrownBy(()->idTokenCustomizer.customize(context)).isInstanceOf(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class);
    }

    @Test void companyLoginNameLinksToTheExistingMdmPerson() {
        String suffix=UUID.randomUUID().toString().substring(0,8);
        var person=imports.mdmPerson(new vip.mate.usercenter.organization.VersionedDirectoryService.Person(
                "mdm:ciic","P-"+suffix,"iam."+suffix,"MDM Employee",null,null,null,true,false,1L),"fixture-mdm");
        var linked=identities.verifiedExternal("company","iam:fixture","subject-"+suffix,null,"Company Employee",null,"iam."+suffix);
        assertThat(linked.id()).isEqualTo(person.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_external_identity WHERE user_id=?",Integer.class,person.id())).isEqualTo(1);
    }

    @Test void companyLoginNameWithoutMdmPersonIsRejected() {
        String suffix=UUID.randomUUID().toString().substring(0,8);
        assertThatThrownBy(()->identities.verifiedExternal("company","iam:fixture","subject-"+suffix,null,"Company Employee",null,"iam."+suffix))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("未找到有效的门户人员账号，请联系管理员");
    }

    @Test void portalMigrationIsIdempotentRejectsConflictsAndCannotReenableIdentity() {
        String source=UUID.randomUUID().toString(),external=UUID.randomUUID().toString();
        var request=new vip.mate.usercenter.identity.PortalBindingMigration.Import(source,"42","a".repeat(64),"同名账号",true,"feishu-app:fixture-app",
                List.of(new vip.mate.usercenter.identity.PortalBindingMigration.Binding(external,null)));
        var created=migration.apply(request,"fixture-reviewer");
        assertThat(created.category()).isEqualTo("TEST");
        assertThat(migration.apply(request,"fixture-reviewer").id()).isEqualTo(created.id());
        identities.setActive(created.id(),false,"fixture-reviewer");
        assertThat(migration.apply(request,"fixture-reviewer").effective()).isFalse();
        assertThat(identities.verifiedExternal("test-unrelated","app",UUID.randomUUID().toString(),null,"同名账号",null).id()).isNotEqualTo(created.id());
        var changed=new vip.mate.usercenter.identity.PortalBindingMigration.Import(source,"42","b".repeat(64),"同名账号",true,"feishu-app:fixture-app",request.bindings());
        assertThatThrownBy(()->migration.apply(changed,"fixture-reviewer")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        String secondExternal=UUID.randomUUID().toString();
        identities.verifiedExternal("feishu","feishu-app:fixture-app",secondExternal,null,"Another",null);
        var collision=new vip.mate.usercenter.identity.PortalBindingMigration.Import(UUID.randomUUID().toString(),"43","c".repeat(64),"冲突账号",true,"feishu-app:fixture-app",
                List.of(new vip.mate.usercenter.identity.PortalBindingMigration.Binding(external,null),new vip.mate.usercenter.identity.PortalBindingMigration.Binding(secondExternal,null)));
        assertThatThrownBy(()->migration.apply(collision,"fixture-reviewer")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test void concurrentFirstLoginsCreateExactlyOneCenterIdentity() throws Exception {
        String subject=UUID.randomUUID().toString();
        var start=new java.util.concurrent.CountDownLatch(1);
        try (var executor=java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var futures=new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (int i=0;i<4;i++) futures.add(executor.submit(()->{
                start.await();
                return identities.verifiedExternal("test-concurrent","one-app",subject,null,"Concurrent User",null).id();
            }));
            start.countDown();
            var ids=new java.util.HashSet<String>();
            for (var f:futures) ids.add(f.get(10,java.util.concurrent.TimeUnit.SECONDS));
            assertThat(ids).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_external_identity WHERE external_id=?",Integer.class,subject)).isEqualTo(1);
        }
    }

    @Test void uncommittedChangesCannotAdvanceThePublishedCursor() throws Exception {
        long before=jdbc.queryForObject("SELECT value FROM uc_change_clock WHERE id=1",Long.class);
        var allocated=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        try (var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first=executor.submit(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(status->{
                var user=identities.verifiedExternal("test-order","first",UUID.randomUUID().toString(),null,"First",null);
                allocated.countDown();
                try { if (!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Test transaction timed out"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                return user.id();
            }));
            try {
                assertThat(allocated.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                var second=executor.submit(()->identities.verifiedExternal("test-order","second",UUID.randomUUID().toString(),null,"Second",null).id());
                assertThat(jdbc.queryForObject("SELECT value FROM uc_change_clock WHERE id=1",Long.class)).isEqualTo(before);
                assertThat(jdbc.queryForList(TestDatabaseSupport.mysql()
                        ? "SELECT `cursor` FROM uc_change WHERE `cursor`>?" : "SELECT cursor FROM uc_change WHERE cursor>?",before)).isEmpty();
                release.countDown();
                String firstId=first.get(10,java.util.concurrent.TimeUnit.SECONDS);
                String secondId=second.get(10,java.util.concurrent.TimeUnit.SECONDS);
                var events=jdbc.queryForList(TestDatabaseSupport.mysql()
                        ? "SELECT entity_id FROM uc_change WHERE `cursor`>? ORDER BY `cursor`"
                        : "SELECT entity_id FROM uc_change WHERE cursor>? ORDER BY cursor",String.class,before);
                assertThat(events).containsExactly(firstId,secondId);
            } finally { release.countDown(); }
        }
    }

    @Test void centerAdministratorCannotBecomeABusinessLoginIdentity() throws Exception {
        mvc.perform(get("/oauth2/authorize").with(user("center-admin").roles("CENTER_ADMIN"))
                .param("client_id","portal-web").param("response_type","code")
                .param("redirect_uri","http://localhost:18088/login/oauth2/code/user-center").param("scope","openid"))
                .andExpect(status().isForbidden());
    }

    @Test void sourceVersionsRejectConflictsAndOldMessagesCannotResurrectDeletedUsers() {
        String source="test:"+UUID.randomUUID(), code="employee-1";
        var first=new vip.mate.usercenter.organization.VersionedDirectoryService.Person(source,code,"login","Name A",null,null,"department-1",true,false,1L);
        var created=imports.person(first,"test-admin");
        assertThat(imports.person(first,"test-admin").outcome()).isEqualTo("DUPLICATE");
        var conflict=new vip.mate.usercenter.organization.VersionedDirectoryService.Person(source,code,"login","Conflicting",null,null,"department-1",true,false,1L);
        assertThatThrownBy(()->imports.person(conflict,"test-admin")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var deleted=new vip.mate.usercenter.organization.VersionedDirectoryService.Person(source,code,"login","Name B",null,null,"department-1",false,true,2L);
        imports.person(deleted,"test-admin");
        assertThat(imports.person(first,"test-admin").outcome()).isEqualTo("OLDER_IGNORED");
        assertThat(repository.find(created.id()).orElseThrow().effective()).isFalse();
        var restored=new vip.mate.usercenter.organization.VersionedDirectoryService.Person(source,code,"login","Name A",null,null,"department-1",true,false,3L);
        imports.person(restored,"test-admin");
        assertThat(repository.find(created.id()).orElseThrow().credentialEpoch()).isEqualTo(2);
        assertThat(repository.find(created.id()).orElseThrow().displayName()).isEqualTo("Name A");
    }

    @Test void directoryScopeSnapshotAndLateOrganizationsRemainConsistent() {
        String source="test:"+UUID.randomUUID();
        access.update("sample-directory",List.of(source),Set.of("id","displayName","organizationPending"),"test-admin");
        var first=new vip.mate.usercenter.organization.VersionedDirectoryService.Person(source,"person-1","login","Before",null,null,"dept-1",true,false,1L);
        String id=imports.person(first,"test-admin").id();
        var pending=directory.users("sample-directory",List.of(id),10,"").getFirst();
        assertThat(pending).containsEntry("organizationPending",true).doesNotContainKey("email");
        imports.organization(new vip.mate.usercenter.organization.VersionedDirectoryService.Organization(source,"dept-1","Department",null,"management",true,false,1L),"test-admin");
        assertThat(directory.users("sample-directory",List.of(id),10,"").getFirst()).containsEntry("organizationPending",false);
        assertThat(directory.users("portal-directory",List.of(id),10,"")).isEmpty();
        assertThat(directory.states("portal-directory",List.of(id))).isEmpty();
        var snapshot=directory.createSnapshot("sample-directory",1);
        imports.person(new vip.mate.usercenter.organization.VersionedDirectoryService.Person(source,"person-1","login","After",null,null,"dept-1",true,false,2L),"test-admin");
        var immutable=directory.snapshotPage("sample-directory",snapshot.snapshotId(),0,200);
        var userRecords=immutable.records().stream().filter(record->"USER".equals(record.get("kind")))
                .map(record->(Map<?,?>)record.get("data")).toList();
        assertThat(userRecords).hasSize(1);
        assertThat(userRecords.getFirst().get("displayName")).isEqualTo("Before");
        assertThat(directory.changes("sample-directory",snapshot.cursor(),100).records())
                .anySatisfy(row->assertThat(row).containsEntry("entityId",id));
        access.update("sample-directory",List.of(),Set.of("id"),"test-admin");
        assertThat(directory.users("sample-directory",List.of(id),10,"")).isEmpty();
        assertThatThrownBy(()->directory.snapshotPage("sample-directory",snapshot.snapshotId(),0,10))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(()->directory.changes("sample-directory",snapshot.cursor(),10))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test void organizationCyclesAreRejectedWhenMissingParentsArrive() {
        String source="test:"+UUID.randomUUID();
        imports.organization(new vip.mate.usercenter.organization.VersionedDirectoryService.Organization(source,"a","A","b","management",true,false,1L),"test-admin");
        assertThatThrownBy(()->imports.organization(new vip.mate.usercenter.organization.VersionedDirectoryService.Organization(source,"b","B","a","management",true,false,1L),"test-admin"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_org WHERE source_system=?",Integer.class,source)).isEqualTo(1);
    }

    @Test void identityDoesNotMergeOnNameAndReinstatementDoesNotRestoreOldCredentials() {
        String external = UUID.randomUUID().toString();
        var first = identities.verifiedExternal("test-provider", "test-app", external, null, "Same Name", "same@example.invalid");
        var repeated = identities.verifiedExternal("test-provider", "test-app", external, null, "Changed Name", null);
        var other = identities.verifiedExternal("test-provider", "other-app", external, null, "Same Name", "same@example.invalid");
        assertThat(repeated.id()).isEqualTo(first.id());
        assertThat(other.id()).isNotEqualTo(first.id());
        assertThat(first.category()).isEqualTo("TEST");
        var disabled = identities.setActive(first.id(), false, "test-admin");
        var duplicate = identities.setActive(first.id(), false, "test-admin");
        var restored = identities.setActive(first.id(), true, "test-admin");
        assertThat(disabled.credentialEpoch()).isEqualTo(first.credentialEpoch() + 1);
        assertThat(duplicate.stateVersion()).isEqualTo(disabled.stateVersion());
        assertThat(restored.credentialEpoch()).isEqualTo(disabled.credentialEpoch());
        assertThat(restored.stateVersion()).isEqualTo(first.stateVersion() + 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_change WHERE entity_id = ?", Integer.class, first.id())).isEqualTo(3);
    }

    @Test void missingCompanyProvenanceCannotBeSavedAsBusinessAuthorization() {
        var user = identities.verifiedExternal("test-provider", "test-app", UUID.randomUUID().toString(), null, "Token Test", null);
        var principal = User.withUsername(user.id()).password("").roles("PERSON").build();
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities());
        var details = new HashMap<String, Object>(); details.put(EncryptedAuthorizationService.EPOCH, user.credentialEpoch());
        authentication.setDetails(details);
        String token = UUID.randomUUID() + "-private-access-value";
        var auth = OAuth2Authorization.withRegisteredClient(clients.findByClientId("portal-web"))
                .principalName(user.id()).authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(Set.of("openid"))
                .attribute(Principal.class.getName(), authentication)
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, token, Instant.now(), Instant.now().plusSeconds(120), Set.of("openid")))
                .build();
        assertThatThrownBy(()->authorizations.save(auth)).isInstanceOf(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class).hasMessageContaining("provenance");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth2_authorization WHERE id=?",Integer.class,auth.getId())).isZero();
        assertThat(authorizations.findByToken(token,OAuth2TokenType.ACCESS_TOKEN)).isNull();
    }

    @Test void keysPersistAndCipherRejectsTamperingAndContextSwaps() throws Exception {
        var before = keys.loadOrCreate();
        assertThat(keys.loadOrCreate().toPublicJWKSet()).isEqualTo(before.toPublicJWKSet());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_signing_key", Integer.class)).isEqualTo(1);
        String stored = jdbc.queryForObject("SELECT encrypted_jwk FROM uc_signing_key", String.class);
        assertThat(stored).doesNotContain("private", "\"d\"");
        String encrypted = cipher.encrypt("secret-test-value", "test-a");
        assertThat(cipher.decrypt(encrypted, "test-a")).isEqualTo("secret-test-value");
        assertThatThrownBy(() -> cipher.decrypt(encrypted, "test-b")).isInstanceOf(IllegalStateException.class);
        byte[] modified = Base64.getDecoder().decode(encrypted); modified[modified.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(Base64.getEncoder().encodeToString(modified), "test-a")).isInstanceOf(IllegalStateException.class);
        mvc.perform(get("/oauth2/jwks")).andExpect(status().isOk()).andExpect(jsonPath("$.keys[0].d").doesNotExist());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test void jdbcSessionsAreEncryptedAndCanBeReadAgain() {
        SessionRepository raw = sessions;
        Session session = raw.createSession();
        session.setAttribute("test-access-token", "sensitive-session-token");
        raw.save(session);
        Session restored = raw.findById(session.getId());
        assertThat((String) restored.getAttribute("test-access-token")).isEqualTo("sensitive-session-token");
        // Spring Session's MySQL schema uses upper-case table names (Linux MySQL
        // is case-sensitive; PostgreSQL folds to lower case).
        byte[] bytes = jdbc.queryForObject(TestDatabaseSupport.mysql()
                ? "SELECT ATTRIBUTE_BYTES FROM UC_SESSION_ATTRIBUTES WHERE SESSION_PRIMARY_ID = (SELECT PRIMARY_ID FROM UC_SESSION WHERE SESSION_ID = ?) AND ATTRIBUTE_NAME = ?"
                : "SELECT attribute_bytes FROM uc_session_attributes WHERE session_primary_id = (SELECT primary_id FROM uc_session WHERE session_id = ?) AND attribute_name = ?",
                byte[].class, session.getId(), "test-access-token");
        assertThat(new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("sensitive-session-token");
    }

    @Test void clientCredentialsAreIsolatedAndCookieManagementRequiresCsrf() throws Exception {
        String response = mvc.perform(post("/oauth2/token").with(httpBasic("portal-directory", CLIENT_SECRET))
                        .param("grant_type", "client_credentials").param("scope", "directory.read"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(response).path("access_token").asText();
        mvc.perform(post("/oauth2/introspect").with(httpBasic("portal-directory", CLIENT_SECRET)).param("token", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        mvc.perform(post("/oauth2/introspect").with(httpBasic("sample-directory", CLIENT_SECRET)).param("token", token))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/oauth2/revoke").with(httpBasic("sample-directory", CLIENT_SECRET)).param("token", token))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/admin/users").with(user("portal-admin").roles("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/admin/users/missing/status").with(user("center-admin").roles("CENTER_ADMIN"))
                .contentType("application/json").content("{\"active\":false}"))
                .andExpect(status().isForbidden());
    }
}
