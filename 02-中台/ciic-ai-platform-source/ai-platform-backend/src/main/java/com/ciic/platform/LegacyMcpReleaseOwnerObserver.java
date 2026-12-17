package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ciic.platform.LegacyMcpObserverTransport.*;

/** Strongly typed client of deployment-owned observations, never a market request deserializer. */
@Component
final class LegacyMcpReleaseOwnerObserver {
    static final String PATH="/v1/legacy-mcp-release-owner";
    private static final Set<String> OWNER=Set.of("workloadUid","configSha256","mount","signer","target","signerPath","targetPrefix"),
        MOUNT=Set.of("capabilityId","revisionId","interfaceId","publicPath","publicAuthority","upstreamPrefix","upstreamSsePath","businessOrigin"),
        PEER=Set.of("name","namespace","serviceUid","port");
    private static final Set<String> NESTED=Set.of("mount","signer","target");
    private final LegacyMcpObserverTransport transport;
    private final String cluster, namespace;

    LegacyMcpReleaseOwnerObserver(NativeGatewayConnection connection,
        @Value("${platform.capability-native.legacy-mcp-owner-observer-origin:}") String origin,
        @Value("${platform.capability-native.legacy-mcp-owner-observer-ca-file:}") String ca,
        @Value("${platform.capability-native.legacy-mcp-owner-observer-token-file:}") String token) {
        cluster=connection.clusterId;
        namespace=connection.namespace;
        transport=new LegacyMcpObserverTransport(connection.mode==NativeGatewayConnection.Mode.KUBERNETES,
            connection.base,connection.gateway,origin,ca,token,PATH);
    }

    record Observation(String epoch, LegacyMcpProtectedReleaseBinding.Owner owner) {
        @Override public String toString(){return "Legacy MCP private owner observation";}
        void requireUnchanged(Observation next){if(!equals(next))throw unavailable();}
    }

    boolean enabled(){return transport.enabled();}

    /** Caller derives the scope from the frozen market job and checks its lease again afterward. */
    Observation observe(LegacyMcpProtectedReleaseBinding.Scope scope, LegacyMcpRoute route, Runnable lease) {
        lease.run();
        if(!enabled())throw unavailable();
        var challenge=Map.<String,Object>of("version",1,"cluster",cluster,"namespace",namespace,"nonce",nonce(),
            "capabilityId",scope.capabilityId(),"revisionId",scope.revisionId(),"interfaceId",scope.interfaceId(),
            "publicPath",route.publicPrefix());
        var response=transport.post(challenge,LegacyMcpReleaseOwnerObserver::unavailable);
        if(!jsonOk(response))throw unavailable();
        var result=evidence(response.body(),challenge);
        lease.run();
        return result;
    }

    static Observation evidence(byte[] raw, Map<String,Object> challenge){
        if(raw.length>LIMIT)throw unavailable();
        try{
            var payload=new LinkedHashMap<>(JSON.readValue(raw,Map.class));
            var epoch=payload.remove("epoch");
            if(!(epoch instanceof String pin)||!HEX.matcher(pin).matches())throw unavailable();
            var owner=shape(payload.remove("owner"),OWNER,null);
            if(!challenge.equals(payload))throw unavailable();
            var mount=shape(owner.get("mount"),MOUNT,null);
            for(String key: Set.of("capabilityId","revisionId","interfaceId","publicPath"))
                if(!mount.get(key).equals(challenge.get(key)))throw unavailable();
            shape(owner.get("signer"),PEER,"port");shape(owner.get("target"),PEER,"port");
            return new Observation(pin,JSON.convertValue(owner,LegacyMcpProtectedReleaseBinding.Owner.class));
        }catch(RuntimeException invalid){throw unavailable();}
    }

    private static Map<?,?> shape(Object value,Set<String> keys,String integer){
        if(!(value instanceof Map<?,?> m)||!m.keySet().equals(keys))throw unavailable();
        for(String key:keys){
            if(keys.equals(OWNER)&&NESTED.contains(key))continue;
            if(key.equals(integer)? !(m.get(key) instanceof Integer): !(m.get(key) instanceof String))throw unavailable();
        }
        return m;
    }

    private static ApiException unavailable(){
        return new ApiException(503,"LEGACY_MCP_RELEASE_OWNER_UNAVAILABLE","暂时无法确认旧版 MCP 的独立保护服务。未继续发布，请管理员核对部署");
    }
}
