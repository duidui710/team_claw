package vip.mate.auth.center;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import vip.mate.identityclient.IdentityClient;

@Component
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalSessionGuard extends OncePerRequestFilter {
    private final PortalIdentityState identities;
    private final PortalMappings mappings;
    private final PortalRefresh refresh;
    private final PortalConnectionCredentials credentials;
    private final String allowedOrigin;
    public PortalSessionGuard(PortalIdentityState identities,PortalMappings mappings,PortalRefresh refresh,PortalIdentityProperties properties,PortalConnectionCredentials credentials){
        this.identities=identities;this.mappings=mappings;this.refresh=refresh;
        var base=java.net.URI.create(properties.publicBaseUrl());
        this.credentials=credentials;
        this.allowedOrigin=base.getScheme()+"://"+base.getRawAuthority();
    }
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws IOException,ServletException {
        String path=req.getRequestURI().substring(req.getContextPath().length());
        if(path.startsWith("/api/") && Set.of("cross-site","same-site").contains(String.valueOf(req.getHeader("Sec-Fetch-Site")))) {
            reject(res,403,"cross_site_identity_request_rejected");return;
        }
        // Browsers can serialize a form-navigation Origin as "null" under a
        // restrictive referrer policy. Accept it only for a same-origin logout
        // document navigation; Fetch Metadata cannot be set by page JavaScript.
        boolean sameOriginLogoutForm = "/logout".equals(path) && "POST".equals(req.getMethod())
                && "null".equals(req.getHeader("Origin"))
                && "same-origin".equals(req.getHeader("Sec-Fetch-Site"))
                && "navigate".equals(req.getHeader("Sec-Fetch-Mode"))
                && "document".equals(req.getHeader("Sec-Fetch-Dest"));
        if(req.getHeader("Origin")!=null && !allowedOrigin.equals(req.getHeader("Origin")) && !sameOriginLogoutForm) {
            reject(res,403,"cross_origin_identity_request_rejected");return;
        }
        if(path.equals("/api/v1/auth/login") || path.startsWith("/api/v1/auth/sso/") || path.startsWith("/api/v1/setup/") || path.startsWith("/h2-console")) {
            reject(res,410,"legacy_authentication_disabled");return;
        }
        // Users can always discard an expired/revoked local session via origin-checked logout.
        if(Set.of("/logout","/api/v1/auth/config","/api/v1/auth/csrf","/actuator/health").contains(path)
                || path.startsWith("/oauth2/") || path.startsWith("/login/oauth2/")) {chain.doFilter(req,res);return;}
        if(!path.startsWith("/api/") && !path.startsWith("/swagger-ui") && !path.startsWith("/v3/api-docs") && !path.startsWith("/webjars/")) {
            chain.doFilter(req,res);return;
        }
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if(auth!=null && auth.getPrincipal() instanceof PortalRenderPrincipal rendering) {
            try {
                credentials.require(rendering.credential());
                if(!Set.of("GET","HEAD").contains(req.getMethod()) || path.matches("/api/v1/agents/[^/]+/chat/stream")) {
                    reject(res,403,"render_session_is_read_only");return;
                }
                var local=mappings.current(rendering.credential().centerId()).orElseThrow(()->new IdentityClient.Rejected("portal_access_revoked"));
                var refreshed=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(rendering,null,
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+local.getRole().toUpperCase(java.util.Locale.ROOT))));
                refreshed.setDetails(local.getId());SecurityContextHolder.getContext().setAuthentication(refreshed);
            }catch(IdentityClient.Unavailable e){reject(res,503,"identity_temporarily_unavailable");return;}
            catch(IdentityClient.Rejected e){invalidate(req);reject(res,401,"identity_or_portal_access_revoked");return;}
        }else if(auth instanceof OAuth2AuthenticationToken oidc) {
            if(!(oidc.getPrincipal() instanceof PortalOidcUser person)) {invalidate(req);reject(res,401,"unrecognized_portal_session");return;}
            try {
                identities.require(person.getSubject(),person.credentialEpoch(),false);
                var user=mappings.current(person.getSubject()).orElseThrow(()->new IdentityClient.Rejected("portal_access_revoked"));
                if(user.getId()!=person.userId() || !user.getUsername().equals(person.getName())) throw new IdentityClient.Rejected("portal_mapping_changed");
                refresh.ensure(auth);
                var updated=person.withRole(user.getRole());
                var current=new OAuth2AuthenticationToken(updated,updated.getAuthorities(),oidc.getAuthorizedClientRegistrationId());
                current.setDetails(user.getId());SecurityContextHolder.getContext().setAuthentication(current);
                new HttpSessionSecurityContextRepository().saveContext(SecurityContextHolder.getContext(),req,res);
            } catch(IdentityClient.Unavailable e){reject(res,503,"identity_temporarily_unavailable");return;}
            catch(IdentityClient.Rejected e){invalidate(req);reject(res,401,"identity_or_portal_access_revoked");return;}
            catch(org.springframework.dao.DataAccessException e){reject(res,503,"portal_identity_storage_unavailable");return;}
        }
        chain.doFilter(req,res);
    }
    private static void invalidate(HttpServletRequest req){SecurityContextHolder.clearContext();if(req.getSession(false)!=null) req.getSession(false).invalidate();}
    public static void reject(HttpServletResponse res,int code,String reason) throws IOException {
        res.setStatus(code);res.setContentType("application/json;charset=UTF-8");res.setHeader("Cache-Control","no-store");
        res.getWriter().write("{\"code\":"+code+",\"msg\":\""+reason+"\",\"data\":null}");
    }
}
