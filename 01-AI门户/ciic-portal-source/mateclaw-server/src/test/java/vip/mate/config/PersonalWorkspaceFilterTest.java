package vip.mate.config;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.workspace.core.model.WorkspaceEntity;
import vip.mate.workspace.core.service.PersonalWorkspaceService;

import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalWorkspaceFilterTest {
    private final PersonalWorkspaceService personal = mock(PersonalWorkspaceService.class);
    private final AuthService auth = mock(AuthService.class);
    private PersonalWorkspaceFilter filter;
    @BeforeEach @SuppressWarnings("unchecked") void setup() {
        ObjectProvider<PersonalWorkspaceService> personalProvider = mock(ObjectProvider.class);
        ObjectProvider<AuthService> authProvider = mock(ObjectProvider.class);
        when(personalProvider.getIfAvailable()).thenReturn(personal);
        when(authProvider.getObject()).thenReturn(auth);
        when(personal.isEnabled()).thenReturn(true);
        filter = new PersonalWorkspaceFilter(personalProvider, authProvider);
        login("alice", 11L, false);
    }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }
    @Test void missingHeaderIsResolvedSeparatelyForEachAccount() throws Exception {
        assertEquals("11", run("GET", "/api/v1/wiki/knowledge-bases", null).get());
        login("bob", 22L, false);
        assertEquals("22", run("GET", "/api/v1/wiki/knowledge-bases", null).get());
    }
    @Test void oldOrForgedWorkspaceHeadersAreDeniedEvenForAnAdministrator() throws Exception {
        login("alice", 11L, true);
        var response = new MockHttpServletResponse();
        var passed = invoke("GET", "/api/v1/wiki/knowledge-bases", "22", response);
        assertNull(passed.get());
        assertEquals(403, response.getStatus());
    }
    @Test void bootstrapIgnoresAnOldHeaderButOnlyPassesThePersonalContext() throws Exception {
        assertEquals("11", run("GET", "/api/v1/workspaces", "old-account").get());
    }
    @Test void anotherWorkspacesPathCannotBeReadWithTheUsersOwnHeader() throws Exception {
        var response = new MockHttpServletResponse();
        assertNull(invoke("GET", "/api/v1/workspaces/22/access", "11", response).get());
        assertEquals(403, response.getStatus());
    }
    @Test void personalDefaultsCannotBeSharedOrDeletedWhileThisModeIsEnabled() throws Exception {
        for (String method : new String[]{"POST", "PUT", "DELETE"}) {
            var response = new MockHttpServletResponse();
            assertNull(invoke(method, "/api/v1/workspaces/11/members", "11", response).get());
            assertEquals(403, response.getStatus());
        }
    }
    @Test void disablingTheModeRestoresTheOriginalWorkspaceHeader() throws Exception {
        when(personal.isEnabled()).thenReturn(false);
        assertEquals("22", run("GET", "/api/v1/wiki/knowledge-bases", "22").get());
        verify(personal, never()).getOrCreate(any());
    }
    private void login(String username, long workspaceId, boolean admin) {
        var user = new UserEntity(); user.setId(workspaceId); user.setUsername(username);
        var workspace = new WorkspaceEntity(); workspace.setId(workspaceId); workspace.setOwnerId(workspaceId);
        when(auth.findByUsername(username)).thenReturn(user);
        when(personal.getOrCreate(user)).thenReturn(workspace);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                username, null, AuthorityUtils.createAuthorityList(admin ? "ROLE_ADMIN" : "ROLE_USER")));
    }
    private AtomicReference<String> run(String method, String path, String header) throws Exception {
        return invoke(method, path, header, new MockHttpServletResponse());
    }
    private AtomicReference<String> invoke(String method, String path, String header, MockHttpServletResponse response) throws Exception {
        var request = new MockHttpServletRequest(method, path);
        if (header != null) request.addHeader("X-Workspace-Id", header);
        var received = new AtomicReference<String>();
        filter.doFilter(request, response, (req, res) -> received.set(((HttpServletRequest) req).getHeader("X-Workspace-Id")));
        return received;
    }
}
