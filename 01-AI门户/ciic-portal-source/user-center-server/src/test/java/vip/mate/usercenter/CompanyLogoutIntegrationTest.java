package vip.mate.usercenter;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.*;

@org.springframework.boot.test.context.SpringBootTest
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
class CompanyLogoutIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @DynamicPropertySource static void companyLogoutConfiguration(DynamicPropertyRegistry r) {
        AuthenticationProvenanceIntegrationTest.configuration(r);
        r.add("user-center.company.enabled", () -> "true");
        r.add("UC_COMPANY_BASE_URL", () -> "https://iam.example.test");
        r.add("UC_COMPANY_CLIENT_ID", () -> "registered-client");
        r.add("UC_COMPANY_CLIENT_SECRET", () -> AuthenticationProvenanceIntegrationTest.SECRET);
        r.add("UC_COMPANY_REDIRECT_URI", () -> "https://portal.example.test/ucenter/login/upstream/company/callback");
        r.add("user-center.company.logout-enabled", () -> "true");
        r.add("UC_COMPANY_LOGOUT_CALLBACK", () -> "https://portal.example.test/ucenter/logout/company/callback");
    }
    @Test void actualContinueFormTokenWorksOnceAndSessionCookieExpires() throws Exception {
        var page = mvc.perform(get("/logout/continue")).andExpect(status().isOk()).andReturn();
        var match = java.util.regex.Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"")
                .matcher(page.getResponse().getContentAsString());
        org.junit.jupiter.api.Assertions.assertTrue(match.find());
        org.junit.jupiter.api.Assertions.assertTrue(page.getResponse().getContentAsString().contains("action=\"../logout\""));
        org.junit.jupiter.api.Assertions.assertTrue(page.getResponse().getContentAsString().contains("src=\"continue.js\""));
        org.junit.jupiter.api.Assertions.assertEquals("https://portal.example.test/ucenter/logout",
                java.net.URI.create("https://portal.example.test/ucenter/logout/continue").resolve("../logout").toString());
        var cookies = page.getResponse().getCookies();
        org.junit.jupiter.api.Assertions.assertTrue(cookies.length > 0, "CSRF session must be persisted");
        mvc.perform(post("/logout").cookie(cookies).param("_csrf", match.group(1)).param("portal", "1"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", containsString("entityId=registered-client")))
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
        mvc.perform(post("/logout").cookie(cookies).param("_csrf", match.group(1)).param("portal", "1"))
                .andExpect(status().isForbidden());
    }
    @Test void enabledLogoutUsesClientIdAndAllowsOnlyCallbackInIamFrame() throws Exception {
        mvc.perform(post("/logout").param("portal", "1"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/logout").param("portal", "1").with(csrf()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", allOf(startsWith("https://iam.example.test/idp/profile/OAUTH2/Redirect/GLO?"),
                        containsString("redirctToUrl=https%3A%2F%2Fportal.example.test%2Fucenter%2Flogout%2Fcompany%2Fcallback"),
                        containsString("entityId=registered-client"))));
        mvc.perform(get("/logout/company/callback"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Frame-Options"))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors https://iam.example.test")));
        mvc.perform(get("/logout/company/complete.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("window.top===window.self")));
        mvc.perform(get("/logout/continue"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")));
    }
}
