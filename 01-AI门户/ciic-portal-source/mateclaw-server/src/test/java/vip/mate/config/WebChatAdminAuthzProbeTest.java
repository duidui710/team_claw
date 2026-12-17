package vip.mate.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import vip.mate.agent.repository.AgentMapper;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.channel.webchat.WebChatAdminController;
import vip.mate.workspace.core.service.WorkspaceService;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises the real authorization interceptor on both actual admin methods.
 * No controller invocation, database writes or running service are needed. */
class WebChatAdminAuthzProbeTest {
    private final AuthService authService = mock(AuthService.class);
    private final WorkspaceAccessInterceptor interceptor = new WorkspaceAccessInterceptor(
            mock(WorkspaceService.class), authService, mock(AgentMapper.class));

    @AfterEach
    void clearContext() { SecurityContextHolder.clearContext(); }

    @ParameterizedTest
    @ValueSource(strings = {"revokeVisitor", "unrevokeVisitor"})
    void normalUserIsForbidden(String method) throws Exception {
        authenticateAs("user");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request(method), response, handler(method)));
        assertEquals(403, response.getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"revokeVisitor", "unrevokeVisitor"})
    void globalAdminIsAllowed(String method) throws Exception {
        authenticateAs("admin");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(request(method), response, handler(method)));
        assertEquals(200, response.getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"revokeVisitor", "unrevokeVisitor"})
    void unauthenticatedRequestIsRejected(String method) throws Exception {
        SecurityContextHolder.clearContext();
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request(method), response, handler(method)));
        assertEquals(401, response.getStatus());
        verifyNoInteractions(authService);
    }

    private HandlerMethod handler(String name) throws Exception {
        Class<?> body = name.equals("revokeVisitor")
                ? WebChatAdminController.RevokeVisitorRequest.class : Map.class;
        return new HandlerMethod(new WebChatAdminController(null, null, null),
                WebChatAdminController.class.getMethod(name, body, Authentication.class));
    }

    private MockHttpServletRequest request(String name) {
        return new MockHttpServletRequest(name.equals("revokeVisitor") ? "POST" : "DELETE",
                "/api/v1/admin/webchat/revoked-visitor");
    }

    private void authenticateAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("tester", "n/a", List.of()));
        UserEntity user = new UserEntity();
        user.setId(2L);
        user.setRole(role);
        when(authService.findByUsername("tester")).thenReturn(user);
    }
}
