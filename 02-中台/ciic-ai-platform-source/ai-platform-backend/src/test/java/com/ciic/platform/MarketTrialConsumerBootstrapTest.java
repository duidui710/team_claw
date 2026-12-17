package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MarketTrialConsumerBootstrapTest {
 private static final String NS="isolated", MARKET="platform-market-trial", TOKEN="fixture-market";

 @Test void registersEvenWithNoConsumersOrRoutesAndDoesNotWriteOnRestart(){
  var before=snapshot(List.of(),List.of(),false);
  var registered=MarketTrialConsumerBootstrap.registration(before,TOKEN);
  var after=new NativeConsumerStore.Snapshot(NS,registered);
  assertEquals(List.of(NativeServiceCredentials.consumer(MARKET,TOKEN)),after.rows);
  assertEquals(List.of(),after.spec.get("matchRules"));
  assertEquals(before.resource.get("metadata"),after.resource.get("metadata"));
  assertSame(registered,MarketTrialConsumerBootstrap.registration(after,TOKEN));
 }

 @Test void preservesExistingCredentialsAndRouteGrants(){
  var other=NativeServiceCredentials.consumer("upstream-trial","fixture-upstream");
  var rules=List.of(rule(Map.of("allow",List.of("upstream-trial"))));
  var after=new NativeConsumerStore.Snapshot(NS,MarketTrialConsumerBootstrap.registration(snapshot(List.of(other),rules,false),TOKEN));
  assertEquals(other,after.entry("upstream-trial"));
  assertEquals(rules,after.spec.get("matchRules"));
  assertEquals(List.of(),after.defaults.get("allow"));
 }

 @Test void doesNotTakeOverExistingIdentityOrActivateAnExistingGrant(){
  var conflict=snapshot(List.of(NativeServiceCredentials.consumer(MARKET,"different")),List.of(),false);
  assertEquals("MARKET_TRIAL_CONSUMER_CONFLICT",assertThrows(ApiException.class,()->MarketTrialConsumerBootstrap.registration(conflict,TOKEN)).code);
  for(var before:List.of(snapshot(List.of(),List.of(),true),
       snapshot(List.of(),List.of(rule(Map.of("allow",List.of(MARKET)))),false),
       snapshot(List.of(),List.of(rule(Map.of("global_auth",true))),false))){
   assertEquals("MARKET_TRIAL_CONSUMER_SCOPE_CONFLICT",assertThrows(ApiException.class,()->MarketTrialConsumerBootstrap.registration(before,TOKEN)).code);
  }
 }

 private static Map<String,Object> rule(Map<String,Object> config){
  return Map.of("ingress",List.of("existing-route"),"config",config);
 }

 private static NativeConsumerStore.Snapshot snapshot(List<?> consumers,List<?> rules,boolean global){
  return new NativeConsumerStore.Snapshot(NS,Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin",
    "metadata",Map.of("name","key-auth.internal","namespace",NS,"uid","uid-1","resourceVersion","rv-1",
      "labels",Map.of("higress.io/wasm-plugin-name","key-auth","higress.io/internal","true")),
    "spec",Map.of("url","oci://official.example/plugins/key-auth:2.0.0","defaultConfigDisable",false,
      "defaultConfig",Map.of("consumers",consumers,"global_auth",global,"allow",List.of()),"matchRules",rules)));
 }
}
