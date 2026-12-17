package com.ciic.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Serializable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationToken;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "platform.user-center", name = "enabled", havingValue = "true")
class UserCenterLogin {
    static final String START = "/api/v1/auth/oidc/start";
    static final String CALLBACK = "/api/v1/auth/oidc/callback/user-center";
    private static final String REGISTRATION = "user-center";
    private static final Set<String> PUBLIC_PATHS = Set.of(
            START + "/" + REGISTRATION, CALLBACK, "/health", "/api/v1/auth/csrf", "/api/v1/auth/mode",
            "/api/v1/auth/logout", "/error");
    private static final Set<String> LOGIN_ERRORS = Set.of("access_denied", "identity_unavailable");
    private final ExternalIdentities identities;
    private final UserCenterStateClient states;
    private final InMemoryClientRegistrationRepository registrations;
    private final URI appOrigin;
    private final String provider;
    private final String bootstrapSubject;

    UserCenterLogin(ExternalIdentities identities,
            @Value("${platform.user-center.issuer}") String issuerValue,
            @Value("${platform.user-center.app-origin}") String origin,
            @Value("${platform.user-center.login-client-id}") String loginClient,
            @Value("${platform.user-center.login-client-secret}") String loginSecret,
            @Value("${platform.user-center.state-client-id}") String stateClient,
            @Value("${platform.user-center.state-client-secret}") String stateSecret,
            @Value("${platform.user-center.bootstrap-subject}") String bootstrapSubject) {
        var issuer = endpoint(issuerValue);
        appOrigin = endpoint(origin);
        if (!appOrigin.getRawPath().isEmpty()) throw new IllegalArgumentException("User center app origin must be scheme and authority");
        if (loginClient.isBlank() || loginSecret.isBlank() || stateClient.isBlank() || stateSecret.isBlank()
                || loginClient.equals(stateClient)) throw new IllegalArgumentException("Separate user center client credentials are required");
        if (bootstrapSubject.length() > 36 || bootstrapSubject.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid user center bootstrap subject");
        }
        this.identities = identities;
        this.bootstrapSubject = bootstrapSubject;
        provider = issuerKey(issuer);
        states = new UserCenterStateClient(issuer, stateClient, stateSecret);
        var client = ClientRegistration.withRegistrationId(REGISTRATION).clientId(loginClient).clientSecret(loginSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).scope("openid")
                .issuerUri(issuer.toString()).authorizationUri(issuer + "/oauth2/authorize")
                .tokenUri(issuer + "/oauth2/token").jwkSetUri(issuer + "/oauth2/jwks")
                .redirectUri(appOrigin + CALLBACK).build();
        registrations = new InMemoryClientRegistrationRepository(client);
    }

    @Bean
    CookieSerializer userCenterSessionCookie(@Value("${server.servlet.session.cookie.name:SESSION}") String name) {
        var cookie = new DefaultCookieSerializer();
        cookie.setCookieName(name);
        cookie.setUseHttpOnlyCookie(true);
        cookie.setUseSecureCookie("https".equals(appOrigin.getScheme()));
        cookie.setSameSite("Lax");
        return cookie;
    }

    void bindBootstrap(String userId) {
        if (!bootstrapSubject.isEmpty()) identities.bindInitialTrusted(provider, bootstrapSubject, userId);
    }

    boolean bindsBootstrap() {
        return !bootstrapSubject.isEmpty();
    }

