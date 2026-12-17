package vip.mate.auth.center;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.RefreshTokenOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import vip.mate.identityclient.IdentityClient;

@Configuration
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
@org.springframework.boot.context.properties.EnableConfigurationProperties(PortalIdentityProperties.class)
@org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession(tableName="PORTAL_SESSION",maxInactiveIntervalInSeconds=1800)
public class PortalIdentityConfiguration {
    @Bean IdentityClient identityClient(PortalIdentityProperties props) {
        return new IdentityClient(URI.create(props.issuer()),"portal-directory",props.directorySecret());
    }
    @Bean ClientRegistrationRepository registrations(PortalIdentityProperties props) {
        String issuer=props.issuer().replaceAll("/$","");
        var client=ClientRegistration.withRegistrationId("user-center").clientId("portal-web")
                .clientSecret(props.clientSecret()).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(props.publicBaseUrl().replaceAll("/$","")+"/login/oauth2/code/user-center")
                .scope("openid","profile").issuerUri(issuer).authorizationUri(issuer+"/oauth2/authorize")
                .tokenUri(issuer+"/oauth2/token").jwkSetUri(issuer+"/oauth2/jwks")
                .userInfoUri(issuer+"/userinfo").userNameAttributeName("sub").clientName("用户中心").build();
        return new InMemoryClientRegistrationRepository(client);
    }
    static JdkClientHttpRequestFactory requestFactory() {
        var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory=new JdkClientHttpRequestFactory(http);factory.setReadTimeout(Duration.ofSeconds(2));return factory;
    }
    static RestClient tokenRestClient() {
        return RestClient.builder().requestFactory(requestFactory()).messageConverters(converters->{
            converters.clear();converters.add(new FormHttpMessageConverter());converters.add(new OAuth2AccessTokenResponseHttpMessageConverter());
        }).defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build();
    }
    @Bean OAuth2AuthorizedClientManager authorizedClientManager(ClientRegistrationRepository registrations,OAuth2AuthorizedClientService clients) {
        var refresh=new RestClientRefreshTokenTokenResponseClient();refresh.setRestClient(tokenRestClient());
        var provider=new RefreshTokenOAuth2AuthorizedClientProvider();provider.setAccessTokenResponseClient(refresh);
        var manager=new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations,clients);
        manager.setAuthorizedClientProvider(provider);return manager;
    }
    @Bean OAuth2UserService<OidcUserRequest,OidcUser> portalUsers(IdentityClient client,PortalMappings mappings) {
        var delegate=new OidcUserService();var info=new DefaultOAuth2UserService();
        var rest=new RestTemplate(requestFactory());rest.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        info.setRestOperations(rest);delegate.setOauth2UserService(info);
        return request->{
            var user=delegate.loadUser(request);Number epoch=user.getIdToken().getClaim("credential_epoch");
            if(epoch==null) throw authError("missing_identity_epoch");
            try {
                var state=client.state(user.getSubject(),true);
                if(!state.effective() || state.credentialEpoch()!=epoch.longValue()) throw authError("identity_disabled_or_revoked");
                var local=mappings.login(user.getSubject(),user.getFullName());
                return new PortalOidcUser(local.getUsername(),local.getId(),local.getRole(),user.getIdToken(),user.getUserInfo());
            } catch(IdentityClient.Unavailable e){throw authError("identity_temporarily_unavailable");}
        };
    }
    private static OAuth2AuthenticationException authError(String code){return new OAuth2AuthenticationException(new OAuth2Error(code));}

    @Bean org.springframework.session.web.http.CookieSerializer portalCookie(PortalIdentityProperties props) {
        var cookie=new org.springframework.session.web.http.DefaultCookieSerializer();
        cookie.setCookieName("PORTAL_SESSION");cookie.setUseBase64Encoding(true);cookie.setUseHttpOnlyCookie(true);cookie.setUseSecureCookie(props.cookieSecure());
        cookie.setSameSite("Lax");cookie.setCookiePath("/");return cookie;
    }
    @Bean("springSessionConversionService") GenericConversionService sessionConverter(PortalCipher cipher) {
        var conversion=new GenericConversionService();var write=new SerializingConverter();var read=new DeserializingConverter();
        conversion.addConverter(Object.class,byte[].class,o->cipher.encrypt(write.convert(o),"portal-session"));
        conversion.addConverter(byte[].class,Object.class,b->read.convert(cipher.decrypt(b,"portal-session")));return conversion;
    }
    @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<PortalSessionGuard> guardRegistration(PortalSessionGuard guard) {
        var registration=new org.springframework.boot.web.servlet.FilterRegistrationBean<>(guard);registration.setEnabled(false);return registration;
    }
    @Bean SecurityFilterChain portalSecurity(HttpSecurity http,ClientRegistrationRepository registrations,
            OAuth2UserService<OidcUserRequest,OidcUser> users,PortalSessionGuard guard,OAuth2AuthorizedClientService clients,
            PortalIdentityProperties properties,vip.mate.config.JwtAuthFilter jwt,vip.mate.kbopen.auth.KbOpenApiAuthFilter kb,
            org.springframework.beans.factory.ObjectProvider<vip.mate.workspace.core.service.PersonalWorkspaceService> personalWorkspace,
            org.springframework.beans.factory.ObjectProvider<vip.mate.auth.service.AuthService> authService) throws Exception {
        URI base=URI.create(properties.publicBaseUrl());
        if(!"https".equals(base.getScheme()) && !("http".equals(base.getScheme()) && java.util.Set.of("localhost","127.0.0.1","::1").contains(base.getHost()))) {
            org.slf4j.LoggerFactory.getLogger(PortalIdentityConfiguration.class)
                .warn("Portal public-base-url {} is not HTTPS or loopback HTTP; allowed for test environments only", properties.publicBaseUrl());
        }
        var resolver=new DefaultOAuth2AuthorizationRequestResolver(registrations,"/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        var exchange=new RestClientAuthorizationCodeTokenResponseClient();exchange.setRestClient(tokenRestClient());
        http.csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a->a.requestMatchers(org.springframework.http.HttpMethod.GET,"/api/v1/auth/config","/api/v1/auth/csrf","/api/v1/settings/language","/actuator/health","/error").permitAll()
                    .requestMatchers("/api/v1/channels/webhook/**","/api/v1/channels/webchat/**","/api/v1/open/kb/**","/api/v1/talk/ws","/api/v1/desktop/ws").permitAll()
                    .requestMatchers("/h2-console/**","/api/v1/setup/**","/api/v1/auth/login","/api/v1/auth/sso/**").denyAll()
                    .requestMatchers("/swagger-ui/**","/swagger-ui.html","/v3/api-docs/**","/v3/api-docs.yaml","/webjars/**").hasRole("ADMIN")
                    .requestMatchers("/api/v1/identity/admissions/**","/api/v1/identity/mdm/**","/api/v1/identity/sync","/api/v1/identity/sync/**").hasRole("ADMIN")
                    .requestMatchers("/api/**").authenticated().anyRequest().permitAll())
                .oauth2Login(o->o.loginPage(properties.publicBaseUrl()+"/login")
                    .authorizationEndpoint(e->e.authorizationRequestResolver(resolver)).tokenEndpoint(t->t.accessTokenResponseClient(exchange))
                    .userInfoEndpoint(u->u.oidcUserService(users)).successHandler((request,response,auth)->{
                        if(auth.getPrincipal() instanceof PortalOidcUser person) {
                            ((org.springframework.security.authentication.AbstractAuthenticationToken)auth).setDetails(person.userId());
                            new HttpSessionSecurityContextRepository().saveContext(org.springframework.security.core.context.SecurityContextHolder.getContext(),request,response);
                        }
                        response.sendRedirect(properties.publicBaseUrl()+"/chat");
                    }).failureHandler((request,response,error)->response.sendRedirect(properties.publicBaseUrl()+"/login?identityError=access_failed")))
                .securityContext(c->c.securityContextRepository(new HttpSessionSecurityContextRepository()))
                .logout(l->l.logoutSuccessUrl(properties.issuer().replaceAll("/$", "")+"/logout/continue").addLogoutHandler((request,response,auth)->{
                    if(auth!=null && auth.getPrincipal() instanceof PortalOidcUser) clients.removeAuthorizedClient("user-center",auth.getName());
                }))
                .exceptionHandling(e->e.authenticationEntryPoint((req,res,ex)->PortalSessionGuard.reject(res,401,"authentication_required")))
                .headers(h->h.frameOptions(f->f.sameOrigin()))
                .addFilterAfter(guard,SecurityContextHolderFilter.class)
                .addFilterBefore(kb,org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwt,org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new vip.mate.config.PersonalWorkspaceFilter(personalWorkspace,authService),vip.mate.config.JwtAuthFilter.class);
        return http.build();
    }
}
