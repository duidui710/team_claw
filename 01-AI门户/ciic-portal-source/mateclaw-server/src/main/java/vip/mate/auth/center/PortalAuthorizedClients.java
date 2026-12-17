package vip.mate.auth.center;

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
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalAuthorizedClients implements OAuth2AuthorizedClientService {
    private final JdbcTemplate jdbc;
    private final ClientRegistrationRepository registrations;
    private final PortalCipher cipher;
    private final ObjectMapper json=new ObjectMapper();
    public PortalAuthorizedClients(JdbcTemplate jdbc,ClientRegistrationRepository registrations,PortalCipher cipher) {
        this.jdbc=jdbc;this.registrations=registrations;this.cipher=cipher;
    }
    @Override @SuppressWarnings("unchecked")
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String registration,String principal) {
        var rows=jdbc.queryForList("SELECT encrypted_tokens,center_user_id,credential_epoch FROM mate_center_authorized_client WHERE registration_id=? AND principal_name=?",registration,principal);
        if (rows.isEmpty()) return null;
        try {
            var row=rows.getFirst();
            if(row.get("center_user_id")==null || row.get("credential_epoch")==null) return null;
            var data=json.readTree(cipher.decrypt((String)row.get("encrypted_tokens"),purpose(registration,principal)));
            if(!row.get("center_user_id").equals(data.path("centerId").asText())
                    || ((Number)row.get("credential_epoch")).longValue()!=data.path("epoch").asLong(-1)) throw new IllegalStateException("Client credential identity metadata mismatch");
            var scopes=new HashSet<String>();data.path("scopes").forEach(node->scopes.add(node.asText()));
            var access=new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,data.path("access").asText(),
                    Instant.parse(data.path("issued").asText()),Instant.parse(data.path("expires").asText()),scopes);
            OAuth2RefreshToken refresh=data.has("refresh")?new OAuth2RefreshToken(data.path("refresh").asText(),
                    Instant.parse(data.path("refreshIssued").asText()),data.has("refreshExpires")?Instant.parse(data.path("refreshExpires").asText()):null):null;
            return (T)new OAuth2AuthorizedClient(registrations.findByRegistrationId(registration),principal,access,refresh);
        } catch (java.io.IOException e) { throw new IllegalStateException("Cannot decode portal client credentials",e); }
    }
    @org.springframework.transaction.annotation.Transactional
    @Override public void saveAuthorizedClient(OAuth2AuthorizedClient client,Authentication principal) {
        if(!(principal.getPrincipal() instanceof PortalOidcUser person)) throw new vip.mate.identityclient.IdentityClient.Rejected("client_credential_identity_missing");
        jdbc.queryForList("SELECT id FROM mate_user WHERE username=? FOR UPDATE",principal.getName());
        var data=new HashMap<String,Object>();data.put("centerId",person.getSubject());data.put("epoch",person.credentialEpoch());
        var token=client.getAccessToken();
        data.put("access",token.getTokenValue());data.put("issued",token.getIssuedAt().toString());
        data.put("expires",token.getExpiresAt().toString());data.put("scopes",token.getScopes());
        if (client.getRefreshToken()!=null) {
            var refresh=client.getRefreshToken();data.put("refresh",refresh.getTokenValue());data.put("refreshIssued",refresh.getIssuedAt().toString());
            if (refresh.getExpiresAt()!=null) data.put("refreshExpires",refresh.getExpiresAt().toString());
        }
        try {
            String registration=client.getClientRegistration().getRegistrationId();
            String encrypted=cipher.encrypt(json.writeValueAsString(data),purpose(registration,principal.getName()));
            if (jdbc.update("UPDATE mate_center_authorized_client SET encrypted_tokens=?,center_user_id=?,credential_epoch=?,updated_at=CURRENT_TIMESTAMP WHERE registration_id=? AND principal_name=?",
                    encrypted,person.getSubject(),person.credentialEpoch(),registration,principal.getName())==0) {
                jdbc.update("INSERT INTO mate_center_authorized_client(registration_id,principal_name,encrypted_tokens,center_user_id,credential_epoch) VALUES (?,?,?,?,?)",
                        registration,principal.getName(),encrypted,person.getSubject(),person.credentialEpoch());
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Cannot encode portal client credentials",e); }
    }
    @org.springframework.transaction.annotation.Transactional
    @Override public void removeAuthorizedClient(String registration,String principal) {
        jdbc.queryForList("SELECT id FROM mate_user WHERE username=? FOR UPDATE",principal);
        jdbc.update("DELETE FROM mate_center_authorized_client WHERE registration_id=? AND principal_name=?",registration,principal);
    }
    private static String purpose(String registration,String principal) { return "portal-client:"+registration+":"+principal; }
}
