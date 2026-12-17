package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeAuthBoundaryTest {
 NativeAuthBoundary boundary(){
  var n=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),false,"","");
  n.authBoundaryPluginUrl="http://plugins.internal/"+"a".repeat(64)+".wasm";
  return new NativeAuthBoundary(n);
 }

 @Test void credentialPolicyStaysNativeAndBoundaryHasOnlyStageAndRoute(){
  var b=boundary();var clean=b.merge(null,"clean",List.of("route-b","route-a"),List.of("route-b","route-a"));
  var check=b.merge(null,"check",List.of("route-b","route-a"),List.of("route-b","route-a"));
  for(var resource:List.of(clean,check)){
   var spec=b.n.map(resource.get("spec"));
   assertEquals("FAIL_CLOSE",spec.get("failStrategy"));assertEquals(true,spec.get("defaultConfigDisable"));
   var rule=b.n.map(((List<?>)spec.get("matchRules")).getFirst());
   assertEquals(List.of("route-a","route-b"),rule.get("ingress"));
   assertEquals(1,b.n.map(rule.get("config")).size());
   assertTrue(NativeGatewayConnection.ownedPlugin(b.n.map(resource.get("metadata")).get("name").toString()));
  }
  assertEquals(311,b.n.map(clean.get("spec")).get("priority"));
  assertEquals(309,b.n.map(check.get("spec")).get("priority"));
 }

 @Test void ambiguousScopeAndUnpinnedArtifactAreRejected(){
  var b=boundary();
  assertThrows(ApiException.class,()->b.merge(null,"clean",List.of(),List.of()));
  assertThrows(ApiException.class,()->b.merge(null,"clean",List.of("route-a","route-a"),List.of()));
  assertThrows(ApiException.class,()->b.merge(null,"clean",List.of("wrong/name"),List.of()));
  assertThrows(ApiException.class,()->b.resource("other"));
  b.n.authBoundaryPluginUrl="http://plugins.internal/latest.wasm";
  assertThrows(ApiException.class,b::artifactDigest);
 }

 @Test void sharedFiltersKeepOtherRoutesAndRejectMixedOwnership(){
  var b=boundary();var first=b.merge(null,"clean",List.of("route-a"),List.of("route-a"));
  var both=b.merge(first,"clean",List.of("route-b"),List.of("route-b"));
  assertTrue(b.probePresent(both,"clean","route-a"));
  var onlyA=b.merge(both,"clean",List.of("route-b"),List.of());
  assertTrue(b.probePresent(onlyA,"clean","route-a"));
  assertFalse(b.probePresent(onlyA,"clean","route-b"));
  var mixed=b.merge(null,"clean",List.of("route-a","route-b"),List.of("route-a","route-b"));
  assertThrows(ApiException.class,()->b.merge(mixed,"clean",List.of("route-a"),List.of()));
 }

 @Test void stockLegacyMcpDottedNameIsAnExactRouteSelectorNotADomainOrPrefix(){
  var b=boundary();String formal="mcp-server-"+"a".repeat(58)+".internal",probe="platform-probe-"+"a".repeat(32);
  var clean=b.merge(null,"clean",List.of(formal),List.of(formal));
  var both=b.merge(clean,"clean",List.of(probe),List.of(probe));
  assertTrue(b.probePresent(both,"clean",formal));assertTrue(b.probePresent(both,"clean",probe));
  assertFalse(NativeAuthBoundary.scopedRouteName("mcp-server-*.internal"));
  assertFalse(NativeAuthBoundary.scopedRouteName(formal+".example"));
  assertThrows(ApiException.class,()->b.merge(null,"check",List.of("*.internal"),List.of()));
 }


 @Test void legacyMountProtectionRequiresBothLiveExactSelectorsAndExposesIdentityForReread(){
  var objects=new HashMap<String,Map<String,Object>>();
  var n=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),false,"",""){
   @Override Map<String,Object> request(String path,String method,Object body){
    assertEquals("GET",method);assertNull(body);return objects.get(path);
   }
  };
  n.sharedNativeAuth=true;n.authBoundaryPluginUrl="http://plugins.internal/"+"a".repeat(64)+".wasm";
  var b=new NativeAuthBoundary(n);String route="mcp-server-catalog.internal";
  for(String stage:List.of("clean","check")){
   var resource=b.merge(null,stage,List.of(route),List.of(route));
   var meta=n.map(resource.get("metadata"));meta.put("uid",stage+"-uid");meta.put("resourceVersion","1");
   objects.put(n.wasm+b.name(stage),resource);
  }
  var original=b.legacyMountProtection(route,()->{});assertEquals(2,original.size());
  var check=objects.get(n.wasm+b.name("check"));n.map(check.get("metadata")).put("resourceVersion","2");
  assertNotEquals(original,b.legacyMountProtection(route,()->{}));
  n.map(check.get("spec")).put("priority",308);
  assertThrows(ApiException.class,()->b.legacyMountProtection(route,()->{}));
  n.map(check.get("spec")).put("priority",309);
  n.map(check.get("spec")).put("matchRules",List.of());
  assertThrows(ApiException.class,()->b.legacyMountProtection(route,()->{}));
 }

}
