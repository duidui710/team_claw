package vip.mate.usercenter.authentication;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import vip.mate.usercenter.configuration.CenterProperties;
import static org.junit.jupiter.api.Assertions.*;

class CompanyLogoutTest {
    CenterProperties properties() {
        return new CenterProperties("https://portal.test/ucenter", "key", "admin", "password", null,
                new CenterProperties.Company(true, "https://iam.test", "client", "secret",
                        "https://portal.test/ucenter/login/upstream/company/callback", "company", false), java.util.List.of());
    }
    CompanyLogout enabled() {
        return new CompanyLogout(properties(), true, "registered entity", "https://portal.test/ucenter/logout/company/callback",
                "https://portal.test/portal/login");
    }
    @Test void missingLogoutSwitchDefaultsToEnabledAndExplicitFalseDisablesIt() {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(CenterProperties.class, this::properties)
                .withUserConfiguration(CompanyLogout.class)
                .withPropertyValues("user-center.company.logout-entity-id=registered-entity",
                        "user-center.company.logout-callback=https://portal.test/ucenter/logout/company/callback",
                        "user-center.portal-logout-redirect=https://portal.test/portal/login");
        runner.run(context -> assertTrue(context.getBean(CompanyLogout.class).enabled()));
        runner.withPropertyValues("user-center.company.logout-enabled=false")
                .run(context -> assertFalse(context.getBean(CompanyLogout.class).enabled()));
    }
    @Test void buildsDocumentedBrowserRedirectWithExplicitEntity() {
        assertEquals("https://iam.test/idp/profile/OAUTH2/Redirect/GLO?redirctToUrl=https%3A%2F%2Fportal.test%2Fucenter%2Flogout%2Fcompany%2Fcallback&redirectToLogin=true&entityId=registered+entity", enabled().url());
        assertThrows(IllegalArgumentException.class, () -> new CompanyLogout(properties(), true, "", "", "/login"));
        assertThrows(IllegalArgumentException.class, () -> new CompanyLogout(properties(), true, "entity",
                "https://portal.test/ucenter/logout/company/callback", "https://other.test/login"));
    }
    @Test void callbackInvalidatesAvailableSessionAndAcceptsRepeatWithoutCookie() throws Exception {
        var controller = new PortalLogoutController(enabled());
        var request = new MockHttpServletRequest();
        request.setContextPath("/ucenter");
        var session = (org.springframework.mock.web.MockHttpSession) request.getSession();
        var response = new MockHttpServletResponse();
        assertEquals(200, controller.companyCallback(request, response).getStatusCode().value());
        assertTrue(session.isInvalid());
        assertEquals(200, controller.companyCallback(new MockHttpServletRequest(), response).getStatusCode().value());
        assertTrue(controller.completeCompanyLogout().getBody().contains("window.top===window.self"));
        assertTrue(controller.completeCompanyLogout().getBody().contains("https://portal.test/portal/login"));
    }
    @Test void disabledFeatureDoesNotExposeCallback() {
        var controller = new PortalLogoutController(new CompanyLogout(properties(), false, "", "", "/login"));
        assertEquals(404, controller.companyCallback(new MockHttpServletRequest(), new MockHttpServletResponse()).getStatusCode().value());
    }
}
