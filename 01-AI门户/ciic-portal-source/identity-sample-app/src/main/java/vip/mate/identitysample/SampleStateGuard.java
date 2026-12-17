package vip.mate.identitysample;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import vip.mate.identityclient.IdentityClient;

@Component
public class SampleStateGuard extends OncePerRequestFilter {
    private final IdentityClient client;
    private final SampleUsers users;
    private final SampleRefresh refresh;
    public SampleStateGuard(IdentityClient client,SampleUsers users,SampleRefresh refresh) { this.client=client;this.users=users;this.refresh=refresh; }
    @Override protected boolean shouldNotFilter(HttpServletRequest req) {
        String path=req.getRequestURI().substring(req.getContextPath().length());
        return path.equals("/login") || path.startsWith("/oauth2/") || path.startsWith("/login/") || path.equals("/logout")
                || path.equals("/access-pending") || path.equals("/actuator/health") || path.equals("/error");
    }
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws IOException,ServletException {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof OAuth2AuthenticationToken oauth && oauth.getPrincipal() instanceof OidcUser user) {
            try {
                Number epoch=user.getIdToken().getClaim("credential_epoch");
                if (epoch==null) throw new IdentityClient.Rejected("missing_identity_epoch");
                client.require(user.getSubject(),epoch.longValue());
                var local=users.find(user.getSubject()).filter(SampleUsers.LocalUser::enabled)
                        .orElseThrow(()->new IdentityClient.Rejected("application_access_denied"));
                refresh.ensure(oauth);
                String authority="ROLE_"+local.role();
                if (oauth.getAuthorities().stream().noneMatch(a->authority.equals(a.getAuthority()))) {
                    var principal=new DefaultOidcUser(List.of(new SimpleGrantedAuthority(authority)),user.getIdToken(),user.getUserInfo(),"sub");
                    var current=new OAuth2AuthenticationToken(principal,principal.getAuthorities(),oauth.getAuthorizedClientRegistrationId());
                    var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(current);SecurityContextHolder.setContext(context);
                    new HttpSessionSecurityContextRepository().saveContext(context,req,res);
                }
            } catch (IdentityClient.Unavailable | org.springframework.dao.DataAccessException e) {
                res.setStatus(503);res.setContentType("application/json");res.getWriter().write("{\"error\":\"identity_temporarily_unavailable\"}");return;
            } catch (IdentityClient.Rejected e) {
                SecurityContextHolder.clearContext();if (req.getSession(false)!=null) req.getSession(false).invalidate();
                res.setStatus(401);res.setContentType("application/json");res.getWriter().write("{\"error\":\"identity_disabled_or_access_revoked\"}");return;
            }
        }
        chain.doFilter(req,res);
    }
    @Bean FilterRegistrationBean<SampleStateGuard> disableContainerRegistration(SampleStateGuard filter) {
        var registration=new FilterRegistrationBean<>(filter);registration.setEnabled(false);return registration;
    }
}