    void configure(HttpSecurity http, HttpSessionSecurityContextRepository contexts) throws Exception {
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(registrations, START);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        var exchange = new RestClientAuthorizationCodeTokenResponseClient();
        exchange.setRestClient(UserCenterStateClient.tokenRestClient());
        http.oauth2Login(login -> login.clientRegistrationRepository(registrations)
                .authorizedClientService(new LoginOnlyClients())
                .loginPage("/login")
                .securityContextRepository(contexts)
                .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver))
                .redirectionEndpoint(endpoint -> endpoint.baseUri(CALLBACK))
                .tokenEndpoint(endpoint -> endpoint.accessTokenResponseClient(exchange))
                .successHandler((request, response, auth) -> response.sendRedirect(appOrigin + "/#/market"))
                .failureHandler((request, response, failure) -> {
                    var code = failure instanceof OAuth2AuthenticationException oauth ? oauth.getError().getErrorCode() : "";
                    response.sendRedirect(appOrigin + "/#/login?oidc=" + (LOGIN_ERRORS.contains(code) ? code : "login_failed"));
                })
                .withObjectPostProcessor(new ObjectPostProcessor<OAuth2LoginAuthenticationFilter>() {
                    @Override
                    public <T extends OAuth2LoginAuthenticationFilter> T postProcess(T filter) {
                        filter.setAuthenticationResultConverter(UserCenterLogin.this::platformLogin);
                        return filter;
                    }
                }));
        http.addFilterAfter(new SessionGuard(contexts), SecurityContextHolderFilter.class);
    }

    private OAuth2AuthenticationToken platformLogin(OAuth2LoginAuthenticationToken login) {
        if (!(login.getPrincipal() instanceof OidcUser oidc) || oidc.getSubject() == null
                || oidc.getSubject().isBlank() || oidc.getSubject().length() > 36) throw authError("access_denied");
        Object claim = oidc.getIdToken().getClaim("credential_epoch");
        if (!(claim instanceof Number epoch) || epoch.longValue() < 1 || epoch.doubleValue() != epoch.longValue()) {
            throw authError("access_denied");
        }
        try {
            String subject = oidc.getSubject();
            var local = identities.resolveAccount(new ExternalIdentities.VerifiedSubject(provider, subject));
            if (!states.permits(subject, epoch.longValue(), true)) throw authError("access_denied");
            return authentication(new PlatformPrincipal(local.id(), local.role(), provider, subject,
                    epoch.longValue(), oidc.getIdToken().getExpiresAt()));
        } catch (ApiException exception) {
            throw authError("access_denied");
        } catch (DataAccessException | UserCenterStateClient.Unavailable exception) {
            throw authError("identity_unavailable");
        }
    }

    private static OAuth2AuthenticationToken authentication(PlatformPrincipal principal) {
        return new OAuth2AuthenticationToken(principal, principal.getAuthorities(), REGISTRATION);
    }

    private static OAuth2AuthenticationException authError(String code) {
        return new OAuth2AuthenticationException(new OAuth2Error(code));
    }

    private static URI endpoint(String value) {
        var uri = URI.create(value);
        var host = uri.getHost();
        boolean secure = "https".equals(uri.getScheme());
        boolean loopback = "http".equals(uri.getScheme()) && host != null
                && Set.of("127.0.0.1", "localhost", "[::1]").contains(host);
        if ((!secure && !loopback) || host == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || uri.getRawQuery() != null || !uri.equals(uri.normalize()) || value.endsWith("/")
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("User center endpoints require HTTPS or loopback HTTP without a trailing slash");
        }
        return uri;
    }

    static String issuerKey(URI issuer) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(issuer.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record PlatformPrincipal(String userId, String role, String provider, String subject,
            long epoch, Instant expiresAt) implements OAuth2User, Serializable {
        @Override public String getName() { return userId; }
        @Override public Map<String, Object> getAttributes() { return Map.of(); }
        @Override public Collection<? extends GrantedAuthority> getAuthorities() {
            return List.of(new SimpleGrantedAuthority("ROLE_" + role));
        }
    }

    /** The user center tokens are used for the callback only. */
    private static final class LoginOnlyClients implements OAuth2AuthorizedClientService {
        @Override public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String registration, String user) { return null; }
        @Override public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication auth) {}
        @Override public void removeAuthorizedClient(String registration, String user) {}
    }

    private final class SessionGuard extends OncePerRequestFilter {
        private final HttpSessionSecurityContextRepository contexts;

        private SessionGuard(HttpSessionSecurityContextRepository contexts) {
            this.contexts = contexts;
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            String path = request.getRequestURI().substring(request.getContextPath().length());
            return PUBLIC_PATHS.contains(path) || path.startsWith("/internal/")
                    || ("GET".equals(request.getMethod()) && OpenAiModelsController.PATH.equals(path));
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && !checkSession(auth, request, response)) return;
            chain.doFilter(request, response);
        }

        private boolean checkSession(Authentication auth, HttpServletRequest request, HttpServletResponse response) throws IOException {
            if (!(auth.getPrincipal() instanceof PlatformPrincipal principal) || !provider.equals(principal.provider())
                    || !Instant.now().isBefore(principal.expiresAt())) return requireLogin(request, response);
            try {
                var local = identities.resolveAccount(new ExternalIdentities.VerifiedSubject(provider, principal.subject()));
                if (!local.id().equals(principal.userId()) || !states.permits(principal.subject(), principal.epoch(), false)) {
                    return requireLogin(request, response);
                }
                if (!local.role().equals(principal.role())) {
                    var context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(authentication(new PlatformPrincipal(local.id(), local.role(), provider,
                            principal.subject(), principal.epoch(), principal.expiresAt())));
                    SecurityContextHolder.setContext(context);
                    contexts.saveContext(context, request, response);
                }
                return true;
            } catch (ApiException exception) {
                return requireLogin(request, response);
            } catch (DataAccessException | UserCenterStateClient.Unavailable exception) {
                return reject(response, 503, "IDENTITY_UNAVAILABLE");
            }
        }

        private boolean requireLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
            SecurityContextHolder.clearContext();
            var session = request.getSession(false);
            if (session != null) session.invalidate();
            return reject(response, 401, "UNAUTHENTICATED");
        }

        private boolean reject(HttpServletResponse response, int status, String code) throws IOException {
            response.setHeader("Cache-Control", "no-store");
            response.setStatus(status);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"" + code + "\"}");
            return false;
        }
    }
}
