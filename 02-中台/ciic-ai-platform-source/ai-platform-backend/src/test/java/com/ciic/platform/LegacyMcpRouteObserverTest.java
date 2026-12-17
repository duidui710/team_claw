package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpRouteObserverTest {
 private static final JsonMapper JSON=JsonMapper.builder().build();
 private static final String MOUNT="/mcp-servers/platform-probe-"+"c".repeat(32), A="a".repeat(64), B="b".repeat(64);
 private final Map<String,Object> challenge=Map.of("version",1,"cluster","isolation","namespace","fixture","mount",MOUNT,
   "nonce","f".repeat(64),"replicaCount",2);
 private Map<String,Object> response(){var x=new LinkedHashMap<>(challenge);x.put("instances",List.of(A,B));return x;}
 private void reject(byte[] bytes){assertEquals("LEGACY_MCP_ROUTE_OBSERVER_UNAVAILABLE",assertThrows(ApiException.class,
        ()->LegacyMcpRouteObserver.evidence(bytes,challenge,2)).code);}
 @Test void completeExactResponseIsUnordered(){assertEquals(Set.of(A,B),LegacyMcpRouteObserver.evidence(JSON.writeValueAsBytes(response()),challenge,2));}
 @Test void rejectsAnyMismatchedScopeOrReplay(){
  for(var key:challenge.keySet()){var modified=response();modified.put(key,"other or stale");reject(JSON.writeValueAsBytes(modified));}
  var extra=response();extra.put("rawConfig",List.of());reject(JSON.writeValueAsBytes(extra));
 }
 @Test void rejectsPartialRepeatedMalformedAndOversizeEvidence(){
  for(var ids:List.of(List.of(),List.of(A),List.of(A,A),List.of(A,B,A),List.of(A,"not-an-instance"))){
   var res=response();res.put("instances",ids);reject(JSON.writeValueAsBytes(res));
  }
  reject(new byte[4097]);reject("null".getBytes(StandardCharsets.UTF_8));
  String exact=JSON.writeValueAsString(response());
  reject((exact+" {}").getBytes(StandardCharsets.UTF_8));
  reject(("{\"version\":1,"+exact.substring(1)).getBytes(StandardCharsets.UTF_8));
 }
 @Test void notOptedInDoesNotUseNetwork(){
  var observer=new LegacyMcpRouteObserver(false,"","","","","","","");assertFalse(observer.enabled());
  var beforeCheck=new ArrayList<String>();
  assertEquals("LEGACY_MCP_ROUTE_OBSERVER_UNAVAILABLE",assertThrows(ApiException.class,
    ()->observer.requireAbsent(null,()->beforeCheck.add("lease"))).code);
  assertEquals(List.of("lease"),beforeCheck);
 }
 @Test void observerAuthorityCannotBeMarketGatewayKubernetesOrArbitraryPath(){
  for(String origin:List.of("http://observer.invalid","https://api.invalid:443","https://gateway.invalid",
    "https://observer.invalid/redirect","https://observer.invalid?target=pod","https://user@observer.invalid","https://observer.invalid:0")){
   assertThrows(IllegalArgumentException.class,()->new LegacyMcpRouteObserver(true,"isolation","fixture",
       "https://api.invalid","https://gateway.invalid:443",origin,"/tmp/no-ca","/tmp/no-token"));
  }
 }
}
