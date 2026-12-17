package vip.mate.usercenter.configuration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import vip.mate.usercenter.authentication.EncryptedAuthorizationService;
import vip.mate.usercenter.authentication.IdentitySessionGuard;
import vip.mate.usercenter.authentication.OwnedTokenProvider;
import vip.mate.usercenter.authentication.TokenTransactionFilter;
import vip.mate.usercenter.authentication.AuthenticationPolicy;
import vip.mate.usercenter.authentication.UpstreamIdentityProvider;
import vip.mate.usercenter.identity.IdentityRepository;

@Configuration
public class SecurityConfiguration {
    @Bean @Order(0)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "user-center.company.logout-enabled", havingValue = "true", matchIfMissing = true)
    SecurityFilterChain companyLogoutCallback(HttpSecurity http,
            vip.mate.usercenter.authentication.CompanyLogout logout) throws Exception {
        http.securityMatcher("/logout/company/callback", "/logout/company/complete.js")
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .headers(h -> h.frameOptions(f -> f.disable()).contentSecurityPolicy(c -> c.policyDirectives(
                        "default-src 'none'; script-src 'self'; frame-ancestors " + logout.origin() + "; base-uri 'none'")));
        return http.build();
    }

    @Bean @Order(1)
    SecurityFilterChain userInfo(HttpSecurity http,OpaqueTokenIntrospector introspector,EncryptedAuthorizationService authorizations) throws Exception {
        // SAS 1.5 adds JWT bearer handling to its OIDC chain. UserInfo uses a
        // separate opaque-token chain and the official OIDC provider/filter.
        var provider=new org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationProvider(authorizations);
        var filter=new org.springframework.security.oauth2.server.authorization.oidc.web.OidcUserInfoEndpointFilter(
                new org.springframework.security.authentication.ProviderManager(provider));
        http.securityMatcher("/userinfo").csrf(c->c.disable())
                .sessionManagement(s->s.sessionCreationPolicy(org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a->a.anyRequest().authenticated())
                .oauth2ResourceServer(o->o.opaqueToken(t->t.introspector(introspector)))
                .addFilterAfter(filter,AuthorizationFilter.class);
        return http.build();
    }

    @Bean @Order(2)
    SecurityFilterChain authorizationEndpoints(HttpSecurity http, IdentityRepository identities,
            EncryptedAuthorizationService authorizations, org.springframework.jdbc.core.JdbcTemplate jdbc,
            org.springframework.transaction.PlatformTransactionManager transactions,AuthenticationPolicy policy,
            CenterProperties properties, SqlDialect dialect) throws Exception {
        var server = OAuth2AuthorizationServerConfigurer.authorizationServer();
        http.securityMatcher(server.getEndpointsMatcher()).with(server, s -> s.oidc(Customizer.withDefaults())
                        .tokenIntrospectionEndpoint(e -> e.authenticationProviders(list -> list.replaceAll(p -> new OwnedTokenProvider(p, authorizations))))
                        .tokenRevocationEndpoint(e -> e.authenticationProviders(list -> list.replaceAll(p -> new OwnedTokenProvider(p, authorizations)))))
                .authorizeHttpRequests(a -> a.requestMatchers("/oauth2/authorize").hasRole("PERSON").anyRequest().authenticated())
                .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint("/login"),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)))
                .addFilterAfter(new IdentitySessionGuard(policy), org.springframework.security.web.context.SecurityContextHolderFilter.class)
                .addFilterAfter(new TokenTransactionFilter(jdbc, transactions, dialect),
                        org.springframework.security.web.context.SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean @Order(3)
    SecurityFilterChain directoryApi(HttpSecurity http, OpaqueTokenIntrospector introspector) throws Exception {
        http.securityMatcher("/api/v1/directory/**", "/api/v1/identity/**", "/api/v1/changes")
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers("/api/v1/identity/**").hasAuthority("SCOPE_identity.state.read")
                        .requestMatchers("/api/v1/directory/mdm/**").hasAuthority("SCOPE_mdm.audit.read")
                        .requestMatchers("/api/v1/changes").hasAuthority("SCOPE_changes.read")
                        .anyRequest().hasAuthority("SCOPE_directory.read"))
                .oauth2ResourceServer(o -> o.opaqueToken(t -> t.introspector(introspector)));
        return http.build();
    }

    @Bean @Order(5)
    SecurityFilterChain browserAndAdministration(HttpSecurity http, AuthenticationPolicy policy,
            CenterProperties properties, java.util.List<UpstreamIdentityProvider> upstreams,
            vip.mate.usercenter.authentication.CompanyLogout companyLogout,
            @org.springframework.beans.factory.annotation.Value("${user-center.portal-logout-redirect:/login}") String portalLogoutRedirect) throws Exception {
        // form-action is checked against the URL after redirects: the login form
        // posts to /login/upstream/** and the 302 points at the upstream
        // authorization page, so that origin has to be listed or the browser
        // silently aborts the hop.
        String upstreamOrigins = upstreams.stream()
                // A non-empty placeholder state is required: providers reject
                // blank states and this call happens at startup, not login.
                .map(p -> java.net.URI.create(p.authorizeUrl("startup")))
                .map(u -> u.getPort() > 0 ? "%s://%s:%d".formatted(u.getScheme(), u.getHost(), u.getPort())
                        : "%s://%s".formatted(u.getScheme(), u.getHost()))
                .distinct().collect(java.util.stream.Collectors.joining(" "));
        http.authorizeHttpRequests(a -> a.requestMatchers("/login", "/login/**", "/center/session", "/logout/continue", "/logout/continue.js", "/error", "/actuator/health").permitAll()
                        .requestMatchers("/api/v1/admin/**", "/admin").hasRole("CENTER_ADMIN")
                        .anyRequest().authenticated())
                // The processing URL deliberately avoids the word "admin": the
                // company WAF blocks /login/admin, and a GET on a POST-only path
                // answers 405, which used to leave administrators staring at the
                // login URL after a refresh.
                .formLogin(f -> f.loginPage("/login").loginProcessingUrl("/center/session")
                        // Administrator form login always lands in the center. Use the configured
                        // browser URL: TLS may terminate before an HTTP reverse-proxy hop, whose
                        // request scheme (or saved request) must not downgrade this redirect.
                        .defaultSuccessUrl(properties.issuer().replaceAll("/$", "") + "/admin", true))
                .securityContext(c -> c.securityContextRepository(new HttpSessionSecurityContextRepository()))
                .logout(l -> l.logoutSuccessHandler((request, response, authentication) ->
                        response.sendRedirect("1".equals(request.getParameter("portal"))
                                ? (companyLogout.enabled() ? companyLogout.url()
                                    : portalLogoutRedirect + (portalLogoutRedirect.contains("?") ? "&" : "?") + "loggedOut=1")
                                : "/login")))
                .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(
                        "default-src 'none'; form-action 'self'"
                                + (upstreamOrigins.isEmpty() ? "" : " " + upstreamOrigins)
                                + "; script-src 'self'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'")))
                .addFilterAfter(new IdentitySessionGuard(policy), org.springframework.security.web.context.SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean OpaqueTokenIntrospector localIntrospector(EncryptedAuthorizationService service) {
        return token -> {
            var auth = service.findByToken(token, org.springframework.security.oauth2.server.authorization.OAuth2TokenType.ACCESS_TOKEN);
            if (auth == null || auth.getAccessToken() == null || !auth.getAccessToken().isActive()) {
                throw new BadOpaqueTokenException("Invalid or revoked access token");
            }
            var attributes = new HashMap<String, Object>();
            attributes.put("sub", auth.getPrincipalName()); attributes.put("client_id", auth.getRegisteredClientId());
            attributes.put("scope", new ArrayList<>(auth.getAccessToken().getToken().getScopes()));
            var authorities = auth.getAccessToken().getToken().getScopes().stream()
                    .<org.springframework.security.core.GrantedAuthority>map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope)).toList();
            return new DefaultOAuth2AuthenticatedPrincipal(auth.getPrincipalName(), attributes, authorities);
        };
    }

    @Bean OAuth2TokenCustomizer<JwtEncodingContext> idTokenClaims(IdentityRepository identities,AuthenticationPolicy policy,EncryptedAuthorizationService authorizations) {
        return context -> {
            if (!"id_token".equals(context.getTokenType().getValue())) return;
            var authorization=context.getAuthorization();
            String subject=authorization==null?context.getPrincipal().getName():authorization.getPrincipalName();
            Map<?,?> evidence=authorization!=null?authorization.getAttributes():
                    context.getPrincipal().getDetails() instanceof Map<?,?> details?details:Map.of();
            Number epoch=evidence.get(EncryptedAuthorizationService.EPOCH) instanceof Number number?number:null;
            var user=identities.find(subject).orElse(null);
            if(epoch==null || user==null || !user.effective() || user.credentialEpoch()!=epoch.longValue()
                    || !policy.valid(subject,evidence) || (authorization!=null && !authorizations.isEligible(authorization))) {
                throw new org.springframework.security.oauth2.core.OAuth2AuthenticationException(
                        new org.springframework.security.oauth2.core.OAuth2Error("invalid_grant"));
            }
            context.getClaims()
                    .subject(user.id()).claim("name", user.displayName())
                    .claim("identity_category", user.category()).claim("credential_epoch", epoch.longValue());
            org.springframework.security.core.Authentication verifiedPrincipal=authorization==null?context.getPrincipal():authorization.getAttribute(java.security.Principal.class.getName());
            Object time=verifiedPrincipal!=null && verifiedPrincipal.getDetails() instanceof Map<?,?> details?details.get(AuthenticationPolicy.VERIFIED_AUTH_TIME):null;
            context.getClaims().claims(claims->{
                // A new center session is not proof of a fresh upstream login.
                if(time instanceof Number number && number.longValue()>0 && number.longValue()<=java.time.Instant.now().getEpochSecond()+30)
                    claims.put("auth_time",number.longValue());
                else claims.remove("auth_time");
            });
        };
    }
}
