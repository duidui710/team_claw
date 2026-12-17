package vip.mate.tool.builtin;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import io.jsonwebtoken.Jwts;
import vip.mate.auth.service.AuthService;
import vip.mate.tool.document.GeneratedFileCache;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class ScreenshotIdentityTest {
    private final AuthService auth = mock(AuthService.class);
    private final ScreenshotTool tool = new ScreenshotTool(mock(GeneratedFileCache.class), auth);
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    @Test void missingIdentityNeverFallsBackToAdministrator() {
        assertThat(tool.capture_screenshot("/chat", false, "test", 0, null)).startsWith("Error:");
        verifyNoInteractions(auth);
    }
    @Test void onlyAnExistingValidCallerTokenCanBeReused() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("alice", "caller-token", List.of()));
        when(auth.parseClaims("caller-token")).thenReturn(Jwts.claims().subject("alice").build());
        assertThat((String) ReflectionTestUtils.invokeMethod(tool, "mintToken")).isEqualTo("caller-token");
        verify(auth, never()).generateToken(any());
    }
    @Test void revokedTokenOrMismatchedPrincipalCannotRenderAuthenticatedContent() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("alice", "caller-token", List.of()));
        assertThat((String) ReflectionTestUtils.invokeMethod(tool, "mintToken")).isNull();
        when(auth.parseClaims("caller-token")).thenReturn(Jwts.claims().subject("bob").build());
        assertThat((String) ReflectionTestUtils.invokeMethod(tool, "mintToken")).isNull();
    }
}
