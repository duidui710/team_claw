package vip.mate.usercenter.authentication;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;

/** Authenticated client A cannot introspect or revoke client B's credentials. */
public final class OwnedTokenProvider implements AuthenticationProvider {
    private final AuthenticationProvider delegate;
    private final EncryptedAuthorizationService authorizations;
    public OwnedTokenProvider(AuthenticationProvider delegate, EncryptedAuthorizationService authorizations) {
        this.delegate = delegate; this.authorizations = authorizations;
    }
    @Override public Authentication authenticate(Authentication authentication) {
        String token;
        if (authentication instanceof OAuth2TokenIntrospectionAuthenticationToken t) token = t.getToken();
        else if (authentication instanceof OAuth2TokenRevocationAuthenticationToken t) token = t.getToken();
        else return delegate.authenticate(authentication);
        var authorization = authorizations.findByToken(token, null);
        if (authorization != null && authentication.getPrincipal() instanceof OAuth2ClientAuthenticationToken client
                && client.getRegisteredClient() != null
                && !client.getRegisteredClient().getId().equals(authorization.getRegisteredClientId())) {
            throw new OAuth2AuthenticationException(new OAuth2Error("invalid_request", "Token is not owned by the authenticated client", null));
        }
        return delegate.authenticate(authentication);
    }
    @Override public boolean supports(Class<?> authentication) { return delegate.supports(authentication); }
}
