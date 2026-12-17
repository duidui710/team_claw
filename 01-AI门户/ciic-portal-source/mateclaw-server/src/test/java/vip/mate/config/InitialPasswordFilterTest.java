package vip.mate.config;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.pat.PersonalAccessTokenService;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class InitialPasswordFilterTest {
    private final AuthService auth = mock(AuthService.class);
    private final UserEntity user = new UserEntity();
    private final JwtAuthFilter filter = new JwtAuthFilter(auth, mock(PersonalAccessTokenService.class));
    @BeforeEach void identity() {
        user.setId(17L); user.setUsername("zhujunjie1"); user.setEnabled(true); user.setRole("user"); user.setMustChangePassword(true);
        when(auth.parseClaims("synthetic")).thenReturn(Jwts.claims().subject(user.getUsername()).build());
        when(auth.findByUsername(user.getUsername())).thenReturn(user); when(auth.findById(17L)).thenReturn(user);
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private MockHttpServletResponse request(String method, String path, boolean allowed) throws Exception {
        var req = new MockHttpServletRequest(method, path); req.addHeader("Authorization", "Bearer synthetic");
        var res = new MockHttpServletResponse(); var chain = new MockFilterChain(); filter.doFilter(req, res, chain);
        assertThat(chain.getRequest() != null).isEqualTo(allowed); return res;
    }
    @Test void encodedApiPrefixCannotEscapeTheInitialPasswordGate() throws Exception {
        assertThat(request("GET", "/%61pi/v1/settings/runtime", false).getStatus()).isEqualTo(403);
    }
    @Test void onlyOwnPasswordEndpointAndLogoutAreAllowed() throws Exception {
        request("PUT", "/api/v1/auth/users/17/password", true); SecurityContextHolder.clearContext();
        request("PUT", "/api/v1/auth/users/18/password", false); SecurityContextHolder.clearContext();
        request("GET", "/api/v1/auth/users/17/password", false); SecurityContextHolder.clearContext();
        request("POST", "/api/v1/auth/logout", true);
    }
    @Test void ordinaryUserIsUnaffectedOncePasswordWasChanged() throws Exception {
        user.setMustChangePassword(false); request("GET", "/api/v1/settings/runtime", true);
    }
}
