package com.ciic.platform;

import java.net.http.HttpResponse;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeSplitGrantVerificationTest {
 private static final String MOUNT="ai-route-market-model-split.internal", BRANCH="platform-route-split-main";
 private static final String APP="app-example", KEY="synthetic-application-key";
 private static final String CONSUMER=NativeCredentialGateway.consumer(APP);

 private static Map<String,Object> rule(String route,String... allowed){
  return MarketNativeAiRoute.authRule(List.of(route),List.of(allowed));
 }
 private static Map<String,Object> plugin(List<Map<String,Object>> rules){
  return Map.of("metadata",Map.of("name","key-auth.internal","uid","synthetic"),"spec",
    Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_OPEN","matchRules",rules));
 }

 @Test void verifiesApplicationKeyWithoutCallingProviderAndFailsClosedOnBranchOrCredentialMismatch() throws Exception {
  var connection=spy(new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322")));
  var adapter=spy(new CapabilityNativeAdapter(null,null,connection));
  var iface=mock(CapabilityModels.Interface.class);
  adapter.sharedNativeAuth=true;adapter.autoCredentialProbe=true;
  doReturn(List.of(MOUNT,BRANCH)).when(adapter).formalNames(iface);
  String path=adapter.wasm+connection.authPlugin;
  // Main is authorized but a retry/selection branch still has the old rule.
  doReturn(plugin(List.of(rule(MOUNT,CONSUMER),rule(BRANCH,"other")))).when(adapter).publicationResource(path);
  assertEquals("GRANT_NOT_EFFECTIVE",assertThrows(ApiException.class,()->adapter.verifyScopedGrant(iface,APP,KEY)).code);
  verify(connection,never()).probe(anyString(),anyString(),anyString(),anyString(),anyBoolean());
  doReturn(plugin(List.of(rule(MOUNT,CONSUMER),rule(BRANCH,CONSUMER)))).when(adapter).publicationResource(path);
  var response=mock(HttpResponse.class);
  doReturn(response).when(connection).probe(adapter.credentialProbePath,"POST","{}",KEY,false);
  when(response.statusCode()).thenReturn(401);
  assertEquals("GRANT_NOT_EFFECTIVE",assertThrows(ApiException.class,()->adapter.verifyScopedGrant(iface,APP,KEY)).code);
  when(response.statusCode()).thenReturn(200);
  assertDoesNotThrow(()->adapter.verifyScopedGrant(iface,APP,KEY));
  verify(connection,times(2)).probe(adapter.credentialProbePath,"POST","{}",KEY,false);
  adapter.autoCredentialProbe=false;
  assertEquals("GRANT_NOT_EFFECTIVE",assertThrows(ApiException.class,()->adapter.verifyScopedGrant(iface,APP,KEY)).code);
 }

 @Test void switchRollbackAcceptsOnlyTheExactRestoredMountAndUnchangedBranchRules(){
  var baseMount=rule(MOUNT,"trial"); var baseBranch=rule(BRANCH,"trial");
  var targetMount=rule(MOUNT,"trial",CONSUMER); var targetBranch=rule(BRANCH,"trial",CONSUMER);
  var unrelated=rule("other-route","other");
  var baseline=plugin(List.of(baseMount,baseBranch,unrelated));var target=plugin(List.of(targetMount,targetBranch,unrelated));
  assertTrue(MarketNativeAiRoute.authAfterSplitGrantRollback(baseline,target,plugin(List.of(unrelated,baseMount,targetBranch)),Set.of(MOUNT)));
  assertFalse(MarketNativeAiRoute.authAfterSplitGrantRollback(baseline,target,plugin(List.of(unrelated,baseMount,targetBranch)),Set.of()));
  assertFalse(MarketNativeAiRoute.authAfterSplitGrantRollback(baseline,target,plugin(List.of(unrelated,baseMount,rule(BRANCH,"modified"))),Set.of(MOUNT)));
  assertFalse(MarketNativeAiRoute.authAfterSplitGrantRollback(baseline,target,plugin(List.of(rule("other-route","modified"),baseMount,targetBranch)),Set.of(MOUNT)));
  assertFalse(MarketNativeAiRoute.authAfterSplitGrantRollback(baseline,target,plugin(List.of(unrelated,baseMount,baseMount,targetBranch)),Set.of(MOUNT)));
 }
}
