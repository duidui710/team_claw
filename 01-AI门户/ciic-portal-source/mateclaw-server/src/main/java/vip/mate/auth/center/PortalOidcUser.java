package vip.mate.auth.center;

import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/** OIDC subject stays immutable; business code continues to see the existing username. */
public final class PortalOidcUser implements OidcUser,Serializable {
    private static final long serialVersionUID=1L;
    private final String username;
    private final long userId;
    private final String role;
    private final OidcIdToken idToken;
    private final OidcUserInfo userInfo;
    public PortalOidcUser(String username,long userId,String role,OidcIdToken idToken,OidcUserInfo userInfo) {
        this.username=username;this.userId=userId;this.role=role;this.idToken=idToken;this.userInfo=userInfo;
    }
    public long userId(){return userId;}
    public long credentialEpoch(){Number epoch=idToken.getClaim("credential_epoch");return epoch==null?-1:epoch.longValue();}
    public PortalOidcUser withRole(String role){return new PortalOidcUser(username,userId,role,idToken,userInfo);}
    @Override public String getName(){return username;}
    @Override public Collection<? extends GrantedAuthority> getAuthorities(){return List.of(new SimpleGrantedAuthority("ROLE_"+role.toUpperCase(java.util.Locale.ROOT)));}
    @Override public Map<String,Object> getAttributes(){return getClaims();}
    @Override public Map<String,Object> getClaims(){return idToken.getClaims();}
    @Override public OidcIdToken getIdToken(){return idToken;}
    @Override public OidcUserInfo getUserInfo(){return userInfo;}
}
