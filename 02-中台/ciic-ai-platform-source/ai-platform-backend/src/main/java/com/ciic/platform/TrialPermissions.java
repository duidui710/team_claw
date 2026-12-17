package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;

/** Control-plane trial admission only. No gateway Key, URL or upstream credential is issued. */
@Service
public final class TrialPermissions {
    public record PolicyInput(Boolean enabled,Boolean sideEffect,Integer ttlSeconds,Integer maxRequestBytes) {}
    record Admission(String callId,String startedAt,String permissionId,String userId,String capabilityId,String interfaceId,String revisionId,
                     String path,CapturePlans.Protocol protocol,int maxRequestBytes) {}
    @org.springframework.beans.factory.annotation.Value("${platform.trial.enabled:false}") boolean trialEnabled;
    @org.springframework.beans.factory.annotation.Value("${platform.trial.thinking-models:}") String thinkingModels="";
    @org.springframework.beans.factory.annotation.Autowired NativeTrialRegistration nativeTrials;
    final CapabilityCatalog catalog;
    final JdbcTemplate db;
    TrialPermissions(CapabilityCatalog catalog,JdbcTemplate db){this.catalog=catalog;this.db=db;}

    public Map<String,Object> policy(String actor,String cap,String iface){
        var source=nativeSource(actor,cap,iface);
        if(source!=null&&db.queryForObject("SELECT COUNT(*) FROM capability WHERE id=? AND active_revision_id=?",Integer.class,cap,nativeTrials.revision(source))==0)
            return chatPolicy(defaults(nativeTrials.revision(source)),source.declaration(),source);
        catalog.get(actor,cap);
        var c=capability(cap,false);
        var entry=currentInterface(c,iface);
        if(source==null&&PublishedTrial.hasRoute(catalog,cap,entry)){
            boolean ready=trialEnabled&&PublishedTrial.serving(c)&&PublishedTrial.authorized(catalog,cap,entry);
            return chatPolicy(Map.of("enabled",ready,"sideEffect",PublishedTrial.eligible(entry)&&PublishedTrial.sideEffect(entry),
                "ttlSeconds",PublishedTrial.TTL_SECONDS,"maxRequestBytes",PublishedTrial.MAX_BYTES,"policyVersion",PublishedTrial.POLICY_VERSION,
                "invocationAvailable",ready,"revisionId",c.get("active_revision_id")),entry,null);
        }
        var rows=db.queryForList("SELECT * FROM interface_trial_policy WHERE capability_id=? AND interface_id=?",cap,iface);
        var policy=rows.isEmpty()?defaults(c.get("active_revision_id")):policyView(c,rows.getFirst());
        return chatPolicy(policy,entry,source);
    }

    private Map<String,Object> chatPolicy(Map<String,Object> policy,Interface entry,MarketCapabilities.NativeTrialSource source){
        if(!Set.of(CapturePlans.Protocol.MODEL,CapturePlans.Protocol.OPENAI_RESPONSES).contains(entry.protocol()))return policy;
        var result=new LinkedHashMap<>(policy);
        String model=source==null?TrialModelRequest.publishedModel(entry):source.trialModel();
        result.put("chatModelConfigured",model!=null);
        result.put("thinkingAvailable",thinkingField(entry,model)!=null);
        return result;
    }

    String thinkingField(Interface entry, String model) {
        if (entry.protocol() != CapturePlans.Protocol.MODEL) return null;
        var declared = entry.chatThinking();
        if (declared != null && declared.toggleField() != null) {
            return declared.hasToggle() ? declared.toggleField() : null;
        }
        return model != null && Arrays.stream(thinkingModels.split(",")).map(String::strip).anyMatch(model::equals)
                ? ChatThinking.TOP_LEVEL : null;
    }

    private static Map<String,Object> defaults(Object revision){
        return Map.of("enabled",false,"sideEffect",false,"ttlSeconds",60,"maxRequestBytes",1048576,
                "policyVersion",0,"invocationAvailable",false,"revisionId",revision);
    }

