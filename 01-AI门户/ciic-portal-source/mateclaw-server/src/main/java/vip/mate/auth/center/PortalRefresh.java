package vip.mate.auth.center;

import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vip.mate.identityclient.IdentityClient;

@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalRefresh {
    private final OAuth2AuthorizedClientService clients;
    private final OAuth2AuthorizedClientManager manager;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    public PortalRefresh(OAuth2AuthorizedClientService clients,OAuth2AuthorizedClientManager manager,
            JdbcTemplate jdbc,PlatformTransactionManager transactions) {
        this.clients=clients;this.manager=manager;this.jdbc=jdbc;this.transaction=new TransactionTemplate(transactions);
    }
    public void ensure(Authentication auth) {
        OAuth2AuthorizedClient stored=clients.loadAuthorizedClient("user-center",auth.getName());
        if(stored==null) throw new IdentityClient.Rejected("portal_credential_missing");
        if(stored.getAccessToken().getExpiresAt().isAfter(Instant.now().plusSeconds(30))) return;
        try {
            transaction.executeWithoutResult(status->{
                jdbc.queryForList("SELECT id FROM mate_user WHERE username=? FOR UPDATE",auth.getName());
                OAuth2AuthorizedClient refreshed=manager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId("user-center").principal(auth).build());
                if(refreshed==null || !refreshed.getAccessToken().getExpiresAt().isAfter(Instant.now())) throw new IdentityClient.Rejected("portal_refresh_rejected");
            });
        } catch(OAuth2AuthorizationException e) {
            if(java.util.Set.of("invalid_grant","invalid_token").contains(e.getError().getErrorCode())) throw new IdentityClient.Rejected("portal_refresh_rejected");
            throw new IdentityClient.Unavailable("portal_refresh_unavailable");
        } catch(org.springframework.web.client.RestClientException e){throw new IdentityClient.Unavailable("portal_refresh_unavailable");}
    }
}
