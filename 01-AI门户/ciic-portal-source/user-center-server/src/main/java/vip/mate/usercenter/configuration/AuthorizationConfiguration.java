package vip.mate.usercenter.configuration;

import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import vip.mate.usercenter.authentication.PersistentSigningKeys;

@Configuration
public class AuthorizationConfiguration {
    @Bean PasswordEncoder passwordEncoder() { return PasswordEncoderFactories.createDelegatingPasswordEncoder(); }

    @Bean @DependsOnDatabaseInitialization
    vip.mate.usercenter.application.ManagedClientRepository registeredClients(JdbcTemplate jdbc, SqlDialect dialect) {
        return new vip.mate.usercenter.application.ManagedClientRepository(jdbc, dialect);
    }

    @Bean @DependsOnDatabaseInitialization
    OAuth2AuthorizationConsentService consents(JdbcTemplate jdbc, RegisteredClientRepository clients) {
        return new JdbcOAuth2AuthorizationConsentService(jdbc, clients);
    }

    @Bean @DependsOnDatabaseInitialization
    JWKSource<SecurityContext> signingKeys(PersistentSigningKeys keys) { return new ImmutableJWKSet<>(keys.loadOrCreate()); }

    @Bean JwtDecoder jwtDecoder(JWKSource<SecurityContext> keys) {
        return OAuth2AuthorizationServerConfiguration.jwtDecoder(keys);
    }

    @Bean AuthorizationServerSettings serverSettings(CenterProperties props) {
        return AuthorizationServerSettings.builder().issuer(props.issuer()).build();
    }

    @Bean UserDetailsService centerAdminDetails(JdbcTemplate jdbc) {
        return username -> jdbc.query("SELECT * FROM uc_admin WHERE username = ?", (r, n) ->
                User.withUsername(r.getString("username")).password(r.getString("password_hash"))
                        .roles("CENTER_ADMIN").disabled(!r.getBoolean("enabled")).build(), username)
                .stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("Unknown center administrator"));
    }

    @org.springframework.beans.factory.annotation.Value("${PORTAL_MDM_AUDIT_SECRET:}")
    private String auditSecret = "";

    @Bean ApplicationRunner initialize(CenterProperties props, JdbcTemplate jdbc, SqlDialect dialect,
                                       PasswordEncoder encoder, RegisteredClientRepository clients,
                                       org.springframework.transaction.PlatformTransactionManager transactions) {
        return args -> {
            if (props.bootstrapPassword().length() < 16) throw new IllegalArgumentException("UC_ADMIN_PASSWORD must have at least 16 characters");
            jdbc.update(dialect.mysql() ? "INSERT IGNORE INTO uc_admin(username,password_hash) VALUES (?,?)"
                            : "INSERT INTO uc_admin(username,password_hash) VALUES (?,?) ON CONFLICT DO NOTHING",
                    props.bootstrapAdmin(), encoder.encode(props.bootstrapPassword()));
            var registrations = new java.util.ArrayList<>(props.clients());
            if (auditSecret.length() >= 32 && auditSecret.length() <= 72) {
                registrations.add(new CenterProperties.Client("portal-mdm-audit", auditSecret,
                        List.of(), List.of("mdm.audit.read")));
            }
            for (var client : registrations) {
                if (client.secret().length() < 32) throw new IllegalArgumentException("Client secrets must have at least 32 characters");
                new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status->{
                dialect.lock(jdbc, client.id(), 3);
                // Disabled or rotated clients must not be recreated from stale
                // bootstrap environment values after a restart.
                if (jdbc.queryForObject("SELECT count(*) FROM oauth2_registered_client WHERE client_id=?",Integer.class,client.id())!=0) {
                    ensurePortalDirectoryPolicy(jdbc, dialect, client.id());
                    return;
                }
                var builder = RegisteredClient.withId(UUID.randomUUID().toString()).clientId(client.id())
                        .clientSecret(encoder.encode(client.secret()))
                        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                        .clientSettings(ClientSettings.builder().requireProofKey(!client.redirectUris().isEmpty())
                                .requireAuthorizationConsent(false).build())
                        .tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                                .accessTokenTimeToLive(Duration.ofMinutes(5)).refreshTokenTimeToLive(Duration.ofHours(8))
                                .reuseRefreshTokens(false).build());
                if (client.redirectUris().isEmpty()) builder.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS);
                else {
                    builder.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN);
                    client.redirectUris().forEach(builder::redirectUri);
                }
                client.scopes().forEach(builder::scope);
                clients.save(builder.build());
                // Deliberately no general directory policy or login grants for this client.
                if ("portal-mdm-audit".equals(client.id())) return;
                if (client.redirectUris().isEmpty()) {
                    if ("portal-directory".equals(client.id())) jdbc.update(dialect.mysql() ? """
                            INSERT IGNORE INTO uc_application_policy(client_id,sources,fields)
                            VALUES (?,CAST('["mdm:ciic"]' AS JSON),CAST('["id","sourceSystem","personCode","displayName","loginName","email","category","active","deleted","effective","stateVersion","credentialEpoch","companyCode","departmentCode","organizationPending"]' AS JSON))
                            """ : """
                            INSERT INTO uc_application_policy(client_id,sources,fields)
                            VALUES (?,ARRAY['mdm:ciic'],ARRAY['id','sourceSystem','personCode','displayName','loginName','email','category','active','deleted','effective','stateVersion','credentialEpoch','companyCode','departmentCode','organizationPending'])
                            ON CONFLICT DO NOTHING
                            """, client.id());
                    else jdbc.update(dialect.mysql() ? """
                            INSERT IGNORE INTO uc_application_policy(client_id,sources,fields)
                            VALUES (?,CAST('["test:feishu","test:mdm"]' AS JSON),CAST('["id","displayName","loginName","category","active","stateVersion","credentialEpoch"]' AS JSON))
                            """ : """
                            INSERT INTO uc_application_policy(client_id,sources,fields)
                            VALUES (?,ARRAY['test:feishu','test:mdm'],ARRAY['id','displayName','loginName','category','active','stateVersion','credentialEpoch'])
                            ON CONFLICT DO NOTHING
                            """, client.id());
                    ensurePortalDirectoryPolicy(jdbc, dialect, client.id());
                }
                });
            }
        };
    }

    /** Merges the portal-directory policy in Java so both dialects share one code path. */
    private static void ensurePortalDirectoryPolicy(JdbcTemplate jdbc, SqlDialect dialect, String clientId) {
        if (!"portal-directory".equals(clientId)) return;
        var policies = jdbc.query("SELECT * FROM uc_application_policy WHERE client_id=?", (r, n) ->
                java.util.Map.entry(dialect.decodeList(r, "sources"), dialect.decodeList(r, "fields")), clientId);
        if (policies.isEmpty()) return;
        var sources = new java.util.ArrayList<>(policies.getFirst().getKey());
        if (!sources.contains("mdm:ciic")) sources.add("mdm:ciic");
        var fields = new java.util.ArrayList<>(policies.getFirst().getValue());
        for (String field : List.of("id","sourceSystem","personCode","displayName","loginName","email","category","active","deleted",
                "effective","stateVersion","credentialEpoch","companyCode","departmentCode","organizationPending")) {
            if (!fields.contains(field)) fields.add(field);
        }
        jdbc.update("UPDATE uc_application_policy SET sources=" + dialect.listPlaceholder()
                        + ",fields=" + dialect.listPlaceholder() + " WHERE client_id=?",
                dialect.encodeList(sources), dialect.encodeList(fields), clientId);
    }
}
