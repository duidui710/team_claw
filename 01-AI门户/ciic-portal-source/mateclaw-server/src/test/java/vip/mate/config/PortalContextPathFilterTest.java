package vip.mate.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import vip.mate.auth.pat.PersonalAccessTokenService;
import vip.mate.auth.service.AuthService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PortalContextPathFilterTest {

    @Test
    void queryTokenStillWorksUnderPortal() throws Exception {
        AuthService authService = mock(AuthService.class);
        JwtAuthFilter filter = new JwtAuthFilter(authService, mock(PersonalAccessTokenService.class));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/portal/api/v1/chat/stream");
        request.setContextPath("/portal");
        request.addParameter("token", "test-token");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        verify(authService).parseClaims("test-token");
    }

    @Test
    void loginRateLimitStillAppliesUnderPortal() throws Exception {
        LoginRateLimitFilter filter = new LoginRateLimitFilter();
        for (int attempt = 1; attempt <= 6; attempt++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/portal/api/v1/auth/login");
            request.setContextPath("/portal");
            request.setRemoteAddr("192.0.2.10");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, new MockFilterChain());

            assertThat(response.getStatus()).isEqualTo(attempt <= 5 ? 200 : 429);
        }
    }
}
