package vip.mate.usercenter;

import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AdminLoginRedirectIntegrationTest {
    private static final String ISSUER = "https://center.example.test/ucenter";
    private static final String PASSWORD = "fixture-" + UUID.randomUUID();
    private static final TestDatabaseSupport.Handle DB = TestDatabaseSupport.database("admin_redirect_test");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::url);
        r.add("spring.datasource.username", DB::username);
        r.add("spring.datasource.password", DB::password);
        r.add("spring.flyway.locations", TestDatabaseSupport::migrationLocation);
        r.add("user-center.issuer", () -> ISSUER + "/");
        r.add("user-center.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("user-center.bootstrap-admin", () -> "fixture-admin");
        r.add("user-center.bootstrap-password", () -> PASSWORD);
        for (String key : new String[]{"UC_PORTAL_CLIENT_SECRET", "UC_PORTAL_DIRECTORY_SECRET",
                "UC_SAMPLE_CLIENT_SECRET", "UC_SAMPLE_DIRECTORY_SECRET"}) {
            r.add(key, () -> "fixture-client-secret-at-least-32-characters");
        }
    }

    @Autowired MockMvc mvc;

    @Test
    void httpProxyRequestWithoutForwardedHeadersStillRedirectsToConfiguredHttpsCenter() throws Exception {
        var result = mvc.perform(post("/ucenter/center/session").contextPath("/ucenter")
                        .with(csrf()).param("username", "fixture-admin").param("password", PASSWORD)
                        .with(request -> { request.setScheme("http"); request.setServerName("internal-proxy");
                            request.setServerPort(19090); return request; }))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl(ISSUER + "/admin")).andReturn();
        mvc.perform(get("/ucenter/admin").contextPath("/ucenter")
                        .cookie(result.getResponse().getCookie("UC_SESSION")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("fixture-admin")));
    }

    @Test
    void httpSavedRequestCannotOverrideTheAdministratorLanding() throws Exception {
        var result = mvc.perform(get("/admin")).andExpect(status().is3xxRedirection()).andReturn();
        mvc.perform(post("/center/session").cookie(result.getResponse().getCookie("UC_SESSION"))
                        .with(csrf()).param("username", "fixture-admin").param("password", PASSWORD))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl(ISSUER + "/admin"));
    }

    @Test
    void administratorPasswordDoesNotBypassCsrf() throws Exception {
        mvc.perform(post("/center/session").param("username", "fixture-admin").param("password", PASSWORD))
                .andExpect(status().isForbidden());
    }

    @Test
    void refreshOnTheLoginSubmissionUrlReturnsToTheLocalLoginPage() throws Exception {
        mvc.perform(get("/center/session"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/login?local=1"));
    }
}
