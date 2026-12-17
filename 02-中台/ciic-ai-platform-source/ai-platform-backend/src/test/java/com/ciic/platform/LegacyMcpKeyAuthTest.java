package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.LegacyMcpKeyAuth.Change.*;

class LegacyMcpKeyAuthTest {
 private static final String ID="platform-probe-"+"a".repeat(32), FORMAL="mcp-server-catalog.internal";
 private static final String APP="app-"+"b".repeat(32), DENY="platform-deny-ungranted";
 private static final String KEY="temporary-fixture", APP_KEY="application-fixture";
 private static final Map<String,Object> OTHER=Map.of("ingress",List.of("some-other-route"),"configDisable",true);
 private final LegacyMcpKeyAuth auth=new LegacyMcpKeyAuth(new LegacyMcpKeyAuth.Scope("higress-fixture",FORMAL,ID,ID),KEY,
  new NativeCaptureConfiguration(false,"")::digest);

 @Test void firstReleaseStagesOnlyPreciseRulesAndRetiresBothEndpointsTogether(){
  var initial=resource(List.of(OTHER),List.of());
  var prepared=auth.project(initial,null,PREPARE);
  assertEquals(List.of(OTHER,rule(ID,ID)),rules(prepared));
  assertEquals(List.of(NativeServiceCredentials.consumer(ID,KEY)),consumers(prepared));
  assertEquals(List.of(OTHER),rules(initial));assertEquals(List.of(),consumers(initial));
  var serving=auth.project(prepared,receipt(prepared),SWITCH);
  assertEquals(Set.of(OTHER,rule(FORMAL,ID),rule(ID,ID)),new HashSet<>(rules(serving)));
  var retired=auth.project(serving,receipt(serving),RETIRE);
  assertEquals(Set.of(OTHER,rule(FORMAL,DENY),rule(ID,DENY)),new HashSet<>(rules(retired)));
  assertEquals(List.of(),consumers(retired));
  var clean=auth.project(retired,receipt(retired),REMOVE_PREVIEW);
  assertEquals(List.of(OTHER,rule(FORMAL,DENY)),rules(clean));
  assertEquals("FAIL_OPEN",spec(clean).get("failStrategy"));
  assertEquals(meta(initial),meta(clean));
 }

 @Test void preservesConfirmedApplicationAndUnrelatedNativeEditAtItsOriginalPosition(){
  var app=NativeServiceCredentials.consumer(APP,APP_KEY);
  var previous=resource(List.of(OTHER,rule(FORMAL,APP)),List.of(app));
  var expected=receipt(previous);
  var newNative=rule("new-native-scope","unrelated");
  var live=resource(List.of(OTHER,rule(FORMAL,APP),newNative),List.of(app,NativeServiceCredentials.consumer("native-owner","native-fixture")));
  meta(live).put("resourceVersion","2");
  var prepare=auth.project(live,expected,PREPARE);
  assertEquals(List.of(OTHER,rule(FORMAL,APP),newNative,rule(ID,ID)),rules(prepare));
  var serving=auth.project(prepare,receipt(prepare),SWITCH);
  assertEquals(List.of(OTHER,rule(FORMAL,APP,ID),newNative,rule(ID,ID)),rules(serving));
  var retired=auth.project(serving,receipt(serving),RETIRE);
  var clean=auth.project(retired,receipt(retired),REMOVE_PREVIEW);
  assertEquals(rules(live),rules(clean));assertEquals(consumers(live),consumers(clean));
  assertEquals("2",meta(clean).get("resourceVersion"));
 }

 @Test void anIdenticallyNamedRuleOrConsumerIsNotFirstReleaseOwnership(){
  reject(()->auth.project(resource(List.of(rule(FORMAL,DENY)),List.of()),null,PREPARE));
  reject(()->auth.project(resource(List.of(rule(ID,DENY)),List.of()),null,PREPARE));
  reject(()->auth.project(resource(List.of(OTHER),List.of(NativeServiceCredentials.consumer(ID,KEY))),null,PREPARE));
  reject(()->auth.project(resource(List.of(OTHER),List.of(NativeServiceCredentials.consumer(ID,"administrator-key"))),null,PREPARE));
 }

 @Test void noSplitOfMixedRulesOrOverrideOfASecondRule(){
  var mixed=Map.of("ingress",List.of(FORMAL,"unrelated"),"config",Map.of("allow",List.of(DENY)));
  var pair=Map.of("ingress",List.of(FORMAL,ID),"config",Map.of("allow",List.of(DENY)));
  for(var rules:List.of(List.of(mixed),List.of(pair),List.of(rule(FORMAL,DENY),rule(FORMAL,DENY))))
   reject(()->auth.observe(resource(rules,List.of())));
  for(String scope:List.of("domain","service")){
   var conflict=new LinkedHashMap<>(rule("unrelated",DENY));conflict.put(scope,List.of("external.example"));
   assertThrows(ApiException.class,()->auth.observe(resource(List.of(conflict),List.of())));
  }
 }

 @Test void credentialAliasAndOutOfScopeReferenceAreNeverInstalledOrRemoved(){
  reject(()->auth.observe(resource(List.of(OTHER),List.of(NativeServiceCredentials.consumer("native-alias",KEY)))));
  reject(()->auth.observe(resource(List.of(rule("native-route",ID)),List.of())));
  reject(()->auth.observe(resource(List.of(),List.of(NativeServiceCredentials.consumer(DENY,"native-fixture")))));
  var before=auth.project(resource(List.of(),List.of()),null,PREPARE);
  var serving=auth.project(before,receipt(before),SWITCH);
  var changed=resource(List.of(rule(FORMAL,ID),rule(ID,ID),rule("native-route",ID)),consumers(serving));
  reject(()->auth.project(changed,receipt(serving),RETIRE));
 }

