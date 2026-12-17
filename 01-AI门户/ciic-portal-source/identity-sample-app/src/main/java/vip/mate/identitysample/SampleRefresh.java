package vip.mate.identitysample;

import java.time.Instant;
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
public class SampleRefresh {
    private final OAuth2AuthorizedClientService clients;
    private final OAuth2AuthorizedClientManager manager;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    public SampleRefresh(OAuth2AuthorizedClientService clients,OAuth2AuthorizedClientManager manager,
                         JdbcTemplate jdbc,PlatformTransactionManager transactions) {
        this.clients=clients;this.manager=manager;this.jdbc=jdbc;this.transaction=new TransactionTemplate(transactions);
    }
    public void ensure(Authentication auth) {
        OAuth2AuthorizedClient stored=clients.loadAuthorizedClient("user-center",auth.getName());
        if (stored==null) throw new IdentityClient.Rejected("application_credential_missing");
        if (stored.getAccessToken().getExpiresAt().isAfter(Instant.now().plusSeconds(30))) return;
        try {
            transaction.executeWithoutResult(status->{
                jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,7))",auth.getName());
                OAuth2AuthorizedClient refreshed=manager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId("user-center").principal(auth).build());
                if (refreshed==null || !refreshed.getAccessToken().getExpiresAt().isAfter(Instant.now())) {
                    throw new IdentityClient.Rejected("application_refresh_rejected");
                }
            });
        } catch (OAuth2AuthorizationException e) {
            if (java.util.Set.of("invalid_grant","invalid_token").contains(e.getError().getErrorCode())) {
                throw new IdentityClient.Rejected("application_refresh_rejected");
            }
            throw new IdentityClient.Unavailable("application_refresh_unavailable");
        } catch (org.springframework.web.client.RestClientException e) { throw new IdentityClient.Unavailable("application_refresh_unavailable"); }
    }
}
