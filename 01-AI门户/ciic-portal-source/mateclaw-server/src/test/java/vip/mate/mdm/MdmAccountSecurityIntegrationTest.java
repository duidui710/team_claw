package vip.mate.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.pat.PersonalAccessTokenService;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP/security/filter/JWT/SQL/migration chain, isolated H2 and synthetic accounts only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:mdm_account_security;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.flyway.locations=classpath:db/migration/h2", "mateclaw.jwt.secret=synthetic-mdm-session-secret-only-for-test-2026",
        "mateclaw.workspace.personal-default-enabled=true", "mateclaw.openapi.expose-ui=false",
        "mateclaw.mdm.enabled=true", "mateclaw.mdm.api-key=synthetic-local-mdm-api-key-2026-only", "mateclaw.mdm.require-version=true"
})
class MdmAccountSecurityIntegrationTest {
    @Autowired TestRestTemplate rest;
    @Autowired MdmIngestionService mdm;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;
    @Autowired PersonalAccessTokenService pats;
    private final ObjectMapper json = new ObjectMapper();
    private static final String NEW_PASSWORD = "Safer-Synthetic-2026!";
    private record Person(String code, String username) {}
    private Person person() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var p = new Person("code-" + suffix, "zhujunjie1-" + suffix);
        assertThat(push(p, 1, "00900").overallStatus()).isEqualTo("1"); return p;
    }
    private MdmIngestionService.BatchResult push(Person p, int version, String deleted) {
        ObjectNode root = json.createObjectNode(); root.put("batchId", UUID.randomUUID().toString());
        ObjectNode data = root.putArray("items").addObject().put("pkId", "1").putObject("ryzsj");
        data.put("CODE", p.code()).put("VERSION", version).put("username", p.username())
                .put("name", "Synthetic User").put("company", "company-001").put("department", "dept-001")
                .put("emp_status", "0145100301").put("sys_delete", deleted);
        return mdm.receive(MdmIngestionService.Kind.PERSON, root);
    }
    private String initialToken(Person p) { return auth.generateToken(auth.findByUsername(p.username())); }
    private long id(Person p) { return auth.findByUsername(p.username()).getId(); }
    private ResponseEntity<JsonNode> request(String token, HttpMethod method, String path, Object body) {
        var headers = new HttpHeaders(); headers.setBearerAuth(token); headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
    private void change(Person p, String token) {
        assertThat(request(token, HttpMethod.PUT, "/api/v1/auth/users/" + id(p) + "/password",
                Map.of("oldPassword", p.username() + "@123", "newPassword", NEW_PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    @Test void initialSessionCannotAccessBusinessApisEvenIfClientHidesTheReminder() {
        var p = person(); var token = initialToken(p);
        for (String path : List.of("/api/v1/settings/runtime", "/api/v1/workspaces", "/api/v1/conversations",
                "/api/v1/mdm/persons", "/api/v1/auth/tokens", "/api/v1/talk/ws", "/api/v1/desktop/ws")) {
            var denied = request(token, HttpMethod.GET, path, null);
            assertThat(denied.getStatusCode()).as(path).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(denied.getBody().path("msg").asText()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        }
        assertThat(request(token, HttpMethod.PUT, "/api/v1/auth/users/999/password",
                Map.of("oldPassword", p.username() + "@123", "newPassword", NEW_PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        String pat = pats.create(id(p), "synthetic", "*", null).plaintext();
        assertThat(request(pat, HttpMethod.GET, "/api/v1/settings/runtime", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    @Test void changedPasswordAndClearedFlagSurviveDirectoryUpdatesAndRevokeInitialJwt() {
        var p = person(); String token = initialToken(p); change(p, token);
        assertThat(auth.parseClaims(token)).isNull();
        assertThat(jdbc.queryForObject("SELECT must_change_password FROM mate_user WHERE id=?", Boolean.class, id(p))).isFalse();
        assertThat(push(p, 2, "00900").overallStatus()).isEqualTo("1");
        assertThat(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().matches(NEW_PASSWORD,
                auth.findByUsername(p.username()).getPassword())).isTrue();
        var normal = initialToken(p);
        assertThat(request(normal, HttpMethod.GET, "/api/v1/settings/runtime", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        push(p, 3, "00900");
        assertThat(auth.parseClaims(normal)).isNotNull(); // Routine directory updates do not kick out active users.
    }
    @Test void mdmSuspendAndRestoreNeverReviveOriginalOrRenewedSessions() {
        var p = person(); change(p, initialToken(p));
        String token = initialToken(p); String renewed = auth.renewToken(auth.parseClaims(token));
        long version = auth.findByUsername(p.username()).getTokenVersion();
        assertThat(push(p, 2, "00901").overallStatus()).isEqualTo("1");
        assertThat(auth.parseClaims(token)).isNull(); assertThat(auth.parseClaims(renewed)).isNull();
        assertThat(push(p, 3, "00900").overallStatus()).isEqualTo("1");
        assertThat(auth.findByUsername(p.username()).getTokenVersion()).isEqualTo(version + 2);
        assertThat(auth.parseClaims(token)).isNull(); assertThat(auth.parseClaims(renewed)).isNull();
        assertThat(auth.parseClaims(initialToken(p))).isNotNull();
    }
    @Test void rejectedRenameIsAtomicAndOldLoginCannotBeAssignedToAnotherPerson() {
        var p = person(); String token = initialToken(p);
        var renamed = new Person(p.code(), p.username() + "-renamed");
        assertThat(push(renamed, 2, "00900").overallStatus()).isEqualTo("0");
        assertThat(auth.findByUsername(renamed.username())).isNull();
        assertThat(jdbc.queryForObject("SELECT version_number FROM mate_mdm_person WHERE code=?", Long.class, p.code())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT username FROM mate_mdm_person WHERE code=?", String.class, p.code())).isEqualTo(p.username());
        assertThat(push(new Person(p.code() + "-other", p.username()), 1, "00900").overallStatus()).isEqualTo("0");
        assertThat(auth.parseClaims(token)).isNotNull();
        assertThat(push(p, 2, "00900").overallStatus()).isEqualTo("1"); // Sender can correct and retry the same version.
    }
    @Test void firstPasswordMustDifferAndLogoutRemainsAvailable() {
        var p = person(); String token = initialToken(p);
        assertThat(request(token, HttpMethod.PUT, "/api/v1/auth/users/" + id(p) + "/password",
                Map.of("oldPassword", p.username() + "@123", "newPassword", p.username() + "@123")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(request(token, HttpMethod.POST, "/api/v1/auth/logout", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(auth.parseClaims(token)).isNull();
    }
}
