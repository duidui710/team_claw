package vip.mate.auth.center;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Service;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.identityclient.IdentityClient;

@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalScreenshotSupport {
    public record Rendering(String sessionId,String cookie,String baseUrl){}
    private final PortalDelegations delegations;private final PortalMappings mappings;
    private final SessionRepository sessions;private final String base;
    public PortalScreenshotSupport(PortalDelegations delegations,PortalMappings mappings,SessionRepository<?> sessions,PortalIdentityProperties properties){
        this.delegations=delegations;this.mappings=mappings;this.sessions=sessions;this.base=properties.publicBaseUrl().replaceAll("/$","");
    }
    @SuppressWarnings("unchecked")
    public Rendering create(ToolContext ctx){
        var credential=delegations.require(ChatOrigin.from(ctx));
        var user=mappings.current(credential.centerId()).orElseThrow(()->new IdentityClient.Rejected("portal_access_revoked"));
        var principal=new PortalRenderPrincipal(credential);
        var auth=UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new SimpleGrantedAuthority("ROLE_"+user.getRole().toUpperCase(java.util.Locale.ROOT))));
        auth.setDetails(user.getId());var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(auth);
        Session session=sessions.createSession();session.setMaxInactiveInterval(Duration.ofSeconds(60));
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,context);sessions.save(session);
        return new Rendering(session.getId(),Base64.getEncoder().encodeToString(session.getId().getBytes(StandardCharsets.UTF_8)),base);
    }
    public void close(Rendering rendering){if(rendering!=null)sessions.deleteById(rendering.sessionId());}
}
