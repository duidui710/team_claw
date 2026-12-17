package vip.mate.usercenter.authentication;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.security.Principal;
import java.sql.ResultSet;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.usercenter.configuration.SqlDialect;
import vip.mate.usercenter.identity.IdentityRepository;

/** Uses the framework's versioned serialization, protecting every sensitive text column. */
@Service
@DependsOnDatabaseInitialization
public class EncryptedAuthorizationService implements OAuth2AuthorizationService {
    public static final String EPOCH = "center.credential_epoch";
    public static final String CLIENT_VERSION = "center.client_version";
    private static final List<String> COLUMNS = List.of("id", "registered_client_id", "principal_name",
            "authorization_grant_type", "authorized_scopes", "attributes", "state",
            "authorization_code_value", "authorization_code_issued_at", "authorization_code_expires_at", "authorization_code_metadata",
            "access_token_value", "access_token_issued_at", "access_token_expires_at", "access_token_metadata",
            "access_token_type", "access_token_scopes", "oidc_id_token_value", "oidc_id_token_issued_at",
            "oidc_id_token_expires_at", "oidc_id_token_metadata", "refresh_token_value", "refresh_token_issued_at",
            "refresh_token_expires_at", "refresh_token_metadata", "user_code_value", "user_code_issued_at",
            "user_code_expires_at", "user_code_metadata", "device_code_value", "device_code_issued_at",
            "device_code_expires_at", "device_code_metadata");
    private static final Set<String> ENCRYPTED = Set.of("attributes", "state", "authorization_code_value",
            "authorization_code_metadata", "access_token_value", "access_token_metadata", "oidc_id_token_value",
            "oidc_id_token_metadata", "refresh_token_value", "refresh_token_metadata", "user_code_value",
            "user_code_metadata", "device_code_value", "device_code_metadata");
    private final JdbcOAuth2AuthorizationService delegate;
    private final JdbcTemplate jdbc;
    private final IdentityRepository identities;
    private final AuthenticationPolicy policy;
    private final SqlDialect dialect;

