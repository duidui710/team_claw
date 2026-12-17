package com.ciic.platform;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.ConcurrentLruCache;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

final class UserCenterStateClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final long STATE_TTL_NANOS = Duration.ofSeconds(15).toNanos();
    private final URI statesUri;
    private final OAuth2ClientCredentialsGrantRequest grant;
    private final RestClientClientCredentialsTokenResponseClient tokens = new RestClientClientCredentialsTokenResponseClient();
    private final RestClient states = RestClient.builder().requestFactory(requestFactory()).build();
    private final ConcurrentLruCache<String, StateEntry> cache = new ConcurrentLruCache<>(2048, id -> new StateEntry());
    private OAuth2AccessToken token;

    UserCenterStateClient(URI issuer, String clientId, String secret) {
        statesUri = URI.create(issuer + "/api/v1/identity/states:batch");
        grant = new OAuth2ClientCredentialsGrantRequest(ClientRegistration.withRegistrationId("user-center-state")
                .clientId(clientId).clientSecret(secret).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("identity.state.read").tokenUri(issuer + "/oauth2/token").build());
        tokens.setRestClient(tokenRestClient());
    }

    boolean permits(String subject, long epoch, boolean fresh) {
        var entry = cache.get(subject);
        synchronized (entry) {
            long now = System.nanoTime();
            if (fresh || now - entry.expiresAt >= 0) {
                entry.expiresAt = now;
                entry.state = lookup(subject);
                entry.expiresAt = now + STATE_TTL_NANOS;
            }
            return entry.state != null && entry.state.effective() && entry.state.credentialEpoch() == epoch;
        }
    }

    private State lookup(String subject) {
        var serviceToken = token();
        try {
            var rows = states.post().uri(statesUri).headers(headers -> headers.setBearerAuth(serviceToken.getTokenValue()))
                    .body(Map.of("ids", List.of(subject))).retrieve().body(State[].class);
            if (rows == null) throw new Unavailable();
            if (rows.length == 0) return null;
            var state = rows[0];
            if (rows.length != 1 || state == null || !subject.equals(state.id()) || state.effective() == null
                    || state.credentialEpoch() == null || state.credentialEpoch() < 1
                    || state.stateVersion() == null || state.stateVersion() < 1) throw new Unavailable();
            return state;
        } catch (HttpClientErrorException.Unauthorized exception) {
            synchronized (this) {
                if (token == serviceToken) token = null;
            }
            throw new Unavailable();
        } catch (RestClientException exception) {
            throw new Unavailable();
        }
    }

    private synchronized OAuth2AccessToken token() {
        if (token != null && token.getExpiresAt() != null && token.getExpiresAt().isAfter(Instant.now().plusSeconds(5))) {
            return token;
        }
        try {
            token = tokens.getTokenResponse(grant).getAccessToken();
            return token;
        } catch (OAuth2AuthorizationException | RestClientException exception) {
            throw new Unavailable();
        }
    }

    static RestClient tokenRestClient() {
        return RestClient.builder().requestFactory(requestFactory())
                .configureMessageConverters(converters -> converters.disableDefaults()
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build();
    }

    private static JdkClientHttpRequestFactory requestFactory() {
        var http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(TIMEOUT);
        return factory;
    }

    private record State(String id, Boolean effective, Long credentialEpoch, Long stateVersion) {}

    private static final class StateEntry {
        private State state;
        private long expiresAt = System.nanoTime();
    }

    static final class Unavailable extends RuntimeException {}
}
