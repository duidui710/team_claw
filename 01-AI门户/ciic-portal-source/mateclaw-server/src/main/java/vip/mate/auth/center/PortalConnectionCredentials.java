package vip.mate.auth.center;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Service;
import vip.mate.auth.pat.PersonalAccessTokenEntity;
import vip.mate.identityclient.IdentityClient;

/** Captures identity evidence, never a bearer token, for work continuing after the HTTP request. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalConnectionCredentials {
    public record Credential(String centerId,long epoch,long userId,String username,String sessionId,Long patId) implements java.io.Serializable {}
    private final PortalIdentityState state;
    private final JdbcTemplate jdbc;
    private final SessionRepository<?> sessions;
    public PortalConnectionCredentials(PortalIdentityState state,JdbcTemplate jdbc,SessionRepository<?> sessions){this.state=state;this.jdbc=jdbc;this.sessions=sessions;}
    public Credential capture(Authentication auth,HttpServletRequest request) {
        if(auth!=null && auth.getPrincipal() instanceof PortalRenderPrincipal rendering) return rendering.credential();
        if(auth!=null && auth.getPrincipal() instanceof PortalOidcUser person) {
            var session=request.getSession(false);
            if(session==null) throw new IdentityClient.Rejected("session_missing");
            return new Credential(person.getSubject(),person.credentialEpoch(),person.userId(),person.getName(),session.getId(),null);
        }
        if(auth!=null && request.getAttribute("mateclaw.pat") instanceof PersonalAccessTokenEntity pat) {
            return new Credential(pat.getCenterUserId(),pat.getCredentialEpoch(),pat.getUserId(),auth.getName(),null,pat.getId());
        }
        throw new IdentityClient.Rejected("delegated_identity_missing");
    }
    public void require(Credential credential) {
        state.require(credential.centerId(),credential.epoch(),false);
        if(credential.sessionId()!=null && sessions.findById(credential.sessionId())==null) throw new IdentityClient.Rejected("session_ended");
        if(credential.patId()!=null && jdbc.queryForObject("""
                SELECT count(*) FROM mate_personal_access_token WHERE id=? AND user_id=? AND center_user_id=?
                AND credential_epoch=? AND enabled=true AND deleted=0 AND (expires_at IS NULL OR expires_at>CURRENT_TIMESTAMP)
                """,Long.class,credential.patId(),credential.userId(),credential.centerId(),credential.epoch())!=1) throw new IdentityClient.Rejected("pat_ended");
        var ids=jdbc.queryForList("""
                SELECT i.user_id FROM mate_center_identity i JOIN mate_user u ON u.id=i.user_id
                WHERE i.center_user_id=? AND i.admitted=true AND i.initialized=true
                AND u.username=? AND u.enabled=true AND u.deleted=0
                """,Long.class,credential.centerId(),credential.username());
        if(ids.size()!=1 || ids.getFirst()!=credential.userId()) throw new IdentityClient.Rejected("mapping_changed");
    }
}