    MarketCapabilities.NativeTrialSource nativeSource(String actor,String cap,String iface){
        return MarketCapabilities.nativeId(cap)?nativeTrials.current(actor,cap,iface):null;
    }

    public Map<String,Object> configure(String actor,String cap,String iface,long version,PolicyInput input){
        if(input==null||input.enabled()==null||input.sideEffect()==null)throw invalid("必须明确试用开关及副作用");
        int ttl=input.ttlSeconds()==null?60:input.ttlSeconds(),bytes=input.maxRequestBytes()==null?1048576:input.maxRequestBytes();
        if(ttl<10||ttl>300||bytes<1||bytes>16777216)throw invalid("试用时长须10至300秒，正文上限须1至16MiB范围内的字节数");
        var source=nativeSource(actor,cap,iface);
        return catalog.tx.execute(s->{
            if(source!=null)nativeTrials.register(actor,source);
            var c=catalog.owned(actor,cap,true);catalog.expected(c,version);catalog.idle(c);var entry=currentInterface(c,iface);
            if(source==null&&PublishedTrial.hasRoute(catalog,cap,entry))throw PublishedTrial.separateSetupRemoved();
            db.update("INSERT INTO interface_trial_policy(interface_id,capability_id,revision_id,enabled,side_effect,ttl_seconds,max_request_bytes) VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE revision_id=VALUES(revision_id),enabled=VALUES(enabled),side_effect=VALUES(side_effect),ttl_seconds=VALUES(ttl_seconds),max_request_bytes=VALUES(max_request_bytes),version=version+1",
                    iface,cap,c.get("active_revision_id"),input.enabled(),input.sideEffect(),ttl,bytes);
            db.update("UPDATE capability SET version=version+1 WHERE id=?",cap);
            catalog.audit(actor,"trial.policy.update",iface);
            return chatPolicy(policyView(c,db.queryForMap("SELECT * FROM interface_trial_policy WHERE interface_id=?",iface)),entry,source);
        });
    }

    public Map<String,Object> issue(String actor,String cap,String iface,String idem){
        if(cap==null||iface==null||cap.isBlank()||iface.isBlank()||cap.length()>64||iface.length()>64)throw invalid("能力与接口标识必填");
        nativeSource(actor,cap,iface);
        String digest=catalog.vault.fingerprint(encode(List.of(cap,iface)));
        return catalog.tx.execute(s->{
            catalog.actorLock(actor);
            String old=catalog.replay(actor,"trial.permission.issue",idem,digest);
            if(old!=null)return get(actor,old);
            var c=capability(cap,true);catalog.get(actor,cap);var entry=currentInterface(c,iface);
            boolean formal=!MarketCapabilities.nativeId(cap)&&PublishedTrial.hasRoute(catalog,cap,entry);
            var p=formal?formalPolicy(c,entry):enabledPolicy(c,iface);
            if(db.queryForObject("SELECT COUNT(*) FROM trial_permission WHERE user_id=? AND capability_id=? AND state='ISSUED' AND expires_at>UTC_TIMESTAMP(3)",Integer.class,actor,cap)>=3)
                throw new ApiException(429,"TRIAL_PERMISSION_LIMIT","尚有未使用试用许可");
            String id=KeyVault.id("trial");
            db.update("INSERT INTO trial_permission(id,user_id,capability_id,interface_id,revision_id,policy_version,max_request_bytes,expires_at) VALUES(?,?,?,?,?,?,?,TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(3)))",
                    id,actor,cap,iface,p.get("revision_id"),p.get("version"),p.get("max_request_bytes"),p.get("ttl_seconds"));
            if(!formal){
                var targets=db.queryForList("SELECT current_revision_id FROM interface_trial_gateway WHERE capability_id=? AND interface_id=?",cap,iface);
                if(!targets.isEmpty())db.update("UPDATE trial_permission SET trial_gateway_revision_id=? WHERE id=?",targets.getFirst().get("current_revision_id"),id);
            }
            catalog.remember(actor,"trial.permission.issue",idem,digest,id);catalog.audit(actor,"trial.permission.issue",id);
            return get(actor,id);
        });
    }

