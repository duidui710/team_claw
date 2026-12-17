package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.MarketRoutePluginDirectory.*;

class MarketRoutePluginDirectoryTest {
 private final Route route=new Route("active",Set.of("api.example.test"),Set.of("provider.internal.dns"));

 @Test void otherRoutesDoNotCountEvenWhenThePluginResourceExists(){
  var spec=Map.<String,Object>of("defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.of("other"),"config",Map.of("upstreamModel","mapped"))));
  assertNull(applies("platform-upstream-model-other",spec,route));
  assertEquals(new State(true,true),applies("platform-upstream-model-other",spec,new Route("other",Set.of(),Set.of())));
  assertEquals("platform-upstream-model",identity("platform-upstream-model-other"));
 }

 @Test void routeSpecificOverrideCanBeExplicitlyDisabled(){
  var spec=Map.<String,Object>of("defaultConfig",Map.of("enabled",true),"matchRules",List.of(Map.of("ingress",List.of("active"),"configDisable",true)));
  assertEquals(new State(false,true),applies("plugin",spec,route));
 }

 @Test void dispatcherGlobalStateStillRequiresARouteBinding(){
  var spec=Map.<String,Object>of("defaultConfig",Map.of("bindings",Map.of("other",Map.of("field","model"))));
  assertNull(applies("platform-operation-dispatch",spec,route));
  assertEquals(new State(true,false),applies("platform-operation-dispatch",spec,new Route("other",Set.of(),Set.of())));
 }

 @Test void nativeAiProxyUsesTheRouteDestinationNotTheProviderCatalog(){
  var spec=Map.<String,Object>of("defaultConfig",Map.of("providers",List.of("other")),"matchRules",List.of(Map.of("service",List.of("provider.internal.dns"),"config",Map.of("provider","chosen"))));
  assertEquals(new State(true,false),applies("ai-proxy.internal",spec,route));
  assertNull(applies("ai-proxy.internal",spec,new Route("active",Set.of(),Set.of("other.internal.dns"))));
 }

 @Test void sharedAndCombinedScopeDoNotBecomeSingleRouteEditors(){
  var spec=Map.<String,Object>of("defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.of("active","other"),"domain",List.of("*.example.test"))));
  assertEquals(new State(true,false),applies("plugin",spec,route));
  assertNull(applies("plugin",spec,new Route("active",Set.of("unrelated.test"),Set.of())));
 }

 @Test void savingOneMarketPluginChangesOnlyThatFieldOnTheSelectedPublishedInterface(){
  var json=JsonMapper.builder().build();
  var probe=new Probe("GET",null,200,true);
  var oldCors=new Cors(List.of("https://previous.example.test"),List.of("GET"),null,null,false,60);
  var target=new Interface("active","entry","/live",CapturePlans.Protocol.HTTP,"up","/target",probe,null,oldCors)
   .withLocalRateLimit(new LocalRateLimit(5,null));
  var other=new Interface("control","other","/other",CapturePlans.Protocol.HTTP,"up","/control",probe,null,oldCors);
  var snapshot=new Snapshot(List.of(target,other));
  var nextCors=new Cors(List.of("https://next.example.test"),List.of("GET"),null,null,false,60);
  var baseline=MarketRoutePolicy.replace(snapshot,"not-an-interface","cors",nextCors,null,json);
  var saved=MarketRoutePolicy.replace(snapshot,"active","cors",nextCors,null,json);
  var expected=new ArrayList<>(baseline);
  var fields=json.valueToTree(baseline.getFirst());
  ((tools.jackson.databind.node.ObjectNode)fields).set("cors",json.valueToTree(nextCors));
  expected.set(0,json.treeToValue(fields,InterfaceInput.class));
  assertEquals(expected,saved);
  assertEquals(oldCors,target.cors());
  assertEquals(baseline.get(1),saved.get(1));
 }
}
