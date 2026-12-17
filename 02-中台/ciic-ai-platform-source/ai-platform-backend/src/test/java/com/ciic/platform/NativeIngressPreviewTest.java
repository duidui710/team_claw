package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeIngressPreviewTest {
 private static final String NAME="native-http.example", NS="higress-test";
 private Map<String,Object> live(String namespace,String uid,String version,String scope){
  var metadata=new LinkedHashMap<String,Object>(Map.of("namespace",namespace,"name",NAME,"uid",uid,"resourceVersion",version));
  metadata.put("annotations",Map.of("higress.io/destination","public-service.dns:8080","higress.io/rewrite-path","/payload",
      "higress.io/exact-match-header-authorization","private-header-value","private-marker","private-annotation-value"));
  return Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",metadata,"spec",Map.of("ingressClassName",scope,"defaultBackend",Map.of("service",Map.of("name","default-service","port",Map.of("name","web"))),"rules",List.of(
      Map.of("host","apps.example.test","http",Map.of("paths",List.of(Map.of("path","/http","pathType","Prefix","backend",Map.of("service",Map.of("name","route-service","port",Map.of("number",8081))))))))));
 }
 private Map<String,Object> view(Map<String,Object> raw){return NativeIngressPreview.view(raw,"isolated-gateway",NS,"higress",NAME);}
 @Test void showsPhysicalIdentityAndOnlyAllowlistedRouteFacts(){
  var result=view(live(NS,"uid-1","12","higress"));
  assertEquals(Map.of("gateway","isolated-gateway","namespace",NS,"kind","Ingress","name",NAME,"uid","uid-1","resourceVersion","12"),result.get("identity"));
  assertEquals(List.of(Map.of("host","apps.example.test","path","/http","pathType","Prefix","kubernetesBackend","route-service:8081")),result.get("paths"));
  assertEquals("public-service.dns:8080",result.get("destination"));
  assertEquals("default-service:web",result.get("defaultKubernetesBackend"));
  assertEquals("/payload",result.get("rewrite"));
  assertEquals(true,result.get("readOnly"));
  assertFalse(CapabilityModels.encode(result).contains("private-"));
  assertFalse(result.containsKey("capabilityId"));
 }
 @Test void rejectsMissingOrUnverifiableObjectsAndWrongGatewayClass(){
  assertEquals("NATIVE_ROUTE_MISSING",assertThrows(ApiException.class,()->view(null)).code);
  for(var bad:List.of(live(NS,"","12","higress"),live(NS,"uid-1","","higress"),live("other-ns","uid-1","12","higress")))
   assertEquals("NATIVE_IDENTITY_UNAVAILABLE",assertThrows(ApiException.class,()->view(bad)).code);
  assertEquals("NATIVE_ROUTE_OUT_OF_SCOPE",assertThrows(ApiException.class,()->view(live(NS,"uid-1","12","other"))).code);
 }
 @Test void permitsOnlyOrdinaryNativeIngressNames(){
  assertDoesNotThrow(()->NativeIngressPreview.requireName(NAME));
  for(String name:List.of("","foo/../bar","path?list=1","path%2fother","foo..bar","ai-route-same.internal","mcp-server-same.internal","platform-probe-test"))
   assertThrows(ApiException.class,()->NativeIngressPreview.requireName(name));
 }
 @Test void nonAdministratorsCannotQueryTheMachineIdentity(){
  var access=mock(ResourceAccess.class);
  var inventory=new GatewayInventory(null,access);
  assertEquals(403,assertThrows(ApiException.class,()->inventory.previewIngress("user",NAME,null,null)).status);
  assertEquals(403,assertThrows(ApiException.class,()->inventory.searchIngress("user","")).status);
  assertEquals(403,assertThrows(ApiException.class,()->inventory.ordinaryIngresses("user")).status);
  verify(access,times(3)).isAdmin("user");
 }
 @Test void discoveryReadsNamesAndPathsWithoutTreatingAnnotationsOrForeignObjectsAsSearchable(){
  var good=new LinkedHashMap<>(live(NS,"uid-1","12","higress"));good.remove("kind");good.remove("apiVersion");
  var internal=new LinkedHashMap<>(good);
  internal.put("metadata",Map.of("namespace",NS,"name","mcp-server-same.internal","uid","uid-2","resourceVersion","13"));
  var malformed=new LinkedHashMap<>(good);malformed.put("kind","ConfigMap");
  var routes=List.of(good,internal,malformed,live("other-ns","uid-4","14","higress"),live(NS,"uid-5","15","other"),live(NS,"","17","higress"));
  for(String term:List.of("", " NATIVE-HTTP ","apps.example","/HTTP")){
   var search=NativeIngressPreview.search(routes,"gw",NS,"higress",term);
   assertEquals(true,search.get("readOnly"));assertEquals(1,search.get("matched"));
   var row=GatewayInventory.map(((List<?>)search.get("items")).getFirst());
   assertEquals(Set.of("identity","paths"),row.keySet());
   assertEquals(NAME,GatewayInventory.map(row.get("identity")).get("name"));
  }
  var hidden=NativeIngressPreview.search(routes,"gw",NS,"higress","private-header");
  assertEquals(0,hidden.get("matched"));
  assertThrows(ApiException.class,()->NativeIngressPreview.search(routes,"gw",NS,"higress","x".repeat(254)));
  assertEquals("DIRECTORY_IDENTITY_CONFLICT",assertThrows(ApiException.class,()->NativeIngressPreview.search(List.of(good,good),"gw",NS,"higress","q")).code);
 }
 @Test void previewRechecksTheExactSelectedVersionAndUid(){
  var route=view(live(NS,"uid-1","12","higress"));
  assertSame(route,NativeIngressPreview.requireSelection(route,null,null));
  assertSame(route,NativeIngressPreview.requireSelection(route,"uid-1","12"));
  assertEquals("NATIVE_ROUTE_SELECTION_CHANGED",assertThrows(ApiException.class,()->NativeIngressPreview.requireSelection(route,"uid-1","11")).code);
  assertEquals("NATIVE_ROUTE_SELECTION_CHANGED",assertThrows(ApiException.class,()->NativeIngressPreview.requireSelection(route,"uid-0","12")).code);
  assertEquals(422,assertThrows(ApiException.class,()->NativeIngressPreview.requireSelection(route,"uid-1",null)).status);
 }

 @Test void machineHttpDirectoryRequiresLiveOwnershipBeforeLinkingOrHidingTypedRows(){
  var resource=new LinkedHashMap<>(live(NS,"uid-1","12","higress"));
  var meta=new LinkedHashMap<>(GatewayInventory.map(resource.get("metadata")));
  meta.put("labels",Map.of("platform.ciic.com/managed-by","market","platform.ciic.com/capability","cap-a"));
  resource.put("metadata",meta);
  var ingresses=NativeIngressPreview.ordinary(List.of(resource),"gw",NS,"higress");
  var http=new CapabilityModels.Interface("iface-a","api","/http",CapturePlans.Protocol.HTTP,null,null,null);
  var model=new CapabilityModels.Interface("iface-a","model","/http",CapturePlans.Protocol.MODEL,null,null,null);
  var linked=new ConsolePublishedRoutes.Published("cap-a","rev-a",http,"HTTP capability","uid-1");
  var replaced=new ConsolePublishedRoutes.Published("cap-a","rev-old",model,"Previous model","uid-old");
  var same=new ConsolePublishedRoutes.Published("cap-a","rev-a",model,"Current model","uid-1");
  var found=GatewayResourceDirectory.nativeHttpRows(ingresses,Map.of(NAME,linked),"market").getFirst();
  assertEquals("VERIFIED",found.get("ownershipState"));
  assertEquals(Map.of("capabilityId","cap-a","interfaceId","iface-a","revisionId","rev-a"),found.get("platformConfiguration"));
  assertEquals("",found.get("configurationVersion"));
  assertEquals("12",GatewayInventory.map(found.get("nativeIdentity")).get("resourceVersion"));
  assertEquals("public-service.dns:8080",found.get("destination"));
  assertEquals(List.of(Map.of("host","apps.example.test","path","/http")),found.get("paths"));
  assertFalse(CapabilityModels.encode(found).contains("private-"));
  var different=GatewayResourceDirectory.nativeHttpRows(ingresses,Map.of(NAME,replaced),"market").getFirst();
  assertEquals("UNVERIFIED",different.get("ownershipState"));
  assertFalse(different.containsKey("platformConfiguration"));
  assertTrue(GatewayResourceDirectory.nativeHttpRows(ingresses,Map.of(NAME,same),"market").isEmpty());
  assertFalse(GatewayResourceDirectory.nativeHttpRows(ingresses,Map.of(NAME,same),"another-market").isEmpty());
 }
 @Test void machineHttpDirectoryShowsActualBackendsWithoutInventingMarketOwnership(){
  var resource=new LinkedHashMap<>(live(NS,"uid-1","12","higress"));
  var meta=new LinkedHashMap<>(GatewayInventory.map(resource.get("metadata")));
  meta.remove("annotations");resource.put("metadata",meta);
  var result=GatewayResourceDirectory.nativeHttpRows(NativeIngressPreview.ordinary(List.of(resource),"gw",NS,"higress"),Map.of(),"market").getFirst();
  assertEquals("UNLINKED",result.get("ownershipState"));
  assertEquals("route-service:8081, default-service:web",result.get("destination"));
  assertFalse(result.containsKey("platformConfiguration"));
 }

}
