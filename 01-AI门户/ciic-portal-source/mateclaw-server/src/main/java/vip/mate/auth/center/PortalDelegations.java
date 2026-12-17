package vip.mate.auth.center;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.identityclient.IdentityClient;

/** Encrypted immutable evidence travels with a turn, including queue/approval persistence.
 * A later login cannot upgrade the credential epoch of already queued work. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalDelegations {
    public record Evidence(PortalConnectionCredentials.Credential credential,long expiresAt){}
    private final PortalCipher cipher;private final PortalConnectionCredentials credentials;
    private final ObjectMapper json=new ObjectMapper();
    public PortalDelegations(PortalCipher cipher,PortalConnectionCredentials credentials){this.cipher=cipher;this.credentials=credentials;}
    public String capture(Authentication auth){
        if(!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)) throw new IdentityClient.Rejected("request_identity_evidence_missing");
        return issue(credentials.capture(auth,request.getRequest()));
    }
    public String issue(PortalConnectionCredentials.Credential credential){
        credentials.require(credential);
        try{return cipher.encrypt(json.writeValueAsString(new Evidence(credential,Instant.now().plusSeconds(3600).getEpochSecond())),"portal-turn-evidence:v1");}
        catch(java.io.IOException e){throw new IllegalStateException("Cannot encode delegated identity",e);}
    }
    public static boolean employeeOrigin(ChatOrigin origin){
        return origin!=null && (origin.requesterUserId()!=null || origin.identityEvidence()!=null || "web".equals(origin.channelType()) || "api".equals(origin.channelType()));
    }
    public PortalConnectionCredentials.Credential require(ChatOrigin origin){
        if(origin==null || origin.identityEvidence()==null) throw new IdentityClient.Rejected("delegated_identity_missing");
        try{
            var proof=json.readValue(cipher.decrypt(origin.identityEvidence(),"portal-turn-evidence:v1"),Evidence.class);
            if(proof.expiresAt()<=Instant.now().getEpochSecond() || (origin.requesterUserId()!=null && origin.requesterUserId()!=proof.credential().userId())) throw new IdentityClient.Rejected("delegated_identity_expired_or_mismatched");
            credentials.require(proof.credential());return proof.credential();
        }catch(java.io.IOException | IllegalStateException e){throw new IdentityClient.Rejected("delegated_identity_invalid");}
    }
}