 @Test void rejectsForeignUidSameScopeEditPolicyChangeAndLearnedResourceVersionChange(){
  var base=resource(List.of(rule(FORMAL,DENY)),List.of());var expected=receipt(base);
  var replaced=resource(rules(base),consumers(base));meta(replaced).put("uid","recreated-uid");
  reject(()->auth.project(replaced,expected,PREPARE));
  reject(()->auth.project(resource(List.of(rule(FORMAL,APP)),List.of()),expected,PREPARE));
  var policy=resource(rules(base),consumers(base));spec(policy).put("failStrategy","FAIL_CLOSE");
  reject(()->auth.project(policy,expected,PREPARE));
  var edited=resource(List.of(rule(FORMAL,DENY),OTHER),List.of());meta(edited).put("resourceVersion","2");
  assertEquals(expected,receipt(edited));
  assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,
    ()->LegacyMcpKeyAuth.requireSameObservation(auth.observe(base),auth.observe(edited))).code);
 }

 @Test void doesNotReissueRetiredKeyOrAllowSkippingStages(){
  var original=resource(List.of(OTHER),List.of());
  reject(()->auth.project(original,receipt(original),SWITCH));
  var prepared=auth.project(original,null,PREPARE);
  reject(()->auth.project(prepared,receipt(prepared),RETIRE));
  var serving=auth.project(prepared,receipt(prepared),SWITCH);
  reject(()->auth.project(serving,receipt(serving),REMOVE_PREVIEW));
  var retired=auth.project(serving,receipt(serving),RETIRE);
  reject(()->auth.project(retired,receipt(prepared),SWITCH));
  reject(()->auth.project(retired,receipt(retired),PREPARE));
 }

 @Test void withdrawsFirstReleaseKeyBeforeAndAfterFormalSwitchWithoutRemovingDenialRules(){
  var original=resource(List.of(OTHER),List.of());
  var prepared=auth.project(original,null,PREPARE);
  var switched=auth.project(prepared,receipt(prepared),SWITCH);
  var before=auth.withdraw(prepared,receipt(prepared));
  assertEquals(List.of(OTHER,rule(ID,DENY)),rules(before));
  assertTrue(consumers(before).isEmpty());
  var after=auth.withdraw(switched,receipt(switched));
  assertEquals(List.of(OTHER,rule(ID,DENY),rule(FORMAL,DENY)),rules(after));
  assertTrue(consumers(after).isEmpty());
  assertEquals(after,auth.withdraw(after,receipt(after)));
  reject(()->auth.withdraw(after,receipt(switched)));
  assertEquals(original,auth.withdraw(original,receipt(original)));
 }

 @Test void withdrawalPreservesPriorApplicationsAndDoesNotRestoreAnAlreadyRetiredKey(){
  var registered=NativeServiceCredentials.consumer(APP,"fixture-app-key");
  var original=resource(List.of(rule(FORMAL,APP),OTHER),List.of(registered));
  var prepared=auth.project(original,receipt(original),PREPARE);
  var switched=auth.project(prepared,receipt(prepared),SWITCH);
  var withdrawn=auth.withdraw(switched,receipt(switched));
  assertEquals(List.of(registered),consumers(withdrawn));
  assertEquals(List.of(rule(FORMAL,APP),OTHER,rule(ID,DENY)),rules(withdrawn));
  var retired=auth.project(switched,receipt(switched),RETIRE);
  assertEquals(retired,auth.withdraw(retired,receipt(retired)));
  var cleaned=auth.project(retired,receipt(retired),REMOVE_PREVIEW);
  assertEquals(cleaned,auth.withdraw(cleaned,receipt(cleaned)));
 }

 @Test void rejectsAnAppRuleWithoutItsRegisteredNativeCredential(){
  var prior=resource(List.of(rule(FORMAL,APP)),List.of());
  var prepared=auth.project(prior,receipt(prior),PREPARE);
  reject(()->auth.project(prepared,receipt(prepared),SWITCH));
 }

 @Test void doesNotAcceptArbitraryNamesForThisJobMount(){
  reject(()->new LegacyMcpKeyAuth.Scope("higress-fixture",FORMAL,ID+"-other",ID));
  reject(()->new LegacyMcpKeyAuth.Scope("higress-fixture","platform-probe-other",ID,ID));
 }

 private LegacyMcpKeyAuth.Receipt receipt(Map<String,Object> live){return auth.observe(live).receipt();}
 private static void reject(org.junit.jupiter.api.function.Executable call){
  assertEquals("NATIVE_SCOPE_CONFLICT",assertThrows(ApiException.class,call).code);
 }
 private static Map<String,Object> rule(String route,String... allow){return Map.of("ingress",List.of(route),"config",Map.of("allow",List.of(allow)));}
 private static Map<String,Object> meta(Map<String,Object> live){return GatewayInventory.map(live.get("metadata"));}
 private static Map<String,Object> spec(Map<String,Object> live){return GatewayInventory.map(live.get("spec"));}
 private static List<?> rules(Map<String,Object> live){return (List<?>)spec(live).get("matchRules");}
 private static List<?> consumers(Map<String,Object> live){return (List<?>)GatewayInventory.map(spec(live).get("defaultConfig")).get("consumers");}
 private static Map<String,Object> resource(List<?> rules,List<?> consumers){
  return Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin",
   "metadata",new LinkedHashMap<>(Map.of("name",LegacyMcpKeyAuth.NAME,"namespace","higress-fixture","uid","fixture-uid","resourceVersion","1")),
   "spec",new LinkedHashMap<>(Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_OPEN","defaultConfigDisable",false,
    "defaultConfig",Map.of("global_auth",false,"consumers",consumers),"matchRules",rules)));
 }
}
