package vip.mate.usercenter.application;

import jakarta.validation.constraints.*;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.configuration.SqlDialect;
import vip.mate.usercenter.identity.IdentityService;

@Service
public class ClientManagement {
    private final JdbcTemplate jdbc;private final ManagedClientRepository clients;private final PasswordEncoder encoder;private final IdentityService identities;
    private final SqlDialect dialect;private final SecureRandom random=new SecureRandom();
    public ClientManagement(JdbcTemplate jdbc,ManagedClientRepository clients,PasswordEncoder encoder,IdentityService identities,SqlDialect dialect){this.jdbc=jdbc;this.clients=clients;this.encoder=encoder;this.identities=identities;this.dialect=dialect;}
    public enum Kind { LOGIN, SERVICE }
    public record Create(@NotBlank @Pattern(regexp="[a-z][a-z0-9-]{2,63}") String clientId,@NotBlank @Size(max=100) String name,
                         @NotNull Kind kind,@NotNull @Size(max=10) Set<String> redirectUris,@NotNull @Size(min=1,max=3) Set<String> scopes){}
    public record Edit(@NotNull @Positive Long expectedVersion,@NotBlank @Size(max=100) String name,
                       @NotNull @Size(max=10) Set<String> redirectUris,@NotNull @Size(min=1,max=3) Set<String> scopes){}
    public record Status(@NotNull @Positive Long expectedVersion,@NotNull Boolean enabled){}
    public record Rotate(@NotNull @Positive Long expectedVersion){}
    public record View(String clientId,String name,Kind kind,Set<String> redirectUris,Set<String> scopes,boolean enabled,long version){}
    public record Issued(View application,String clientSecret){}
    @Transactional public List<View> list(){return jdbc.queryForList("SELECT client_id FROM oauth2_registered_client ORDER BY client_id",String.class).stream().map(this::get).toList();}
    @Transactional public View get(String clientId){
        var rows=jdbc.queryForList("SELECT l.enabled,l.version FROM uc_client_lifecycle l JOIN oauth2_registered_client c ON c.id=l.registered_client_id WHERE c.client_id=? " + dialect.shareLockOf("l"),clientId);
        if(rows.isEmpty())throw missing();var row=rows.getFirst();var client=clients.includingDisabled(clientId);
        return view(client,(boolean)row.get("enabled"),((Number)row.get("version")).longValue());
    }
    @Transactional public Issued create(Create input,String actor){
        validate(input.kind(),input.redirectUris(),input.scopes());
        dialect.lock(jdbc, input.clientId(), 3);
        if(clients.includingDisabled(input.clientId())!=null)throw conflict();
        String secret=secret();
        var builder=RegisteredClient.withId(UUID.randomUUID().toString()).clientId(input.clientId()).clientName(input.name())
                .clientSecret(encoder.encode(secret)).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSettings(ClientSettings.builder().requireProofKey(input.kind()==Kind.LOGIN).requireAuthorizationConsent(false).build())
                .tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE).accessTokenTimeToLive(Duration.ofMinutes(5))
                        .refreshTokenTimeToLive(Duration.ofHours(8)).reuseRefreshTokens(false).build());
        if(input.kind()==Kind.LOGIN)builder.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN);
        else builder.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS);
        input.redirectUris().forEach(builder::redirectUri);input.scopes().forEach(builder::scope);var client=builder.build();clients.save(client);
        if(input.kind()==Kind.SERVICE)jdbc.update(dialect.mysql()
                ? "INSERT INTO uc_application_policy(client_id,sources,fields) VALUES (?,CAST('[]' AS JSON),CAST('[\"id\"]' AS JSON))"
                : "INSERT INTO uc_application_policy(client_id,sources,fields) VALUES (?,ARRAY[]::text[],ARRAY['id'])",input.clientId());
        identities.audit(actor,"application.created",input.clientId(),"SUCCESS");return new Issued(view(client,true,1),secret);
    }
    @Transactional public View edit(String id,Edit input,String actor){
        var client=lock(id,input.expectedVersion());validate(kind(client),input.redirectUris(),input.scopes());
        if(client.getClientName().equals(input.name()) && client.getRedirectUris().equals(input.redirectUris()) && client.getScopes().equals(input.scopes()))return get(id);
        var replacement=RegisteredClient.from(client).clientName(input.name()).redirectUris(uris->{uris.clear();uris.addAll(input.redirectUris());})
                .scopes(scopes->{scopes.clear();scopes.addAll(input.scopes());}).build();clients.save(replacement);advance(client.getId());
        identities.audit(actor,"application.configuration.changed",id,"SUCCESS");return get(id);
    }
    @Transactional public View status(String id,Status input,String actor){
        var client=lock(id,input.expectedVersion());var current=get(id);
        if(current.enabled()==input.enabled())return current;
        jdbc.update("UPDATE uc_client_lifecycle SET enabled=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE registered_client_id=?",input.enabled(),client.getId());
        identities.audit(actor,input.enabled()?"application.enabled":"application.disabled",id,"SUCCESS");return get(id);
    }
    @Transactional public Issued rotate(String id,Rotate input,String actor){
        var client=lock(id,input.expectedVersion());String secret=secret();clients.save(RegisteredClient.from(client).clientSecret(encoder.encode(secret)).build());advance(client.getId());
        identities.audit(actor,"application.secret.rotated",id,"SUCCESS");return new Issued(get(id),secret);
    }
    private RegisteredClient lock(String id,long expected){
        var rows=jdbc.queryForList("SELECT l.version FROM uc_client_lifecycle l JOIN oauth2_registered_client c ON c.id=l.registered_client_id WHERE c.client_id=? " + dialect.updateLockOf("l"),id);
        if(rows.isEmpty())throw missing();if(((Number)rows.getFirst().get("version")).longValue()!=expected)throw conflict();
        return clients.includingDisabled(id);
    }
    private void advance(String id){jdbc.update("UPDATE uc_client_lifecycle SET version=version+1,updated_at=CURRENT_TIMESTAMP WHERE registered_client_id=?",id);}
    private String secret(){byte[] bytes=new byte[48];random.nextBytes(bytes);return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    private static View view(RegisteredClient c,boolean enabled,long version){return new View(c.getClientId(),c.getClientName(),kind(c),Set.copyOf(c.getRedirectUris()),Set.copyOf(c.getScopes()),enabled,version);}
    private static Kind kind(RegisteredClient c){return c.getAuthorizationGrantTypes().contains(AuthorizationGrantType.CLIENT_CREDENTIALS)?Kind.SERVICE:Kind.LOGIN;}
    private static void validate(Kind kind,Set<String> uris,Set<String> scopes){
        var allowed=kind==Kind.LOGIN?Set.of("openid","profile"):Set.of("directory.read","identity.state.read","changes.read");
        if(!allowed.containsAll(scopes) || String.join(",",uris).length()>1000 || (kind==Kind.LOGIN && (!scopes.contains("openid") || uris.isEmpty())) || (kind==Kind.SERVICE && !uris.isEmpty()))throw invalid();
        for(String text:uris){
            try{
                URI uri=URI.create(text);String host=uri.getHost();
                boolean transport="https".equals(uri.getScheme()) || ("http".equals(uri.getScheme()) && Set.of("localhost","127.0.0.1","::1","[::1]").contains(String.valueOf(host)));
                if(text.length()>1000 || !transport || host==null || uri.getRawUserInfo()!=null || uri.getRawFragment()!=null || uri.getPort()>65535 || uri.getPort()==0
                        || uri.getPath()==null || !uri.getPath().startsWith("/") || !uri.normalize().equals(uri) || text.contains("*") || text.contains(","))throw invalid();
            }catch(IllegalArgumentException ex){throw invalid();}
        }
    }
    private static ResponseStatusException invalid(){return new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid application type, scopes or exact callback URI");}
    private static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT,"Application already exists or version changed; read its current state first");}
    private static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Unknown application");}
}
