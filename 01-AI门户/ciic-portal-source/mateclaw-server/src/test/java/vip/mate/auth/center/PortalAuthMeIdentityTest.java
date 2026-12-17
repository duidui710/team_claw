package vip.mate.auth.center;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import vip.mate.auth.controller.AuthController;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.pat.PersonalAccessTokenEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.service.UserProvisioningService;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** DTO regression with the real controller. Filter authentication is covered separately. */
class PortalAuthMeIdentityTest {
    private static final String CENTER="00000000-0000-0000-0000-000000000042";
    private MockMvc mvc;
    private Authentication local;

    @BeforeEach void setup() {
        var service=mock(AuthService.class);var user=new UserEntity();
        user.setId(42L);user.setUsername("fixture");user.setRole("user");
        when(service.findByUsername("fixture")).thenReturn(user);
        mvc=MockMvcBuilders.standaloneSetup(new AuthController(service,mock(UserProvisioningService.class))).build();
        local=UsernamePasswordAuthenticationToken.authenticated("fixture",null,List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    @Test void oidcSessionKeepsStableCenterIdAndLocalRole() throws Exception {
        var now=Instant.now();var token=new OidcIdToken("fixture-id-token",now,now.plusSeconds(60),Map.of("sub",CENTER,"credential_epoch",1L));
        var person=new PortalOidcUser("fixture",42,"user",token,null);
        var auth=new OAuth2AuthenticationToken(person,person.getAuthorities(),"user-center");
        mvc.perform(get("/api/v1/auth/me").principal(auth)).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.data.centerUserId").value(CENTER))
            .andExpect(jsonPath("$.data.userId").value("42"))
            .andExpect(jsonPath("$.data.role").value("user"));
    }

    @Test void validatedPatReturnsItsStableCenterId() throws Exception {
        var pat=new PersonalAccessTokenEntity();pat.setUserId(42L);pat.setCenterUserId(CENTER);pat.setCredentialEpoch(1L);
        mvc.perform(get("/api/v1/auth/me").principal(local).requestAttr("mateclaw.pat",pat)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.centerUserId").value(CENTER))
            .andExpect(jsonPath("$.data.role").value("user"));
    }

    @Test void renderSessionKeepsCallerCenterIdAndLocalRole() throws Exception {
        var evidence=new PortalConnectionCredentials.Credential(CENTER,1,42,"fixture","fixture-session",null);
        var auth=UsernamePasswordAuthenticationToken.authenticated(new PortalRenderPrincipal(evidence),null,local.getAuthorities());
        mvc.perform(get("/api/v1/auth/me").principal(auth)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.centerUserId").value(CENTER))
            .andExpect(jsonPath("$.data.userId").value("42"))
            .andExpect(jsonPath("$.data.role").value("user"));
    }

    @Test void localIdentityDoesNotAcceptCenterIdFromClientHeadersOrParameters() throws Exception {
        mvc.perform(get("/api/v1/auth/me").principal(local).header("X-Center-User-Id",CENTER).param("centerUserId",CENTER))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.centerUserId").value(""));
    }
}
