package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.Test;import static org.junit.jupiter.api.Assertions.*;
class TrialGatewayReadinessTest {
 @Test void addsOnlyInternalProbePermissionAndPreservesExistingApplications(){var unrelated=Map.<String,Object>of("ingress",List.of("business"),"config",Map.of("allow",List.of("owner")));var rules=new ArrayList<Object>(List.of(unrelated,Map.of("ingress",List.of("probe"),"config",Map.of("allow",List.of("app")))));TrialGatewayReadiness.authorize(rules,"probe","trial");assertSame(unrelated,rules.getFirst());assertEquals(List.of("app","trial"),GatewayInventory.map(GatewayInventory.map(rules.getLast()).get("config")).get("allow"));TrialGatewayReadiness.authorize(rules,"probe","trial");assertEquals(2,((List<?>)GatewayInventory.map(GatewayInventory.map(rules.getLast()).get("config")).get("allow")).size());}
 @Test void rejectsMissingMixedOrDisabledProbeScopes(){for(var rules:List.of(new ArrayList<Object>(),new ArrayList<Object>(List.of(Map.of("ingress",List.of("probe","business")))),new ArrayList<Object>(List.of(Map.of("ingress",List.of("probe"),"configDisable",true)))))assertThrows(ApiException.class,()->TrialGatewayReadiness.authorize(rules,"probe","trial"));}
 @Test void repeatedPreparationAllowsOnlyTheDedicatedInternalProbe(){assertTrue(TrialGatewayReadiness.internalProbeScope(true,List.of("probe"),"probe"));assertFalse(TrialGatewayReadiness.internalProbeScope(false,List.of("probe"),"probe"));assertFalse(TrialGatewayReadiness.internalProbeScope(true,List.of("probe","business"),"probe"));assertFalse(TrialGatewayReadiness.internalProbeScope(true,List.of("business"),"probe"));}
 @Test void retirementRemovesOnlyTheTrialIdentityAndItsOwnRules(){
  var business=Map.of("ingress",List.of("business"),"config",Map.of("allow",List.of("app")));
  var probe=Map.of("ingress",List.of("probe"),"config",Map.of("allow",List.of("app","trial-user")));
  var trial=Map.of("ingress",List.of("trial-route"),"config",Map.of("allow",List.of("trial-user")));
  var app=Map.of("name","app");
  var spec=new LinkedHashMap<String,Object>();
  spec.put("defaultConfig",Map.of("consumers",List.of(app,Map.of("name","trial-user"))));
  spec.put("matchRules",List.of(business,probe,trial));
  TrialGatewayNative.retireAuth(spec,Map.of("trial-route","trial-user"),"probe");
  assertEquals(Map.of("consumers",List.of(app)),spec.get("defaultConfig"));
  assertEquals(List.of(business,Map.of("ingress",List.of("probe"),"config",Map.of("allow",List.of("app")))),spec.get("matchRules"));
 }
 @Test void retirementRejectsReferencesOutsideTheTrialAndProbeScopes(){
  var mixed=Map.of("ingress",List.of("trial-route","business"),"config",Map.of("allow",List.of("trial-user")));
  var spec=new LinkedHashMap<String,Object>();
  spec.put("matchRules",List.of(mixed));
  assertEquals("NATIVE_SCOPE_CONFLICT",assertThrows(ApiException.class,()->TrialGatewayNative.retireAuth(spec,Map.of("trial-route","trial-user"),"probe")).code);
  assertEquals(List.of(mixed),spec.get("matchRules"));
 }
}
