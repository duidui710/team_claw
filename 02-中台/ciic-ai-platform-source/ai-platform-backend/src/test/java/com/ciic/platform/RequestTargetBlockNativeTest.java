package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RequestTargetBlockNativeTest {
 @Test void standaloneExactRuleUsesTheSeparateExtensionWithoutFakeSubstringRules(){
  var rule=new CapabilityModels.RequestBlocking(null,List.of("/protected?x=1"),null,null);
  assertDoesNotThrow(()->EntryProtectionNative.validate(null,rule));
  var plan=EntryProtectionNative.blockRules(rule);
  assertTrue(plan.official().isEmpty());
  assertEquals(List.of("/protected?x=1"),plan.exact().get("block_exact_urls"));
  assertEquals(true,plan.exact().get("case_sensitive"));
  assertEquals(403,plan.exact().get("blocked_code"));
 }

 @Test void officialMatchingIsPreservedAndOnlyTheRuntimeGapIsSplit(){
  var exact=List.of("/Private");var headers=List.of("X-Prefix");var bodies=List.of("example");
  var nativePlan=EntryProtectionNative.blockRules(new CapabilityModels.RequestBlocking(List.of("match"),exact,headers,false,bodies,451));
  assertTrue(nativePlan.exact().isEmpty());
  assertEquals(exact,nativePlan.official().get("block_exact_urls"));
  var split=EntryProtectionNative.blockRules(new CapabilityModels.RequestBlocking(List.of(),exact,headers,false,bodies,451));
  assertEquals(headers,split.official().get("block_headers"));
  assertEquals(bodies,split.official().get("block_bodies"));
  assertFalse(split.official().containsKey("block_exact_urls"));
  assertEquals(Set.of("block_exact_urls","blocked_code","blocked_message","case_sensitive"),split.exact().keySet());
  assertEquals(451,split.exact().get("blocked_code"));
 }

 @Test void stopBeforeMutatingWhenExactRulesRelyOnUnverifiedKubernetesRuntime(){
  var mode=NativeGatewayConnection.Mode.KUBERNETES;
  var exact=List.of("/protected?x=1");
  for(var policy:List.of(new CapabilityModels.RequestBlocking(null,exact,null,true),
      new CapabilityModels.RequestBlocking(List.of(),exact,List.of("X-Block"),true,List.of("blocked"),451))){
   assertEquals("REQUEST_TARGET_BLOCK_RUNTIME_UNVERIFIED",
      assertThrows(ApiException.class,()->EntryProtectionNative.verifyExactRuntime(mode,policy)).code);
  }
  for(var policy:Arrays.asList(null,new CapabilityModels.RequestBlocking(null,null,List.of("X-Block"),true),
      new CapabilityModels.RequestBlocking(List.of("/genuine-substring"),exact,null,true)))
   assertDoesNotThrow(()->EntryProtectionNative.verifyExactRuntime(mode,policy));
 }

 @Test void invalidTargetsCannotProduceAnUnusableWasmConfiguration(){
  for(var invalid:List.of(List.of("a"),List.of("/a#fragment"),List.of("/a b"),List.of("/A","/a"),List.of("/"+"界".repeat(86))))
   assertThrows(ApiException.class,()->EntryProtectionNative.validate(null,new CapabilityModels.RequestBlocking(null,invalid,null,false)));
  assertThrows(ApiException.class,()->RequestTargetBlockNative.validate(List.of("/a"),100,true));
  assertDoesNotThrow(()->RequestTargetBlockNative.validate(List.of("/A","/a","/a?b=2"),451,true));
 }

 @Test void artifactIsOptionalButExactPublishingFailsClosedWithoutIt(){
  String digest="a".repeat(64),filename=digest+".wasm";
  for(String invalid:List.of("","https://plugins.example.test/latest.wasm","https://plugins.example.test/"+filename+"?x=1",
     "https://user@plugins.example.test/"+filename,"https://plugins.example.test/../"+filename,"https://plugins.example.test/"+filename+"#extra")){
   assertEquals("REQUEST_TARGET_BLOCK_UNCONFIGURED",assertThrows(ApiException.class,()->RequestTargetBlockNative.artifact(invalid)).code);
  }
  var artifact=RequestTargetBlockNative.artifact("https://plugins.example.test/owned/"+filename);
  var settings=Map.<String,Object>of("block_exact_urls",List.of("/protected"));
  var spec=artifact.spec(List.of("market-resource"),settings);
  assertEquals(digest,spec.get("sha256"));
  assertEquals("FAIL_CLOSE",spec.get("failStrategy"));
  assertEquals(true,spec.get("defaultConfigDisable"));
  assertFalse(spec.containsKey("defaultConfig"));
  assertEquals(List.of(Map.of("ingress",List.of("market-resource"),"configDisable",false,"config",settings)),spec.get("matchRules"));
 }
}
