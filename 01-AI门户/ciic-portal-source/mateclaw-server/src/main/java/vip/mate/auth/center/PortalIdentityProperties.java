package vip.mate.auth.center;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Application-owned configuration. Upstream credentials never enter this service. */
@ConfigurationProperties("mateclaw.identity")
public record PortalIdentityProperties(String mode, String issuer, String clientSecret,
        String directorySecret, String encryptionKey, String publicBaseUrl, boolean cookieSecure) {}
