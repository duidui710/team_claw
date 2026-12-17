package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeServiceCredentialsTest {
 private static final String IDENTITY="platform-service-check-sample";
 private static final String TOKEN="synthetic-maas_01";
 private static final String READINESS="internal-credential-check";

 @Test
 void sameBearerIsReusedAndAnotherConsumerCannotClaimIt(){
  var config=Map.<String,Object>of("global_auth",false);
  var consumers=new ArrayList<Map<String,Object>>();
  assertEquals(TOKEN,NativeServiceCredentials.bearerToken("Bearer "+TOKEN));
  NativeServiceCredentials.install(config,consumers,IDENTITY,TOKEN);
  NativeServiceCredentials.install(config,consumers,IDENTITY,TOKEN);
  assertEquals(List.of(NativeServiceCredentials.consumer(IDENTITY,TOKEN)),consumers);
  assertEquals("SERVICE_KEY_CONFLICT",assertThrows(ApiException.class,
   ()->NativeServiceCredentials.install(config,consumers,"another-consumer",TOKEN)).code);
 }

 @Test
 void retireKeepsTheIdentityUntilTheLastBusinessScopeIsRemoved(){
  var config=Map.of("global_auth",false,"consumers",List.of(NativeServiceCredentials.consumer(IDENTITY,TOKEN)));
  var readiness=rule(READINESS,"persistent-probe",IDENTITY);
  var trial=rule("trial-route",IDENTITY);
  var spec=new LinkedHashMap<String,Object>(Map.of("defaultConfig",config,"matchRules",List.of(readiness,trial)));

  NativeServiceCredentials.pruneUnused(spec,READINESS);
  assertEquals(config,spec.get("defaultConfig"));
  assertEquals(List.of(readiness,trial),spec.get("matchRules"));

  spec.put("matchRules",List.of(readiness));
  NativeServiceCredentials.pruneUnused(spec,READINESS);
  assertEquals(List.of(),GatewayInventory.map(spec.get("defaultConfig")).get("consumers"));
  assertEquals(List.of(rule(READINESS,"persistent-probe")),spec.get("matchRules"));
 }

 @Test
 void retainsPublishedServiceIdentityWhenAllowlistIsBuiltFromASet(){
  var consumers=List.of(NativeServiceCredentials.consumer(IDENTITY,TOKEN));
  var auth=Map.of("global_auth",false,"consumers",consumers);
  for(String route:List.of("ordinary-route","ai-route-market-model-test.internal")){
   var published=MarketNativeAiRoute.authRule(List.of(route),new TreeSet<>(Set.of(IDENTITY)));
   var spec=new LinkedHashMap<String,Object>(Map.of("defaultConfig",auth,"matchRules",List.of(published)));
   NativeServiceCredentials.pruneUnused(spec,READINESS);
   assertEquals(consumers,GatewayInventory.map(spec.get("defaultConfig")).get("consumers"));
  }
 }

 @Test
 void disallowsGlobalAuthAndHeaderInjection(){
  assertEquals("SERVICE_KEY_SCOPE_CONFLICT",assertThrows(ApiException.class,
   ()->NativeServiceCredentials.install(Map.of("global_auth",true),new ArrayList<>(),IDENTITY,TOKEN)).code);
  assertThrows(ApiException.class,()->NativeServiceCredentials.bearerToken("Bearer a\r\nInjected: x"));
 }

 private Map<String,Object> rule(String ingress,String... allow){
  return Map.of("ingress",List.of(ingress),"config",Map.of("allow",List.of(allow)));
 }
}
