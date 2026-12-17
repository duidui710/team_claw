package vip.mate.mdm;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Configuration
@ConditionalOnProperty(name = "mateclaw.mdm.enabled", havingValue = "true")
public class MdmSecurityConfiguration {
    @Bean
    @Order(1)
    SecurityFilterChain mdmSecurityChain(HttpSecurity http,
            @Value("${mateclaw.mdm.api-key:}") String key) throws Exception {
        if (key == null || key.isBlank() || key.length() < 32) {
            throw new IllegalStateException("MDM API key must contain at least 32 characters");
        }
        return http.securityMatcher("/api/v1/integrations/mdm/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .addFilterBefore(new ApiKeyFilter(key), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    static class ApiKeyFilter extends OncePerRequestFilter {
        private final byte[] expected;
        ApiKeyFilter(String key) { expected = key.getBytes(StandardCharsets.UTF_8); }
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            String supplied = request.getHeader("X-MDM-API-Key");
            if (supplied == null || !MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.UTF_8))) {
                response.setStatus(401);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"message\":\"Invalid MDM API key\"}");
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
