package vip.mate.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.service.PersonalWorkspaceService;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;

/** Resolves account isolation before MVC binds optional workspace headers. Not a servlet bean. */
public class PersonalWorkspaceFilter extends OncePerRequestFilter {
    private final ObjectProvider<PersonalWorkspaceService> personalProvider;
    private final ObjectProvider<AuthService> authProvider;

    public PersonalWorkspaceFilter(ObjectProvider<PersonalWorkspaceService> personalProvider,
                                   ObjectProvider<AuthService> authProvider) {
        this.personalProvider = personalProvider;
        this.authProvider = authProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!path.startsWith("/api/v1/") || path.startsWith("/api/v1/auth/")
                || path.startsWith("/api/v1/setup/") || path.startsWith("/api/v1/open/")
                || path.startsWith("/api/v1/channels/webchat/") || path.startsWith("/api/v1/channels/webhook/")
                || authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {
            chain.doFilter(request, response);
            return;
        }
        PersonalWorkspaceService personal = personalProvider.getIfAvailable();
        if (personal == null || !personal.isEnabled()) {
            chain.doFilter(request, response);
            return;
        }
        String personalId;
        try {
            var user = authProvider.getObject().findByUsername(authentication.getName());
            personalId = personal.getOrCreate(user).getId().toString();
        } catch (MateClawException ex) {
            reject(response, ex.getCode() == 401 ? 401 : 403);
            return;
        }
        boolean listRequest = path.equals("/api/v1/workspaces") && request.getMethod().equals("GET");
        String header = request.getHeader("X-Workspace-Id");
        if (!listRequest && header != null && !header.isBlank() && !personalId.equals(header.trim())) {
            reject(response, 403);
            return;
        }
        if (path.equals("/api/v1/workspaces") || path.startsWith("/api/v1/workspaces/")) {
            // Personal defaults cannot be shared, deleted or converted through a hidden API.
            if (!listRequest && !(request.getMethod().equals("GET")
                    && (path.equals("/api/v1/workspaces/" + personalId)
                    || path.equals("/api/v1/workspaces/" + personalId + "/access")))) {
                reject(response, 403);
                return;
            }
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public String getHeader(String name) {
                return "X-Workspace-Id".equalsIgnoreCase(name) ? personalId : super.getHeader(name);
            }
            @Override public Enumeration<String> getHeaders(String name) {
                return "X-Workspace-Id".equalsIgnoreCase(name)
                        ? Collections.enumeration(Collections.singletonList(personalId)) : super.getHeaders(name);
            }
            @Override public Enumeration<String> getHeaderNames() {
                var names = new LinkedHashSet<>(Collections.list(super.getHeaderNames()));
                names.add("X-Workspace-Id");
                return Collections.enumeration(names);
            }
        }, response);
    }

    private void reject(HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + status + ",\"msg\":\"Personal workspace access denied\",\"data\":null}");
    }
}
