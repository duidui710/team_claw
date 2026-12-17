package vip.mate.usercenter.authentication;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class IdentitySessionGuard extends OncePerRequestFilter {
    private final AuthenticationPolicy policy;
    public IdentitySessionGuard(AuthenticationPolicy policy) {
        this.policy = policy;
    }
    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String path = req.getServletPath().isEmpty() ? req.getRequestURI().substring(req.getContextPath().length()) : req.getServletPath();
        if("/oauth2/authorize".equals(path) && (req.getParameter("max_age")!=null
                || java.util.Arrays.asList(String.valueOf(req.getParameter("prompt")).split(" ")).contains("login"))){
            res.setStatus(400);res.setContentType("application/json");
            res.getWriter().write("{\"error\":\"invalid_request\",\"error_description\":\"Upstream reauthentication evidence is not configured\"}");return;
        }
        boolean isCenterAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_CENTER_ADMIN".equals(a.getAuthority()));
        if (isCenterAdmin && "/oauth2/authorize".equals(path)) {
            res.sendError(403, "Center management identity cannot log into business applications"); return;
        }
        if (auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_PERSON".equals(a.getAuthority()))) {
            boolean valid;
            try {
                valid = auth.getDetails() instanceof Map<?,?> details && policy.valid(auth.getName(),details);
            } catch (org.springframework.dao.DataAccessException ex) {
                res.setStatus(503); res.setContentType("application/json");
                res.getWriter().write("{\"error\":\"identity_temporarily_unavailable\"}"); return;
            }
            if (!valid) {
                SecurityContextHolder.clearContext();
                if (req.getSession(false) != null) req.getSession(false).invalidate();
                // A revoked center cookie must not strand a fresh application
                // login on a JSON 401 page. Continue anonymously so the normal
                // authorization entry point saves this request and starts login.
                if ("GET".equals(req.getMethod()) && java.util.Set.of("/oauth2/authorize", "/login").contains(path)) {
                    chain.doFilter(req,res); return;
                }
                res.setStatus(401); res.setContentType("application/json");
                res.getWriter().write("{\"error\":\"identity_disabled_or_revoked\"}"); return;
            }
        }
        chain.doFilter(req, res);
    }
}
