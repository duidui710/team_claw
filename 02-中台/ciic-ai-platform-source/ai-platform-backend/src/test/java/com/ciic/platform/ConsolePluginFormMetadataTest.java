package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConsolePluginFormMetadataTest {
 @Test void localizesLabelsAndDoesNotCopyExamplesOrDefaultValues(){
  var child=Map.<String,Object>of("type","string","title","原生标题","x-title-i18n",Map.of("zh-CN","市场显示标题","en-US","English title"),
      "format","password","default","fixture-secret","example","fixture-secret","x-scope","GLOBAL","other","ignored");
  var form=ConsolePluginFormMetadata.copy(Map.of("type","object","required",List.of("token"),"properties",Map.of("token",child),"x-example-raw","fixture-secret"));
  assertEquals(List.of("token"),form.get("required"));
  var fields=GatewayInventory.map(form.get("properties"));
  assertEquals(Map.of("type","string","title","市场显示标题","format","password","x-scope","GLOBAL"),fields.get("token"));
  assertFalse(CapabilityModels.encode(form).contains("fixture-secret"));
 }
 @Test void addsMarketOnlyDefinitionsForWithheldNativeFields(){
  var loadBalancer=ConsolePluginFormMetadata.forPlugin("ai-load-balancer",Map.of("type","object","example",Map.of("secret","fixture-secret")));
  assertEquals(5,((List<?>)loadBalancer.get("oneOf")).size());
  assertFalse(CapabilityModels.encode(loadBalancer).contains("fixture-secret"));
  var transform=ConsolePluginFormMetadata.forPlugin("transformer",Map.of("type","object","properties",Map.of("reqRules",Map.of("type","array"))));
  assertEquals(Set.of("reroute","reqRules"),GatewayInventory.map(transform.get("properties")).keySet());
  assertTrue(GatewayInventory.map(GatewayInventory.map(transform.get("components")).get("schemas")).containsKey("transformRule"));
 }
 @Test void scopedWritesCannotChangeAddOrRemoveGlobalFields(){
  var form=Map.<String,Object>of("properties",Map.of("consumers",Map.of("x-scope","GLOBAL"),"allow",Map.of("x-scope","INSTANCE")));
  var before=Map.<String,Object>of("consumers",List.of("original"),"allow",List.of());
  assertDoesNotThrow(()->ConsolePluginFormMetadata.requireInstanceFields(form,before,Map.of("consumers",List.of("original"),"allow",List.of("one"))));
  for(var after:List.<Map<String,Object>>of(Map.of("consumers",List.of("replacement")),Map.of()))
   assertEquals("PLUGIN_FIELD_REQUIRES_GLOBAL_SCOPE",assertThrows(ApiException.class,()->ConsolePluginFormMetadata.requireInstanceFields(form,before,after)).code);
  assertThrows(ApiException.class,()->ConsolePluginFormMetadata.requireInstanceFields(form,Map.of(),Map.of("consumers",List.of("new"))));
 }
 @Test void onlyPlatformOwnedPluginsAreReservedOnPublishedRoutes(){
  var independent=new LinkedHashMap<String,Object>(Map.of("name","geo-ip","configured",false,"editable",true));
  var owned=new LinkedHashMap<String,Object>(Map.of("name","key-auth","configured",false,"editable",true));
  var businessForm=Map.<String,Object>of("name","key-auth.internal","configured",true,"editable",true);
  var link=Map.of("capabilityId","orders","interfaceId","lookup");
  java.util.function.Predicate<String> managed=name->ConsoleManagedPlugins.routePluginRequiresManagedForm(name,"private-auth","recorder");
  ConsoleResourceConfigurations.protectPluginCatalogRows(List.of(independent,owned,businessForm),link,managed);
  assertEquals(true,independent.get("editable"));assertFalse(independent.containsKey("platformConfiguration"));
  assertEquals(false,owned.get("editable"));assertEquals(link,owned.get("platformConfiguration"));
  assertEquals(true,businessForm.get("editable"));
  for(String name:List.of("private-auth","recorder","platform-rate-fixture","key-auth.internal"))assertTrue(managed.test(name));
  for(String name:List.of("cors","request-block","ip-restriction","transformer"))assertFalse(managed.test(name));
  assertEquals("CAPABILITY_FORM_REQUIRED",assertThrows(ApiException.class,()->ConsolePublishedRoutes.requireNativeEdit(null,"platform-route-fixture")).code);
 }
 @Test void singleRouteDoesNotEditSharedOrCompositeRules(){
  var distinct=Map.of("ingress",List.of("other"),"domain",List.of("d"));
  var single=Map.of("ingress",List.of("chosen"),"config",Map.of());
  var shared=Map.of("ingress",List.of("chosen","other"));
  var composite=Map.of("ingress",List.of("chosen"),"service",List.of("upstream"));
  var identity=Map.of("name","geo-ip-x","labels",Map.of("higress.io/wasm-plugin-name","geo-ip"));
  java.util.function.Predicate<List<?>> protects=rules->ConsoleManagedPlugins.hasSharedRouteRule(
    List.of(Map.of("metadata",identity,"spec",Map.of("matchRules",rules))),"geo-ip","chosen");
  assertFalse(protects.test(List.of(distinct,single)));
  assertTrue(protects.test(List.of(shared)));
  assertTrue(protects.test(List.of(composite)));
  assertTrue(protects.test(List.of(single,single)));
 }
 @Test void routePluginPayloadCannotOverrideRouteOrInternalResource(){
  var current=Map.<String,Object>of("pluginName","geo-ip","version","42","pluginVersion","2.1.0");
  var desired=new LinkedHashMap<String,Object>(Map.of("enabled",true,"configurations",Map.of(),"rawConfigurations","{}",
      "targets",Map.of("GLOBAL",""),"target","other","scope","GLOBAL","pluginVersion","other"));
  var result=ConsoleResourceConfigurations.routePluginPayload("geo-ip",current,desired);
  assertEquals(Map.of("pluginName","geo-ip","pluginVersion","2.1.0","version","42","enabled",true,"configurations",Map.of(),"rawConfigurations","{}"),result);
  desired.put("internal",true);assertThrows(ApiException.class,()->ConsoleResourceConfigurations.routePluginPayload("geo-ip",current,desired));
 }
 @Test void marketBoundariesDoNotBanDirectConnectionsOrDomainSelection(){
  assertEquals("domains",GatewayResourceConfigurationsController.marketKind("domains",false));
  assertEquals("GATEWAY_ONLY_CONFIGURATION",assertThrows(ApiException.class,()->GatewayResourceConfigurationsController.marketKind("certificates",false)).code);
  assertEquals("GATEWAY_ONLY_CONFIGURATION",assertThrows(ApiException.class,()->ConsoleServiceSources.requireMarketEditable(Map.of("type","nacos"))).code);
  for(String type:List.of("dns","static"))assertDoesNotThrow(()->ConsoleServiceSources.requireMarketEditable(Map.of("type",type)));
 }
}
