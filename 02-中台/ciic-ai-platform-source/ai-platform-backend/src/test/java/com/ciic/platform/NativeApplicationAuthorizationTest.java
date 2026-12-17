package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeApplicationAuthorizationTest {
 final String app="platform-"+"a".repeat(32);
 NativeApplicationAuthorization.Target route(String name){return new NativeApplicationAuthorization.Target(name,List.of("example.test"),List.of("svc"));}
 Map<String,Object> rule(List<String> ingress,List<String> allow){return Map.of("ingress",ingress,"configDisable",false,"config",Map.of("allow",allow,"other","preserved"));}
 Map<String,Object> auth(List<Object> rules){return Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("consumers",List.of(Map.of("name",app,"credentials",List.of("Bearer synthetic-key"),"in_header",true,"keys",List.of("Authorization")))),"matchRules",rules));}
 List<?> rules(Map<String,Object> value){return (List<?>)GatewayInventory.map(value.get("spec")).get("matchRules");}
 List<String> allowed(Object r){return GatewayConsoleOperations.strings(GatewayInventory.map(GatewayInventory.map(r).get("config")).get("allow"));}

 @Test void addingApplicationPreservesOriginalConsumersAndUnrelatedRules(){
  var original=auth(List.of(rule(List.of("ocr"),List.of("legacy")),rule(List.of("other"),List.of("other-user"))));
  var changed=NativeApplicationAuthorization.change(original,List.of(route("ocr")),app,true);
  assertEquals(List.of("legacy"),allowed(rules(original).getFirst()));
  assertEquals(List.of("legacy",app),allowed(rules(changed).getFirst()));
  assertEquals(rules(original).get(1),rules(changed).get(1));
  assertEquals(GatewayInventory.map(original.get("spec")).get("defaultConfig"),GatewayInventory.map(changed.get("spec")).get("defaultConfig"));
 }
 @Test void editingOneRouteSplitsSharedRuleWithoutChangingOtherRoutes(){
  var original=auth(List.of(rule(List.of("ocr","other"),List.of("legacy"))));
  assertEquals(original,NativeApplicationAuthorization.change(original,List.of(route("ocr")),app,false));
  var changed=NativeApplicationAuthorization.change(original,List.of(route("ocr")),app,true);
  assertEquals(List.of("other"),GatewayInventory.map(rules(changed).getFirst()).get("ingress"));
  assertEquals(List.of("legacy"),allowed(rules(changed).getFirst()));
  assertEquals(List.of("ocr"),GatewayInventory.map(rules(changed).get(1)).get("ingress"));
  assertEquals(List.of("legacy",app),allowed(rules(changed).get(1)));
  assertEquals(changed,NativeApplicationAuthorization.change(changed,List.of(route("ocr")),app,true));
 }
 @Test void modelPrimaryAndFallbackAreBothChangedAndRevokeKeepsOtherConsumers(){
  var original=auth(List.of(rule(List.of("ai-main"),List.of("legacy")),rule(List.of("ai-fallback"),List.of("legacy"))));
  var targets=List.of(route("ai-main"),route("ai-fallback"));
  var added=NativeApplicationAuthorization.change(original,targets,app,true);
  assertEquals(List.of("legacy",app),allowed(rules(added).getFirst()));assertEquals(List.of("legacy",app),allowed(rules(added).get(1)));
  var removed=NativeApplicationAuthorization.change(added,targets,app,false);
  assertEquals(List.of("legacy"),allowed(rules(removed).getFirst()));assertEquals(List.of("legacy"),allowed(rules(removed).get(1)));
 }
 @Test void revokingLastConsumerLeavesExplicitDenyInsteadOfOpeningAccess(){
  var result=NativeApplicationAuthorization.change(auth(List.of(rule(List.of("ocr"),List.of(app)))),List.of(route("ocr")),app,false);
  assertEquals(List.of("platform-deny-ungranted"),allowed(rules(result).getFirst()));
  var unsafe=new LinkedHashMap<>(auth(List.of(rule(List.of("ocr"),List.of(app)))));
  var spec=new LinkedHashMap<>(GatewayInventory.map(unsafe.get("spec")));
  spec.put("defaultConfig",Map.of("consumers",List.of(Map.of("name","platform-deny-ungranted"))));unsafe.put("spec",spec);
  assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(unsafe,List.of(route("ocr")),app,false));
 }
 @Test void missingKeyOrConflictingScopesAreRejectedWithoutMutatingInput(){
  var missing=auth(List.of(rule(List.of("ocr"),List.of("legacy"))));
  assertEquals("APPLICATION_KEY_NOT_READY",assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(missing,List.of(route("ocr")),"platform-"+"b".repeat(32),true)).code);
  var overlapping=auth(List.of(Map.of("domain",List.of("example.test"),"config",Map.of("allow",List.of("legacy"))),rule(List.of("ocr"),List.of("legacy"))));
  var before=CapabilityModels.encode(overlapping);
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(overlapping,List.of(route("ocr")),app,true)).code);
  assertEquals(before,CapabilityModels.encode(overlapping));
  assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(missing,List.of(route("absent")),app,true));
  assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(missing,List.of(route("ocr"),route("ocr")),app,true));
 }
 @Test void routeBeforeDomainAndServiceStillRejectsAmbiguousScopeChanges(){
  var domain=Map.<String,Object>of("domain",List.of("example.test"),"config",Map.of("allow",List.of("domain-user")));
  var service=Map.<String,Object>of("service",List.of("svc"),"config",Map.of("allow",List.of("service-user")));
  var original=auth(List.of(rule(List.of("ocr"),List.of("legacy")),domain,service));
  var before=CapabilityModels.encode(original);
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(original,List.of(route("ocr")),app,true)).code);
  assertEquals(before,CapabilityModels.encode(original));
  var mixed=auth(List.of(rule(List.of("ocr"),List.of("legacy")),Map.of("ingress",List.of("other"),"domain",List.of("example.test"),"config",Map.of("allow",List.of("x")))));
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->NativeApplicationAuthorization.change(mixed,List.of(route("ocr")),app,true)).code);
 }
 @Test void domainAfterAnExplicitRouteDoesNotChangeWhenApplicationAccessChanges(){
  var domain=Map.<String,Object>of("domain",List.of("example.test"),"config",Map.of("allow",List.of("domain-user")));
  var original=auth(List.of(rule(List.of("ocr"),List.of("legacy")),domain));
  var added=NativeApplicationAuthorization.change(original,List.of(route("ocr")),app,true);
  assertEquals(List.of("legacy",app),allowed(rules(added).getFirst()));assertEquals(domain,rules(added).get(1));
  var removed=NativeApplicationAuthorization.change(added,List.of(route("ocr")),app,false);
  assertEquals(original,removed);
 }
 @Test void approvalCannotClaimAccessAlreadyGrantedByAdministrator(){
  var targets=List.of(route("ocr"),route("backup"));
  var safe=auth(List.of(rule(List.of("ocr"),List.of("legacy")),rule(List.of("backup"),List.of("legacy"))));
  assertDoesNotThrow(()->NativeCapabilityDecisions.requireNotAlreadyAuthorized(safe,targets,app));
  var existing=auth(List.of(rule(List.of("ocr"),List.of("legacy")),rule(List.of("backup"),List.of("legacy",app))));
  assertEquals("APPLICATION_ALREADY_AUTHORIZED",assertThrows(ApiException.class,()->NativeCapabilityDecisions.requireNotAlreadyAuthorized(existing,targets,app)).code);
 }
}
