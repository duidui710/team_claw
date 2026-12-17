package vip.mate.usercenter.authentication;

import java.time.Instant;

/** Upstreams return identity evidence only; they never grant application roles. */
public interface UpstreamIdentityProvider {
    String id();
    /** Stable identity domain for the configured issuer/tenant/application. */
    String identityDomain();
    String displayName();
    String authorizeUrl(String state);
    ExternalIdentity resolve(String code);

    record ExternalIdentity(String provider, String domain, String subject, String unionId,
                            String displayName, String email, Instant verifiedAuthenticationTime,
                            String loginName) {
        public ExternalIdentity(String provider, String domain, String subject, String unionId,
                                String displayName, String email, Instant verifiedAuthenticationTime) {
            this(provider, domain, subject, unionId, displayName, email, verifiedAuthenticationTime, null);
        }
    }
}
