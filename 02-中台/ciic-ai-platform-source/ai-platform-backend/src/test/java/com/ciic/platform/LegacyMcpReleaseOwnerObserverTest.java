package com.ciic.platform;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static com.ciic.platform.LegacyMcpObserverTransport.JSON;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpReleaseOwnerObserverTest {
    private static final String A="a".repeat(64),B="b".repeat(64),
        C="cap-"+"1".repeat(32), R="revision-"+"2".repeat(32), I="interface-"+"3".repeat(32),
        M="/mcp-servers/inventory";
    private final Map<String,Object> challenge=Map.of("version",1,"cluster","isolated","namespace","gateway","nonce",A,
        "capabilityId",C,"revisionId",R,"interfaceId",I,"publicPath",M);
    private static String uid(int id){return "00000000-0000-0000-0000-"+"0".repeat(11)+id;}
    private Map<String,Object> response(){
        var result=new LinkedHashMap<>(challenge);
        result.put("epoch",B);
        var mount=new LinkedHashMap<>(Map.of("capabilityId",C,"revisionId",R,"interfaceId",I,"publicPath",M,
            "publicAuthority","api.example.invalid","upstreamPrefix","/inventory","upstreamSsePath","/inventory/sse",
            "businessOrigin","https://business.example.invalid:8443"));
        result.put("owner",new LinkedHashMap<>(Map.of("workloadUid",uid(1),"configSha256",A,"mount",mount,
            "signer",new LinkedHashMap<>(Map.of("name","signer","namespace","private-owner","serviceUid",uid(2),"port",9443)),
            "target",Map.of("name","target","namespace","private-owner","serviceUid",uid(3),"port",9444),
            "signerPath","/authorize","targetPrefix","/protected/inventory")));
        return result;
    }
    private LegacyMcpReleaseOwnerObserver.Observation read(Map<String,Object> res){
        return LegacyMcpReleaseOwnerObserver.evidence(JSON.writeValueAsBytes(res),challenge);
    }
    private static void rejected(org.junit.jupiter.api.function.Executable action){
        assertEquals("LEGACY_MCP_RELEASE_OWNER_UNAVAILABLE", assertThrows(ApiException.class,action).code);
    }
    @Test void verifiesExactScopeAndKeepsTheEpochSeparateFromTheOwner(){
        var observation=read(response());
        assertEquals(URI.create("https://business.example.invalid:8443"),observation.owner().mount().businessOrigin());
        assertEquals("target.private-owner.svc.cluster.local",observation.owner().target().host());
        assertFalse(observation.toString().contains(B));
        observation.requireUnchanged(read(response()));
        var modified=response();modified.put("epoch",A);
        var next=read(modified);
        assertEquals(observation.owner(),next.owner());
        rejected(()->observation.requireUnchanged(next));
    }
    @SuppressWarnings("unchecked")
    @Test void rejectsReplaysExtrasMismatchedMountAndTypeCoercion(){
        for(var key:challenge.keySet()){
            var res=response();res.put(key,"stale");rejected(()->read(res));
        }
        var extra=response();extra.put("rawConfig",Map.of());rejected(()->read(extra));
        var different=response();var owner=(Map<String,Object>)different.get("owner");
        ((Map<String,Object>)owner.get("mount")).put("interfaceId","interface-"+"4".repeat(32));
        rejected(()->read(different));
        var coercion=response();owner=(Map<String,Object>)coercion.get("owner");
        ((Map<String,Object>)owner.get("signer")).put("port","9443");rejected(()->read(coercion));
    }
    @Test void rejectsOversizeDuplicateAndTrailingInput(){
        var encoded=JSON.writeValueAsString(response());
        for(byte[] bytes:java.util.List.of(new byte[4097], (encoded+"{}").getBytes(StandardCharsets.UTF_8),
            ("{\"epoch\":\"evil\","+encoded.substring(1)).getBytes(StandardCharsets.UTF_8)))
            rejected(()->LegacyMcpReleaseOwnerObserver.evidence(bytes,challenge));
    }
}
