package vip.mate.identitysample;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.stereotype.Service;

@Service
public class EncryptedAuthorizedClients implements OAuth2AuthorizedClientService {
    private final JdbcTemplate jdbc;
    private final ClientRegistrationRepository registrations;
    private final SampleCipher cipher;
    private final ObjectMapper json=new ObjectMapper();
    public EncryptedAuthorizedClients(JdbcTemplate jdbc,ClientRegistrationRepository registrations,SampleCipher cipher) {
        this.jdbc=jdbc;this.registrations=registrations;this.cipher=cipher;
    }
    @Override @SuppressWarnings("unchecked")
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String registration,String principal) {
        var rows=jdbc.queryForList("SELECT encrypted_tokens FROM sample_authorized_client WHERE registration_id=? AND principal_name=?",String.class,registration,principal);
        if (rows.isEmpty()) return null;
        try {
            var data=json.readTree(cipher.decrypt(rows.getFirst(),purpose(registration,principal)));
            var scopes=new HashSet<String>();data.path("scopes").forEach(node->scopes.add(node.asText()));
            var access=new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,data.path("access").asText(),
                    Instant.parse(data.path("issued").asText()),Instant.parse(data.path("expires").asText()),scopes);
            OAuth2RefreshToken refresh=data.has("refresh")?new OAuth2RefreshToken(data.path("refresh").asText(),
                    Instant.parse(data.path("refreshIssued").asText()),data.has("refreshExpires")?Instant.parse(data.path("refreshExpires").asText()):null):null;
            return (T)new OAuth2AuthorizedClient(registrations.findByRegistrationId(registration),principal,access,refresh);
        } catch (java.io.IOException e) { throw new IllegalStateException("Cannot decode sample client credentials",e); }
    }
    @Override public void saveAuthorizedClient(OAuth2AuthorizedClient client,Authentication principal) {
        var data=new HashMap<String,Object>();
        var token=client.getAccessToken();
        data.put("access",token.getTokenValue());data.put("issued",token.getIssuedAt().toString());
        data.put("expires",token.getExpiresAt().toString());data.put("scopes",token.getScopes());
        if (client.getRefreshToken()!=null) {
            var refresh=client.getRefreshToken();data.put("refresh",refresh.getTokenValue());data.put("refreshIssued",refresh.getIssuedAt().toString());
            if (refresh.getExpiresAt()!=null) data.put("refreshExpires",refresh.getExpiresAt().toString());
        }
        try {
            String registration=client.getClientRegistration().getRegistrationId();
            jdbc.update("""
                    INSERT INTO sample_authorized_client(registration_id,principal_name,encrypted_tokens) VALUES (?,?,?)
                    ON CONFLICT(registration_id,principal_name) DO UPDATE SET encrypted_tokens=EXCLUDED.encrypted_tokens,updated_at=CURRENT_TIMESTAMP
                    """,registration,principal.getName(),cipher.encrypt(json.writeValueAsString(data),purpose(registration,principal.getName())));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Cannot encode sample client credentials",e); }
    }
    @Override public void removeAuthorizedClient(String registration,String principal) {
        jdbc.update("DELETE FROM sample_authorized_client WHERE registration_id=? AND principal_name=?",registration,principal);
    }
    private static String purpose(String registration,String principal) { return "sample-client:"+registration+":"+principal; }
}
