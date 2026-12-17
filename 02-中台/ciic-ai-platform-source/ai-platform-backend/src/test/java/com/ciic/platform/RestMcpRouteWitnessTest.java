package com.ciic.platform;

import java.io.IOException;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RestMcpRouteWitnessTest {
 private static final String A="https://gateway-1.invalid:443", B="https://gateway-2.invalid:443";
 private static final String SERVICE="https://gateway.invalid", API="https://cluster.invalid";
 private static final String MARKER="1234567890abcdef".repeat(2), PATH="/mcp/entry";
 private static final Runnable LEASE=()->{};
 private RestMcpRouteWitness witness(){return new RestMcpRouteWitness(true,SERVICE,API,A+","+B);}
 @SuppressWarnings("unchecked") private HttpResponse<Void> response(int status,String... values){
  HttpResponse<Void> result=mock(HttpResponse.class);
  when(result.statusCode()).thenReturn(status);
  when(result.headers()).thenReturn(HttpHeaders.of(values.length==0?Map.of():Map.of("x-platform-route-stage",List.of(values)),(k,v)->true));
  return result;
 }
 @Test void confirmsAnonymousRejectionAndTheExactStageOnEachReplica(){
  var origins=new ArrayList<String>();var renewals=new AtomicInteger();
  witness().verify(PATH,MARKER,renewals::incrementAndGet,(origin,path)->{
   origins.add(origin);assertEquals(PATH,path);
   return response(A.equals(origin)?401:403,MARKER);
  });
  assertEquals(List.of(A,B),origins);
  assertEquals(4,renewals.get());
 }
 @Test void oneLaggingReplicaOrAmbiguousHeaderBlocksTheStage(){
  for(var invalid:List.of(response(401),response(403,"f".repeat(32)),response(401,MARKER,MARKER),response(401,MARKER+", "+MARKER))){
   var origins=new ArrayList<String>();
   var error=assertThrows(ApiException.class,()->witness().verify(PATH,MARKER,LEASE,(origin,path)->{
    origins.add(origin);return A.equals(origin)?response(401,MARKER):invalid;
   }));
   assertEquals("REST_MCP_ROUTE_STAGE_PENDING",error.code);
   assertEquals(List.of(A,B),origins);
  }
 }
 @Test void routeMarkerIsInsufficientWithoutAnonymousDenial(){
  for(int status:new int[]{200,301,404,429,500}){
   var error=assertThrows(ApiException.class,()->witness().verify(PATH,MARKER,LEASE,(origin,path)->response(status,MARKER)));
   assertEquals("REST_MCP_AUTH_NOT_CONFIRMED",error.code);
  }
 }
 @Test void unavailableAndInterruptedReplicasStopTheTransition(){
  var unavailable=assertThrows(ApiException.class,()->witness().verify(PATH,MARKER,LEASE,(origin,path)->{
   if(A.equals(origin))return response(401,MARKER);
   throw new IOException("no response");
  }));
  assertEquals("REST_MCP_ROUTE_STAGE_PENDING",unavailable.code);
  try{
   var interrupted=assertThrows(ApiException.class,()->witness().verify(PATH,MARKER,LEASE,(origin,path)->{throw new InterruptedException();}));
   assertEquals("REST_MCP_ROUTE_STAGE_PENDING",interrupted.code);
   assertTrue(Thread.currentThread().isInterrupted());
  }finally{Thread.interrupted();}
 }
 @Test void lostLeaseCannotBeMistakenForAConfirmedStage(){
  var calls=new AtomicInteger();var renewals=new AtomicInteger();
  var lost=new ApiException(409,"LEASE_LOST","fixture lease lost");
  assertSame(lost,assertThrows(ApiException.class,()->witness().verify(PATH,MARKER,()->{
   if(renewals.incrementAndGet()==2)throw lost;
  },(origin,path)->{calls.incrementAndGet();return response(403,MARKER);})));
  assertEquals(1,calls.get());
 }

 private static final String FORMATTER="platform-rest-"+"a".repeat(24);
 private static String attemptId(String body){
  return tools.jackson.databind.json.JsonMapper.shared().readTree(body).path("id").asText();
 }
 private static NativeGatewayConnection.ProbeContent formatterResponse(int status,String id,String name){
  return new NativeGatewayConnection.ProbeContent(status,
   """
     {"jsonrpc":"2.0","id":"%s","result":{"serverInfo":{"name":"%s"}}}
     """.formatted(id,name));
 }
 @Test void formatterStageRequiresTheExactRevisionAndAFreshAttemptOnEachReplica(){
  var visited=new ArrayList<String>();var attempts=new HashSet<String>();var renewals=new AtomicInteger();
  witness().verifyFormatter(PATH,FORMATTER,renewals::incrementAndGet,(origin,path,body)->{
   visited.add(origin);assertEquals(PATH,path);String id=attemptId(body);
   assertNotEquals(RestMcpInitialization.TEMPLATE_ID,id);assertTrue(attempts.add(id));
   return formatterResponse(200,id,FORMATTER);
  });
  assertEquals(List.of(A,B),visited);assertEquals(4,renewals.get());
 }
 @Test void formatterStageRejectsStaleRevisionReplayedReplyAndDenialOnSecondReplica(){
  for(int failure=0;failure<3;failure++){
   int variant=failure;var attempts=new ArrayList<String>();
   var error=assertThrows(ApiException.class,()->witness().verifyFormatter(PATH,FORMATTER,LEASE,(origin,path,body)->{
    String id=attemptId(body);attempts.add(id);
    if(A.equals(origin))return formatterResponse(200,id,FORMATTER);
    return switch(variant){
     case 0->formatterResponse(200,id,"platform-rest-"+"b".repeat(24));
     case 1->formatterResponse(200,attempts.getFirst(),FORMATTER);
     default->formatterResponse(403,id,FORMATTER);
    };
   }));
   assertEquals("REST_MCP_FORMATTER_STAGE_PENDING",error.code);assertEquals(2,attempts.size());
  }
 }
 @Test void formatterStageNeverUsesAnUnconfiguredOrUnsafeDestination(){
  var unconfigured=new RestMcpRouteWitness(true,SERVICE,API,"");
  RestMcpRouteWitness.FormatterProbe probe=(origin,path,body)->fail("must not send the temporary key");
  assertEquals("REST_MCP_REPLICA_WITNESS_UNCONFIGURED",assertThrows(ApiException.class,
   ()->unconfigured.verifyFormatter(PATH,FORMATTER,LEASE,probe)).code);
  for(String path:List.of("//other.invalid/mcp","/mcp/../other","/mcp?query"))
   assertEquals("REST_MCP_ROUTE_WITNESS_INVALID",assertThrows(ApiException.class,
    ()->witness().verifyFormatter(path,FORMATTER,LEASE,probe)).code);
 }
 @Test void formatterStageStopsAfterLeaseLossOrUnavailableReplica(){
  var calls=new AtomicInteger();var renewals=new AtomicInteger();
  var lost=new ApiException(409,"LEASE_LOST","fixture lease lost");
  assertSame(lost,assertThrows(ApiException.class,()->witness().verifyFormatter(PATH,FORMATTER,()->{
   if(renewals.incrementAndGet()==2)throw lost;
  },(origin,path,body)->{
   calls.incrementAndGet();return formatterResponse(200,attemptId(body),FORMATTER);
  })));
  assertEquals(1,calls.get());
  assertEquals("REST_MCP_FORMATTER_STAGE_PENDING",assertThrows(ApiException.class,
   ()->witness().verifyFormatter(PATH,FORMATTER,LEASE,(origin,path,body)->{throw new IOException("unavailable");})).code);
 }
 @SuppressWarnings("unchecked") private HttpResponse<Void> retirementResponse(int status,Map<String,List<String>> headers){
  HttpResponse<Void> result=mock(HttpResponse.class);
  when(result.statusCode()).thenReturn(status);
  when(result.headers()).thenReturn(HttpHeaders.of(headers,(k,v)->true));
  return result;
 }
 private static final Map<String,List<String>> NO_ROUTE=Map.of("Server",List.of("istio-envoy"),"Content-Length",List.of("0"));
 @Test void retirementCannotUseAnEmptyResponseFromOutsideTheOriginalRouteMatch(){
  for(String condition:List.of("domains","headers","urlParams","methods")){
   assertEquals("REST_MCP_RETIREMENT_SCOPE_UNVERIFIED",assertThrows(ApiException.class,
    ()->RestMcpRouteWitness.requireRetirementScope(Map.of(condition,List.of("GET")))).code);
  }
  for(var extra:List.<Map<String,Object>>of(Map.of("path",Map.of("matchType","REGULAR")),
      Map.of("customConfigs",Map.of("higress.io/exact-match-header-x-tenant","value")))){
   assertEquals("REST_MCP_RETIREMENT_SCOPE_UNVERIFIED",assertThrows(ApiException.class,
    ()->RestMcpRouteWitness.requireRetirementScope(extra)).code);
  }
  assertDoesNotThrow(()->RestMcpRouteWitness.requireRetirementScope(Map.of("domains",List.of(),"methods",List.of("POST"))));
  assertDoesNotThrow(()->RestMcpRouteWitness.requireRetirementScope(Map.of()));
 }
 @Test void retirementWaitsForBothExactReplicaPathsAndChecksTheLease(){
  var origins=new ArrayList<String>();var renewals=new AtomicInteger();
  witness().verifyRetired(PATH,renewals::incrementAndGet,(origin,path)->{
   origins.add(origin);assertEquals(PATH,path);
   return retirementResponse(404,NO_ROUTE);
  });
  assertEquals(List.of(A,B),origins);
  assertEquals(4,renewals.get());
 }
 @Test void retirementDoesNotMistakeAuthDenialOrAnUpstream404ForNoRoute(){
  var cases=new ArrayList<HttpResponse<Void>>();
  for(int status:new int[]{200,401,403,503})cases.add(retirementResponse(status,NO_ROUTE));
  cases.add(retirementResponse(404,Map.of()));
  for(String name:List.of("X-Platform-Revision","X-Envoy-Upstream-Service-Time",RestMcpRouteWitness.HEADER)){
   var headers=new HashMap<>(NO_ROUTE);
   headers.put(name,List.of("fixture"));
   cases.add(retirementResponse(404,headers));
  }
  for(var lagging:cases){
   var origins=new ArrayList<String>();
   var error=assertThrows(ApiException.class,()->witness().verifyRetired(PATH,LEASE,(origin,path)->{
    origins.add(origin);return A.equals(origin)?retirementResponse(404,NO_ROUTE):lagging;
   }));
   assertEquals("REST_MCP_RETIREMENT_PENDING",error.code);
   assertEquals(List.of(A,B),origins);
  }
 }
 @Test void retirementCannotSucceedOnUnsupportedReplicaConfigOrTransportError(){
  var off=new RestMcpRouteWitness(true,SERVICE,API,"");
  assertEquals("REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED",assertThrows(ApiException.class,
   ()->off.verifyRetired(PATH,LEASE,(origin,path)->fail("must not probe"))).code);
  assertEquals("REST_MCP_RETIREMENT_PENDING",assertThrows(ApiException.class,
   ()->witness().verifyRetired(PATH,LEASE,(origin,path)->{throw new IOException();})).code);
 }
 @Test void refusesUnconfiguredUntrustedOrRepeatedOriginsAndMalformedInputs(){
  var off=new RestMcpRouteWitness(true,SERVICE,API,"");
  assertFalse(off.enabled());
  RestMcpRouteWitness.AnonymousProbe noProbe=(o,p)->fail("invalid witness must not send a request");
  assertEquals("REST_MCP_REPLICA_WITNESS_UNCONFIGURED",assertThrows(ApiException.class,()->off.verify(PATH,MARKER,LEASE,noProbe)).code);
  assertThrows(IllegalArgumentException.class,()->new RestMcpRouteWitness(false,SERVICE,API,A+","+B));
  for(var invalid:List.of(A,A+","+A,A+",https://GATEWAY-1.invalid",A+","+SERVICE,A+","+API,
    A+","+B+"/mcp",A+","+B+"?k=v",A+",http://gateway-2.invalid",A+",https://user@gateway-2.invalid"))
   assertThrows(IllegalArgumentException.class,()->new RestMcpRouteWitness(true,SERVICE,API,invalid));
  assertEquals("REST_MCP_ROUTE_WITNESS_INVALID",assertThrows(ApiException.class,()->witness().verify(PATH,"invalid",LEASE,noProbe)).code);
  assertEquals("REST_MCP_ROUTE_WITNESS_INVALID",assertThrows(ApiException.class,()->witness().verify("//wrong.invalid/x",MARKER,LEASE,noProbe)).code);
 }
}
