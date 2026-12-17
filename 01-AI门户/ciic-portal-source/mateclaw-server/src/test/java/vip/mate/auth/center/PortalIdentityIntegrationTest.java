package vip.mate.auth.center;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import vip.mate.auth.model.LoginRequest;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.pat.PersonalAccessTokenService;
import vip.mate.auth.pat.repository.PersonalAccessTokenMapper;
import vip.mate.auth.repository.UserMapper;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.service.PasswordPolicy;
import vip.mate.config.JwtAuthFilter;
import vip.mate.config.MybatisPlusConfig;
import vip.mate.identityclient.IdentityClient;
import vip.mate.kbopen.auth.KbOpenApiAuthFilter;
import vip.mate.workspace.core.service.WorkspaceService;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Uses the portal's current H2 database dialect and the real client migration.
 * This is a persistence/security regression suite, not evidence of real Feishu login. */
@SpringJUnitConfig(PortalIdentityIntegrationTest.Config.class)
@WebAppConfiguration
class PortalIdentityIntegrationTest {
    static final HttpServer CENTER;
    static final AtomicBoolean AVAILABLE=new AtomicBoolean(true),WORKSPACE_FAIL=new AtomicBoolean(false);
    static final AtomicLong EPOCH=new AtomicLong(1);
    static final java.util.concurrent.atomic.AtomicInteger SYNC_MODE=new java.util.concurrent.atomic.AtomicInteger(0);
    static String SYNC_ID=UUID.randomUUID().toString();
    static final String SYNC_EVENT=UUID.randomUUID().toString();
    static {
        try {
            CENTER=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            CENTER.createContext("/oauth2/token",exchange->{
                byte[] body="{\"access_token\":\"test-service-token\",\"token_type\":\"Bearer\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            });
            CENTER.createContext("/api/v1/identity/states:batch",exchange->{
                String input=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
                String id=new com.fasterxml.jackson.databind.ObjectMapper().readTree(input).path("ids").get(0).asText();
                byte[] body=(AVAILABLE.get()?"[{\"id\":\""+id+"\",\"effective\":true,\"credentialEpoch\":"+EPOCH.get()+",\"stateVersion\":"+EPOCH.get()+"}]":"{}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(AVAILABLE.get()?200:503,body.length);exchange.getResponseBody().write(body);exchange.close();
            });
            CENTER.createContext("/api/v1/directory/snapshot",exchange->respond(exchange,200,
                    "{\"snapshotId\":\"fixture-snapshot\",\"cursor\":\""+(SYNC_MODE.get()==4?"2:20":"1:10")+"\",\"nextOffset\":null,\"records\":[{\"kind\":\"USER\",\"data\":{\"id\":\""+SYNC_ID+"\",\"stateVersion\":1,\"displayName\":\"Before\"}}]}"));
            CENTER.createContext("/api/v1/changes",exchange->{
                int mode=SYNC_MODE.get();
                if(mode==2 || mode==3){respond(exchange,mode==2?503:409,"{}");return;}
                String records=mode==1?"[{\"cursor\":11,\"eventId\":\""+SYNC_EVENT+"\",\"entityType\":\"USER\",\"entityId\":\""+SYNC_ID+"\",\"entityVersion\":2,\"changeType\":\"UPDATED\"}]":"[]";
                respond(exchange,200,"{\"records\":"+records+",\"nextCursor\":\""+(mode==1?"1:11":"1:10")+"\"}");
            });
            CENTER.createContext("/api/v1/directory/users/batch",exchange->respond(exchange,200,
                    "[{\"id\":\""+SYNC_ID+"\",\"stateVersion\":2,\"displayName\":\"After\"}]"));
            CENTER.createContext("/api/v1/directory/mdm/persons", exchange ->
                    respond(exchange,AVAILABLE.get()?200:503,"{\"rows\":[{\"id\":\""+SYNC_ID+"\"}],\"total\":1}"));
            CENTER.start();
        }catch(java.io.IOException e){throw new ExceptionInInitializerError(e);}
    }
    static void respond(com.sun.net.httpserver.HttpExchange exchange,int code,String content) throws java.io.IOException {
        byte[] body=content.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(code,body.length);exchange.getResponseBody().write(body);exchange.close();
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){
        p.add("PORTAL_MDM_AUDIT_SECRET",()->"test-fixture-dedicated-client-with-32-characters");
        p.add("mateclaw.identity.sync.enabled",()->"false");
        p.add("mateclaw.identity.mode",()->"user-center");p.add("mateclaw.identity.issuer",()->"http://127.0.0.1:"+CENTER.getAddress().getPort());
        p.add("mateclaw.identity.client-secret",()->"fixture-secret");p.add("mateclaw.identity.directory-secret",()->"fixture-directory-secret");
        p.add("mateclaw.identity.encryption-key",()->"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        p.add("mateclaw.identity.public-base-url",()->"http://localhost:5174");p.add("mateclaw.identity.cookie-secure",()->"false");
    }
    @Configuration @EnableWebMvc @EnableWebSecurity @EnableTransactionManagement
    @MapperScan(basePackageClasses={UserMapper.class,PersonalAccessTokenMapper.class})
    @Import({PortalIdentityConfiguration.class,PortalCipher.class,PortalMappings.class,PortalIdentityState.class,PortalSessionGuard.class,
        PortalRefresh.class,PortalAuthorizedClients.class,PortalAdmissions.class,PortalAdmissionController.class,PortalMdmController.class,PortalDirectoryConsumer.class,PortalDirectoryProjector.class,PortalCredentialRevocations.class,StreamFixture.class,vip.mate.tool.document.GeneratedFileController.class,PortalDelegations.class,PortalScreenshotSupport.class,PortalConnectionCredentials.class,PortalConnectionTickets.class,PortalLiveConnections.class,PortalWebSocketIdentity.class,PortalAsyncConfiguration.class,AuthService.class,vip.mate.auth.service.AuthSessionStore.class,PasswordPolicy.class,JwtAuthFilter.class,PersonalAccessTokenService.class,vip.mate.exception.GlobalExceptionHandler.class})
    static class Config {
        @Bean vip.mate.i18n.I18nService i18nService(){return mock(vip.mate.i18n.I18nService.class);}
        @Bean vip.mate.tool.document.GeneratedFileAccessService generatedFileAccessService(){
            return mock(vip.mate.tool.document.GeneratedFileAccessService.class);}
        @Bean DriverManagerDataSource dataSource(){
            var ds=new DriverManagerDataSource("jdbc:h2:mem:portal_center;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
            String tables="CREATE TABLE mate_user(id BIGINT PRIMARY KEY,username VARCHAR(64) UNIQUE,password VARCHAR(200),nickname VARCHAR(64),avatar VARCHAR(256),email VARCHAR(128),role VARCHAR(32),org_code VARCHAR(100),department VARCHAR(128),job_title VARCHAR(128),must_change_password BOOLEAN,mdm_person_code VARCHAR(64),token_version INT,enabled BOOLEAN,create_time TIMESTAMP,update_time TIMESTAMP,deleted INT);"
                +"CREATE TABLE mate_personal_access_token(id BIGINT PRIMARY KEY,user_id BIGINT,name VARCHAR(100),token_hash VARCHAR(64) UNIQUE,scopes VARCHAR(100),last_used_at TIMESTAMP,expires_at TIMESTAMP,enabled BOOLEAN,create_time TIMESTAMP,update_time TIMESTAMP,deleted INT);"
                +"CREATE TABLE workspace_fixture(id BIGINT PRIMARY KEY,user_id BIGINT);";
            new ResourceDatabasePopulator(new ByteArrayResource(tables.getBytes(StandardCharsets.UTF_8)),new ClassPathResource("db/migration/h2/V185__user_center_client.sql"),new ClassPathResource("db/migration/h2/V186__center_directory_consumer.sql"),new ClassPathResource("db/migration/h2/V187__portal_admission_management.sql"),new ClassPathResource("db/migration/h2/V189__center_directory_cursor_rename.sql")).execute(ds);return ds;
        }
        @Bean com.fasterxml.jackson.databind.ObjectMapper objectMapper(){return new com.fasterxml.jackson.databind.ObjectMapper();}
        @Bean JdbcTemplate jdbcTemplate(DriverManagerDataSource ds){return new JdbcTemplate(ds);}
        @Bean DataSourceTransactionManager transactionManager(DriverManagerDataSource ds){return new DataSourceTransactionManager(ds);}
        @Bean org.apache.ibatis.session.SqlSessionFactory sqlSessionFactory(DriverManagerDataSource ds) throws Exception{
            var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(ds);
            var config=new MybatisConfiguration();config.setMapUnderscoreToCamelCase(true);factory.setConfiguration(config);
            factory.setGlobalConfig(new GlobalConfig().setMetaObjectHandler(new MybatisPlusConfig()));return factory.getObject();
        }
        @Bean org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder passwordEncoder(){return new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder();}
        @Bean vip.mate.tool.document.GeneratedFileCache generatedFiles(){
            var cache=mock(vip.mate.tool.document.GeneratedFileCache.class);
            when(cache.get("fixture-file")).thenReturn(java.util.Optional.of(new vip.mate.tool.document.GeneratedFileCache.Entry(
                    "fixture-content".getBytes(StandardCharsets.UTF_8),"fixture.txt","text/plain",Long.MAX_VALUE)));
            return cache;
        }
        @Bean KbOpenApiAuthFilter kb(){return new KbOpenApiAuthFilter(mock(vip.mate.kbopen.auth.KbApiKeyService.class),mock(vip.mate.kbopen.auth.KbApiKeyRateLimiter.class));}
        @Bean WorkspaceService workspaces(JdbcTemplate jdbc){
            var service=mock(WorkspaceService.class);
            when(service.create(any(),anyLong())).thenAnswer(call->{
                jdbc.update("INSERT INTO workspace_fixture(id,user_id) VALUES (?,?)",System.nanoTime(),call.getArgument(1));
                if(WORKSPACE_FAIL.get()) throw new IllegalStateException("fixture workspace initialization failed");
                return call.getArgument(0);
            });return service;
        }
    }
    @Autowired JdbcTemplate jdbc;@Autowired PortalMappings mappings;@Autowired AuthService auth;
    @Autowired PortalSessionGuard guard;@Autowired org.springframework.security.oauth2.client.OAuth2AuthorizedClientService clients;@Autowired IdentityClient client;
    @org.springframework.web.bind.annotation.RestController
    static class StreamFixture {
        @org.springframework.web.bind.annotation.GetMapping("/api/v1/fixture/stream")
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter stream(){return new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(600_000L);}
    }
    @Autowired PortalDirectoryConsumer consumer;
    @Autowired PortalAdmissions admissions;
    @Autowired PortalDelegations delegations;@Autowired PortalScreenshotSupport screenshots;
    @Autowired PortalConnectionCredentials credentials;@Autowired PortalConnectionTickets tickets;@Autowired PortalLiveConnections live;
    @Autowired PersonalAccessTokenService pats;@Autowired PortalCipher cipher;@Autowired ClientRegistrationRepository registrations;
    @Autowired org.springframework.session.SessionRepository sessions;@Autowired WebApplicationContext context;
    @BeforeEach void reset(){AVAILABLE.set(true);EPOCH.set(1);WORKSPACE_FAIL.set(false);SYNC_MODE.set(0);
        jdbc.update("DELETE FROM PORTAL_SESSION");jdbc.update("DELETE FROM mate_center_directory");jdbc.update("DELETE FROM mate_center_consumed_event");jdbc.update("UPDATE mate_center_sync_state SET sync_cursor=NULL,last_error=NULL WHERE id=1");
        jdbc.update("DELETE FROM mate_center_admission_audit");jdbc.update("DELETE FROM mate_center_authorized_client");jdbc.update("DELETE FROM mate_personal_access_token");jdbc.update("DELETE FROM mate_center_identity");jdbc.update("DELETE FROM workspace_fixture");jdbc.update("DELETE FROM mate_user");
        jdbc.update("INSERT INTO mate_user(id,username,nickname,role,enabled,deleted) VALUES (42,'legacy-name','原账号','admin',true,0)");
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @AfterAll static void stop(){CENTER.stop(0);}
    String existing(){String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO mate_center_identity(center_user_id,user_id,initialized) VALUES (?,42,true)",id);return id;}
    OAuth2AuthenticationToken authentication(String id,String role){
        var token=new OidcIdToken("test-id-token",Instant.now(),Instant.now().plusSeconds(300),Map.of("sub",id,"credential_epoch",1L,"iss","fixture"));
        var person=new PortalOidcUser("legacy-name",42,role,token,null);
        var authentication=new OAuth2AuthenticationToken(person,person.getAuthorities(),"user-center");authentication.setDetails(42L);return authentication;
    }
    void store(OAuth2AuthenticationToken auth){
        var token=new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,"fixture-private-access",Instant.now(),Instant.now().plusSeconds(300));
        clients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("user-center"),auth.getName(),token),auth);
    }
    @Test void importedMappingPreservesBusinessIdNameAndRole(){
        String id=existing();var user=mappings.login(id,"重命名不会改变门户账号");
        assertThat(user.getId()).isEqualTo(42L);assertThat(user.getUsername()).isEqualTo("legacy-name");assertThat(user.getRole()).isEqualTo("admin");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_fixture",Integer.class)).isZero();
        assertThatThrownBy(()->mappings.login(UUID.randomUUID().toString(),"同名用户")).isInstanceOf(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class);
    }
    @Test void generatedDownloadsCannotOutliveIdentityByUsingAnAnonymousOrLegacyTokenUrl() throws Exception {
        var mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/api/v1/files/generated/fixture-file")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/files/generated/fixture-file").param("token","old-jwt")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/files/generated/fixture-file").header("Authorization","Bearer old-jwt"))
                .andExpect(status().isUnauthorized());
        // The real download controller returns bytes to a valid center session,
        // then stops doing so after revocation. Only the file store is a fixture.
        String id=existing();var authentication=authentication(id,"admin");store(authentication);
        mvc.perform(get("/api/v1/files/generated/fixture-file")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(authentication)))
                .andExpect(status().isOk()).andExpect(content().bytes("fixture-content".getBytes(StandardCharsets.UTF_8)));
        EPOCH.set(2);client.state(id,true);
        mvc.perform(get("/api/v1/files/generated/fixture-file")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(authentication)))
                .andExpect(status().isUnauthorized());
    }
    @Test void firstWorkspaceFailureRollsBackAndConcurrentRetryCreatesOnlyOne() throws Exception {
        String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO mate_center_identity(center_user_id) VALUES (?)",id);WORKSPACE_FAIL.set(true);
        assertThatThrownBy(()->mappings.login(id,"测试用户")).hasMessageContaining("initialization failed");
        assertThat(jdbc.queryForObject("SELECT user_id FROM mate_center_identity WHERE center_user_id=?",Long.class,id)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_user",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_fixture",Integer.class)).isZero();WORKSPACE_FAIL.set(false);
        try(var pool=Executors.newFixedThreadPool(8)){
            var calls=new java.util.ArrayList<java.util.concurrent.Future<Long>>();for(int i=0;i<8;i++)calls.add(pool.submit(()->mappings.login(id,"测试用户").getId()));
            var ids=new java.util.HashSet<Long>();for(var call:calls)ids.add(call.get());assertThat(ids).hasSize(1);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_user",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_fixture",Integer.class)).isEqualTo(1);
    }
    @Test void admissionsAreConcurrentIdempotentAndCreateNoBusinessUserBeforeLogin() throws Exception {
        var administrator=authentication(existing(),"admin");String target=UUID.randomUUID().toString();
        try(var pool=Executors.newFixedThreadPool(8)) {
            var calls=new java.util.ArrayList<java.util.concurrent.Future<Map<String,Object>>>();
            for(int i=0;i<8;i++)calls.add(pool.submit(()->admissions.set(administrator,target,true)));
            for(var call:calls)assertThat(call.get()).containsEntry("userId",null).containsEntry("initialized",false);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_admission_audit",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_user",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_fixture",Integer.class)).isZero();
        assertThat(mappings.login(target,"Explicit admission").getRole()).isEqualTo("user");
        var page=admissions.list(administrator,null,1);assertThat((List<?>)page.get("items")).hasSize(1);
        assertThat(page.get("nextAfter")).isNotNull();
    }
    @Test void admissionRevocationCleansCredentialsAndReadmissionCannotReviveThem() {
        var administrator=authentication(existing(),"admin");String target=UUID.randomUUID().toString();
        admissions.set(administrator,target,true);var local=mappings.login(target,"Admitted ordinary user");
        var token=new OidcIdToken("fixture-target",Instant.now(),Instant.now().plusSeconds(300),Map.of("sub",target,"credential_epoch",1L));
        var person=new PortalOidcUser(local.getUsername(),local.getId(),"user",token,null);
        var authentication=new OAuth2AuthenticationToken(person,person.getAuthorities(),"user-center");
        authentication.setDetails(local.getId());SecurityContextHolder.getContext().setAuthentication(authentication);store(authentication);
        var pat=pats.create(local.getId(),"admission-regression",null,null);
        org.springframework.session.Session session=sessions.createSession();
        var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(authentication);
        session.setAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,context);sessions.save(session);
        var evidence=new PortalConnectionCredentials.Credential(target,1,local.getId(),local.getUsername(),session.getId(),null);
        credentials.require(evidence);
        AVAILABLE.set(false);admissions.set(administrator,target,false); // Local denial must work during a center outage.
        assertThat(sessions.findById(session.getId())).isNull();
        OAuth2AuthorizedClient removedClient=clients.loadAuthorizedClient("user-center",local.getUsername());
        assertThat(removedClient).isNull();
        assertThat(jdbc.queryForObject("SELECT enabled FROM mate_personal_access_token WHERE user_id=?",Boolean.class,local.getId())).isFalse();
        AVAILABLE.set(true);admissions.set(administrator,target,true);
        assertThat(mappings.login(target,"Same person").getId()).isEqualTo(local.getId());
        assertThat(pats.findActiveByPlaintext(pat.plaintext())).isEmpty();
        assertThatThrownBy(()->credentials.require(evidence)).isInstanceOf(IdentityClient.Rejected.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_admission_audit",Integer.class)).isEqualTo(3);
    }
    @Test void admissionGrantRequiresCenterAndAuditFailureRollsBackGrant() {
        var administrator=authentication(existing(),"admin");String target=UUID.randomUUID().toString();
        AVAILABLE.set(false);assertThatThrownBy(()->admissions.set(administrator,target,true)).isInstanceOf(IdentityClient.Unavailable.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_identity WHERE center_user_id=?",Integer.class,target)).isZero();
        AVAILABLE.set(true);
        jdbc.execute("ALTER TABLE mate_center_admission_audit ADD CONSTRAINT fixture_audit_failure CHECK(center_user_id <> '"+target+"')");
        try {
            assertThatThrownBy(()->admissions.set(administrator,target,true)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_identity WHERE center_user_id=?",Integer.class,target)).isZero();
        }finally{jdbc.execute("ALTER TABLE mate_center_admission_audit DROP CONSTRAINT fixture_audit_failure");}
        assertThatThrownBy(()->admissions.set(administrator,((PortalOidcUser)administrator.getPrincipal()).getSubject(),false))
                .isInstanceOf(PortalAdmissions.Rejected.class).hasMessageContaining("当前管理员");
    }
    @Test void auditEndpointRequiresCurrentAdminAndKeepsFailuresDistinctFromEmpty() throws Exception {
        String adminId=existing();var administrator=authentication(adminId,"admin");store(administrator);
        var mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        String path="/api/v1/identity/mdm/persons";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        var auth=org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(administrator);
        mvc.perform(get(path).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        mvc.perform(get("/api/v1/identity/mdm/gaps?issue=directory").with(auth)).andExpect(status().isOk());
        AVAILABLE.set(false);
        try { mvc.perform(get(path).with(auth)).andExpect(status().isServiceUnavailable()); }
        finally { AVAILABLE.set(true); }
        jdbc.update("UPDATE mate_user SET role='user' WHERE id=42");
        mvc.perform(get(path).with(auth)).andExpect(status().isForbidden());
    }
    @Test void admissionHttpRequiresApplicationAdminAndCannotGrantRoles() throws Exception {
        String adminId=existing();var administrator=authentication(adminId,"admin");store(administrator);
        var mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();String target=UUID.randomUUID().toString();
        mvc.perform(get("/api/v1/identity/admissions")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/identity/admissions/"+target).contentType("application/json").content("{\"admitted\":true}")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(administrator)))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/identity/admissions/"+target).contentType("application/json").content("{\"admitted\":true,\"userId\":42,\"role\":\"admin\"}")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(administrator)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").doesNotExist()).andExpect(jsonPath("$.data.initialized").value(false));
        assertThat(mappings.login(target,"Cannot elevate role").getRole()).isEqualTo("user");
        jdbc.update("UPDATE mate_user SET role='user' WHERE id=42");
        mvc.perform(get("/api/v1/identity/admissions")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(administrator)))
                .andExpect(status().isForbidden());
        assertThatThrownBy(()->admissions.list(administrator,null,100)).isInstanceOf(PortalAdmissions.Rejected.class);
    }
    @Test void legacyCredentialsAndUnprovenSensitiveReauthenticationAreRejected(){
        assertThat(auth.parseToken("old-jwt")).isNull();assertThat(auth.parseClaims("old-jwt")).isNull();
        assertThatThrownBy(()->auth.login(new LoginRequest())).hasMessageContaining("本地凭证已停用");
        assertThat(auth.renewToken(null)).isNull();
        assertThatThrownBy(()->auth.verifyCurrentUserPassword(42L,"any-password")).hasMessageContaining("再认证证据");
    }
    @Test void credentialsAndSessionAttributesAreEncryptedAndClientRoundTrips(){
        var authentication=authentication(existing(),"admin");store(authentication);
        assertThat(jdbc.queryForObject("SELECT encrypted_tokens FROM mate_center_authorized_client",String.class)).doesNotContain("fixture-private-access");
        assertThat(clients.loadAuthorizedClient("user-center","legacy-name").getAccessToken().getTokenValue()).isEqualTo("fixture-private-access");
        org.springframework.session.Session session=sessions.createSession();session.setAttribute("private-value","fixture-session-secret");sessions.save(session);
        assertThat(new String(jdbc.queryForObject("SELECT attribute_bytes FROM PORTAL_SESSION_ATTRIBUTES WHERE attribute_name='private-value'",byte[].class),StandardCharsets.ISO_8859_1)).doesNotContain("fixture-session-secret");
        assertThat((String)sessions.findById(session.getId()).getAttribute("private-value")).isEqualTo("fixture-session-secret");
        assertThatThrownBy(()->cipher.decrypt(cipher.encrypt("x","one"),"another")).isInstanceOf(IllegalStateException.class);
    }
    @Test void patRemainsRevokedAfterEpochChangesAndLegacyPatCannotBypass(){
        String id=existing();SecurityContextHolder.getContext().setAuthentication(authentication(id,"admin"));var created=pats.create(42L,"fixture",null,null);
        assertThat(pats.findActiveByPlaintext(created.plaintext())).isPresent();
        EPOCH.set(2);
        assertThatThrownBy(()->pats.create(42L,"must-not-revive",null,null)).isInstanceOf(IdentityClient.Rejected.class);
        assertThat(pats.findActiveByPlaintext(created.plaintext())).isEmpty();
        jdbc.update("UPDATE mate_personal_access_token SET center_user_id=NULL,credential_epoch=NULL");
        assertThat(pats.findActiveByPlaintext(created.plaintext())).isEmpty();
    }
    @Test void sessionGuardUsesLocalRoleAndFailsClosedAfterCacheExpiresWithoutDestroyingSession() throws Exception {
        String id=existing();var authentication=authentication(id,"user");store(authentication);
        var req=new MockHttpServletRequest("GET","/api/v1/auth/me");var session=req.getSession();var res=new MockHttpServletResponse();
        SecurityContextHolder.getContext().setAuthentication(authentication);
        guard.doFilter(req,res,(request,response)->{});
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_ADMIN");
        AVAILABLE.set(false);Thread.sleep(15_100);
        var failed=new MockHttpServletResponse();guard.doFilter(req,failed,(request,response)->{throw new AssertionError("Unavailable center must not reach business code");});
        assertThat(failed.getStatus()).isEqualTo(503);assertThat(req.getSession(false)).isSameAs(session);
        AVAILABLE.set(true);EPOCH.set(2);
        var revoked=new MockHttpServletResponse();guard.doFilter(req,revoked,(request,response)->{throw new AssertionError("Old session cannot revive after credential epoch changed");});
        assertThat(revoked.getStatus()).isEqualTo(401);assertThat(req.getSession(false)).isNull();
    }
    @Test void directoryConsumerCommitsCursorWithProjectionRevokesOldEpochAndRebasesVisibility() {
        String id=existing();SYNC_ID=id;
        var authentication=authentication(id,"admin");SecurityContextHolder.getContext().setAuthentication(authentication);store(authentication);
        var pat=pats.create(42L,"consumer-fixture",null,null);
        org.springframework.session.Session source=sessions.createSession();
        var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(authentication);
        source.setAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,context);sessions.save(source);
        consumer.retry();assertThat(consumer.status().get("sync_cursor")).isEqualTo("1:10");
        assertThat(jdbc.queryForObject("SELECT payload FROM mate_center_directory",String.class)).contains("Before");
        EPOCH.set(2);SYNC_MODE.set(1);consumer.retry();consumer.retry();
        assertThat(consumer.status().get("sync_cursor")).isEqualTo("1:11");
        assertThat(jdbc.queryForObject("SELECT payload FROM mate_center_directory",String.class)).contains("After");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_consumed_event",Integer.class)).isEqualTo(1);
        assertThat(pats.findActiveByPlaintext(pat.plaintext())).isEmpty();assertThat(sessions.findById(source.getId())).isNull();
        assertThat((OAuth2AuthorizedClient)clients.loadAuthorizedClient("user-center","legacy-name")).isNull();
        SYNC_MODE.set(2);consumer.retry();assertThat(consumer.status().get("sync_cursor")).isEqualTo("1:11");
        assertThat(consumer.status().get("last_error")).isEqualTo("identity_http_503");
        SYNC_MODE.set(3);consumer.retry();assertThat(consumer.status().get("sync_cursor")).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_directory",Integer.class)).isZero();
        SYNC_MODE.set(4);consumer.retry();assertThat(consumer.status().get("sync_cursor")).isEqualTo("2:20");
        assertThat(consumer.status().get("last_error")).isNull();
        assertThat(pats.findActiveByPlaintext(pat.plaintext())).isEmpty();
    }
    @Test void mvcSseEmitterIsClosedByPeriodicGuardWithoutWaitingForAnotherMessage() throws Exception {
        String id=existing();var authentication=authentication(id,"admin");store(authentication);
        org.springframework.session.Session source=sessions.createSession();
        var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(authentication);
        source.setAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,context);sessions.save(source);
        var servletSession=new org.springframework.mock.web.MockHttpSession(null,source.getId());
        var mvc=MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
        var request=mvc.perform(get("/api/v1/fixture/stream").session(servletSession).accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(authentication)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted()).andReturn();
        EPOCH.set(2);client.state(id,true);live.recheck();
        assertThat(request.getAsyncResult(1000)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        mvc.perform(asyncDispatch(request)).andExpect(status().isUnauthorized());
    }
    @Test void encryptedTurnEvidenceRetainsOriginalEpochAndCannotReviveWithNewLogin() throws Exception {
        String id=existing();org.springframework.session.Session session=sessions.createSession();sessions.save(session);
        var credential=new PortalConnectionCredentials.Credential(id,1,42,"legacy-name",session.getId(),null);
        String proof=delegations.issue(credential);
        var origin=vip.mate.agent.context.ChatOrigin.web("fixture-turn","legacy-name",1L,null,null,42L).withIdentityEvidence(proof)
                .withAgent(9L).withWorkspace(1L,"/fixture").withConversationId("same-turn").withBaseUrl("http://localhost:5174");
        assertThat(proof).doesNotContain(session.getId()).doesNotContain(id);
        assertThat(origin.toString()).doesNotContain(proof);
        var restored=new com.fasterxml.jackson.databind.ObjectMapper().readValue(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(origin),vip.mate.agent.context.ChatOrigin.class);
        assertThat(delegations.require(restored).epoch()).isEqualTo(1);
        EPOCH.set(2);client.state(id,true);
        assertThatThrownBy(()->delegations.require(restored)).isInstanceOf(IdentityClient.Rejected.class);
        assertThatThrownBy(()->screenshots.create(restored.toToolContext())).isInstanceOf(IdentityClient.Rejected.class);
    }
    @Test void screenshotSessionHasOnlyCallersCurrentRoleAndIsReadOnly() throws Exception {
        String id=existing();jdbc.update("UPDATE mate_user SET role='user' WHERE id=42");
        org.springframework.session.Session source=sessions.createSession();sessions.save(source);
        var credential=new PortalConnectionCredentials.Credential(id,1,42,"legacy-name",source.getId(),null);
        var origin=vip.mate.agent.context.ChatOrigin.web("fixture-shot","legacy-name",1L,null,null,42L).withIdentityEvidence(delegations.issue(credential));
        var rendering=screenshots.create(origin.toToolContext());
        var context=(org.springframework.security.core.context.SecurityContext)sessions.findById(rendering.sessionId()).getAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(context.getAuthentication().getName()).isEqualTo("legacy-name");
        assertThat(context.getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
        SecurityContextHolder.setContext(context);
        var request=new MockHttpServletRequest("POST","/api/v1/auth/tokens");var response=new MockHttpServletResponse();
        guard.doFilter(request,response,(req,res)->{throw new AssertionError("Rendering may not create credentials");});
        assertThat(response.getStatus()).isEqualTo(403);
        screenshots.close(rendering);assertThat(sessions.findById(rendering.sessionId())).isNull();
        assertThatThrownBy(()->screenshots.create(vip.mate.agent.context.ChatOrigin.EMPTY.toToolContext())).isInstanceOf(IdentityClient.Rejected.class);
    }
    @Test void delegatedRenderingCannotFollowAReusedUsernameAndRespectsLocalDisable() throws Exception {
        String id=existing();jdbc.update("UPDATE mate_user SET role='user' WHERE id=42");
        org.springframework.session.Session source=sessions.createSession();sessions.save(source);
        var credential=new PortalConnectionCredentials.Credential(id,1,42,"legacy-name",source.getId(),null);
        var origin=vip.mate.agent.context.ChatOrigin.web("rename-render","legacy-name",1L,null,null,42L).withIdentityEvidence(delegations.issue(credential));
        var rendering=screenshots.create(origin.toToolContext());
        var renderContext=(org.springframework.security.core.context.SecurityContext)sessions.findById(rendering.sessionId()).getAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        jdbc.update("UPDATE mate_user SET username='renamed-user' WHERE id=42");
        jdbc.update("INSERT INTO mate_user(id,username,nickname,role,enabled,deleted) VALUES (43,'legacy-name','另一个管理员','admin',true,0)");
        assertThatThrownBy(()->credentials.require(credential)).isInstanceOf(IdentityClient.Rejected.class);
        assertThatThrownBy(()->delegations.require(origin)).isInstanceOf(IdentityClient.Rejected.class);
        SecurityContextHolder.setContext(renderContext);
        var request=new MockHttpServletRequest("GET","/api/v1/auth/me");var response=new MockHttpServletResponse();
        guard.doFilter(request,response,(req,res)->{throw new AssertionError("Old render evidence must not resolve the reused username");});
        assertThat(response.getStatus()).isEqualTo(401);screenshots.close(rendering);
        var fresh=new PortalConnectionCredentials.Credential(id,1,42,"renamed-user",source.getId(),null);
        credentials.require(fresh);
        var freshOrigin=vip.mate.agent.context.ChatOrigin.web("renamed-render","renamed-user",1L,null,null,42L).withIdentityEvidence(delegations.issue(fresh));
        var current=screenshots.create(freshOrigin.toToolContext());
        var currentContext=(org.springframework.security.core.context.SecurityContext)sessions.findById(current.sessionId()).getAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(currentContext.getAuthentication().getName()).isEqualTo("renamed-user");
        assertThat(currentContext.getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
        screenshots.close(current);
        jdbc.update("UPDATE mate_user SET enabled=false WHERE id=42");
        assertThatThrownBy(()->credentials.require(fresh)).isInstanceOf(IdentityClient.Rejected.class);
    }
    @Test void connectionTicketsArePurposeBoundSessionBoundAndConsumedOnlyOnce() throws Exception {
        String id=existing();org.springframework.session.Session session=sessions.createSession();sessions.save(session);
        var evidence=new PortalConnectionCredentials.Credential(id,1,42,"legacy-name",session.getId(),null);
        String ticket=tickets.issueEvidence("talk",evidence);
        var request=new MockHttpServletRequest();request.setSession(new org.springframework.mock.web.MockHttpSession(null,session.getId()));
        assertThatThrownBy(()->tickets.consume("desktop",ticket,request,true)).isInstanceOf(IdentityClient.Rejected.class);
        assertThatThrownBy(()->tickets.consume("talk",ticket,new MockHttpServletRequest(),true)).isInstanceOf(IdentityClient.Rejected.class);
        try(var pool=Executors.newFixedThreadPool(8)) {
            var outcomes=new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for(int i=0;i<8;i++) outcomes.add(pool.submit(()->{try{tickets.consume("talk",ticket,request,true);return true;}catch(IdentityClient.Rejected e){return false;}}));
            int accepted=0;for(var result:outcomes)if(result.get())accepted++;assertThat(accepted).isEqualTo(1);
        }
        assertThatThrownBy(()->tickets.consume("talk",ticket,request,true)).isInstanceOf(IdentityClient.Rejected.class);
    }
    @Test void idleConnectionEndsWhenSessionIsDeletedAndDoesNotDependOnNewMessages() {
        String id=existing();org.springframework.session.Session session=sessions.createSession();sessions.save(session);
        var evidence=new PortalConnectionCredentials.Credential(id,1,42,"legacy-name",session.getId(),null);
        var closed=new AtomicBoolean(false);live.track(evidence,()->closed.set(true));
        sessions.deleteById(session.getId());live.recheck();assertThat(closed).isTrue();
    }
    @Test void nullOriginLogoutRequiresSameOriginDocumentNavigation() throws Exception {
        MockMvc mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(post("/logout").header("Origin","null").header("Sec-Fetch-Site","same-origin")
                .header("Sec-Fetch-Mode","navigate").header("Sec-Fetch-Dest","document"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location",org.hamcrest.Matchers.endsWith("/logout/continue")));
        for(String site:java.util.List.of("cross-site","same-site","none"))
            mvc.perform(post("/logout").header("Origin","null").header("Sec-Fetch-Site",site)
                    .header("Sec-Fetch-Mode","navigate").header("Sec-Fetch-Dest","document"))
                    .andExpect(status().isForbidden());
        mvc.perform(post("/logout").header("Origin","null")).andExpect(status().isForbidden());
        mvc.perform(post("/logout").header("Origin","https://evil.example").header("Sec-Fetch-Site","same-origin")
                .header("Sec-Fetch-Mode","navigate").header("Sec-Fetch-Dest","document"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/logout").header("Origin","null").header("Sec-Fetch-Site","same-origin")
                .header("Sec-Fetch-Mode","cors").header("Sec-Fetch-Dest","empty"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/chat/stream").header("Origin","null").header("Sec-Fetch-Site","same-origin")
                .header("Sec-Fetch-Mode","navigate").header("Sec-Fetch-Dest","document"))
                .andExpect(status().isForbidden());
    }
    @Test void realSecurityChainUsesPkceRejectsOldLoginAndProtectsLogout() throws Exception {
        MockMvc mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/oauth2/authorization/user-center")).andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location",org.hamcrest.Matchers.containsString("code_challenge_method=S256")))
                .andExpect(header().string("Location",org.hamcrest.Matchers.containsString("nonce=")));
        mvc.perform(get("/api/v1/auth/sso/providers")).andExpect(status().isGone());
        mvc.perform(get("/api/v1/auth/csrf").header("Origin","https://untrusted.example")).andExpect(status().isForbidden());
        mvc.perform(post("/logout")).andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location",org.hamcrest.Matchers.endsWith("/logout/continue")));
        mvc.perform(get("/api/v1/auth/me").header("Authorization","Bearer old.jwt.token")).andExpect(status().isUnauthorized());
    }
}
