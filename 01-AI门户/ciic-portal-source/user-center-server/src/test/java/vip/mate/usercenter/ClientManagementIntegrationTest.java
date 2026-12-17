package vip.mate.usercenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.application.ClientManagement;
import vip.mate.usercenter.application.ManagedClientRepository;
import vip.mate.usercenter.configuration.AuthorizationConfiguration;
import vip.mate.usercenter.configuration.CenterProperties;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc
class ClientManagementIntegrationTest {
    static final String BOOTSTRAP_SECRET="bootstrap-fixture-"+UUID.randomUUID();
    static final TestDatabaseSupport.Handle DB=TestDatabaseSupport.database("client_management");
    @DynamicPropertySource static void configuration(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",DB::url);r.add("spring.datasource.username",DB::username);r.add("spring.datasource.password",DB::password);
        r.add("spring.flyway.locations",TestDatabaseSupport::migrationLocation);
        r.add("user-center.encryption-key",()->Base64.getEncoder().encodeToString(new byte[32]));
        r.add("user-center.bootstrap-admin",()->"client-fixture-admin");r.add("user-center.bootstrap-password",()->"client-administrator-"+UUID.randomUUID());
        for(String key:List.of("UC_PORTAL_CLIENT_SECRET","UC_PORTAL_DIRECTORY_SECRET","UC_SAMPLE_CLIENT_SECRET","UC_SAMPLE_DIRECTORY_SECRET"))r.add(key,()->BOOTSTRAP_SECRET);
    }
    @Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired JdbcTemplate jdbc;
    @Autowired ClientManagement management;@Autowired ManagedClientRepository clients;@Autowired PasswordEncoder encoder;
    @Autowired PlatformTransactionManager transactions;@Autowired CenterProperties properties;
    @Autowired vip.mate.usercenter.configuration.SqlDialect dialect;
    String id(){return "fixture-"+UUID.randomUUID();}
    ClientManagement.Issued service(){return management.create(new ClientManagement.Create(id(),"Service fixture",ClientManagement.Kind.SERVICE,Set.of(),Set.of("directory.read")),"fixture-admin");}
    String token(ClientManagement.Issued client) throws Exception {
        return json.readTree(mvc.perform(post("/oauth2/token").with(httpBasic(client.application().clientId(),client.clientSecret()))
                .param("grant_type","client_credentials").param("scope","directory.read")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("access_token").asText();
    }
    @Test void administrativeApiRequiresCenterRoleAndCsrfAndNeverListsSecrets() throws Exception {
        var input=new ClientManagement.Create(id(),"API fixture",ClientManagement.Kind.SERVICE,Set.of(),Set.of("directory.read"));String body=json.writeValueAsString(input);
        mvc.perform(post("/api/v1/admin/applications").with(user("portal-admin").roles("ADMIN")).with(csrf()).contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/applications").with(user("center-admin").roles("CENTER_ADMIN")).contentType("application/json").content(body)).andExpect(status().isForbidden());
        var created=mvc.perform(post("/api/v1/admin/applications").with(user("center-admin").roles("CENTER_ADMIN")).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn();
        String secret=json.readTree(created.getResponse().getContentAsString()).path("clientSecret").asText();assertThat(secret).hasSize(64);
        var stored=clients.findByClientId(input.clientId());assertThat(stored.getClientSecret()).doesNotContain(secret);assertThat(encoder.matches(secret,stored.getClientSecret())).isTrue();
        String listing=mvc.perform(get("/api/v1/admin/applications").with(user("center-admin").roles("CENTER_ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(listing).doesNotContain(secret,"clientSecret","{bcrypt}");
        assertThat(jdbc.queryForObject(TestDatabaseSupport.mysql()
                ? "SELECT count(*) FROM uc_application_policy WHERE client_id=? AND JSON_LENGTH(sources)=0"
                : "SELECT count(*) FROM uc_application_policy WHERE client_id=? AND array_to_string(sources,',')=''",Integer.class,input.clientId())).isEqualTo(1);
        assertThat(jdbc.queryForObject(TestDatabaseSupport.mysql()
                ? "SELECT IFNULL(GROUP_CONCAT(result SEPARATOR ','),'') FROM uc_audit WHERE target=?"
                : "SELECT string_agg(result,',') FROM uc_audit WHERE target=?",String.class,input.clientId())).doesNotContain(secret);
    }
    @Test void rotationInvalidatesOldSecretAndAllOldServiceGrants() throws Exception {
        var first=service();String access=token(first);var rotated=management.rotate(first.application().clientId(),new ClientManagement.Rotate(1L),"fixture-admin");
        mvc.perform(post("/oauth2/token").with(httpBasic(first.application().clientId(),first.clientSecret())).param("grant_type","client_credentials")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/directory/users").header("Authorization","Bearer "+access)).andExpect(status().isUnauthorized());
        mvc.perform(post("/oauth2/introspect").with(httpBasic(rotated.application().clientId(),rotated.clientSecret())).param("token",access)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        assertThat(token(rotated)).isNotBlank();
    }
    @Test void disableAndReenableNeverReviveExistingGrants() throws Exception {
        var client=service();String access=token(client);String id=client.application().clientId();
        management.status(id,new ClientManagement.Status(1L,false),"fixture-admin");assertThat(clients.findByClientId(id)).isNull();
        mvc.perform(post("/oauth2/token").with(httpBasic(id,client.clientSecret())).param("grant_type","client_credentials")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/directory/users").header("Authorization","Bearer "+access)).andExpect(status().isUnauthorized());
        management.status(id,new ClientManagement.Status(2L,true),"fixture-admin");
        mvc.perform(get("/api/v1/directory/users").header("Authorization","Bearer "+access)).andExpect(status().isUnauthorized());
        assertThat(token(client)).isNotBlank();
    }
    @Test void invalidScopesAndCallbacksCannotCreateAClient() throws Exception {
        for(var input:List.of(
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.LOGIN,Set.of("http://example.com/callback"),Set.of("openid")),
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.LOGIN,Set.of("https://example.com/callback#fragment"),Set.of("openid")),
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.LOGIN,Set.of("https://user:pass@example.com/callback"),Set.of("openid")),
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.LOGIN,Set.of("https://example.com/*"),Set.of("openid")),
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.LOGIN,Set.of("http://localhost/callback"),Set.of("directory.read")),
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.SERVICE,Set.of("http://localhost/callback"),Set.of("directory.read")),
                new ClientManagement.Create(id(),"bad",ClientManagement.Kind.SERVICE,Set.of(),Set.of("admin")))){
            mvc.perform(post("/api/v1/admin/applications").with(user("center-admin").roles("CENTER_ADMIN")).with(csrf()).contentType("application/json").content(json.writeValueAsString(input))).andExpect(status().isBadRequest());
            assertThat(clients.includingDisabled(input.clientId())).isNull();
        }
    }
    @Test void concurrentRotationsHaveExactlyOneWinnerAndStaleEditsCannotOverwriteIt() throws Exception {
        var client=service();String id=client.application().clientId();var ready=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<Object> rotate=()->{ready.await();try{return management.rotate(id,new ClientManagement.Rotate(1L),"fixture-admin");}catch(ResponseStatusException e){return e.getStatusCode().value();}};
            var one=pool.submit(rotate);var two=pool.submit(rotate);ready.countDown();var results=List.of(one.get(5,TimeUnit.SECONDS),two.get(5,TimeUnit.SECONDS));
            assertThat(results.stream().filter(ClientManagement.Issued.class::isInstance).count()).isEqualTo(1);assertThat(results).contains(409);
        }
        assertThat(management.get(id).version()).isEqualTo(2);
        assertThatThrownBy(()->management.edit(id,new ClientManagement.Edit(1L,"stale",Set.of(),Set.of("directory.read")),"fixture-admin")).isInstanceOf(ResponseStatusException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM uc_audit WHERE target=? AND action='application.secret.rotated'",Integer.class,id)).isEqualTo(1);
    }
    @Test void auditFailureRollsBackSecretAndVersionTogether() throws Exception {
        var client=service();String id=client.application().clientId();
        if(TestDatabaseSupport.mysql()){
            jdbc.execute("CREATE TRIGGER reject_fixture_rotation BEFORE INSERT ON uc_audit FOR EACH ROW BEGIN IF NEW.action='application.secret.rotated' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture audit failure'; END IF; END");
            try{assertThatThrownBy(()->management.rotate(id,new ClientManagement.Rotate(1L),"fixture-admin")).isInstanceOf(org.springframework.dao.DataAccessException.class);}
            finally{jdbc.execute("DROP TRIGGER reject_fixture_rotation");}
        }else{
            jdbc.execute("CREATE FUNCTION reject_fixture_rotation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.action='application.secret.rotated' THEN RAISE EXCEPTION 'fixture audit failure'; END IF; RETURN NEW; END $$");
            jdbc.execute("CREATE TRIGGER reject_fixture_rotation BEFORE INSERT ON uc_audit FOR EACH ROW EXECUTE FUNCTION reject_fixture_rotation()");
            try{assertThatThrownBy(()->management.rotate(id,new ClientManagement.Rotate(1L),"fixture-admin")).isInstanceOf(org.springframework.dao.DataAccessException.class);}
            finally{jdbc.execute("DROP TRIGGER reject_fixture_rotation ON uc_audit");jdbc.execute("DROP FUNCTION reject_fixture_rotation()");}
        }
        assertThat(management.get(id).version()).isEqualTo(1);assertThat(token(client)).isNotBlank();
    }
    @Test void tokenAuthenticationWaitsForConcurrentRotationBeforeCheckingOldSecret() throws Exception {
        var client=service();String id=client.application().clientId();var future=new AtomicReference<Future<Integer>>();
        try(var pool=Executors.newSingleThreadExecutor()){
            new TransactionTemplate(transactions).executeWithoutResult(status->{
                jdbc.queryForList("SELECT l.registered_client_id FROM uc_client_lifecycle l JOIN oauth2_registered_client c ON c.id=l.registered_client_id WHERE c.client_id=? "
                        + (TestDatabaseSupport.mysql()?"FOR UPDATE":"FOR UPDATE OF l"),id);
                future.set(pool.submit(()->mvc.perform(post("/oauth2/token").with(httpBasic(id,client.clientSecret())).param("grant_type","client_credentials")).andReturn().getResponse().getStatus()));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);boolean blocked=false;
                while(System.nanoTime()<deadline){
                    if(!TestDatabaseSupport.mysql())jdbc.queryForList("SELECT pg_stat_clear_snapshot()");
                    blocked=TestDatabaseSupport.mysql()
                            ? jdbc.queryForObject("SELECT count(*) FROM performance_schema.data_lock_waits",Integer.class)>0
                            : jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE '%FOR SHARE OF l%'",Integer.class)>0;
                    if(blocked)break;try{Thread.sleep(10);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
                }
                assertThat(blocked).as("HTTP admission must wait before client-secret authentication").isTrue();
                management.rotate(id,new ClientManagement.Rotate(1L),"fixture-admin");
            });
            assertThat(future.get().get(5,TimeUnit.SECONDS)).isEqualTo(401);
        }
    }
    @Test void initializerCannotRestoreDisabledClientOrItsBootstrapSecret() throws Exception {
        var first=service();String id=first.application().clientId();var rotated=management.rotate(id,new ClientManagement.Rotate(1L),"fixture-admin");
        management.status(id,new ClientManagement.Status(2L,false),"fixture-admin");
        var stale=new CenterProperties(properties.issuer(),properties.encryptionKey(),properties.bootstrapAdmin(),properties.bootstrapPassword(),properties.feishu(),properties.company(),
                List.of(new CenterProperties.Client(id,first.clientSecret(),List.of(),List.of("directory.read"))));
        org.springframework.boot.ApplicationRunner initializer=org.springframework.test.util.ReflectionTestUtils.invokeMethod(new AuthorizationConfiguration(),"initialize",stale,jdbc,dialect,encoder,clients,transactions);
        initializer.run(new DefaultApplicationArguments());
        assertThat(management.get(id).enabled()).isFalse();assertThat(management.get(id).version()).isEqualTo(3);
        var persisted=clients.includingDisabled(id);assertThat(encoder.matches(rotated.clientSecret(),persisted.getClientSecret())).isTrue();assertThat(encoder.matches(first.clientSecret(),persisted.getClientSecret())).isFalse();
    }
    @Test void concurrentInitializersCreateOneRegistrationWithoutRestoringStaleState() throws Exception {
        String id=id();var configured=new CenterProperties(properties.issuer(),properties.encryptionKey(),properties.bootstrapAdmin(),properties.bootstrapPassword(),properties.feishu(),properties.company(),
                List.of(new CenterProperties.Client(id,BOOTSTRAP_SECRET,List.of(),List.of("directory.read"))));
        org.springframework.boot.ApplicationRunner initializer=org.springframework.test.util.ReflectionTestUtils.invokeMethod(new AuthorizationConfiguration(),"initialize",configured,jdbc,dialect,encoder,clients,transactions);
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<Boolean> run=()->{start.await();initializer.run(new DefaultApplicationArguments());return true;};var one=pool.submit(run);var two=pool.submit(run);start.countDown();
            assertThat(one.get(5,TimeUnit.SECONDS)).isTrue();assertThat(two.get(5,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth2_registered_client WHERE client_id=?",Integer.class,id)).isEqualTo(1);
        assertThat(management.get(id).version()).isEqualTo(1);assertThat(management.get(id).enabled()).isTrue();
    }
}
