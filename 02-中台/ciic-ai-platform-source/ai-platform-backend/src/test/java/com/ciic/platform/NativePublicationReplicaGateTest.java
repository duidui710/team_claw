package com.ciic.platform;

import java.io.IOException;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.NativePublicationReplicaGate.Stage.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativePublicationReplicaGateTest {
 private static final String A="https://gateway-1.invalid:443", B="https://gateway-2.invalid:443", REV="fixture-revision";
 private static final String CHECK="/entry|fixture.svc|80|/health";
 private static final Map<String,Object> UPSTREAM=Map.of("host","fixture.svc","port",80,"scheme","HTTP","auth_mode","GATEWAY_ONLY");
 private final Runnable lease=()->{};
 private NativePublicationReplicaGate gate(String origins,String checks){
  return new NativePublicationReplicaGate(true,"https://gateway-service.invalid","https://cluster.invalid",origins,checks);
 }
 private NativePublicationReplicaGate gate(){return gate(A+","+B,CHECK);}
 private Interface iface(CapturePlans.Protocol protocol,String method,String body,String path){
  return new Interface("id","entry","/entry",protocol,"upstream",path,new Probe(method,body,200,true));
 }
 @SuppressWarnings("unchecked") private HttpResponse<Void> response(int status,String... revisions){
  HttpResponse<Void> result=mock(HttpResponse.class);
  when(result.statusCode()).thenReturn(status);
  when(result.headers()).thenReturn(HttpHeaders.of(revisions.length==0?Map.of():Map.of("X-Platform-Revision",List.of(revisions)),(name,value)->true));
  return result;
 }
 @Test void deploymentMustProvideDistinctTrustedHttpsReplicaEndpointsAndSafeTargets(){
  assertFalse(gate("","").enabled());
  for(var invalid:List.of(A,A+","+A,"https://GATEWAY-1.invalid,"+A,A+",",A+",https://gateway-2.invalid:0",
      A+",https://gateway-2.invalid:65536",A+",http://gateway-2.invalid",A+",https://user@gateway-2.invalid",
      A+",https://gateway-2.invalid/path",A+",https://gateway-service.invalid:443",A+",https://cluster.invalid"))
   assertThrows(IllegalArgumentException.class,()->gate(invalid,CHECK));
  for(var invalid:List.of("",CHECK+",",CHECK+","+CHECK,"/x/..|fixture.svc|80|/health","/entry|fixture.svc|65536|/health"))
   assertThrows(IllegalArgumentException.class,()->gate(A+","+B,invalid));
  assertThrows(IllegalArgumentException.class,()->new NativePublicationReplicaGate(false,A,B,A+","+B,CHECK));
 }
 @Test void userReadOnlyDeclarationAloneCannotAuthorizeReplicaReplay(){
  var permitted=iface(CapturePlans.Protocol.HTTP,"GET","{}","/health");
  assertDoesNotThrow(()->gate().requireSafe(permitted,UPSTREAM,false));
  for(var i:List.of(iface(CapturePlans.Protocol.HTTP,"POST","{}","/health"),
      iface(CapturePlans.Protocol.HTTP,"GET","{\"action\":\"write\"}","/health"),
      iface(CapturePlans.Protocol.HTTP,"GET","{}","/different"),
      iface(CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"GET","{}","/health")))
   assertEquals("REPLICA_PROBE_UNSUPPORTED",assertThrows(ApiException.class,()->gate().requireSafe(i,UPSTREAM,false)).code);
  for(var change:Map.<String,Object>of("host","other.svc","port",81,"auth_mode","FIXED_UPSTREAM_CREDENTIAL","native_service_name","unattested").entrySet()){
   var changed=new HashMap<>(UPSTREAM);changed.put(change.getKey(),change.getValue());
   assertThrows(ApiException.class,()->gate().requireSafe(permitted,changed,false));
  }
  assertThrows(ApiException.class,()->gate().requireSafe(permitted,UPSTREAM,true));
 }
 @Test void formalRequiresEveryReplicaToServeTheRevisionAndDenyAnonymousAndInvalidKeys(){
  var requests=new ArrayList<String>();var unknown=new ArrayList<String>();var renewals=new AtomicInteger();
  gate().verify(FORMAL,"/entry","temporary",REV,200,renewals::incrementAndGet,(origin,path,key)->{
   assertEquals("/entry",path);requests.add(origin);
   if("temporary".equals(key))return response(200,REV);
   if(key!=null)unknown.add(key);
   return response(401);
  });
  assertEquals(List.of(A,A,A,B,B,B),requests);
  assertEquals(2,unknown.size());assertEquals(unknown.getFirst(),unknown.getLast());assertNotEquals("temporary",unknown.getFirst());
  assertEquals(12,renewals.get());
 }
 @Test void oneReplicaDenyingTemporaryKeyBlocksTheFormalCheckEvenWhenTheOtherAccepts(){
  var error=assertThrows(ApiException.class,()->gate().verify(FORMAL,"/entry","temporary",REV,200,lease,
     (origin,path,key)->!"temporary".equals(key)||origin.equals(B)?response(403):response(200,REV)));
  assertEquals("PROBE_HTTP_403",error.code);
 }
 @Test void staleOrAmbiguousRevisionAndInvalidKeyAcceptanceBlockCompletion(){
  for(var bad:List.of(response(200,"old"),response(200,REV,"old"),response(200)))
   assertEquals("ROUTE_NOT_EFFECTIVE",assertThrows(ApiException.class,()->gate().verify(PREVIEW,"/entry","temporary",REV,200,lease,
       (origin,path,key)->origin.equals(B)?bad:response(200,REV))).code);
  assertEquals("AUTH_NOT_EFFECTIVE",assertThrows(ApiException.class,()->gate().verify(FORMAL,"/entry","temporary",REV,200,lease,
      (origin,path,key)->"temporary".equals(key)?response(200,REV):key!=null&&origin.equals(B)?response(200,REV):response(403))).code);
 }
 @Test void retirementNeverTreatsMissingRouteOrAcceptingTemporaryKeyAsSuccess(){
  for(int status:List.of(200,404,503))
   assertEquals("PROBE_KEY_STILL_ACTIVE",assertThrows(ApiException.class,()->gate().verify(RETIRE,"/entry","temporary",REV,200,lease,
       (origin,path,key)->origin.equals(B)&&"temporary".equals(key)?response(status):response(403))).code);
  assertDoesNotThrow(()->gate().verify(RETIRE,"/entry","temporary",REV,200,lease,(origin,path,key)->response(403)));
 }
 @Test void leaseLossAndNetworkFailureDoNotAllowSuccess(){
  var revoked=new ApiException(409,"LEASE_LOST","lease lost");var count=new AtomicInteger();
  assertSame(revoked,assertThrows(ApiException.class,()->gate().verify(PREVIEW,"/entry","temporary",REV,200,()->{
   if(count.incrementAndGet()==2)throw revoked;
  },(origin,path,key)->response(200,REV))));
  assertEquals("PROBE_UNAVAILABLE",assertThrows(ApiException.class,()->gate().verify(PREVIEW,"/entry","temporary",REV,200,lease,
      (origin,path,key)->{if(B.equals(origin))throw new IOException("timeout or TLS failure");return response(200,REV);})).code);
 }
}
