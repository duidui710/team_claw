package vip.mate.usercenter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vip.mate.usercenter.authentication.*;
import vip.mate.usercenter.change.ChangeLog;
import vip.mate.usercenter.configuration.CenterProperties;
import vip.mate.usercenter.identity.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Test-only company adapter + actual SAS/JDBC protocol. This is not corporate-login acceptance. */
@SpringBootTest @AutoConfigureMockMvc
@Import(AuthenticationProvenanceIntegrationTest.Fixture.class)
class AuthenticationProvenanceIntegrationTest {
    static final String SECRET="protocol-test-secret-"+UUID.randomUUID();
    static final String DOMAIN="company:protocol-fixture";
    static final String REDIRECT="http://localhost:18088/login/oauth2/code/user-center";
    static final AtomicInteger RESOLVED=new AtomicInteger();
    static final TestDatabaseSupport.Handle DB=TestDatabaseSupport.database("provenance_test");
    @DynamicPropertySource static void configuration(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",DB::url);r.add("spring.datasource.username",DB::username);r.add("spring.datasource.password",DB::password);
        r.add("spring.flyway.locations",TestDatabaseSupport::migrationLocation);
        r.add("user-center.encryption-key",()->Base64.getEncoder().encodeToString(new byte[32]));
        r.add("user-center.bootstrap-admin",()->"fixture-admin");r.add("user-center.bootstrap-password",()->"fixture-administrator-password-"+UUID.randomUUID());
        r.add("user-center.feishu.enabled",()->"false");r.add("UC_COOKIE_SECURE",()->"false");
        r.add("UC_PORTAL_LOGOUT_REDIRECT",()->"https://portal.example.test/portal/login");
        for(String name:List.of("UC_PORTAL_CLIENT_SECRET","UC_PORTAL_DIRECTORY_SECRET","UC_SAMPLE_CLIENT_SECRET","UC_SAMPLE_DIRECTORY_SECRET"))r.add(name,()->SECRET);
    }
    @TestConfiguration static class Fixture {
        @Bean UpstreamIdentityProvider fixtureCompany(){return adapter("company",DOMAIN);}
    }
    static UpstreamIdentityProvider adapter(String id,String domain){return new UpstreamIdentityProvider(){
        public String id(){return id;}public String identityDomain(){return domain;}public String displayName(){return "测试替身";}
        public String authorizeUrl(String state){return "https://fixture.invalid/auth?state="+state;}
        public ExternalIdentity resolve(String code){RESOLVED.incrementAndGet();return new ExternalIdentity(id,domain,code,null,"Protocol fixture",null,null);}
    };}
    @Autowired AuthenticationPolicy policy;@Autowired IdentityService identities;@Autowired IdentityRepository repository;
    @Autowired EncryptedAuthorizationService authorizations;@Autowired RegisteredClientRepository clients;@Autowired SecretCipher cipher;
    @Autowired JdbcTemplate jdbc;@Autowired ChangeLog changes;@Autowired PlatformTransactionManager transactions;
    @Autowired CenterProperties properties;@Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired JwtDecoder decoder;
    @Autowired SessionRepository sessions;
    @Autowired vip.mate.usercenter.application.ClientManagement clientManagement;
    @Autowired org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer<org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext> customizer;
    @Test void portalLogoutUsesCenterCsrfAndReturnsToPortal() throws Exception {
        mvc.perform(get("/logout/continue"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"portal\" value=\"1\"")));
        mvc.perform(post("/logout").param("portal", "1").with(csrf()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://portal.example.test/portal/login?loggedOut=1"));
        mvc.perform(post("/logout").with(csrf()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/login"));
    }
    @AfterEach void restoreConfiguration(){policy.activate();SecurityContextHolder.clearContext();RESOLVED.set(0);}
    AuthenticationPolicy unconfigured(){return new AuthenticationPolicy(jdbc,repository,changes,transactions,properties,new MockEnvironment(),List.of());}
    /** Detects a peer transaction blocked on a row lock (pg_stat_activity on PostgreSQL, data_lock_waits on MySQL). */
    boolean lockedPeerTransaction(){
        if(TestDatabaseSupport.mysql())return jdbc.queryForObject("SELECT count(*) FROM performance_schema.data_lock_waits",Integer.class)>0;
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE '%uc_authentication_policy%FOR UPDATE%'",Integer.class)>0;
    }
    AuthenticationPolicy laboratory(){var environment=new MockEnvironment();environment.setActiveProfiles("feishu-lab");return new AuthenticationPolicy(jdbc,repository,changes,transactions,properties,environment,List.of(adapter("feishu","feishu-app:fixture")));}
    record Person(CenterUser user,UsernamePasswordAuthenticationToken authentication){}
    Person person(){
        String external=UUID.randomUUID().toString();var user=identities.verifiedExternal("company",DOMAIN,external,null,"Protocol fixture",null);
        var principal=User.withUsername(user.id()).password("").roles("PERSON").build();
        var auth=UsernamePasswordAuthenticationToken.authenticated(principal,null,principal.getAuthorities());
        auth.setDetails(policy.evidence(user.id(),new UpstreamIdentityProvider.ExternalIdentity("company",DOMAIN,external,null,"Fixture",null,null),policy.generation("company")));
        return new Person(user,auth);
    }
    OAuth2Authorization authorization(Person person,String token){return OAuth2Authorization.withRegisteredClient(clients.findByClientId("portal-web"))
            .principalName(person.user().id()).authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizedScopes(Set.of("openid","profile"))
            .attribute(Principal.class.getName(),person.authentication())
            .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,token,Instant.now(),Instant.now().plusSeconds(300),Set.of("openid","profile"))).build();}
    String parameter(String location,String name){
        String query=URI.create(location).getRawQuery();if(query==null)throw new AssertionError("Missing redirect query");
        return java.util.Arrays.stream(query.split("&")).map(part->part.split("=",2)).filter(parts->parts[0].equals(name))
                .map(parts->URLDecoder.decode(parts.length==2?parts[1]:"",StandardCharsets.UTF_8)).findFirst().orElseThrow();
    }
    record Code(String value,String verifier,String nonce){}
    Code authorize(Person person) throws Exception {
        String verifier=UUID.randomUUID()+UUID.randomUUID().toString();String state=UUID.randomUUID().toString();
        String nonce=UUID.randomUUID().toString();
        String challenge=Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        var result=mvc.perform(get("/oauth2/authorize").with(authentication(person.authentication()))
                .queryParam("client_id","portal-web").queryParam("response_type","code").queryParam("redirect_uri",REDIRECT).queryParam("scope","openid profile")
                .queryParam("state",state).queryParam("nonce",nonce).queryParam("code_challenge",challenge).queryParam("code_challenge_method","S256"))
                .andExpect(status().isFound()).andReturn();
        String location=result.getResponse().getHeader("Location");assertThat(parameter(location,"state")).isEqualTo(state);
        return new Code(parameter(location,"code"),verifier,nonce);
    }
    JsonNode exchange(Code code) throws Exception {
        return json.readTree(mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET))
                .param("grant_type","authorization_code").param("code",code.value()).param("redirect_uri",REDIRECT).param("code_verifier",code.verifier()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    @Test void authorizationCodeUserInfoRefreshRotationAndEpochRevocationUseRealProtocol() throws Exception {
        var person=person();var code=authorize(person);var tokens=exchange(code);
        var id=decoder.decode(tokens.path("id_token").asText());assertThat(id.getSubject()).isEqualTo(person.user().id());
        assertThat(id.getAudience()).containsExactly("portal-web");assertThat(((Number)id.getClaims().get("credential_epoch")).longValue()).isEqualTo(person.user().credentialEpoch());
        assertThat(id.getClaims()).doesNotContainKey("auth_time");
        assertThat(id.getClaimAsString("nonce")).isEqualTo(code.nonce());
        String access=tokens.path("access_token").asText(),refresh=tokens.path("refresh_token").asText();
        mvc.perform(get("/userinfo")).andExpect(status().isUnauthorized());
        mvc.perform(get("/userinfo").header("Authorization","Bearer "+tokens.path("id_token").asText())).andExpect(status().isUnauthorized());
        mvc.perform(get("/userinfo").header("Authorization","Bearer "+access)).andExpect(status().isOk()).andExpect(jsonPath("$.sub").value(person.user().id()));
        mvc.perform(post("/userinfo").header("Authorization","Bearer "+access)).andExpect(status().isOk()).andExpect(jsonPath("$.sub").value(person.user().id()));
        var renewed=json.readTree(mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET)).param("grant_type","refresh_token").param("refresh_token",refresh))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(renewed.path("refresh_token").asText()).isNotBlank().isNotEqualTo(refresh);
        assertThat(decoder.decode(renewed.path("id_token").asText()).getSubject()).isEqualTo(person.user().id());
        mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET)).param("grant_type","refresh_token").param("refresh_token",refresh))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/oauth2/token").with(httpBasic("identity-sample",SECRET)).param("grant_type","refresh_token").param("refresh_token",renewed.path("refresh_token").asText()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/oauth2/introspect").with(httpBasic("portal-web",SECRET)).param("token",renewed.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        identities.setActive(person.user().id(),false,"fixture-reviewer");identities.setActive(person.user().id(),true,"fixture-reviewer");
        mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET)).param("grant_type","refresh_token").param("refresh_token",renewed.path("refresh_token").asText()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/oauth2/introspect").with(httpBasic("portal-web",SECRET)).param("token",renewed.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
    }
    @Test void clientRotationRevokesCodesRefreshAndUserInfoAndNewCredentialsStillCompleteOidc() throws Exception {
        var original=clients.findByClientId("portal-web");var person=person();var oldTokens=exchange(authorize(person));var unused=authorize(person);
        try{
            var view=clientManagement.get("portal-web");var rotated=clientManagement.rotate("portal-web",new vip.mate.usercenter.application.ClientManagement.Rotate(view.version()),"fixture-admin");
            mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET)).param("grant_type","authorization_code").param("code",unused.value()).param("redirect_uri",REDIRECT).param("code_verifier",unused.verifier()))
                    .andExpect(status().isUnauthorized());
            mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",rotated.clientSecret())).param("grant_type","authorization_code").param("code",unused.value()).param("redirect_uri",REDIRECT).param("code_verifier",unused.verifier()))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",rotated.clientSecret())).param("grant_type","refresh_token").param("refresh_token",oldTokens.path("refresh_token").asText()))
                    .andExpect(status().isBadRequest());
            mvc.perform(get("/userinfo").header("Authorization","Bearer "+oldTokens.path("access_token").asText())).andExpect(status().isUnauthorized());
            var fresh=authorize(person);
            var tokens=json.readTree(mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",rotated.clientSecret())).param("grant_type","authorization_code").param("code",fresh.value()).param("redirect_uri",REDIRECT).param("code_verifier",fresh.verifier()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            mvc.perform(get("/userinfo").header("Authorization","Bearer "+tokens.path("access_token").asText())).andExpect(status().isOk()).andExpect(jsonPath("$.sub").value(person.user().id()));
            clientManagement.edit("portal-web",new vip.mate.usercenter.application.ClientManagement.Edit(rotated.application().version(),original.getClientName(),Set.of("http://localhost:18089/changed-callback"),Set.of("openid","profile")),"fixture-admin");
            mvc.perform(get("/userinfo").header("Authorization","Bearer "+tokens.path("access_token").asText())).andExpect(status().isUnauthorized());
            mvc.perform(get("/oauth2/authorize").with(authentication(person.authentication())).queryParam("client_id","portal-web").queryParam("response_type","code").queryParam("redirect_uri",REDIRECT).queryParam("scope","openid profile"))
                    .andExpect(status().isBadRequest());
        }finally{
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status->{
                jdbc.queryForList("SELECT registered_client_id FROM uc_client_lifecycle WHERE registered_client_id=? FOR UPDATE",original.getId());
                clients.save(original);jdbc.update("UPDATE uc_client_lifecycle SET version=version+1 WHERE registered_client_id=?",original.getId());
            });
        }
    }
    @Test void pkceFailureAndReusedAuthorizationCodeAreRejected() throws Exception {
        var wrong=authorize(person());
        mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET)).param("grant_type","authorization_code").param("code",wrong.value())
                .param("redirect_uri",REDIRECT).param("code_verifier","wrong-verifier-"+UUID.randomUUID()+UUID.randomUUID()))
                .andExpect(status().isBadRequest());
        var code=authorize(person());exchange(code);
        mvc.perform(post("/oauth2/token").with(httpBasic("portal-web",SECRET)).param("grant_type","authorization_code").param("code",code.value())
                .param("redirect_uri",REDIRECT).param("code_verifier",code.verifier())).andExpect(status().isBadRequest());
    }
    @Test void verifiedAuthorizationIsEncryptedAndLegacyMissingProvenanceIsRejected() throws Exception {
        var person=person();String token="fixture-access-"+UUID.randomUUID();var original=authorization(person,token);authorizations.save(original);
        assertThat(authorizations.findByToken(token,OAuth2TokenType.ACCESS_TOKEN).getPrincipalName()).isEqualTo(person.user().id());
        String encrypted=jdbc.queryForObject("SELECT attributes FROM oauth2_authorization WHERE id=?",String.class,original.getId());
        assertThat(encrypted).doesNotContain(person.user().id(),DOMAIN);
        assertThat(jdbc.queryForObject("SELECT access_token_value FROM oauth2_authorization WHERE id=?",String.class,original.getId())).doesNotContain(token);
        JsonNode tree=json.readTree(cipher.decrypt(encrypted,"authorization:"+original.getId()+":attributes"));removeProvenance(tree);
        jdbc.update("UPDATE oauth2_authorization SET attributes=? WHERE id=?",cipher.encrypt(json.writeValueAsString(tree),"authorization:"+original.getId()+":attributes"),original.getId());
        assertThat(authorizations.findById(original.getId())).isNull();assertThat(authorizations.findByToken(token,OAuth2TokenType.ACCESS_TOKEN)).isNull();
    }
    static void removeProvenance(JsonNode node){
        if(node.isObject()){
            ((com.fasterxml.jackson.databind.node.ObjectNode)node).remove(List.of(AuthenticationPolicy.GENERATION,AuthenticationPolicy.PROVIDER,AuthenticationPolicy.DOMAIN,AuthenticationPolicy.SUBJECT,AuthenticationPolicy.MODE));
            node.elements().forEachRemaining(AuthenticationProvenanceIntegrationTest::removeProvenance);
        }else if(node.isArray())node.elements().forEachRemaining(AuthenticationProvenanceIntegrationTest::removeProvenance);
    }
    @Test void idTokenSubjectComesFromTheVerifiedGrantAndCannotUpgradeAnOldEpoch() {
        var person=person();var original=authorization(person,"fixture-"+UUID.randomUUID());authorizations.save(original);
        var stored=authorizations.findById(original.getId());
        var clientPrincipal=UsernamePasswordAuthenticationToken.authenticated("portal-web",null,List.of());
        var context=org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext.with(
                org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256),
                org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()).registeredClient(clients.findByClientId("portal-web")).principal(clientPrincipal)
                .authorization(stored).authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN).tokenType(new OAuth2TokenType("id_token")).build();
        customizer.customize(context);assertThat(context.getClaims().build().getSubject()).isEqualTo(person.user().id());
        identities.setActive(person.user().id(),false,"fixture-reviewer");identities.setActive(person.user().id(),true,"fixture-reviewer");
        assertThatThrownBy(()->customizer.customize(context)).isInstanceOf(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class);
    }
    @Test void wrongProviderDomainOrExternalSubjectCannotReuseAnActiveIdentity() {
        var person=person();var second=person();
        Map<String,Object> evidence=new HashMap<>((Map<String,Object>)person.authentication().getDetails());
        assertThat(policy.valid(person.user().id(),evidence)).isTrue();
        for(var entry:Map.of(AuthenticationPolicy.PROVIDER,"feishu",AuthenticationPolicy.DOMAIN,"company:other",AuthenticationPolicy.SUBJECT,
                ((Map<?,?>)second.authentication().getDetails()).get(AuthenticationPolicy.SUBJECT)).entrySet()){
            var altered=new HashMap<>(evidence);altered.put(entry.getKey(),entry.getValue());assertThat(policy.valid(person.user().id(),altered)).isFalse();
        }
    }
    @Test void unsupportedForcedReauthenticationRequestsAreExplicitlyRejected() throws Exception {
        var person=person();
        mvc.perform(get("/oauth2/authorize").with(authentication(person.authentication())).queryParam("max_age","0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(get("/oauth2/authorize").with(authentication(person.authentication())).queryParam("prompt","login"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_request"));
    }
    @Test void unchangedConfigurationDoesNotRotateCredentialsOnEveryRestart(){
        var person=person();long generation=policy.generation("company");
        policy.activate();policy.activate();
        assertThat(policy.generation("company")).isEqualTo(generation);
        assertThat(repository.find(person.user().id()).orElseThrow().credentialEpoch()).isEqualTo(person.user().credentialEpoch());
    }
    @Test void serviceIdentityCannotBecomeAPersonEvenWithAnExternalBinding(){
        var person=person();assertThat(policy.valid(person.user().id(),(Map<?,?>)person.authentication().getDetails())).isTrue();
        jdbc.update("UPDATE uc_user SET category='SERVICE' WHERE id=?",person.user().id());
        assertThat(policy.valid(person.user().id(),(Map<?,?>)person.authentication().getDetails())).isFalse();
    }
    @Test void oldPrincipalCannotBeUpgradedByReplacingOnlyTheAuthorizationEpoch(){
        var person=person();var original=authorization(person,"fixture-"+UUID.randomUUID());authorizations.save(original);
        var stored=authorizations.findById(original.getId());
        identities.setActive(person.user().id(),false,"fixture-reviewer");var restored=identities.setActive(person.user().id(),true,"fixture-reviewer");
        var altered=OAuth2Authorization.from(stored).attribute(EncryptedAuthorizationService.EPOCH,restored.credentialEpoch()).build();
        assertThatThrownBy(()->authorizations.save(altered)).isInstanceOf(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class);
        assertThat(authorizations.findById(original.getId())).isNull();
    }
    @Test void policyChangeAndReturnCannotReviveOldGrantsOrApplicationEpochsButKeepServiceClients() throws Exception {
        var person=person();String token="fixture-"+UUID.randomUUID();var authorization=authorization(person,token);authorizations.save(authorization);
        long generation=policy.generation("company"),epoch=person.user().credentialEpoch();
        laboratory().activate();assertThat(authorizations.findById(authorization.getId())).isNull();
        mvc.perform(post("/login/upstream/company").with(csrf())).andExpect(status().isServiceUnavailable());
        policy.activate();assertThat(policy.generation("company")).isGreaterThan(generation);
        assertThat(repository.find(person.user().id()).orElseThrow().credentialEpoch()).isGreaterThan(epoch);
        assertThat(authorizations.findByToken(token,OAuth2TokenType.ACCESS_TOKEN)).isNull();
        mvc.perform(post("/oauth2/token").with(httpBasic("portal-directory",SECRET)).param("grant_type","client_credentials").param("scope","directory.read"))
                .andExpect(status().isOk());
    }
    @Test void policyActivationWaitsForInFlightUserCreationAndRevokesItsEpoch() throws Exception {
        var created=new CountDownLatch(1);var release=new CountDownLatch(1);long generation=policy.generation("company");
        try(var pool=Executors.newFixedThreadPool(2)){
            var writer=pool.submit(()->new TransactionTemplate(transactions).execute(status->{
                var person=identities.verifiedExternal("company",DOMAIN,UUID.randomUUID().toString(),null,"In-flight fixture",null);created.countDown();
                try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("fixture timed out");}catch(InterruptedException error){throw new RuntimeException(error);}
                return person;
            }));
            try {
                assertThat(created.await(5,TimeUnit.SECONDS)).isTrue();var activation=pool.submit(()->unconfigured().activate());
                boolean waiting=false;
                for(int i=0;i<100;i++){
                    if(lockedPeerTransaction()){waiting=true;break;}
                    Thread.sleep(20);
                }
                assertThat(waiting).isTrue();assertThat(policy.generation("company")).isEqualTo(generation);
                release.countDown();var person=writer.get(5,TimeUnit.SECONDS);activation.get(5,TimeUnit.SECONDS);
                assertThat(repository.find(person.id()).orElseThrow().credentialEpoch()).isGreaterThan(person.credentialEpoch());
            }finally{release.countDown();}
        }
    }
    Cookie cookie(MvcResult result,Cookie previous){
        // Session invalidation and a new saved authorization request can both
        // set the same cookie in one response. Browsers retain the last value.
        Cookie latest=null;
        for(String header:result.getResponse().getHeaders("Set-Cookie")){var cookie=MockCookie.parse(header);if(cookie.getName().equals("UC_SESSION"))latest=cookie;}
        if(latest!=null)return latest;
        if(previous==null)throw new AssertionError("Missing center session cookie");return previous;
    }
    record Login(Cookie cookie,String state){}
    Login begin() throws Exception {
        var page=mvc.perform(get("/login?local=1")).andExpect(status().isOk()).andReturn();Cookie cookie=cookie(page,null);
        var matcher=java.util.regex.Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.getResponse().getContentAsString());assertThat(matcher.find()).isTrue();
        var started=mvc.perform(post("/login/upstream/company").cookie(cookie).param("_csrf",matcher.group(1))).andExpect(status().isFound()).andReturn();
        return new Login(cookie(started,cookie),parameter(started.getResponse().getHeader("Location"),"state"));
    }
    @Test void loginPageStartsTheOnlyUpstreamAutomaticallyForTransparentLogin() throws Exception {
        var started=mvc.perform(get("/login")).andExpect(status().isFound()).andReturn();
        String location=started.getResponse().getHeader("Location");
        assertThat(location).startsWith("https://fixture.invalid/auth?state=");
        Cookie session=cookie(started,null);
        var callback=mvc.perform(get("/login/upstream/company/callback").cookie(session)
                .param("state",parameter(location,"state")).param("code",UUID.randomUUID().toString()))
                .andExpect(status().isFound()).andReturn();
        assertThat(callback.getResponse().getHeader("Location")).isEqualTo("/");
        mvc.perform(get("/login?local=1")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("action=\"/login/upstream/company\"")));
    }
    @Test void callbackBindsPersistedEvidenceRotatesSessionAndPolicyChangeInvalidatesTheStoredSession() throws Exception {
        var login=begin();var result=mvc.perform(get("/login/upstream/company/callback").cookie(login.cookie()).param("state",login.state()).param("code",UUID.randomUUID().toString()))
                .andExpect(status().isFound()).andReturn();
        Cookie authenticated=cookie(result,null);assertThat(authenticated.getValue()).isNotEqualTo(login.cookie().getValue());
        String sessionId=new String(Base64.getDecoder().decode(authenticated.getValue()),StandardCharsets.UTF_8);
        var stored=sessions.findById(sessionId);assertThat(stored).isNotNull();
        var context=(org.springframework.security.core.context.SecurityContext)stored.getAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        var details=(Map<?,?>)context.getAuthentication().getDetails();assertThat(details.get(AuthenticationPolicy.PROVIDER)).isEqualTo("company");
        assertThat(details.get(AuthenticationPolicy.DOMAIN)).isEqualTo(DOMAIN);assertThat(policy.valid(context.getAuthentication().getName(),details)).isTrue();
        mvc.perform(get("/").cookie(authenticated)).andExpect(status().isOk());
        unconfigured().activate();mvc.perform(get("/").cookie(authenticated)).andExpect(status().isUnauthorized());
        assertThat(sessions.findById(sessionId)).isNull();
    }
    @Test void revokedPersistedCenterCookieStartsFreshAuthorizationInsteadOfStrandingTheBrowser() throws Exception {
        var login=begin();String external=UUID.randomUUID().toString();
        var callback=mvc.perform(get("/login/upstream/company/callback").cookie(login.cookie()).param("state",login.state()).param("code",external))
                .andExpect(status().isFound()).andReturn();
        Cookie old=cookie(callback,null);String oldId=new String(Base64.getDecoder().decode(old.getValue()),StandardCharsets.UTF_8);
        var person=repository.external("company",DOMAIN,external).orElseThrow();
        identities.setActive(person.id(),false,"fixture-reviewer");identities.setActive(person.id(),true,"fixture-reviewer");
        var started=mvc.perform(get("/oauth2/authorize").with(request->{request.setServerPort(19090);return request;})
                .cookie(old).accept(org.springframework.http.MediaType.TEXT_HTML)
                .queryParam("response_type","code").queryParam("client_id","portal-web").queryParam("redirect_uri",REDIRECT)
                .queryParam("scope","openid profile").queryParam("state","fixture-new-state").queryParam("nonce","fixture-new-nonce")
                .queryParam("code_challenge","7rYJ-hyYgXoK6l1Y3m76L93pVtNXvdvC6XQIfDdP2rQ").queryParam("code_challenge_method","S256"))
                .andExpect(status().isFound()).andReturn();
        assertThat(started.getResponse().getHeader("Location")).endsWith("/login");
        assertThat(sessions.findById(oldId)).isNull();
        Cookie fresh=cookie(started,old);
        var page=mvc.perform(get("/login?local=1").cookie(fresh)).andExpect(status().isOk()).andReturn();
        var csrf=java.util.regex.Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.getResponse().getContentAsString());assertThat(csrf.find()).isTrue();
        var upstream=mvc.perform(post("/login/upstream/company").cookie(cookie(page,fresh)).param("_csrf",csrf.group(1)))
                .andExpect(status().isFound()).andReturn();
        var completed=mvc.perform(get("/login/upstream/company/callback").cookie(cookie(upstream,fresh))
                .param("state",parameter(upstream.getResponse().getHeader("Location"),"state")).param("code",external))
                .andExpect(status().isFound()).andReturn();
        assertThat(completed.getResponse().getHeader("Location")).contains("/oauth2/authorize");
        var stored=sessions.findById(new String(Base64.getDecoder().decode(cookie(completed,null).getValue()),StandardCharsets.UTF_8));
        var context=(org.springframework.security.core.context.SecurityContext)stored.getAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(context.getAuthentication().getName()).isEqualTo(person.id());
        assertThat(policy.valid(person.id(),(Map<?,?>)context.getAuthentication().getDetails())).isTrue();
    }
    @Test void callbackRestoresAuthorizeWhenSavedRequestSchemeDiffersFromIssuer() throws Exception {
        var started=mvc.perform(get("/oauth2/authorize").with(request->{
                    request.setScheme("https");request.setSecure(true);request.setServerName("localhost");request.setServerPort(19090);return request;})
                .accept(org.springframework.http.MediaType.TEXT_HTML)
                .queryParam("response_type","code").queryParam("client_id","portal-web").queryParam("redirect_uri",REDIRECT)
                .queryParam("scope","openid profile").queryParam("state","scheme+state").queryParam("nonce","scheme-nonce")
                .queryParam("code_challenge","7rYJ-hyYgXoK6l1Y3m76L93pVtNXvdvC6XQIfDdP2rQ").queryParam("code_challenge_method","S256"))
                .andExpect(status().isFound()).andReturn();
        assertThat(started.getResponse().getHeader("Location")).endsWith("/login");
        String query=started.getRequest().getQueryString();assertThat(query).isNotNull();
        Cookie login=cookie(started,null);
        var upstream=mvc.perform(get("/login").cookie(login)).andExpect(status().isFound()).andReturn();
        var completed=mvc.perform(get("/login/upstream/company/callback").cookie(cookie(upstream,login))
                .param("state",parameter(upstream.getResponse().getHeader("Location"),"state")).param("code",UUID.randomUUID().toString()))
                .andExpect(status().isFound()).andReturn();
        assertThat(completed.getResponse().getHeader("Location")).isEqualTo(properties.issuer()+"/oauth2/authorize?"+query+"&continue");
    }
    @Test void callbackStartedBeforePolicyChangeIsRejectedBeforeResolvingUpstreamCode() throws Exception {
        var login=begin();RESOLVED.set(0);unconfigured().activate();policy.activate();
        mvc.perform(get("/login/upstream/company/callback").cookie(login.cookie()).param("state",login.state()).param("code","must-not-resolve"))
                .andExpect(status().isBadRequest());assertThat(RESOLVED.get()).isZero();
    }
}
