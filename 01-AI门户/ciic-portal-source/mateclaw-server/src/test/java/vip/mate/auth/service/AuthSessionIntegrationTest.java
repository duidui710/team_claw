package vip.mate.auth.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.util.ReflectionTestUtils;
import vip.mate.config.LoginRateLimitFilter;
import com.github.benmanes.caffeine.cache.Cache;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import vip.mate.auth.model.UserEntity;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:auth_session_isolation;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.flyway.locations=classpath:db/migration/h2", "mateclaw.jwt.secret=synthetic-local-auth-session-test-secret-2026",
        "mateclaw.workspace.personal-default-enabled=true", "mateclaw.openapi.expose-ui=false"
})
class AuthSessionIntegrationTest {
    private static final String PASSWORD = "Synthetic-Only-2026!";
    private static final String NEW_PASSWORD = "Another-Synthetic-2026!";
    @Autowired AuthService auth;
    @Autowired AuthSessionStore sessions;
    @Autowired UserProvisioningService provisioning;
    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoginRateLimitFilter loginRateLimit;

    @BeforeEach void independentRateLimitWindow() {
        ((Cache<?, ?>) ReflectionTestUtils.getField(loginRateLimit, "attempts")).invalidateAll();
    }

    private UserEntity account() {
        var user = new UserEntity(); user.setUsername("session-" + UUID.randomUUID());
        user.setNickname("synthetic"); user.setPassword(PASSWORD); user.setRole("user");
        return provisioning.createUserWithDefaultWorkspace(user);
    }
    private String login(UserEntity user, String password) {
        var response = rest.postForEntity("/api/v1/auth/login", Map.of("username", user.getUsername(), "password", password), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody().path("data").path("token").asText();
    }
    private ResponseEntity<String> request(String token, HttpMethod method, String path, Object body) {
        var headers = new HttpHeaders(); headers.setBearerAuth(token); headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }
    private void rejected(String token) {
        assertThat(auth.parseClaims(token)).isNull();
        assertThat(request(token, HttpMethod.GET, "/api/v1/settings/runtime", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    @Test void logoutRevokesOriginalAndRenewedTokensButNotAnotherLogin() {
        var user = account(); String original = login(user, PASSWORD), independent = login(user, PASSWORD);
        var claims = auth.parseClaims(original); assertThat(claims).isNotNull();
        String renewed = auth.renewToken(claims);
        assertThat(auth.parseClaims(renewed).get("sid")).isEqualTo(claims.get("sid"));
        assertThat(request(renewed, HttpMethod.POST, "/api/v1/auth/logout", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        rejected(original); rejected(renewed);
        assertThat(auth.renewToken(claims)).isNull();
        assertThat(request(independent, HttpMethod.GET, "/api/v1/settings/runtime", null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    @Test void passwordChangeInvalidatesAllSessionsAndNewPasswordCanLogin() {
        var user = account(); String first = login(user, PASSWORD), second = login(user, PASSWORD);
        var claims = auth.parseClaims(first);
        assertThat(request(first, HttpMethod.PUT, "/api/v1/auth/users/999/password",
                Map.of("oldPassword", PASSWORD, "newPassword", NEW_PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.OK);
        rejected(first); rejected(second); assertThat(auth.renewToken(claims)).isNull();
        assertThat(auth.parseClaims(login(user, NEW_PASSWORD))).isNotNull();
        assertThat(rest.postForEntity("/api/v1/auth/login", Map.of("username", user.getUsername(), "password", PASSWORD), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    @Test void passwordResetAlsoRevokesEveryLogin() {
        var user = account(); String token = login(user, PASSWORD);
        auth.resetPassword(user.getId(), NEW_PASSWORD); rejected(token);
        assertThat(auth.parseClaims(login(user, NEW_PASSWORD))).isNotNull();
    }
    @Test void wrongPasswordDoesNotRevokeCurrentLogin() {
        var user = account(); String token = login(user, PASSWORD);
        assertThat(request(token, HttpMethod.PUT, "/api/v1/auth/users/1/password",
                Map.of("oldPassword", "wrong", "newPassword", NEW_PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(auth.parseClaims(token)).isNotNull();
    }
    @Test void revocationSurvivesStoreRecreationAndCannotExtendRevokedSession() {
        var user = account(); String token = login(user, PASSWORD); String id = auth.parseClaims(token).get("sid", String.class);
        var otherInstance = new AuthSessionStore(jdbc);
        assertThat(otherInstance.active(id, user.getId())).isTrue();
        sessions.revoke(id, user.getId());
        assertThat(otherInstance.active(id, user.getId())).isFalse();
        assertThat(otherInstance.extend(id, user.getId(), System.currentTimeMillis() + 60000)).isFalse();
        rejected(token);
    }
    @Test void sessionIdCannotBeRevokedByAnotherAccount() {
        var alice = account(); var bob = account(); String token = login(alice, PASSWORD);
        String id = auth.parseClaims(token).get("sid", String.class);
        sessions.revoke(id, bob.getId());
        assertThat(auth.parseClaims(token)).isNotNull();
    }
    @Test void credentialVersionPreventsSessionReactivationAfterReset() {
        var user = account(); String token = login(user, PASSWORD); String id = auth.parseClaims(token).get("sid", String.class);
        auth.resetPassword(user.getId(), NEW_PASSWORD);
        jdbc.update("UPDATE mate_auth_session SET revoked = FALSE WHERE id = ?", id);
        rejected(token);
    }
    @Test void suspendingAndReEnablingDoesNotReviveOldLogins() {
        var user = account(); String token = login(user, PASSWORD);
        auth.setUserEnabled(user.getId(), false); rejected(token);
        auth.setUserEnabled(user.getId(), true); rejected(token);
        assertThat(auth.parseClaims(login(user, PASSWORD))).isNotNull();
    }
    @Test void ordinaryAccountCannotSuspendAnotherAccount() {
        var alice = account(); var bob = account(); String token = login(alice, PASSWORD);
        assertThat(request(token, HttpMethod.PUT, "/api/v1/auth/users/" + bob.getId() + "/enabled", Map.of("enabled", false))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(auth.findById(bob.getId()).getEnabled()).isTrue();
    }
    @ParameterizedTest @ValueSource(strings = {"legacy", "wrong-user", "unknown-session", "expired"})
    void invalidTokensNeverPass(String scenario) {
        var user = account(); String issued = login(user, PASSWORD); var claims = auth.parseClaims(issued);
        var builder = Jwts.builder().subject(user.getUsername()).claim("userId", scenario.equals("wrong-user") ? user.getId()+1 : user.getId())
                .issuedAt(new Date()).expiration(new Date(System.currentTimeMillis() + (scenario.equals("expired") ? -10000 : 60000)));
        if (!scenario.equals("legacy")) builder.claim("ver", 0).claim("sid", scenario.equals("unknown-session") ? UUID.randomUUID().toString() : claims.get("sid"));
        rejected(builder.signWith(Keys.hmacShaKeyFor("synthetic-local-auth-session-test-secret-2026".getBytes(StandardCharsets.UTF_8))).compact());
    }
}
