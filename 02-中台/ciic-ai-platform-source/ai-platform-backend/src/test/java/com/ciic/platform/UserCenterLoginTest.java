package com.ciic.platform;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.util.UriComponentsBuilder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserCenterLoginTest {
    private static final String ORIGIN = "http://127.0.0.1:18761";
    private static final String SUBJECT = "ed0bf687-39a2-43f4-a2e5-35af18d9eb57";
    private HttpServer server;
    private RSAKey key;
    private String issuer;
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;
    private volatile String nonce;
    private volatile long currentEpoch = 1;
    private volatile String exchangeBody;

    @BeforeEach
    void setup() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("fixture").generate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/ucenter";
        server.createContext("/ucenter/oauth2/jwks", exchange -> json(exchange, new JWKSet(key.toPublicJWK()).toString()));
        server.createContext("/ucenter/oauth2/token", this::token);
        server.createContext("/ucenter/api/v1/identity/states:batch", exchange -> json(exchange,
                "[{\"id\":\"" + SUBJECT + "\",\"effective\":true,\"credentialEpoch\":" + currentEpoch + ",\"stateVersion\":1}]"));
        server.start();
    }

    private void open(boolean enabled) {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                "platform.user-center.enabled=" + enabled, "platform.user-center.issuer=" + issuer,
                "platform.user-center.app-origin=" + ORIGIN, "platform.user-center.login-client-id=local-web",
                "platform.user-center.login-client-secret=fixture-login-secret", "platform.user-center.state-client-id=local-state",
                "platform.user-center.state-client-secret=fixture-state-secret", "platform.user-center.bootstrap-subject=",
                "platform.admin-password=fixture-admin-password");
        context.register(Web.class, SecurityConfig.class, IdentityController.class, UserCenterLogin.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @AfterEach
    void close() {
        if (context != null) context.close();
        server.stop(0);
    }

    @Test
    void signedLoginUsesFixedCallbackAndLocalIdentityAndRejectsRevokedSession() throws Exception {
        open(true);
        mvc.perform(get("/api/v1/auth/mode")).andExpect(jsonPath("$.data.mode").value("user-center"));
        var response = new MockHttpServletResponse();
        context.getBean(CookieSerializer.class).writeCookieValue(
                new CookieSerializer.CookieValue(new MockHttpServletRequest(), response, "session-id"));
        assertTrue(response.getHeader("Set-Cookie").contains("SameSite=Lax"));
        var local = context.getBean(ExternalIdentities.class);
        when(local.resolveAccount(new ExternalIdentities.VerifiedSubject(UserCenterLogin.issuerKey(URI.create(issuer)), SUBJECT)))
                .thenReturn(new ExternalIdentities.LocalAccount("existing-local", "USER"));
        var mapped = callback(start(), null).andExpect(redirectedUrl(ORIGIN + "/#/market")).andReturn();
        assertTrue(exchangeBody.contains("code_verifier="));
        var session = (MockHttpSession) mapped.getRequest().getSession(false);
        var auth = ((SecurityContext) session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY))
                .getAuthentication();
        assertEquals("existing-local", auth.getName());
        assertEquals(List.of("ROLE_USER"), auth.getAuthorities().stream().map(Object::toString).toList());
        assertFalse(auth.getPrincipal() instanceof OidcUser);
        var persisted = new String(new org.springframework.core.serializer.DefaultSerializer().serializeToByteArray(auth),
                StandardCharsets.ISO_8859_1);
        assertFalse(persisted.contains("login-token"));
        assertFalse(persisted.contains("refresh-token"));
        mvc.perform(get("/api/v1/me").session(session)).andExpect(jsonPath("$.data.userId").value("existing-local"));
        currentEpoch = 2;
        callback(start(), null).andExpect(redirectedUrl(ORIGIN + "/#/login?oidc=access_denied"));
        mvc.perform(get("/api/v1/me").session(session)).andExpect(status().isUnauthorized());
        assertTrue(session.isInvalid());
    }

    @Test
    void callbackRejectsUnmappedIdentityAndMismatchedStateAndDisablesPassword() throws Exception {
        open(true);
        when(context.getBean(ExternalIdentities.class).resolveAccount(any()))
                .thenThrow(new ApiException(403, "IDENTITY_UNMAPPED", "未授权"));
        callback(start(), "incorrect").andExpect(redirectedUrl(ORIGIN + "/#/login?oidc=login_failed"));
        callback(start(), null).andExpect(redirectedUrl(ORIGIN + "/#/login?oidc=access_denied"));
        assertPasswordEndpoint(401);
    }

    @Test
    void passwordModeRemainsDefault() throws Exception {
        open(false);
        mvc.perform(get("/api/v1/auth/mode")).andExpect(jsonPath("$.data.mode").value("password"));
        assertPasswordEndpoint(200);
    }

    private void assertPasswordEndpoint(int status) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andReturn();
        var token = tools.jackson.databind.json.JsonMapper.shared().readTree(csrf.getResponse().getContentAsString()).get("data");
        mvc.perform(post("/api/v1/auth/login").session((MockHttpSession) csrf.getRequest().getSession(false))
                .header(token.get("headerName").asText(), token.get("token").asText()).contentType("application/json")
                .content("{\"username\":\"fixture\",\"password\":\"fixture-password\"}")).andExpect(status().is(status));
    }

    private MvcResult start() throws Exception {
        return mvc.perform(get(UserCenterLogin.START + "/user-center").header("X-Forwarded-Host", "elsewhere.test"))
                .andExpect(status().isFound()).andReturn();
    }

    private org.springframework.test.web.servlet.ResultActions callback(MvcResult start, String overrideState) throws Exception {
        var query = UriComponentsBuilder.fromUriString(start.getResponse().getRedirectedUrl()).build().getQueryParams();
        assertEquals(ORIGIN + UserCenterLogin.CALLBACK, URLDecoder.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8));
        assertEquals("S256", query.getFirst("code_challenge_method"));
        nonce = URLDecoder.decode(query.getFirst("nonce"), StandardCharsets.UTF_8);
        return mvc.perform(get(UserCenterLogin.CALLBACK).session((MockHttpSession) start.getRequest().getSession(false))
                .param("code", "fixture-code").param("state", overrideState == null
                        ? URLDecoder.decode(query.getFirst("state"), StandardCharsets.UTF_8) : overrideState));
    }

    private void token(HttpExchange exchange) throws IOException {
        var form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (form.contains("grant_type=client_credentials")) {
            json(exchange, "{\"access_token\":\"service-token\",\"token_type\":\"Bearer\",\"expires_in\":300}");
            return;
        }
        exchangeBody = form;
        try {
            var now = Instant.now();
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                    new JWTClaimsSet.Builder().issuer(issuer).audience("local-web").subject(SUBJECT).claim("nonce", nonce)
                            .claim("credential_epoch", 1).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300))).build());
            jwt.sign(new RSASSASigner(key));
            json(exchange, "{\"access_token\":\"login-token\",\"refresh_token\":\"refresh-token\",\"token_type\":\"Bearer\","
                    + "\"expires_in\":300,\"scope\":\"openid\",\"id_token\":\"" + jwt.serialize() + "\"}");
        } catch (com.nimbusds.jose.JOSEException exception) {
            throw new IOException(exception);
        }
    }

    private static void json(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var response = exchange.getResponseBody()) {
            response.write(bytes);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    static class Web {
        @Bean ExternalIdentities identities() { return mock(ExternalIdentities.class); }
        @Bean JdbcTemplate jdbcTemplate(org.springframework.security.crypto.password.PasswordEncoder passwords) {
            var db = mock(JdbcTemplate.class);
            when(db.queryForList(anyString(), eq("existing-local")))
                    .thenReturn(List.of(Map.of("username", "fixture", "role", "USER")));
            when(db.queryForList(anyString(), eq("fixture"))).thenReturn(List.of(
                    Map.of("id", "existing-local", "password_hash", passwords.encode("fixture-password"), "role", "USER")));
            return db;
        }
    }
}