    public Map<String,Object> get(String actor,String id){
        catalog.active(actor);var r=permission(actor,id,false);var out=new LinkedHashMap<String,Object>();
        for(var f:Map.of("permissionId","id","userId","user_id","capabilityId","capability_id","interfaceId","interface_id","revisionId","revision_id","policyVersion","policy_version","maxRequestBytes","max_request_bytes").entrySet())out.put(f.getKey(),r.get(f.getValue()));
        Instant until=GrantValidity.instant(r.get("expires_at"));String state=(String)r.get("state");
        if("ISSUED".equals(state)&&!now().isBefore(until))state="EXPIRED";
        out.put("state",state);out.put("expiresAt",until.toString());out.put("invocationAvailable",false);
        out.put("trialGatewayRevisionId",r.get("trial_gateway_revision_id"));
        out.put("invocationAvailable","ISSUED".equals(state)&&(PublishedTrial.recordedPermit(r)?formalAvailable(r):
            r.get("trial_gateway_revision_id")!=null&&available((String)r.get("capability_id"),(String)r.get("interface_id"),(String)r.get("trial_gateway_revision_id"))));
        var calls=db.queryForList("SELECT b.call_id,b.transport_state,b.transport_http_status,c.capture_state,c.producer_id FROM trial_call_binding b LEFT JOIN call_record c ON c.call_id=b.call_id WHERE b.permission_id=?",id);
        if(!calls.isEmpty()){out.put("callId",calls.getFirst().get("call_id"));out.put("transportState",calls.getFirst().get("transport_state"));out.put("transportHttpStatus",calls.getFirst().get("transport_http_status"));out.put("recordState",calls.getFirst().get("producer_id")==null||TrialCallBindings.TRANSPORT_PRODUCER.equals(calls.getFirst().get("producer_id"))?"NOT_RECEIVED":"RECEIVED");out.put("captureState",calls.getFirst().get("capture_state")==null?"MISSING":calls.getFirst().get("capture_state"));}
        return out;
    }

    public Map<String,Object> revoke(String actor,String id){
        return catalog.tx.execute(s->{catalog.actorLock(actor);permission(actor,id,true);
            int changed=db.update("UPDATE trial_permission SET state='REVOKED' WHERE id=? AND state='ISSUED'",id);
            if(changed>0)catalog.audit(actor,"trial.permission.revoke",id);return get(actor,id);
        });
    }

