package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.Test;import static org.junit.jupiter.api.Assertions.*;
class ConsoleManagedPluginsTest {
 Map<String,Object> plugin(){return Map.of("metadata",Map.of("name","platform-test","uid","uid"),"spec",Map.of("url","http://localhost/fixture.wasm","phase","AUTHN","priority",410,"defaultConfig",Map.of("secret","fixture-secret","mode","default"),"defaultConfigDisable",false,"matchRules",List.of(Map.of("ingress",List.of("r"),"domain",List.of("example.test"),"configDisable",false,"config",Map.of("mode","route","apiToken","route-secret")),Map.of("ingress",List.of("disabled"),"configDisable",true,"config",Map.of()))));}
 @Test void descriptorReflectsActualIdentityAndExecutionOrder(){var d=ConsoleManagedPlugins.descriptor(plugin(),"opaque");assertEquals("platform-test",d.get("name"));assertEquals("AUTHN",d.get("phase"));assertEquals(410,d.get("priority"));assertEquals(true,d.get("readOnly"));assertFalse(CapabilityModels.encode(d).contains("fixture-secret"));}
 @Test void globalReadKeepsConfigurationAndHidesSecrets(){var row=ConsoleManagedPlugins.instance(plugin(),"GLOBAL",null,"opaque");assertEquals(true,row.get("enabled"));assertEquals("GLOBAL",row.get("configurationOrigin"));assertEquals("default",GatewayInventory.map(row.get("configurations")).get("mode"));String safe=CapabilityModels.encode(row);assertFalse(safe.contains("fixture-secret"));assertFalse(safe.contains("route-secret"));assertTrue(safe.contains("scopes"));}
 @Test void scopedReadRetainsConditionsAndExplicitDisable(){var row=ConsoleManagedPlugins.instance(plugin(),"ROUTE","r","opaque");assertEquals("route",GatewayInventory.map(row.get("configurations")).get("mode"));assertEquals("ROUTE",row.get("configurationOrigin"));assertEquals(List.of("example.test"),GatewayInventory.map(row.get("scopeConditions")).get("domain"));assertEquals(false,ConsoleManagedPlugins.instance(plugin(),"ROUTE","disabled","opaque").get("enabled"));}
 @Test void unmatchedRouteUsesActualGlobalDefaultWithoutInventingNewRule(){var row=ConsoleManagedPlugins.instance(plugin(),"ROUTE","other","opaque");assertEquals("GLOBAL",row.get("configurationOrigin"));assertEquals("default",GatewayInventory.map(row.get("configurations")).get("mode"));assertEquals(2,((List<?>)row.get("scopes")).size());}
 @Test void onlySystemRuntimeIdentitiesAreLocked(){
  for(String name:List.of("platform-frontend-recorder","platform-frontend-recorder-upstream","key-auth","key-auth.internal","key-auth-2.0.3","ai-proxy.internal","platform-boundary-check","platform-operation-dispatch","platform-operation-check-one","platform-operation-record-one","platform-upstream-model-one"))
   assertTrue(ConsoleManagedPlugins.fixedRuntime(name,"key-auth.internal","platform-frontend-recorder"),name);
  for(String name:List.of("cors","request-block","ip-restriction","platform-limit-statistics-one","ai-statistics","platform-ai-proxy-one"))
   assertFalse(ConsoleManagedPlugins.fixedRuntime(name,"key-auth.internal","platform-frontend-recorder"),name);
  assertTrue(ConsoleManagedPlugins.stockStatistics("ai-statistics-2.0.3"));
  assertFalse(ConsoleManagedPlugins.stockStatistics("platform-limit-statistics-one"));
 }
 @Test void nativeFormUsesExistingYamlForUnrepresentableJsonAndNestedTables(){
  assertTrue(ConsolePluginSchema.nativeFormSupported(ConsolePluginPolicies.typeAt("aiRouting")));
  assertTrue(ConsolePluginSchema.nativeFormSupported(ConsolePluginPolicies.typeAt("ipAccess")));
  assertFalse(ConsolePluginSchema.nativeFormSupported(ConsolePluginPolicies.typeAt("requestValidation")));
  assertFalse(ConsolePluginSchema.nativeFormSupported(ConsolePluginPolicies.typeAt("messageTransform")));
  assertFalse(ConsolePluginSchema.nativeFormSupported(ConsolePluginPolicies.typeAt("staticResponse")));
 }
 @Test void mergedDirectoryUsesSharedTitleOnlyForPlatformBusinessPolicies(){
  String name="platform-localrate-test";
  var nativeEntry=Map.of("name",name,"title","原生限流名称","category","traffic","builtIn",true);
  var projection=new LinkedHashMap<String,Object>(Map.of("name",name,"title","瞬时流量保护","category","custom","builtIn",false,"managementMode","BUSINESS_POLICY"));
  var list=new ArrayList<Object>(List.of(nativeEntry));
  ConsoleManagedPlugins.upsert(list,"name",name,projection,true);
  assertEquals("原生限流名称",GatewayInventory.map(list.getFirst()).get("title"));
  list.set(0,nativeEntry);
  projection.put("platformConfiguration",ConsolePublishedRoutes.configuration("cap","rev","iface"));
  ConsoleManagedPlugins.upsert(list,"name",name,projection,true);
  var row=GatewayInventory.map(list.getFirst());
  assertEquals("瞬时流量保护",row.get("title"));assertEquals("traffic",row.get("category"));assertEquals(true,row.get("builtIn"));
 }
 @Test void selectedRouteShowsOneEditableEntryForEachBusinessPolicy(){
  var other=Map.of("name","platform-error-other","managementMode","BUSINESS_POLICY","editTarget","other","policyField","errorResponse");
  var gatewayError=Map.of("name","platform-gwerror-live","managementMode","BUSINESS_POLICY","editTarget","current","policyField","errorResponse");
  var primaryError=Map.of("name","platform-error-live","managementMode","BUSINESS_POLICY","editTarget","current","policyField","errorResponse");
  var tokenLimit=Map.of("name","platform-limit-tokens-live","managementMode","BUSINESS_POLICY","editTarget","current","policyField","trafficLimits");
  var tokenStats=Map.of("name","platform-limit-statistics-live","managementMode","BUSINESS_POLICY","editTarget","current","policyField","trafficLimits");
  var shared=Map.of("name","cors","managementMode","SCOPED_RULES");
  var listings=new ArrayList<Object>(List.of(other,gatewayError,primaryError,tokenStats,tokenLimit,shared));
  ConsoleManagedPlugins.restrictPolicies(listings,"name","current");
  assertEquals(List.of(primaryError,tokenLimit,shared),listings);
  listings=new ArrayList<Object>(List.of(other,gatewayError));
  ConsoleManagedPlugins.restrictPolicies(listings,"name","current");
  assertEquals(List.of(gatewayError),listings);
 }
}
