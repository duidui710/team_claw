package com.ciic.platform;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeIngressDomainBindingsTest {
 private static final String NS="higress-test", NAME="native-orders", HOST="orders.example", WILD="*.api.example", CERT="native-cert";
 private Map<String,Object> ingress(String uid,String version,List<String> hosts,List<?> tls,Map<String,String> annotations){
  return Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",Map.of("name",NAME,"namespace",NS,"uid",uid,"resourceVersion",version,"annotations",annotations),
      "spec",Map.of("ingressClassName","higress","rules",hosts.stream().map(h->Map.of("host",h,"http",Map.of("paths",List.of(Map.of("path","/orders","pathType","Exact"))))).toList(),"tls",tls));
 }
 private Map<String,Object> config(String name,String host,String ns,String mode,String cert,String uid,String version){
  return Map.of("apiVersion","v1","kind","ConfigMap","metadata",Map.of("name",name,"namespace",ns,"uid",uid,"resourceVersion",version,
      "labels",Map.of("higress.io/config-map-type","domain","private-marker","must-not-leak")),"data",Map.of("domain",host,"enableHttps",mode,"cert",cert));
 }
 private Map<String,Object> read(NativeIngressDomainBindings.Read route,NativeIngressDomainBindings.Read configs)throws Exception{
  return NativeIngressDomainBindings.read(NAME,"route-uid","10","isolated",NS,"higress",route,configs);
 }
 private Map<String,Object> http(){return ingress("route-uid","10",List.of(HOST),List.of(),Map.of());}
 @Test void readsExactAndWildcardByNameAndComparesHttpsAndForceRedirect()throws Exception{
  for(String mode:List.of("on","force")){
   var route=ingress("route-uid","10",List.of(HOST,WILD),List.of(Map.of("hosts",List.of(HOST),"secretName",CERT),Map.of("hosts",List.of(WILD),"secretName",CERT)),
       mode.equals("force")?Map.of("higress.io/ssl-redirect","true"):Map.of());
   var order=new ArrayList<String>();
   var result=read(n->{order.add(n);return route;},n->{order.add(n);return config(n,n.equals("domain-"+HOST)?HOST:WILD,NS,mode,CERT,"uid-"+n,"8");});
   assertEquals(List.of(NAME,"domain-"+HOST,"domain-wildcard.api.example","domain-wildcard.api.example","domain-"+HOST,NAME),order);
   assertEquals(true,result.get("readOnly"));
   assertEquals(List.of(Map.of("host",HOST,"name","domain-"+HOST,"enableHttps",mode,"certificateReference",CERT,"uid","uid-domain-"+HOST,"resourceVersion","8"),
       Map.of("host",WILD,"name","domain-wildcard.api.example","enableHttps",mode,"certificateReference",CERT,"uid","uid-domain-wildcard.api.example","resourceVersion","8")),result.get("domains"));
   assertFalse(CapabilityModels.encode(result).contains("must-not-leak"));
  }
 }
 @Test void anExplicitOffDeclarationIsNecessaryEvenWhenTlsIsAbsent()throws Exception{
  assertEquals("NATIVE_HTTP_DOMAIN_UNVERIFIED",assertThrows(ApiException.class,()->read(n->http(),n->null)).code);
  var result=read(n->http(),n->config(n,HOST,NS,"off","","domain-uid","11"));
  assertEquals("off",GatewayInventory.map(((List<?>)result.get("domains")).getFirst()).get("enableHttps"));
  assertEquals("NATIVE_HTTP_DOMAIN_UNVERIFIED",assertThrows(ApiException.class,()->read(n->http(),n->config(n,HOST,NS,"unknown","","domain-uid","11"))).code);
 }
 @Test void rejectsOtherDomainNamespaceAndCatchAllInsteadOfInferringDefaults(){
  for(var c:List.of(config("domain-"+HOST,"another.example",NS,"off","","d","11"),config("domain-"+HOST,HOST,"other-ns","off","","d","11")))
   assertEquals("NATIVE_HTTP_DOMAIN_UNVERIFIED",assertThrows(ApiException.class,()->read(n->http(),n->c)).code);
  assertEquals("NATIVE_HTTP_DOMAIN_UNVERIFIED",assertThrows(ApiException.class,()->read(n->ingress("route-uid","10",List.of(""),List.of(),Map.of()),n->{throw new AssertionError("no domain guess");})).code);
 }
 @Test void rejectsWrongOrDuplicateCertificateReferencesAndRedirectDrift(){
  var drift=List.of(http(),ingress("route-uid","10",List.of(HOST),List.of(Map.of("hosts",List.of(HOST),"secretName","wrong")),Map.of()),
      ingress("route-uid","10",List.of(HOST),List.of(Map.of("hosts",List.of(HOST,HOST),"secretName",CERT)),Map.of()),
      ingress("route-uid","10",List.of(HOST),List.of(Map.of("hosts",List.of(HOST),"secretName",CERT)),Map.of("higress.io/ssl-redirect","true")));
  for(var r:drift)assertEquals("NATIVE_HTTP_TLS_MISMATCH",assertThrows(ApiException.class,()->read(n->r,n->config(n,HOST,NS,"on",CERT,"d","11"))).code);
 }
 @Test void rejectsAChangedDomainAndSameNameRouteReplacement(){
  var domainReads=new AtomicInteger();
  assertEquals("NATIVE_HTTP_DOMAIN_CHANGED",assertThrows(ApiException.class,()->read(n->http(),n->config(n,HOST,NS,"off","","d",String.valueOf(domainReads.incrementAndGet())))).code);
  var routeReads=new AtomicInteger();
  assertEquals("NATIVE_ROUTE_SELECTION_CHANGED",assertThrows(ApiException.class,()->read(n->routeReads.incrementAndGet()==1?http():ingress("new-uid","10",List.of(HOST),List.of(),Map.of()),
      n->config(n,HOST,NS,"off","","d","11"))).code);
 }
 @Test void ordinaryUsersCannotReachGatewayAndDeniedDependencyDoesNotBecomeOff()throws Exception{
  var access=mock(ResourceAccess.class);var connection=mock(NativeGatewayConnection.class);
  assertEquals(403,assertThrows(ApiException.class,()->new GatewayInventory(connection,access).ingressDomainBindings("ordinary",NAME,"route-uid","10")).status);
  verifyNoInteractions(connection);
  assertEquals(503,assertThrows(ApiException.class,()->read(n->http(),n->{throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","denied");})).status);
 }
}
