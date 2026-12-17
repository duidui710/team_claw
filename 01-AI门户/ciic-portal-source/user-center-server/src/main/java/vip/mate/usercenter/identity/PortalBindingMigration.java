package vip.mate.usercenter.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.change.ChangeLog;
import vip.mate.usercenter.configuration.CenterProperties;
import vip.mate.usercenter.configuration.SqlDialect;

/** Administrative import of already verified portal bindings; names/emails never participate in matching. */
@Service
public class PortalBindingMigration {
    private final JdbcTemplate jdbc;private final IdentityRepository identities;private final IdentityService audit;
    private final ChangeLog changes;private final CenterProperties properties;private final SqlDialect dialect;
    public PortalBindingMigration(JdbcTemplate jdbc,IdentityRepository identities,IdentityService audit,ChangeLog changes,CenterProperties properties,SqlDialect dialect){
        this.jdbc=jdbc;this.identities=identities;this.audit=audit;this.changes=changes;this.properties=properties;this.dialect=dialect;
    }
    public record Binding(@NotBlank @Size(max=200) String externalId,@Size(max=200) String unionId){}
    public record Import(@NotBlank String sourceInstance,@NotBlank @Pattern(regexp="[0-9]{1,32}") String sourceUserId,
            @NotBlank @Pattern(regexp="[a-f0-9]{64}") String evidenceHash,@NotBlank @Size(max=200) String displayName,
            boolean active,@NotBlank String identityDomain,@NotEmpty @Size(max=20) List<@Valid Binding> bindings){}
    @Transactional
    public CenterUser apply(Import request,String actor){
        identities.lockAuthenticationPolicy();
        String source=UUID.fromString(request.sourceInstance()).toString();
        String domain="feishu-app:"+properties.feishu().appId();
        if(!properties.feishu().enabled() || !domain.equals(request.identityDomain())) throw conflict("Feishu application identity domain must be confirmed before import");
        var ordered=request.bindings().stream().sorted(java.util.Comparator.comparing(Binding::externalId)).toList();
        if(ordered.stream().map(Binding::externalId).distinct().count()!=ordered.size()) throw conflict("Duplicate external identities in import");
        dialect.lock(jdbc, source+":"+request.sourceUserId(), 9);
        // Use the same external-identity locks as first login, in deterministic order.
        for(var binding:ordered){String key="feishu".length()+":feishu"+domain.length()+":"+domain+binding.externalId();dialect.lock(jdbc,key,0);}
        var previous=jdbc.queryForList("SELECT user_id,evidence_hash FROM uc_portal_migration WHERE source_instance=? AND source_user_id=? FOR UPDATE",source,request.sourceUserId());
        var candidates=new HashSet<String>();
        if(!previous.isEmpty()){
            if(!previous.getFirst().get("evidence_hash").equals(request.evidenceHash())) throw conflict("Import evidence changed; review the difference before remapping");
            candidates.add((String)previous.getFirst().get("user_id"));
        }
        for(var binding:ordered) identities.external("feishu",domain,binding.externalId()).ifPresent(user->candidates.add(user.id()));
        if(candidates.size()>1) throw conflict("The confirmed portal bindings currently resolve to different center users");
        String id;
        if(candidates.isEmpty()){
            id=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO uc_user(id,source_system,login_name,display_name,category,active) VALUES (?,'test:feishu',?,?,'TEST',?)",id,id,request.displayName(),request.active());
            changes.append("USER",id,1,"test:feishu","CREATED");
        }else id=candidates.iterator().next();
        // Existing inactive center users stay inactive; portal state cannot re-enable them.
        for(var binding:ordered)jdbc.update(dialect.mysql()
                ? "INSERT IGNORE INTO uc_external_identity(provider,identity_domain,external_id,user_id,union_id) VALUES ('feishu',?,?,?,?)"
                : "INSERT INTO uc_external_identity(provider,identity_domain,external_id,user_id,union_id) VALUES ('feishu',?,?,?,?) ON CONFLICT(provider,identity_domain,external_id) DO NOTHING",
                domain,binding.externalId(),id,binding.unionId());
        if(previous.isEmpty()){
            jdbc.update("INSERT INTO uc_portal_migration(source_instance,source_user_id,user_id,evidence_hash) VALUES (?,?,?,?)",source,request.sourceUserId(),id,request.evidenceHash());
            audit.audit(actor,"migration.portal_binding",id,"CONFIRMED_TEST_BINDING");
        }
        return identities.find(id).orElseThrow();
    }
    private static ResponseStatusException conflict(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}
}