    /** Must run once before trial dispatch; package-private, never an HTTP bypass endpoint. */
    Admission consume(String actor,String id,long requestBytes,boolean acknowledgeSideEffect){
        return consume(actor,id,requestBytes,acknowledgeSideEffect,null);
    }
    Admission consume(String actor,String id,long requestBytes,boolean acknowledgeSideEffect,String target){
        return consume(actor,id,requestBytes,acknowledgeSideEffect,target,false);
    }
    Admission consume(String actor,String id,long requestBytes,boolean acknowledgeSideEffect,String target,boolean textModelTrial){
        if(requestBytes<0)throw invalid("请求字节数无效");
        return catalog.tx.execute(s->{
            catalog.actorLock(actor);
            // Read the owner-bound ID first, then use the same capability -> permission lock order as issue.
            var preliminary=permission(actor,id,false);
            if(!actor.equals(preliminary.get("user_id")))throw new ApiException(404,"NOT_FOUND","试用许可不存在");
            nativeSource(actor,(String)preliminary.get("capability_id"),(String)preliminary.get("interface_id"));
            String cap=(String)preliminary.get("capability_id");var c=capability(cap,true);
            var r=permission(actor,id,true);catalog.get(actor,cap);
            var i=currentInterface(c,(String)r.get("interface_id"));
            boolean formal=PublishedTrial.recordedPermit(r);
            boolean bound=!MarketCapabilities.nativeId(cap)&&PublishedTrial.hasRoute(catalog,cap,i);
            if(formal!=bound)throw PublishedTrial.unavailable();
            var p=formal?formalPolicy(c,i):enabledPolicy(c,i.interfaceId());
            if(!Objects.equals(r.get("revision_id"),p.get("revision_id"))||((Number)r.get("policy_version")).longValue()!=((Number)p.get("version")).longValue())
                throw new ApiException(409,"TRIAL_PERMISSION_STALE","试用配置已变化，请重新申请");
            if(target!=null){
                if(!target.equals(r.get("trial_gateway_revision_id")))throw new ApiException(409,"TRIAL_TARGET_STALE","许可未绑定当前试用目标");
                var targets=db.queryForList("SELECT g.current_revision_id,t.capability_revision_id,t.policy_version,j.state,j.encrypted_context,j.id FROM interface_trial_gateway g JOIN trial_gateway_revision t ON t.id=g.current_revision_id JOIN trial_gateway_preparation x ON x.revision_id=t.id JOIN capability_job j ON j.id=x.operation_id WHERE g.capability_id=? AND g.interface_id=? FOR UPDATE",cap,i.interfaceId());
                if(targets.isEmpty()||!target.equals(targets.getFirst().get("current_revision_id"))||!r.get("revision_id").equals(targets.getFirst().get("capability_revision_id"))||((Number)r.get("policy_version")).longValue()!=((Number)targets.getFirst().get("policy_version")).longValue()||!"SUCCEEDED".equals(targets.getFirst().get("state")))throw new ApiException(409,"TRIAL_TARGET_STALE","试用目标未就绪或已变化");
            }
            if(!"ISSUED".equals(r.get("state")))throw new ApiException(409,"TRIAL_PERMISSION_USED","许可已使用或撤销");
            if(!now().isBefore(GrantValidity.instant(r.get("expires_at"))))throw new ApiException(403,"TRIAL_PERMISSION_EXPIRED","许可已过期");
            int max=((Number)r.get("max_request_bytes")).intValue();
            if(requestBytes>max)throw new ApiException(413,"TRIAL_REQUEST_TOO_LARGE","请求超过许可上限");
            if(textModelTrial&&!Set.of(CapturePlans.Protocol.MODEL,CapturePlans.Protocol.OPENAI_RESPONSES).contains(i.protocol()))
                throw new ApiException(422,"INVALID_TRIAL_CHAT","当前接口不支持文字对话试用。");
            if(Boolean.TRUE.equals(p.get("side_effect"))&&!acknowledgeSideEffect&&!textModelTrial)
                throw new ApiException(422,"TRIAL_EFFECT_ACK_REQUIRED","必须确认本次试用副作用");
            db.update("UPDATE trial_permission SET state='CONSUMED',consumed_at=UTC_TIMESTAMP(3) WHERE id=?",id);
            catalog.audit(actor,"trial.permission.consume",id);
            String call=KeyVault.id("call");Instant started=now();
            db.update("INSERT INTO trial_call_binding(call_id,permission_id,user_id,capability_id,interface_id,revision_id,started_at) VALUES(?,?,?,?,?,?,?)",call,id,actor,cap,i.interfaceId(),r.get("revision_id"),GrantValidity.sql(started));
            return new Admission(call,started.toString(),id,actor,cap,i.interfaceId(),(String)r.get("revision_id"),i.path(),i.protocol(),max);
        });
    }