    public EncryptedAuthorizationService(JdbcTemplate jdbc, RegisteredClientRepository clients,
                                         SecretCipher cipher, IdentityRepository identities,AuthenticationPolicy policy,SqlDialect dialect) {
        this.jdbc = jdbc; this.identities = identities;this.policy=policy;this.dialect=dialect;
        this.delegate = new JdbcOAuth2AuthorizationService(jdbc, clients);
        var parameters = new JdbcOAuth2AuthorizationService.OAuth2AuthorizationParametersMapper();
        var rows = new JdbcOAuth2AuthorizationService.OAuth2AuthorizationRowMapper(clients);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        json.registerModules(org.springframework.security.jackson2.SecurityJackson2Modules.getModules(getClass().getClassLoader()));
        json.registerModule(new org.springframework.security.oauth2.server.authorization.jackson2.OAuth2AuthorizationServerJackson2Module());
        // Explicitly permit this scalar type; do not enable unrestricted polymorphic deserialization.
        json.addMixIn(Long.class, LongValueMixin.class);
        parameters.setObjectMapper(json);
        rows.setObjectMapper(json);
        delegate.setAuthorizationParametersMapper(auth -> {
            var values = parameters.apply(auth);
            if (values.size() != COLUMNS.size()) throw new IllegalStateException("Framework authorization schema changed");
            for (int i = 0; i < values.size(); i++) {
                String column = COLUMNS.get(i);
                Object value = values.get(i).getValue();
                if (value != null && ENCRYPTED.contains(column)) {
                    values.set(i, new SqlParameterValue(Types.VARCHAR,
                            cipher.encrypt(value.toString(), "authorization:" + auth.getId() + ":" + column)));
                }
            }
            return values;
        });
        delegate.setAuthorizationRowMapper((rs, index) -> {
            String id = rs.getString("id");
            ResultSet decrypted = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
                    new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(rs, args);
                            if ("getString".equals(method.getName()) && args[0] instanceof String column
                                    && ENCRYPTED.contains(column) && result != null) {
                                return cipher.decrypt(result.toString(), "authorization:" + id + ":" + column);
                            }
                            return result;
                        } catch (InvocationTargetException e) { throw e.getCause(); }
                    });
            return rows.mapRow(decrypted, index);
        });
    }

    @Override
    @Transactional
    public void save(OAuth2Authorization original) {
        OAuth2Authorization auth = original;
        // Token/authorization requests hold this shared fence before client
        // authentication. Management writes take the exclusive lock.
        var client=jdbc.queryForList("SELECT enabled,version FROM uc_client_lifecycle WHERE registered_client_id=? " + dialect.shareLock(),auth.getRegisteredClientId());
        if(client.isEmpty() || !Boolean.TRUE.equals(client.getFirst().get("enabled")))throw invalidClientGrant();
        long version=((Number)client.getFirst().get("version")).longValue();
        Object admitted=auth.getAttribute(CLIENT_VERSION);
        if(admitted==null){
            if(jdbc.queryForObject("SELECT count(*) FROM oauth2_authorization WHERE id=?",Integer.class,auth.getId())!=0)throw invalidClientGrant();
            auth=OAuth2Authorization.from(auth).attribute(CLIENT_VERSION,version).build();
        }else if(!(admitted instanceof Number number) || number.longValue()!=version)throw invalidClientGrant();
        if (!AuthorizationGrantType.CLIENT_CREDENTIALS.equals(auth.getAuthorizationGrantType())) {
            Authentication principal = auth.getAttribute(Principal.class.getName());
            if(principal!=null && principal.getDetails() instanceof Map<?,?> details){
                var builder=OAuth2Authorization.from(auth);
                for(String key:List.of(EPOCH,AuthenticationPolicy.GENERATION,AuthenticationPolicy.MODE,AuthenticationPolicy.PROVIDER,AuthenticationPolicy.DOMAIN,AuthenticationPolicy.SUBJECT)){
                    if(auth.getAttribute(key)==null && details.get(key)!=null)builder.attribute(key,details.get(key));
                }
                auth=builder.build();
            }
            if (!isEligible(auth)) throw new org.springframework.security.oauth2.core.OAuth2AuthenticationException(
                    new org.springframework.security.oauth2.core.OAuth2Error("invalid_grant","Verified authentication provenance is missing or no longer valid",null));
        }
        delegate.save(auth);
        jdbc.update("DELETE FROM uc_oauth_token_index WHERE authorization_id = ?", auth.getId());
        index(auth, auth.getAttribute("state"), "state");
        for (var type : List.of(OAuth2AuthorizationCode.class, OAuth2AccessToken.class,
                OidcIdToken.class, OAuth2RefreshToken.class)) {
            var token = auth.getToken(type);
            if (token != null) index(auth, token.getToken().getTokenValue(), switch (type.getSimpleName()) {
                case "OAuth2AuthorizationCode" -> "code";
                case "OAuth2AccessToken" -> "access_token";
                case "OidcIdToken" -> "id_token";
                default -> "refresh_token";
            });
        }
    }

    private void index(OAuth2Authorization auth, String value, String type) {
        if (value != null) jdbc.update("INSERT INTO uc_oauth_token_index(token_hash,token_type,authorization_id) VALUES (?,?,?)",
                SecretCipher.hash(value), type, auth.getId());
    }

    @Override @Transactional
    public void remove(OAuth2Authorization authorization) {
        // MySQL/PolarDB-X has no ON DELETE CASCADE from oauth2_authorization.
        jdbc.update("DELETE FROM uc_oauth_token_index WHERE authorization_id = ?", authorization.getId());
        delegate.remove(authorization);
    }

    @Override @Transactional
    public OAuth2Authorization findById(String id) {
        if(jdbc.queryForList("SELECT a.id FROM oauth2_authorization a JOIN uc_client_lifecycle c ON c.registered_client_id=a.registered_client_id WHERE a.id=? AND c.enabled=true " + dialect.shareLockOf("c"),String.class,id).isEmpty())return null;
        var auth = delegate.findById(id);
        return auth != null && isEligible(auth) ? auth : null;
    }

    @Override @Transactional
    public OAuth2Authorization findByToken(String token, OAuth2TokenType type) {
        var ids = type == null
                ? jdbc.queryForList("SELECT authorization_id FROM uc_oauth_token_index WHERE token_hash = ?", String.class, SecretCipher.hash(token))
                : jdbc.queryForList("SELECT authorization_id FROM uc_oauth_token_index WHERE token_hash = ? AND token_type = ?",
                        String.class, SecretCipher.hash(token), type.getValue());
        return ids.stream().distinct().map(this::findById).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    public boolean isEligible(OAuth2Authorization auth) {
        if(!(auth.getAttribute(CLIENT_VERSION) instanceof Number generation))return false;
        if(jdbc.queryForObject("SELECT count(*) FROM uc_client_lifecycle WHERE registered_client_id=? AND enabled=true AND version=?",Integer.class,auth.getRegisteredClientId(),generation.longValue())!=1)return false;
        if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(auth.getAuthorizationGrantType())) return true;
        Authentication principal=auth.getAttribute(Principal.class.getName());
        if(principal==null || !principal.isAuthenticated() || !auth.getPrincipalName().equals(principal.getName())
                || principal.getAuthorities().stream().noneMatch(authority->"ROLE_PERSON".equals(authority.getAuthority()))
                || !(principal.getDetails() instanceof Map<?,?> details))return false;
        for(String key:List.of(EPOCH,AuthenticationPolicy.GENERATION,AuthenticationPolicy.MODE,AuthenticationPolicy.PROVIDER,AuthenticationPolicy.DOMAIN,AuthenticationPolicy.SUBJECT)){
            if(!java.util.Objects.equals(auth.getAttribute(key),details.get(key)))return false;
        }
        return policy.valid(auth.getPrincipalName(),auth.getAttributes());
    }

    private static org.springframework.security.oauth2.core.OAuth2AuthenticationException invalidClientGrant(){return new org.springframework.security.oauth2.core.OAuth2AuthenticationException(
            new org.springframework.security.oauth2.core.OAuth2Error("invalid_grant","Application configuration or credentials changed",null));}

    @com.fasterxml.jackson.annotation.JsonTypeInfo(use = com.fasterxml.jackson.annotation.JsonTypeInfo.Id.CLASS)
    private abstract static class LongValueMixin {}
}
