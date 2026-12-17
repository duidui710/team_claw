package vip.mate.usercenter.authentication;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.change.ChangeLog;
import vip.mate.usercenter.configuration.CenterProperties;
import vip.mate.usercenter.identity.IdentityRepository;

/** Persistent authentication provenance; hiding a login button is not a trust boundary. */
@Service
@DependsOnDatabaseInitialization
public class AuthenticationPolicy implements ApplicationRunner {
    public static final String GENERATION="center.authentication_generation";
    public static final String PROVIDER="center.authentication_provider";
    public static final String DOMAIN="center.identity_domain";
    public static final String SUBJECT="center.external_subject";
    public static final String MODE="center.authentication_mode";
    public static final String VERIFIED_AUTH_TIME="upstream.auth_time";
    private final JdbcTemplate jdbc;private final IdentityRepository identities;private final ChangeLog changes;
    private final TransactionTemplate transaction;
    private final String mode,provider,domain,fingerprint;
    private final boolean configured;
    public AuthenticationPolicy(JdbcTemplate jdbc,IdentityRepository identities,ChangeLog changes,
            PlatformTransactionManager transactions,CenterProperties properties,Environment environment,List<UpstreamIdentityProvider> adapters) {
        this.jdbc=jdbc;this.identities=identities;this.changes=changes;this.transaction=new TransactionTemplate(transactions);
        boolean laboratory=environment.acceptsProfiles(Profiles.of("feishu-lab"));
        mode=laboratory?"feishu-lab":"company";provider=laboratory?"feishu":"company";
        if(laboratory){
            String host=URI.create(properties.issuer()).getHost();
            if(!List.of("localhost","127.0.0.1","::1","[::1]").contains(String.valueOf(host)))
                throw new IllegalArgumentException("Historical laboratory authentication requires a loopback issuer");
        }
        if(adapters.size()>1 || adapters.stream().anyMatch(adapter->!provider.equals(adapter.id())))
            throw new IllegalArgumentException("Only the selected authentication source may be configured");
        configured=adapters.size()==1;domain=configured?adapters.getFirst().identityDomain():"";
        if(configured && (domain==null || domain.isBlank() || domain.length()>200))
            throw new IllegalArgumentException("Configured upstream must declare a stable identity domain");
        fingerprint=SecretCipher.hash(mode+"\n"+provider+"\n"+domain+"\n"+configured);
    }
    @Override public void run(ApplicationArguments args){activate();}

    /** Called at startup, never by a login request. Older replicas fail closed on a different stored configuration. */
    public void activate(){
        transaction.executeWithoutResult(status->{
            var row=jdbc.queryForMap("SELECT * FROM uc_authentication_policy WHERE id=1 FOR UPDATE");
            if(fingerprint.equals(row.get("configuration_hash")))return;
            long generation=((Number)row.get("generation")).longValue()+1;
            // All identity mutations acquire a shared policy lock first. No
            // newly-created user can escape this configuration-change fence.
            var users=jdbc.queryForList("SELECT id,source_system,state_version FROM uc_user ORDER BY id FOR UPDATE");
            for(var user:users){
                jdbc.update("UPDATE uc_user SET credential_epoch=credential_epoch+1,state_version=state_version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",user.get("id"));
            }
            // Acquire the publication clock only after every user lock, keeping
            // the single-user writers' user -> publication lock order.
            for(var user:users)changes.append("USER",(String)user.get("id"),((Number)user.get("state_version")).longValue()+1,
                    (String)user.get("source_system"),"CREDENTIALS_REVOKED");
            jdbc.update("UPDATE uc_authentication_policy SET authentication_mode=?,configuration_hash=?,generation=?,updated_at=CURRENT_TIMESTAMP WHERE id=1",mode,fingerprint,generation);
            jdbc.update("INSERT INTO uc_audit(actor,action,target,result) VALUES ('configuration','authentication.policy.changed','authentication-policy',?)","GENERATION_"+generation);
        });
    }
    public long generation(String selectedProvider){
        var row=jdbc.queryForMap("SELECT generation,configuration_hash FROM uc_authentication_policy WHERE id=1");
        if(!configured || !provider.equals(selectedProvider) || !fingerprint.equals(row.get("configuration_hash")))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Authentication configuration changed or is unavailable; start again");
        return ((Number)row.get("generation")).longValue();
    }
    public Map<String,Object> status(){
        var row=jdbc.queryForMap("SELECT generation,configuration_hash FROM uc_authentication_policy WHERE id=1");
        boolean current=fingerprint.equals(row.get("configuration_hash"));
        return Map.of("mode",mode,"upstreamConfigured",configured,"configurationCurrent",current,
                "businessLoginEnabled",configured && current,"generation",row.get("generation"));
    }
    public Map<String,Object> evidence(String userId,UpstreamIdentityProvider.ExternalIdentity external,long startedGeneration){
        return transaction.execute(status->{
            identities.lockAuthenticationPolicy();
            long current=generation(external.provider());
            if(current!=startedGeneration || !domain.equals(external.domain()))throw invalidEvidence();
            var user=identities.external(provider,domain,external.subject()).filter(person->person.id().equals(userId) && person.effective()
                    && List.of("TEST","EMPLOYEE").contains(person.category())).orElseThrow(AuthenticationPolicy::invalidEvidence);
            var result=new HashMap<String,Object>();result.put(GENERATION,current);result.put(PROVIDER,provider);result.put(DOMAIN,domain);
            result.put(SUBJECT,external.subject());result.put(MODE,mode);result.put(EncryptedAuthorizationService.EPOCH,user.credentialEpoch());return result;
        });
    }
    public boolean valid(String userId,Map<?,?> evidence){
        if(!configured || evidence==null || !(evidence.get(GENERATION) instanceof Number generation)
                || !(evidence.get(EncryptedAuthorizationService.EPOCH) instanceof Number epoch)
                || !mode.equals(evidence.get(MODE)) || !provider.equals(evidence.get(PROVIDER)) || !domain.equals(evidence.get(DOMAIN))
                || !(evidence.get(SUBJECT) instanceof String subject) || subject.isBlank())return false;
        var row=jdbc.queryForMap("SELECT generation,configuration_hash FROM uc_authentication_policy WHERE id=1");
        if(generation.longValue()!=((Number)row.get("generation")).longValue() || !fingerprint.equals(row.get("configuration_hash")))return false;
        return identities.external(provider,domain,subject)
                .filter(user->user.id().equals(userId) && user.effective() && user.credentialEpoch()==epoch.longValue()
                        && List.of("TEST","EMPLOYEE").contains(user.category())).isPresent();
    }
    private static ResponseStatusException invalidEvidence(){return new ResponseStatusException(HttpStatus.BAD_REQUEST,"Authentication evidence no longer matches the configured upstream");}
}
