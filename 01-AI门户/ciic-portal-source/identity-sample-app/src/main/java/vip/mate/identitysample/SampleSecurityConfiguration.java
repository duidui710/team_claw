package vip.mate.identitysample;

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
public class SampleSecurityConfiguration {
    @Bean IdentityClient identityClient(SampleProperties props) {
        return new IdentityClient(URI.create(props.issuer()),"sample-directory",props.directorySecret());
    }
    @Bean ClientRegistrationRepository registrations(SampleProperties props) {
        String issuer=props.issuer().replaceAll("/$","");
        var client=ClientRegistration.withRegistrationId("user-center").clientId("identity-sample")
                .clientSecret(props.clientSecret()).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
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
    @Bean OAuth2UserService<OidcUserRequest,OidcUser> oidcUsers(IdentityClient client,SampleUsers users) {
        var delegate=new OidcUserService();
        var userInfo=new DefaultOAuth2UserService();
        var rest=new RestTemplate(requestFactory());rest.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        userInfo.setRestOperations(rest);delegate.setOauth2UserService(userInfo);
        return request->{
            var user=delegate.loadUser(request);
            Number epoch=user.getIdToken().getClaim("credential_epoch");
            if (epoch==null) throw authError("missing_identity_epoch");
            try {
                var state=client.state(user.getSubject(),true);
                if (!state.effective() || state.credentialEpoch()!=epoch.longValue()) throw authError("identity_disabled_or_revoked");
            } catch (IdentityClient.Unavailable e) { throw authError("identity_temporarily_unavailable"); }
            var local=users.find(user.getSubject()).filter(SampleUsers.LocalUser::enabled)
                    .orElseThrow(()->authError("application_access_pending"));
            return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_"+local.role())),user.getIdToken(),user.getUserInfo(),"sub");
        };
    }
    private static OAuth2AuthenticationException authError(String code) { return new OAuth2AuthenticationException(new OAuth2Error(code)); }

    @Bean SecurityFilterChain security(HttpSecurity http,ClientRegistrationRepository registrations,
            OAuth2UserService<OidcUserRequest,OidcUser> users,SampleStateGuard guard,OAuth2AuthorizedClientService clients) throws Exception {
        var resolver=new DefaultOAuth2AuthorizationRequestResolver(registrations,"/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        var exchange=new RestClientAuthorizationCodeTokenResponseClient();exchange.setRestClient(tokenRestClient());
        http.authorizeHttpRequests(a->a.requestMatchers("/login","/access-pending","/error","/actuator/health").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN").anyRequest().authenticated())
                .oauth2Login(o->o.loginPage("/login").authorizationEndpoint(e->e.authorizationRequestResolver(resolver))
                        .tokenEndpoint(t->t.accessTokenResponseClient(exchange)).userInfoEndpoint(u->u.oidcUserService(users))
                        .defaultSuccessUrl("/",true).failureUrl("/access-pending"))
                .securityContext(c->c.securityContextRepository(new HttpSessionSecurityContextRepository()))
                .logout(l->l.logoutSuccessUrl("/login").addLogoutHandler((request,response,auth)->{
                    if (auth!=null) clients.removeAuthorizedClient("user-center",auth.getName());
                }))
                .headers(h->h.contentSecurityPolicy(c->c.policyDirectives("default-src 'none'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")))
                .addFilterAfter(guard,SecurityContextHolderFilter.class);
        return http.build();
    }
    @Bean("springSessionConversionService") GenericConversionService sessionConverter(SampleCipher cipher) {
        var result=new GenericConversionService();var write=new SerializingConverter();var read=new DeserializingConverter();
        result.addConverter(Object.class,byte[].class,o->cipher.encrypt(write.convert(o),"sample-session"));
        result.addConverter(byte[].class,Object.class,b->read.convert(cipher.decrypt(b,"sample-session")));
        return result;
    }
}