    private Map<String,Object> capability(String id,boolean lock){
        var rows=db.queryForList("SELECT * FROM capability WHERE id=?"+(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","能力不存在");return rows.getFirst();
    }
    private Interface currentInterface(Map<String,Object> c,String id){
        if(!ModelScopeMigration.serves(catalog,c,c.get("active_revision_id")))
            throw new ApiException(409,"TRIAL_CAPABILITY_UNAVAILABLE","试用需稳定的已发布能力");
        var snapshot=decode(db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,c.get("active_revision_id")));
        return snapshot.interfaces().stream().filter(i->Objects.equals(i.interfaceId(),id)).findFirst().orElseThrow(()->new ApiException(404,"NOT_FOUND","接口不存在"));
    }
    private Map<String,Object> formalPolicy(Map<String,Object> c,Interface entry){
        if(!trialEnabled||!PublishedTrial.serving(c)||!PublishedTrial.authorized(catalog,(String)c.get("id"),entry))throw PublishedTrial.unavailable();
        return Map.of("revision_id",c.get("active_revision_id"),"version",PublishedTrial.POLICY_VERSION,
            "side_effect",PublishedTrial.sideEffect(entry),"max_request_bytes",PublishedTrial.MAX_BYTES,"ttl_seconds",PublishedTrial.TTL_SECONDS);
    }
    Interface formalInterface(Map<String,Object> permit){
        String cap=(String)permit.get("capabilityId");
        var c=capability(cap,false);
        if(!PublishedTrial.serving(c)||!Objects.equals(c.get("active_revision_id"),permit.get("revisionId")))throw PublishedTrial.unavailable();
        var entry=currentInterface(c,(String)permit.get("interfaceId"));
        if(!PublishedTrial.hasRoute(catalog,cap,entry))throw PublishedTrial.unavailable();
        return entry;
    }
    private boolean formalAvailable(Map<String,Object> r){
        try{
            var entry=formalInterface(Map.of("capabilityId",r.get("capability_id"),"interfaceId",r.get("interface_id"),"revisionId",r.get("revision_id")));
            return trialEnabled&&PublishedTrial.authorized(catalog,(String)r.get("capability_id"),entry);
        }catch(ApiException e){return false;}
    }
    private Map<String,Object> enabledPolicy(Map<String,Object> c,String iface){
        var rows=db.queryForList("SELECT * FROM interface_trial_policy WHERE interface_id=? AND capability_id=? FOR UPDATE",iface,c.get("id"));
        if(rows.isEmpty()||!Boolean.TRUE.equals(rows.getFirst().get("enabled"))||!ModelScopeMigration.serves(catalog,c,rows.getFirst().get("revision_id")))
            throw new ApiException(403,"TRIAL_DISABLED","接口未开放当前版本试用");
        return rows.getFirst();
    }
    private Map<String,Object> permission(String actor,String id,boolean lock){
        var rows=db.queryForList("SELECT * FROM trial_permission WHERE id=? AND (user_id=? OR ?=TRUE)"+(lock?" FOR UPDATE":""),id,actor,catalog.access.isAdmin(actor));
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","试用许可不存在");return rows.getFirst();
    }
    private Instant now(){return GrantValidity.instant(db.queryForObject("SELECT UTC_TIMESTAMP(3)",java.sql.Timestamp.class));}
    private Map<String,Object> policyView(Map<String,Object> c,Map<String,Object> p){
        return Map.of("enabled",Boolean.TRUE.equals(p.get("enabled"))&&ModelScopeMigration.serves(catalog,c,p.get("revision_id")),
                "sideEffect",p.get("side_effect"),"ttlSeconds",p.get("ttl_seconds"),"maxRequestBytes",p.get("max_request_bytes"),
                "policyVersion",p.get("version"),"revisionId",p.get("revision_id"),"invocationAvailable",available((String)c.get("id"),(String)p.get("interface_id"),null));
    }
    boolean available(String cap,String iface,String frozen){
        return trialEnabled&&ready(catalog,cap,iface,frozen);
    }
    private static final String CURRENT_TARGETS="""
        SELECT g.capability_id,g.interface_id,g.current_revision_id,j.id,j.encrypted_context,j.state
        FROM interface_trial_gateway g
        JOIN trial_gateway_revision t ON t.id=g.current_revision_id
        JOIN trial_gateway_preparation x ON x.revision_id=t.id
        JOIN capability_job j ON j.id=x.operation_id
        JOIN capability c ON c.id=g.capability_id
        JOIN interface_trial_policy p ON p.interface_id=g.interface_id
        WHERE p.enabled=TRUE AND p.version=t.policy_version AND p.revision_id=t.capability_revision_id
        """;
    private static final String READY="j.state='SUCCEEDED' AND "+ModelScopeMigration.servingSql("t.capability_revision_id");
    private static final String READY_TARGETS=CURRENT_TARGETS+" AND ("+READY+")";
    private static final String PREPARING="""
        j.kind='TRIAL_PREPARE' AND j.state IN ('ACCEPTED','EXECUTING','RETRY_WAIT')
          AND c.status='PUBLISHED' AND c.active_operation_id=j.id AND c.active_revision_id=t.capability_revision_id
        """;

    static boolean ready(CapabilityCatalog catalog,String cap,String iface,String frozen){
        var rows=catalog.db.queryForList(READY_TARGETS+" AND g.capability_id=? AND g.interface_id=?",cap,iface);
        if(rows.isEmpty()||frozen!=null&&!frozen.equals(rows.getFirst().get("current_revision_id")))return false;
        return activated(catalog,rows.getFirst());
    }
    static boolean usesPreparedUpstream(CapabilityCatalog catalog,String upstream){
        return !preparedUpstream(catalog,upstream).isEmpty();
    }
    static List<Map<String,Object>> preparedUpstream(CapabilityCatalog catalog,String upstream){
        return catalog.db.queryForList(READY_TARGETS+
                " AND JSON_UNQUOTE(JSON_EXTRACT(t.snapshot_json,'$.upstreamId'))=?",upstream)
                .stream().filter(row->activated(catalog,row)).toList();
    }

    static Map<String,Set<String>> readyInterfaces(CapabilityCatalog catalog,List<String> caps){
        return marketAvailability(catalog,caps).ready();
    }

    record MarketTrialAvailability(Map<String,Set<String>> ready,Map<String,Set<String>> preparing){
        Set<String> readyFor(String cap){return ready.getOrDefault(cap,Set.of());}
        Set<String> preparingFor(String cap){return preparing.getOrDefault(cap,Set.of());}
    }

    static MarketTrialAvailability marketAvailability(CapabilityCatalog catalog,List<String> caps){
        var ready=new HashMap<String,Set<String>>();
        var preparing=new HashMap<String,Set<String>>();
        if(caps.isEmpty())return new MarketTrialAvailability(ready,preparing);
        var placeholders=String.join(",",Collections.nCopies(caps.size(),"?"));
        var rows=catalog.db.queryForList(CURRENT_TARGETS+" AND (("+READY+") OR ("+PREPARING+"))"
                +" AND g.capability_id IN ("+placeholders+")",caps.toArray());
        for(var row:rows){
            boolean succeeded="SUCCEEDED".equals(row.get("state"));
            if(succeeded&&!activated(catalog,row))continue;
            var byCapability=succeeded?ready:preparing;
            byCapability.computeIfAbsent((String)row.get("capability_id"),id->new HashSet<>()).add((String)row.get("interface_id"));
        }
        var published=catalog.db.queryForList("""
            SELECT c.id,r.snapshot_json FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id
            WHERE c.status='PUBLISHED' AND c.active_operation_id IS NULL AND c.id IN (
            """+placeholders+")",caps.toArray());
        for(var row:published){
            String cap=(String)row.get("id");
            if(MarketCapabilities.nativeId(cap))continue;
            for(var entry:decode(row.get("snapshot_json").toString()).interfaces()){
                if(!PublishedTrial.hasRoute(catalog,cap,entry))continue;
                Set<String> old=ready.get(cap);if(old!=null)old.remove(entry.interfaceId());
                Set<String> pending=preparing.get(cap);if(pending!=null)pending.remove(entry.interfaceId());
                if(PublishedTrial.authorized(catalog,cap,entry))ready.computeIfAbsent(cap,id->new HashSet<>()).add(entry.interfaceId());
            }
        }
        return new MarketTrialAvailability(ready,preparing);
    }

    private static boolean activated(CapabilityCatalog catalog,Map<String,Object> target){
        var context=ConsoleRouteOptions.decodeObject(catalog.vault.decrypt((String)target.get("encrypted_context"),(String)target.get("id")));
        return Boolean.TRUE.equals(GatewayInventory.map(context).get("trialActive"));
    }
    private static ApiException invalid(String message){return new ApiException(422,"INVALID_TRIAL_POLICY",message);}
}
