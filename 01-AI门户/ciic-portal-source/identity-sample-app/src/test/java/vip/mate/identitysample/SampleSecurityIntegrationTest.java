package vip.mate.identitysample;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import vip.mate.identityclient.IdentityClient;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Client security/storage regression against a fixture HTTP center, not evidence of real upstream login. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class SampleSecurityIntegrationTest {
    private static final Map<String,Long> EPOCHS=new ConcurrentHashMap<>();
    private static final Set<String> DOWN=ConcurrentHashMap.newKeySet();
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final java.util.concurrent.atomic.AtomicInteger SYNC_MODE=new java.util.concurrent.atomic.AtomicInteger();
    private static final String SYNC_ID=UUID.randomUUID().toString(),SYNC_EVENT=UUID.randomUUID().toString();
    private static final HttpServer CENTER=startCenter();
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("sample_test").withUsername("sample_test").withPassword(UUID.randomUUID().toString());
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);
        r.add("identity-sample.issuer",()->"http://127.0.0.1:"+CENTER.getAddress().getPort());
        r.add("identity-sample.client-secret",()->"fixture-client-"+UUID.randomUUID());
        r.add("identity-sample.directory-secret",()->"fixture-directory-"+UUID.randomUUID());
        r.add("identity-sample.encryption-key",()->Base64.getEncoder().encodeToString(new byte[32]));
        r.add("server.servlet.session.cookie.secure",()->false);
        r.add("identity-sample.sync.enabled",()->false);
    }
    private static HttpServer startCenter() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/oauth2/token",e->{
                byte[] body=JSON.writeValueAsBytes(Map.of("access_token","fixture-service-access","expires_in",300));
                e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();
            });
            server.createContext("/api/v1/identity/states:batch",e->{
                String id=JSON.readTree(e.getRequestBody()).path("ids").get(0).asText();
                byte[] body=JSON.writeValueAsBytes(DOWN.contains(id)?Map.of("error","unavailable"):
                        List.of(Map.of("id",id,"effective",true,"credentialEpoch",EPOCHS.getOrDefault(id,1L),"stateVersion",1)));
                e.sendResponseHeaders(DOWN.contains(id)?503:200,body.length);e.getResponseBody().write(body);e.close();
            });
            server.createContext("/api/v1/directory/snapshot",e->{
                byte[] body=JSON.writeValueAsBytes(Map.of("snapshotId","fixture-snapshot","cursor","1:10","records",
                        List.of(Map.of("kind","USER","data",Map.of("id",SYNC_ID,"displayName","Before","stateVersion",1)))));
                e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();
            });
            server.createContext("/api/v1/changes",e->{
                int mode=SYNC_MODE.get();
                byte[] body=JSON.writeValueAsBytes(Map.of("nextCursor","1:11","records",List.of(Map.of(
                        "eventId",SYNC_EVENT,"cursor",11,"entityType","USER","entityId",SYNC_ID,"entityVersion",2,"changeType","UPDATED"))));
                e.sendResponseHeaders(mode==2?503:mode==3?409:200,body.length);e.getResponseBody().write(body);e.close();
            });
            server.createContext("/api/v1/directory/users/batch",e->{
                byte[] body=JSON.writeValueAsBytes(List.of(Map.of("id",SYNC_ID,"displayName","After","stateVersion",2)));
                e.sendResponseHeaders(200,body.length);e.getResponseBody().write(body);e.close();
            });
            server.start();return server;
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
    @AfterAll static void stop() { CENTER.stop(0); }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired EncryptedAuthorizedClients clients;
    @Autowired ClientRegistrationRepository registrations;
    @Autowired IdentityClient identity;
    @Autowired SessionRepository<? extends Session> sessions;
    @Autowired SampleDirectoryConsumer consumer;

    @Test void consumerCursorAndResultsCommitTogetherAndScopeRebuildClearsOldVisibility() {
        consumer.synchronizeOnce();
        assertThat(jdbc.queryForObject("SELECT payload->>'displayName' FROM sample_directory WHERE id=?",String.class,SYNC_ID)).isEqualTo("Before");
        assertThat(consumer.status()).containsEntry("cursor","1:10");
        SYNC_MODE.set(1);consumer.synchronizeOnce();consumer.synchronizeOnce();
        assertThat(jdbc.queryForObject("SELECT payload->>'displayName' FROM sample_directory WHERE id=?",String.class,SYNC_ID)).isEqualTo("After");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sample_consumed_event WHERE event_id=?",Integer.class,SYNC_EVENT)).isEqualTo(1);
        assertThat(consumer.status()).containsEntry("cursor","1:11");
        SYNC_MODE.set(2);consumer.retry();
        assertThat(consumer.status()).containsEntry("cursor","1:11").containsEntry("last_error","identity_http_503");
        SYNC_MODE.set(3);consumer.retry();
        assertThat(consumer.status()).containsEntry("cursor",null).containsEntry("last_error","directory_baseline_required");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sample_directory",Integer.class)).isZero();
        SYNC_MODE.set(0);consumer.retry();
        assertThat(consumer.status()).containsEntry("cursor","1:10").containsEntry("last_error",null);
    }

    private String allow(String role) {
        String id=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sample_user(id,center_user_id,role) VALUES (?,?,?)",UUID.randomUUID().toString(),id,role);
        var token=new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,"private-web-access-"+id,
                Instant.now(),Instant.now().plusSeconds(300),Set.of("openid","profile"));
        var client=new OAuth2AuthorizedClient(registrations.findByRegistrationId("user-center"),id,token,
                new OAuth2RefreshToken("private-refresh-"+id,Instant.now(),Instant.now().plusSeconds(3600)));
        clients.saveAuthorizedClient(client,UsernamePasswordAuthenticationToken.authenticated(id,null,List.of()));
        return id;
    }
    private org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor login(String id,String role,long epoch) {
        return oidcLogin().clientRegistration(registrations.findByRegistrationId("user-center"))
                .idToken(t->t.subject(id).claim("credential_epoch",epoch).claim("name","Fixture user"))
                .authorities(new SimpleGrantedAuthority("ROLE_"+role));
    }
    @Test void localQualificationAndRoleAreAuthoritative() throws Exception {
        String id=allow("USER");
        mvc.perform(get("/api/me").with(login(id,"USER",1))).andExpect(status().isOk())
                .andExpect(jsonPath("$.centerUserId").value(id)).andExpect(jsonPath("$.role").value("USER"));
        // Even an old/misassigned ADMIN claim is replaced by the application's local role.
        mvc.perform(get("/api/admin/overview").with(login(id,"ADMIN",1))).andExpect(status().isForbidden());
        mvc.perform(get("/api/me").with(login(UUID.randomUUID().toString(),"ADMIN",1))).andExpect(status().isUnauthorized());
    }
    @Test void epochsRevokeOldSessionsAndOutagesReturn503() throws Exception {
        String id=allow("USER");EPOCHS.put(id,2L);
        identity.state(id,true);
        mvc.perform(get("/api/me").with(login(id,"USER",1))).andExpect(status().isUnauthorized());
        String offline=allow("USER");DOWN.add(offline);
        mvc.perform(get("/api/me").with(login(offline,"USER",1))).andExpect(status().isServiceUnavailable());
        DOWN.remove(offline);
        mvc.perform(get("/api/me").with(login(offline,"USER",1))).andExpect(status().isOk());
    }
    @Test void credentialsAreEncryptedAndLogoutRequiresCsrf() throws Exception {
        String id=allow("USER");
        var restored=clients.loadAuthorizedClient("user-center",id);
        assertThat(restored.getRefreshToken().getTokenValue()).isEqualTo("private-refresh-"+id);
        String raw=jdbc.queryForObject("SELECT encrypted_tokens FROM sample_authorized_client WHERE principal_name=?",String.class,id);
        assertThat(raw).doesNotContain("private-web-access","private-refresh");
        mvc.perform(post("/logout").with(login(id,"USER",1))).andExpect(status().isForbidden());
        mvc.perform(post("/logout").with(login(id,"USER",1)).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat((OAuth2AuthorizedClient)clients.loadAuthorizedClient("user-center",id)).isNull();
    }
    @SuppressWarnings({"rawtypes","unchecked"})
    @Test void sessionsPersistInTheApplicationDatabaseWithEncryption() {
        SessionRepository raw=sessions;Session session=raw.createSession();session.setAttribute("token","sample-session-secret");raw.save(session);
        Session read=raw.findById(session.getId());assertThat((String)read.getAttribute("token")).isEqualTo("sample-session-secret");
        byte[] bytes=jdbc.queryForObject("SELECT attribute_bytes FROM sample_session_attributes WHERE attribute_name='token'",byte[].class);
        assertThat(new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("sample-session-secret");
    }
    @Test void authorizationRequestsUseTheCenterAndPkce() throws Exception {
        var response=mvc.perform(get("/oauth2/authorization/user-center")).andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String location=response.getHeader("Location");
        assertThat(location).startsWith("http://127.0.0.1:"+CENTER.getAddress().getPort()+"/oauth2/authorize?")
                .contains("client_id=identity-sample","code_challenge=","code_challenge_method=S256","nonce=","state=")
                .doesNotContain("client_secret");
    }
}
