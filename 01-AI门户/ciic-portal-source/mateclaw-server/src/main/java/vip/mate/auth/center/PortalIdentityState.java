package vip.mate.auth.center;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import vip.mate.auth.pat.PersonalAccessTokenEntity;
import vip.mate.identityclient.IdentityClient;

@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalIdentityState {
    private final IdentityClient client;
    private final PortalMappings mappings;
    public PortalIdentityState(IdentityClient client,PortalMappings mappings){this.client=client;this.mappings=mappings;}
    public IdentityClient.IdentityState require(String id,long epoch,boolean fresh) {
        var state=client.state(id,fresh);
        if(!state.effective() || epoch<1 || state.credentialEpoch()!=epoch) throw new IdentityClient.Rejected("identity_disabled_or_revoked");
        if(mappings.current(id).isEmpty()) throw new IdentityClient.Rejected("portal_access_revoked");
        return state;
    }
    public IdentityClient.IdentityState forNewCredential(long localUserId) {
        String id=mappings.centerId(localUserId).orElseThrow(()->new IdentityClient.Rejected("center_mapping_missing"));
        var auth=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        long epoch;
        if(auth!=null && auth.getPrincipal() instanceof PortalOidcUser person && person.userId()==localUserId && id.equals(person.getSubject())) {
            epoch=person.credentialEpoch();
        }else if(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes request
                && request.getRequest().getAttribute("mateclaw.pat") instanceof PersonalAccessTokenEntity pat
                && pat.getUserId()==localUserId && id.equals(pat.getCenterUserId()) && pat.getCredentialEpoch()!=null) {
            epoch=pat.getCredentialEpoch();
        }else throw new IdentityClient.Rejected("credential_issuer_evidence_missing");
        // New credentials inherit the caller's verified epoch. Reading a newer epoch
        // must never upgrade a session/PAT revoked during a stale cache window.
        return require(id,epoch,true);
    }
    public void requirePat(PersonalAccessTokenEntity token) {
        if(token.getCenterUserId()==null || token.getCredentialEpoch()==null) throw new IdentityClient.Rejected("legacy_pat_rejected");
        var local=mappings.current(token.getCenterUserId());
        if(local.isEmpty() || !local.get().getId().equals(token.getUserId())) throw new IdentityClient.Rejected("pat_mapping_mismatch");
        require(token.getCenterUserId(),token.getCredentialEpoch(),false);
    }
}
