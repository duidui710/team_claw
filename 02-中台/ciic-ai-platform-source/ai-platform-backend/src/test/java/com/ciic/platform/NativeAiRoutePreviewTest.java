package com.ciic.platform;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class NativeAiRoutePreviewTest {
 private static final String MAIN="ai-route-chat.internal", BACKUP="ai-route-chat.fallback.internal";
 private static final JsonMapper JSON=JsonMapper.builder().build();
 private static Map<String,Object> declaration(String name,String namespace,boolean fallback){
  return Map.of("apiVersion","v1","kind","ConfigMap","metadata",Map.of("name","ai-route-chat","namespace",namespace,
    "uid","cm-1","resourceVersion","7","labels",Map.of("higress.io/config-map-type","ai-route")),"data",Map.of("data",CapabilityModels.encode(Map.of(
      "name",name,"secret","unused-credential-marker","fallbackConfig",Map.of("enabled",fallback,"upstreams",List.of(Map.of("name","other")))))));
 }
 private static Map<String,Object> ingress(String name,String uid,String version){
  return Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",Map.of("name",name,"namespace","gateway","uid",uid,"resourceVersion",version,
     "annotations",Map.of("authorization","unused-ingress-secret")),"spec",Map.of("ingressClassName","higress","rules",List.of(Map.of("host","ai.example",
      "http",Map.of("paths",List.of(Map.of("path","/v1/chat/completions","pathType","Exact")))))));
 }
 private Map<String,Object> read(NativeAiRoutePreview.Read configs,NativeAiRoutePreview.Read ingresses)throws Exception{
  return NativeAiRoutePreview.read("chat","gateway-1","gateway","higress",configs,ingresses,JSON);
 }
 @Test void projectsTwoOriginalIdentitiesAndVisibleMatchingPathWithoutRawDeclarations()throws Exception{
  var names=new ArrayList<String>();
  var result=read(n->{names.add(n);return declaration("chat","gateway",false);},n->{names.add(n);return MAIN.equals(n)?ingress(n,"route-1","8"):null;});
  assertEquals(List.of("ai-route-chat",MAIN,BACKUP,BACKUP,MAIN,"ai-route-chat"),names);
  assertEquals("cm-1",GatewayInventory.map(result.get("declaration")).get("uid"));
  assertEquals("route-1",GatewayInventory.map(GatewayInventory.map(result.get("primary")).get("identity")).get("uid"));
  var shown=CapabilityModels.encode(result);
  assertTrue(shown.contains("/v1/chat/completions"));assertFalse(shown.contains("unused-"));
  assertEquals(Map.of(),result.get("fallback"));assertEquals(true,result.get("readOnly"));
 }
 @Test void enabledFallbackRequiresARealFallbackIngress()throws Exception{
  var error=assertThrows(ApiException.class,()->read(n->declaration("chat","gateway",true),n->MAIN.equals(n)?ingress(n,"route-1","8"):null));
  assertEquals("NATIVE_AI_ROUTE_INCOMPLETE",error.code);
  var result=read(n->declaration("chat","gateway",true),n->ingress(n,n,"8"));
  assertEquals(BACKUP,GatewayInventory.map(GatewayInventory.map(result.get("fallback")).get("identity")).get("name"));
 }
 @Test void refusesUnrelatedOrMissingDeclarationInsteadOfGuessingFromIngress(){
  for(var candidate:List.of(declaration("other","gateway",false),declaration("chat","another",false)))
   assertEquals("NATIVE_AI_ROUTE_INCOMPLETE",assertThrows(ApiException.class,()->read(n->candidate,n->{fail("must validate declaration first");return null;})).code);
  assertEquals("NATIVE_AI_ROUTE_MISSING",assertThrows(ApiException.class,()->read(n->null,n->{fail("must not fall back to a same-name ingress");return null;})).code);
 }
 @Test void refusesMutationAndReplacementDuringRead(){
  for(boolean changeUid:List.of(false,true)){
   var reads=new AtomicInteger();
   var error=assertThrows(ApiException.class,()->read(n->declaration("chat","gateway",false),n->{
     if(!MAIN.equals(n))return null;
     boolean changed=reads.incrementAndGet()>1;
     return ingress(n,changed&&changeUid?"route-2":"route-1",changed&&!changeUid?"9":"8");}));
   assertEquals("NATIVE_AI_ROUTE_CHANGED",error.code);
  }
 }
 @Test void rejectsNonNamePathComponentsBeforeAnyRead(){
  for(String input:List.of("","foo/../x","foo.internal","?foo", "a".repeat(55)))
   assertThrows(ApiException.class,()->NativeAiRoutePreview.read(input,"g","ns","h",n->{throw new AssertionError();},n->{throw new AssertionError();},JSON));
 }
 @Test void marketKeysWithDotsHaveDistinctLiteralNativePreviewPaths(){
  String segment=MarketNativeAiRoute.previewSegment("Qwen3.6-27B","interface-one");
  String other=MarketNativeAiRoute.previewSegment("Qwen3.8-27B","interface-two");
  assertEquals("_interface-one",segment);
  assertNotEquals(segment,other);
  assertEquals("Qwen3-Embedding-4B",MarketNativeAiRoute.previewSegment("Qwen3-Embedding-4B","interface-one"));
  String path="/_platform_preflight/release-one/"+segment+"/v1/chat/completions";
  assertEquals(path,MarketNativeAiRoute.exactPath(path));
  assertThrows(ApiException.class,()->MarketNativeAiRoute.exactPath("/v1/chat.some"));
 }
 @Test void rollbackAcceptsOnlyAnExactRemovedPreviewAuthRule(){
  String preview="ai-route-market-probe-one.internal";
  var temporary=MarketNativeAiRoute.authRule(List.of(preview),List.of("check"));
  var regular=MarketNativeAiRoute.authRule(List.of("ordinary"),List.of("app"));
  var target=Map.<String,Object>of("spec",Map.of("matchRules",List.of(temporary,regular),"priority",450));
  var live=Map.<String,Object>of("spec",Map.of("matchRules",List.of(regular),"priority",450));
  assertTrue(MarketNativeAiRoute.authAfterPreviewRollback(target,live,"uid",Set.of(preview)));
  assertFalse(MarketNativeAiRoute.authAfterPreviewRollback(target,target,"uid",Set.of(preview)));
  assertFalse(MarketNativeAiRoute.authAfterPreviewRollback(target,live,"uid",Set.of()));
  assertFalse(MarketNativeAiRoute.authAfterPreviewRollback(target,live,"uid",Set.of("ai-route-market-model-one.internal")));
  assertFalse(MarketNativeAiRoute.authAfterPreviewRollback(target,Map.of("spec",Map.of("matchRules",List.of(),"priority",450)),"uid",Set.of(preview)));
 }
 @Test void rerankRollbackRecognizesTheConsoleSideEffectButNotOtherAuthorizationChanges(){
  String route="ai-route-market-model-rerank.internal";
  var own=MarketNativeAiRoute.authRule(List.of(route),List.of("service-check"));
  var other=MarketNativeAiRoute.authRule(List.of("ordinary"),List.of("app"));
  var target=Map.<String,Object>of("spec",Map.of("matchRules",List.of(own,other),"priority",450));
  var live=Map.<String,Object>of("spec",Map.of("matchRules",List.of(other),"priority",450));
  assertTrue(MarketNativeAiRoute.authAfterFormalRerankRollback(target,live,"uid",Set.of(route)));
  assertFalse(MarketNativeAiRoute.authAfterFormalRerankRollback(target,target,"uid",Set.of(route)));
  assertFalse(MarketNativeAiRoute.authAfterFormalRerankRollback(target,live,"uid",Set.of()));
  assertFalse(MarketNativeAiRoute.authAfterFormalRerankRollback(target,live,"uid",Set.of("ai-route-market-model-other.internal")));
  assertFalse(MarketNativeAiRoute.authAfterFormalRerankRollback(target,Map.of("spec",Map.of("matchRules",List.of(),"priority",450)),"uid",Set.of(route)));
  assertFalse(MarketNativeAiRoute.authAfterFormalRerankRollback(target,Map.of("spec",live.get("spec"),"metadata",Map.of("annotations",Map.of("external","changed"))),"uid",Set.of(route)));
 }
 @Test void lostWriteCanOnlyAdoptAnExactNewJobPreview(){
  String p=MarketNativeAiRoute.PATH+"market-probe-one";
  assertTrue(MarketNativeAiRoute.canRecoverCreate(true,false,false,p,null,true,"uid",true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(false,false,false,p,null,true,"uid",true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(true,false,true,p,null,true,"uid",true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(true,false,false,MarketNativeAiRoute.PATH+"market-model-one",null,true,"uid",true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(true,false,false,p,"before",true,"uid",true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(true,false,false,p,null,false,"uid",true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(true,false,false,p,null,true,null,true));
  assertFalse(MarketNativeAiRoute.canRecoverCreate(true,false,false,p,null,true,"uid",false));
  assertTrue(MarketNativeAiRoute.canRecoverCreate(false,true,false,MarketNativeAiRoute.PATH+"market-model-one",null,true,"uid",true));
 }
 @Test void nativeSdkMayOnlyReorderDisjointRulesAndNeverChangeAuthorization(){
  var a=Map.of("ingress",List.of("a"),"config",Map.of("allow",List.of("consumer-a")));
  var b=Map.of("ingress",List.of("b"),"config",Map.of("allow",List.of("consumer-b")));
  var overlap=Map.of("ingress",List.of("a","b"),"config",Map.of("allow",List.of("consumer-b")));
  var service=Map.of("ingress",List.of("b"),"service",List.of("upstream"));
  assertTrue(MarketNativeAiRoute.otherAuthUnchanged(auth(List.of(a,b)),auth(List.of(b,a))));
  assertFalse(MarketNativeAiRoute.otherAuthUnchanged(auth(List.of(a,b)),auth(List.of(a))));
  assertFalse(MarketNativeAiRoute.otherAuthUnchanged(auth(List.of(a,b)),auth(List.of(a,Map.of("ingress",List.of("b"))))));
  assertFalse(MarketNativeAiRoute.otherAuthUnchanged(auth(List.of(a,overlap)),auth(List.of(overlap,a))));
  assertFalse(MarketNativeAiRoute.otherAuthUnchanged(auth(List.of(a,service)),auth(List.of(service,a))));
 }
 private Map<String,Object> auth(List<?> rules){return Map.of("uid","auth-uid","spec",Map.of("matchRules",rules));}
 @Test void nativeModelSelectionUsesTheDeclaredModelAndRejectsLegacyOrMismatchedBindings(){
  String model="qwen3-embedding-4b";
  var predicate=MarketNativeAiRoute.modelPredicate(model);
  assertEquals(Map.of("matchType","EQUAL","matchValue",model),predicate);
  var spec=Map.<String,Object>of("modelPredicates",List.of(predicate));
  var runtime=Map.<String,Object>of(MarketNativeAiRoute.NATIVE_MODEL_MATCH,model);
  assertTrue(MarketNativeAiRoute.selectionMatches(spec,runtime));
  assertFalse(MarketNativeAiRoute.selectionMatches(spec,Map.of()));
  assertFalse(MarketNativeAiRoute.selectionMatches(spec,Map.of(MarketNativeAiRoute.NATIVE_MODEL_MATCH,"other")));
  assertFalse(MarketNativeAiRoute.selectionMatches(spec,Map.of(MarketNativeAiRoute.NATIVE_MODEL_MATCH,model,OperationScope.ANNOTATION,"old")));
  var legacy=Map.<String,Object>of("headerPredicates",List.of(Map.of("key",OperationScope.HEADER,"matchType","EQUAL","matchValue","legacy")));
  assertTrue(MarketNativeAiRoute.selectionMatches(legacy,Map.of(OperationScope.MATCH_HEADER,"legacy")));
  assertFalse(MarketNativeAiRoute.selectionMatches(legacy,runtime));
 }
 @Test void modelRoutingMigrationOnlyAdmitsVerifiedJsonProtocols(){
  for(var protocol:CapturePlans.Protocol.values())
   assertEquals(Set.of(CapturePlans.Protocol.MODEL,CapturePlans.Protocol.OPENAI_EMBEDDINGS).contains(protocol),
       MarketNativeAiRoute.supportsNativeModel(protocol,protocol.path));
  assertFalse(MarketNativeAiRoute.supportsNativeModel(CapturePlans.Protocol.MODEL,"/v1/chat/completions/extra"));
 }
}
