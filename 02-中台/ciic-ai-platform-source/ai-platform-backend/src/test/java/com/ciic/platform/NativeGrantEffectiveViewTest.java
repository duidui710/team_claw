package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeGrantEffectiveViewTest {
 final String app="app-"+"a".repeat(32),consumer=NativeCredentialGateway.consumer(app);
 Map<String,Object> physical(String name,String uid){return Map.of("metadata",Map.of("name",name,"uid",uid));}
 Map<String,Object> rule(String route,List<String> allow){return Map.of("ingress",List.of(route),"configDisable",false,"config",Map.of("allow",allow));}
 Map<String,Object> plugin(List<Object> rules){return Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false),"matchRules",rules));}
 String state(String route,String uid,String kind,List<Map<String,Object>> routes,List<Map<String,Object>> plugins){return NativeGrantEffectiveView.effective(app,route,uid,kind,routes,plugins);}

 @Test void reflectsCurrentNativeGrantRatherThanTheHistoricalRequest(){
  var routes=List.of(physical("sample","one"));
  assertEquals("DENIED",state("sample","one","routes",routes,List.of(plugin(List.of(rule("sample",List.of("legacy")))))));
  assertEquals("ALLOWED",state("sample","one","routes",routes,List.of(plugin(List.of(rule("sample",List.of("legacy",consumer)))))));
  assertEquals("UNRESTRICTED",state("sample","one","routes",routes,List.of(plugin(List.of()))));
  assertEquals("UNAVAILABLE",state("sample","replaced","routes",routes,List.of(plugin(List.of()))));
 }
 @Test void differentModelPrimaryAndFallbackPermissionsAreNotShownAsFullyAllowed(){
  var routes=List.of(physical("ai-route-chat.internal","one"),physical("ai-route-chat.fallback.internal","two"));
  var plugin=plugin(List.of(rule("ai-route-chat.internal",List.of(consumer)),rule("ai-route-chat.fallback.internal",List.of("legacy"))));
  assertEquals("PARTIAL",state("ai-route-chat.internal","one","ai-routes",routes,List.of(plugin)));
 }
 @Test void ambiguousRulesAndUnrecognizedAuthenticationAreNotReportedAsAllowed(){
  var routes=List.of(physical("sample","one"));
  var domainRule=Map.<String,Object>of("domain",List.of("example.test"),"config",Map.of("allow",List.of(consumer)));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of(domainRule)))));
  var other=Map.<String,Object>of("metadata",Map.of("name","another-key-auth"));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of()),other)));
 }
 @Test void domainAndServiceScopesAreNotAssumedStableEvenWhenRouteIsFirst(){
  var routes=List.of(physical("sample","one"));
  var domain=Map.<String,Object>of("domain",List.of("example.test"),"config",Map.of("allow",List.of("other")));
  var service=Map.<String,Object>of("service",List.of("service.dns"),"config",Map.of("allow",List.of("other")));
  var route=rule("sample",List.of(consumer));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of(route,domain,service)))));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of(domain,route)))));
  var mixed=Map.<String,Object>of("ingress",List.of("other"),"domain",List.of("example.test"),"config",Map.of("allow",List.of("other")));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of(route,mixed)))));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of(route,route,domain)))));
 }
 @Test void aSingleRouteRuleBeforeDomainIsReadFromThatRoute(){
  var routes=List.of(physical("sample","one"));var domain=Map.<String,Object>of("domain",List.of("example.test"),"config",Map.of("allow",List.of("other")));
  assertEquals("ALLOWED",state("sample","one","routes",routes,List.of(plugin(List.of(rule("sample",List.of(consumer)),domain)))));
  assertEquals("DENIED",state("sample","one","routes",routes,List.of(plugin(List.of(rule("sample",List.of("old")),domain)))));
  assertEquals("UNKNOWN",state("sample","one","routes",routes,List.of(plugin(List.of(domain,rule("sample",List.of(consumer)))))));
 }
 @Test void unavailableInventoryNeverLeaksInternalIdentityFields(){
  var rows=List.of(Map.<String,Object>of("applicationId",app,"_nativeRoute","sample","_nativeUid","one","_nativeKind","routes"));
  var result=NativeGrantEffectiveView.unknown(rows).getFirst();assertEquals("UNKNOWN",result.get("nativeAccessConfiguration"));
  assertFalse(result.containsKey("_nativeRoute"));assertFalse(result.containsKey("_nativeUid"));
 }
 @Test void managedGrantPageOmitsInternalJoinColumnsWithNullValues(){
  var row=new LinkedHashMap<String,Object>();
  row.put("applicationId",app);
  row.put("_nativeRoute",null);
  row.put("_nativeUid",null);
  row.put("_nativeKind",null);
  var view=new NativeGrantEffectiveView(null);
  assertEquals(List.of(Map.of("applicationId",app)),view.enrich(List.of(row)));
 }
 @Test void modelRequestCannotClaimExistingOrUncertainAccess(){
  assertDoesNotThrow(()->NativeCapabilityRequests.requireUnassignedAccess("DENIED"));
  for(String state:List.of("ALLOWED","PARTIAL"))assertEquals("APPLICATION_ALREADY_AUTHORIZED",assertThrows(ApiException.class,()->NativeCapabilityRequests.requireUnassignedAccess(state)).code);
  assertEquals("NATIVE_AUTH_DISABLED",assertThrows(ApiException.class,()->NativeCapabilityRequests.requireUnassignedAccess("UNRESTRICTED")).code);
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->NativeCapabilityRequests.requireUnassignedAccess("UNKNOWN")).code);
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->NativeCapabilityRequests.requireUnassignedAccess("UNAVAILABLE")).code);
 }
}
