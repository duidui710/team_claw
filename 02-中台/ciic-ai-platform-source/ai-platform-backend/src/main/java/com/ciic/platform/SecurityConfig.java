package com.ciic.platform;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.*;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
@Configuration
public class SecurityConfig {
 @Bean PasswordEncoder passwords(){return new BCryptPasswordEncoder(12);}
 @Bean UserDetailsService users(JdbcTemplate db){return username->{var rows=db.queryForList("SELECT id,username,password_hash,role FROM platform_user WHERE username=? AND status='ACTIVE'",username);if(rows.isEmpty())throw new UsernameNotFoundException("Invalid credentials");var u=rows.getFirst();return User.withUsername((String)u.get("id")).password((String)u.get("password_hash")).roles((String)u.get("role")).build();};}
 @Bean AuthenticationManager manager(UserDetailsService users,PasswordEncoder passwords){var provider=new DaoAuthenticationProvider(users);provider.setPasswordEncoder(passwords);return new ProviderManager(provider);}
 @Bean HttpSessionSecurityContextRepository contexts(){return new HttpSessionSecurityContextRepository();}
 @Bean HttpSessionCsrfTokenRepository csrf(){return new HttpSessionCsrfTokenRepository();}
 @Bean SecurityFilterChain security(HttpSecurity http,HttpSessionSecurityContextRepository contexts,HttpSessionCsrfTokenRepository csrf,ObjectProvider<UserCenterLogin> userCenters)throws Exception{
  var userCenter = userCenters.getIfAvailable();
  http.securityContext(c->c.securityContextRepository(contexts)).csrf(c->c.csrfTokenRepository(csrf).ignoringRequestMatchers("/internal/**"))
   .authorizeHttpRequests(a->{
    a.dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
        .requestMatchers(HttpMethod.GET, OpenAiModelsController.PATH).permitAll()
        .requestMatchers("/health", "/api/v1/auth/csrf", "/api/v1/auth/mode", "/internal/**").permitAll();
    if (userCenter == null) {
     a.requestMatchers("/api/v1/auth/login").permitAll();
     var authenticated = AuthenticatedAuthorizationManager.<RequestAuthorizationContext>authenticated();
     a.anyRequest().access((auth, request) -> auth.get() instanceof OAuth2AuthenticationToken
         ? new AuthorizationDecision(false) : authenticated.authorize(auth, request));
    } else {
     a.requestMatchers(UserCenterLogin.START + "/user-center", UserCenterLogin.CALLBACK).permitAll()
         .requestMatchers("/api/v1/auth/login").denyAll();
     a.anyRequest().authenticated();
    }
   })
   .exceptionHandling(e->e.authenticationEntryPoint((q,r,x)->{r.setStatus(401);r.setContentType("application/json");r.getWriter().write("{\"code\":\"UNAUTHENTICATED\"}");}).accessDeniedHandler((q,r,x)->{r.setStatus(403);r.setContentType("application/json");r.getWriter().write("{\"code\":\"FORBIDDEN\"}");}))
   .logout(l->l.logoutUrl("/api/v1/auth/logout").logoutSuccessHandler((q,r,a)->r.setStatus(204)));
  if (userCenter != null) userCenter.configure(http, contexts);
  return http.build();
 }
}
