package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.Test;import static org.junit.jupiter.api.Assertions.*;
class GatewayInventoryTest {
 @Test void neverProjectsRegistryCredentials(){var source=GatewayInventory.source(Map.of("name","maas","type","dns","domain","maas.example","port",443,"password","never-output","username","hidden"));assertEquals(Set.of("name","type","domain","port","configuration"),source.keySet());assertFalse(CapabilityModels.encode(source).contains("never-output"));assertTrue(CapabilityModels.encode(source).contains("maas.example"));}
 @Test void pluginProjectionContainsScopesButNoProviderOrConsumerSecrets(){var p=GatewayInventory.plugin(Map.of("metadata",Map.of("name","ai-proxy"),"spec",Map.of("defaultConfig",Map.of("providers",List.of(Map.of("apiTokens",List.of("never-output")))),"matchRules",List.of(Map.of("ingress",List.of("route"),"config",Map.of("password","never-output"))))));assertFalse(CapabilityModels.encode(p).contains("never-output"));assertEquals(List.of("providers"),new ArrayList<>((Set<?>)p.get("configurationKeys")));}
 @Test void originalRouteIsNotSilentlyAdopted(){var p=GatewayInventory.route(Map.of("metadata",Map.of("name","existing","annotations",Map.of("Authorization","secret","higress.io/destination","maas.dns")),"spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path","/ocr","pathType","Exact"))))))));assertEquals(false,p.get("managed"));assertEquals("maas.dns",p.get("destination"));assertFalse(CapabilityModels.encode(p).contains("secret"));}
 Map<String,Object> nativeRoute(String path,String kind,String capability,String owner){return Map.of("metadata",Map.of("name","existing","labels",Map.of("platform.ciic.com/capability",capability,"platform.ciic.com/managed-by",owner)),"spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",path,"pathType",kind)))))));}
 @Test void refusesExistingExactAndPrefixRoutesButAllowsIndependentPaths(){var routes=List.of(nativeRoute("/ocr","Exact","external","elsewhere"),nativeRoute("/v1/chat","Prefix","external","elsewhere"));for(String path:List.of("/ocr","/v1/chat","/v1/chat/completions"))assertThrows(ApiException.class,()->GatewayInventory.checkPaths(routes,"cap","platform","higress",List.of(path)));assertDoesNotThrow(()->GatewayInventory.checkPaths(routes,"cap","platform","higress",List.of("/local-validation/http","/v1/chatter","/ocr/other")));}
 @Test void onlySameOwnerAndCapabilityMayUpdateAnExistingPath(){var own=List.of(nativeRoute("/mine","Exact","cap","platform"));assertDoesNotThrow(()->GatewayInventory.checkPaths(own,"cap","platform","higress",List.of("/mine")));assertThrows(ApiException.class,()->GatewayInventory.checkPaths(own,"other","platform","higress",List.of("/mine")));assertThrows(ApiException.class,()->GatewayInventory.checkPaths(own,"cap","different","higress",List.of("/mine")));}
 private static final String MOUNT = "/mcp-servers/search";
 private static final List<GatewayInventory.RouteCheck> PREFIX = List.of(GatewayInventory.RouteCheck.legacyMcp(
     LegacyMcpRoute.forPublication("search", "/backend/events", "/events")));
 private static Map<String,Object> routeWith(String path,String type,Map<String,String> annotations,String uid,String version){
  return Map.of("metadata",Map.of("name","native-route","uid",uid,"resourceVersion",version,"annotations",annotations,
      "labels",Map.of("platform.ciic.com/capability","cap","platform.ciic.com/managed-by","platform")),
      "spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",path,"pathType",type)))))));
 }
 @Test void prefixChecksWholeMountWithoutTreatingSiblingNamesAsDescendants(){
  for(var route:List.of(nativeRoute(MOUNT,"Exact","other","console"),nativeRoute(MOUNT+"/messages","Exact","other","console"),
                        nativeRoute("/mcp-servers","Prefix","other","console"),nativeRoute(MOUNT+"/messages","Prefix","other","console")))
   assertEquals("EXISTING_GATEWAY_ROUTE_CONFLICT",assertThrows(ApiException.class,
       ()->GatewayInventory.checkOperations(List.of(route),"cap","platform","higress",PREFIX)).code);
  for(var independent:List.of(nativeRoute(MOUNT+"-related","Prefix","other","console"),
                              nativeRoute("/mcp-servers","Exact","other","console")))
   assertDoesNotThrow(()->GatewayInventory.checkOperations(List.of(independent),"cap","platform","higress",PREFIX));
 }
 @Test void prefixRejectsUnknownNativePredicatesAndASeparateNativeMcpMatch(){
  var candidates=List.of(routeWith("/outside","Prefix",Map.of("higress.io/use-regex","true"),"uid","8"),
      routeWith("/outside","ImplementationSpecific",Map.of(),"uid","8"),
      routeWith("/mcp-servers/SEARCH/events","Exact",Map.of("higress.io/ignore-path-case","true"),"uid","8"),
      routeWith("/outside","Prefix",Map.of("higress.io/mcp-server","true","higress.io/mcp-server-match-rule-type","prefix",
          "higress.io/mcp-server-match-rule-value",MOUNT+"/messages"),"uid","8"));
  for(var route:candidates) assertThrows(ApiException.class,
      ()->GatewayInventory.checkOperations(List.of(route),"cap","platform","higress",PREFIX));
 }
 @Test void prefixLabelMatchIsNotAuthorityToReplaceDriftedOrRecreatedResource(){
  var verified=Set.of(new GatewayInventory.VerifiedIngress("native-route","original-uid","8"));
  var current=routeWith(MOUNT,"Prefix",Map.of(),"original-uid","8");
  assertThrows(ApiException.class,()->GatewayInventory.checkOperations(List.of(current),"cap","platform","higress",PREFIX));
  assertDoesNotThrow(()->GatewayInventory.checkOperations(List.of(current),"cap","platform","higress",PREFIX,verified));
  for(var route:List.of(routeWith(MOUNT,"Prefix",Map.of(),"recreated-uid","8"),
                       routeWith(MOUNT,"Prefix",Map.of(),"original-uid","9")))
   assertThrows(ApiException.class,()->GatewayInventory.checkOperations(List.of(route),"cap","platform","higress",PREFIX,verified));
 }

 @Test void exactClaimsCannotShadowAnExistingLegacyMountEvenIfItsNativeMatcherIsSeparate(){
  var annotations=Map.of("higress.io/mcp-server","true","higress.io/mcp-server-upstream-type","sse",
    "higress.io/mcp-server-upstream-transport-type","sse","higress.io/mcp-server-match-rule-type","prefix",
    "higress.io/mcp-server-match-rule-value",MOUNT);
  var legacy=routeWith("/original-entry","Prefix",annotations,"uid","8");
  for(String path:List.of(MOUNT,MOUNT+"/messages","/mcp-servers/SEARCH/messages","/original-entry/message"))
   assertThrows(ApiException.class,()->GatewayInventory.checkPaths(List.of(legacy),"cap","platform","higress",List.of(path)));
  assertDoesNotThrow(()->GatewayInventory.checkPaths(List.of(legacy),"cap","platform","higress",List.of(MOUNT+"-sibling/events")));
 }
 @Test void sharedNativeAiPathAllowsDifferentModelsButNotConflictingOrUnknownSelectors(){
  var annotations=new HashMap<String,Object>(Map.of("higress.io/ignore-path-case","false","higress.io/full-path-regex","true",
      MarketNativeAiRoute.NATIVE_MODEL_MATCH,"model-a",MarketNativeAiRoute.NATIVE_METHOD_MATCH,"POST"));
  var path="/v1/chat/completions";
  var ingress=Map.<String,Object>of("metadata",Map.of("name","ai-route-market-model-one.internal","annotations",annotations,
      "labels",Map.of("higress.io/internal","true","platform.ciic.com/capability","other","platform.ciic.com/managed-by","platform")),
      "spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",path,"pathType","Prefix")))))));
  var otherModel=List.of(new GatewayInventory.RouteCheck(path,new OperationScope("POST","model","model-b")));
  var sameModel=List.of(new GatewayInventory.RouteCheck(path,new OperationScope("POST","model","model-a")));
  assertDoesNotThrow(()->GatewayInventory.checkOperations(List.of(ingress),"cap","platform","higress",otherModel));
  assertThrows(ApiException.class,()->GatewayInventory.checkOperations(List.of(ingress),"cap","platform","higress",sameModel));
  annotations.put(OperationScope.MATCH_HEADER,"unverified");
  assertThrows(ApiException.class,()->GatewayInventory.checkOperations(List.of(ingress),"cap","platform","higress",otherModel));
 }
}
