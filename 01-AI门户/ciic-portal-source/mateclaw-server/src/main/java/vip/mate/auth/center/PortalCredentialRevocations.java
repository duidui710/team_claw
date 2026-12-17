package vip.mate.auth.center;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import vip.mate.identityclient.IdentityClient;

/** Durable event consumption accelerates revocation; request/connection guards still cover missed events. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalCredentialRevocations {
    private final IdentityClient client;private final JdbcTemplate jdbc;
    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    public PortalCredentialRevocations(IdentityClient client,JdbcTemplate jdbc,FindByIndexNameSessionRepository<? extends Session> sessions){this.client=client;this.jdbc=jdbc;this.sessions=sessions;}
    public List<IdentityClient.IdentityState> states(List<String> ids){
        var result=new ArrayList<IdentityClient.IdentityState>();
        var mapped=new java.util.HashSet<>(jdbc.queryForList("SELECT center_user_id FROM mate_center_identity",String.class));
        for(String id:ids)if(mapped.contains(id))result.add(client.state(id,true));return result;
    }
    public void apply(List<IdentityClient.IdentityState> states){
        for(var state:states){
            var users=jdbc.queryForList("SELECT u.id,u.username FROM mate_user u JOIN mate_center_identity m ON m.user_id=u.id WHERE m.center_user_id=?",state.id());
            for(var user:users){
                String username=(String)user.get("username");
                jdbc.queryForList("SELECT id FROM mate_user WHERE id=? FOR UPDATE",user.get("id"));
                String condition=state.effective()?"(credential_epoch IS NULL OR credential_epoch<>?)":"1=1";
                if(state.effective()){
                    jdbc.update("UPDATE mate_personal_access_token SET enabled=false WHERE center_user_id=? AND "+condition,state.id(),state.credentialEpoch());
                    jdbc.update("DELETE FROM mate_center_authorized_client WHERE center_user_id=? AND "+condition,state.id(),state.credentialEpoch());
                }else{
                    jdbc.update("UPDATE mate_personal_access_token SET enabled=false WHERE center_user_id=?",state.id());
                    jdbc.update("DELETE FROM mate_center_authorized_client WHERE center_user_id=?",state.id());
                }
                for(var entry:sessions.findByPrincipalName(username).entrySet()){
                    Object value=entry.getValue().getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
                    Long epoch=null;
                    if(value instanceof SecurityContext context && context.getAuthentication()!=null){
                        var principal=context.getAuthentication().getPrincipal();
                        if(principal instanceof PortalOidcUser person && person.getSubject().equals(state.id()))epoch=person.credentialEpoch();
                        if(principal instanceof PortalRenderPrincipal rendering && rendering.credential().centerId().equals(state.id()))epoch=rendering.credential().epoch();
                    }
                    if(!state.effective() || epoch==null || epoch!=state.credentialEpoch())sessions.deleteById(entry.getKey());
                }
            }
        }
    }
    /** Any directory-policy generation change invalidates old application credentials as well as visibility. */
    public void revokeAllMappedCredentials(){
        jdbc.update("UPDATE mate_personal_access_token SET enabled=false WHERE center_user_id IS NOT NULL");
        jdbc.update("DELETE FROM mate_center_authorized_client");
        for(String username:jdbc.queryForList("SELECT u.username FROM mate_user u JOIN mate_center_identity m ON m.user_id=u.id",String.class)){
            for(String session:sessions.findByPrincipalName(username).keySet())sessions.deleteById(session);
        }
    }
}
