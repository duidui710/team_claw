package com.ciic.platform;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpReadinessTest {
 private static final String PREFIX="/mcp-servers/fixture", REVISION="revision-1", KEY="synthetic-fixture-key";
 private static final String RETIRED="synthetic-retired-key";
 private static final JsonMapper JSON=JsonMapper.builder().build();

 @Test void validServerNegotiatesAndListsToolsOnOneStream() throws Exception {
  try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,false)){
   assertEquals(200,fixture.probe());
   assertEquals(List.of("initialize","notifications/initialized","tools/list"),List.copyOf(fixture.messages));
   assertEquals(0,fixture.other.get());
  }
 }
 @Test void checksAnonymousAndUnknownKeyAreDeniedOnBothEndpointsOfAnActiveSession() throws Exception {
  try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,false)){
   fixture.protectedProbe();
   assertEquals(2,fixture.deniedGet.get());
   assertEquals(2,fixture.deniedPost.get());
   assertEquals(List.of("initialize","notifications/initialized","tools/list"),List.copyOf(fixture.messages));
   assertEquals(0,fixture.other.get());
  }
 }
 @Test void specificallyRetiredKeyMustBeDeniedOnTheActiveMessageEndpoint() throws Exception {
  try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,false)){
   fixture.retiredProbe();
   assertEquals(3,fixture.deniedGet.get());assertEquals(3,fixture.deniedPost.get());
   assertEquals(1,fixture.retiredPost.get());
   assertEquals(List.of("initialize","notifications/initialized","tools/list"),List.copyOf(fixture.messages));
  }
  try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,false,401)){
   fixture.acceptRetiredPost=true;
   assertThrows(IOException.class,fixture::retiredProbe);
   assertEquals(1,fixture.retiredPost.get());
   assertEquals(List.of("initialize","notifications/initialized"),List.copyOf(fixture.messages));
  }
 }
 @Test void anUnprotectedOrAbsentPostEndpointCannotPassAsDenial() throws Exception {
  for(int unexpected : List.of(202,404)){
   try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,false,unexpected)){
    assertThrows(IOException.class,fixture::protectedProbe);
    assertEquals(2,fixture.deniedGet.get());
    assertEquals(1,fixture.deniedPost.get());
    assertEquals(List.of("initialize","notifications/initialized"),List.copyOf(fixture.messages));
   }
  }
 }
 @Test void absentEntryRequiresTwoUnstamped404ResponsesAndDoesNotSendMessages() throws Exception {
  var seen=new ArrayList<String>();var status=new AtomicInteger(404);var stamped=new AtomicInteger(0);
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext(PREFIX+"/sse",exchange->{
   try(exchange){
    synchronized(seen){seen.add(exchange.getRequestMethod()+" "+exchange.getRequestHeaders().getFirst("Authorization"));}
    if(stamped.get()!=0)exchange.getResponseHeaders().add("X-Platform-Revision",REVISION);
    exchange.sendResponseHeaders(status.get(),-1);
   }
  });
  server.start();
  try{
   var origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
   var probe=new LegacyMcpReadiness(java.net.http.HttpClient.newHttpClient(),Duration.ofSeconds(2));
   probe.verifyEntryAbsent(origin,PREFIX,"/sse",KEY);
   synchronized(seen){assertEquals(List.of("GET null","GET Bearer "+KEY),seen);}
   stamped.set(1);
   assertThrows(IOException.class,()->probe.verifyEntryAbsent(origin,PREFIX,"/sse",KEY));
   stamped.set(0);
   for(int code:List.of(200,401,403,503)){
    status.set(code);assertThrows(IOException.class,()->probe.verifyEntryAbsent(origin,PREFIX,"/sse",KEY));
   }
  }finally{server.stop(0);}
 }

 @Test void noCredentialLeavesTheSelectedNativeRoute() throws Exception {
  for(String endpoint:List.of("http://example.invalid"+PREFIX+"/messages", "//example.invalid"+PREFIX+"/messages",
    "/mcp-servers/fixture-other/messages", PREFIX+"/../messages", PREFIX+"/%2e%2e/messages",
    PREFIX+"/messages#part", PREFIX+"//messages", PREFIX+"/sse")){
   try(var fixture=new Fixture(endpoint,REVISION,REVISION,false)){
    assertThrows(IOException.class,fixture::probe);
    assertTrue(fixture.messages.isEmpty());
    assertEquals(0,fixture.other.get());
   }
  }
 }
 @Test void exactOriginAndScopeAcceptAbsoluteEndpointWithBoundQuery() {
  var origin=URI.create("https://gateway.internal:8443");
  assertEquals(origin.resolve(PREFIX+"/messages?session=a%2Fb"),LegacyMcpRoute.messageTarget(origin,PREFIX,PREFIX+"/sse",
    origin+PREFIX+"/messages?session=a%2Fb"));
  for(String value:List.of("https://gateway.internal:443"+PREFIX+"/messages",
     "https://user@gateway.internal:8443"+PREFIX+"/messages",PREFIX+"/messages?x=%0a",PREFIX+"/messages?next=%5c"))
   assertThrows(IllegalArgumentException.class,()->LegacyMcpRoute.messageTarget(origin,PREFIX,PREFIX+"/sse",value));
 }
 @Test void rejectsMixedReleaseAndUncorrelatedListResults() throws Exception {
  try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,"older-revision",false)){
   assertThrows(IOException.class,fixture::probe);
   assertEquals(List.of("initialize"),List.copyOf(fixture.messages));
  }
  try(var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,true)){
   assertThrows(IOException.class,fixture::probe);
   assertEquals(3,fixture.messages.size());
  }
 }
 @Test void completeMissingEndpointIsBoundedAndReadinessNeverSendsPost() throws Exception {
  try(var fixture=new Fixture(null,REVISION,REVISION,false)){
   long start=System.nanoTime();
   assertThrows(IOException.class,()->fixture.probe(Duration.ofMillis(500)));
   assertTrue(Duration.ofNanos(System.nanoTime()-start).compareTo(Duration.ofSeconds(3))<0);
   assertTrue(fixture.messages.isEmpty());
  }
 }

 @Test void firstReleaseWithdrawsTemporaryKeyFromBothEndpointsOfTheOriginalStream() throws Exception {
  try(var fixture=retirementFixture(401);var witness=fixture.witness(Duration.ofSeconds(3))){
   fixture.keyRetired=true;
   witness.verify();
   assertEquals(3,fixture.deniedGet.get());
   assertEquals(3,fixture.deniedPost.get());
   assertEquals(1,fixture.retiredPost.get());
   assertEquals(0,fixture.deniedWithoutStream.get());
   assertEquals(List.of("initialize","notifications/initialized","tools/list"),List.copyOf(fixture.messages));
   assertEquals(0,fixture.other.get());
  }
 }
 @Test void firstReleaseCannotCountAcceptedOrMissingMessageEndpointAsWithdrawal() throws Exception {
  for(int status:List.of(202,404)){
   try(var fixture=retirementFixture(status);var witness=fixture.witness(Duration.ofSeconds(3))){
    fixture.keyRetired=true;
    var invalid=assertThrows(IOException.class,witness::verify);
    assertEquals(status==202,invalid instanceof LegacyMcpReadiness.WithdrawalPending);
    assertEquals(1,fixture.deniedGet.get());
    assertEquals(1,fixture.retiredPost.get());
    assertEquals(0,fixture.deniedWithoutStream.get());
   }
  }
 }
 @Test void firstReleaseFailsIfOriginalStreamClosesEvenWhenTheAuthenticationLayerStillResponds() throws Exception {
  try(var fixture=retirementFixture(401);var witness=fixture.witness(Duration.ofSeconds(3))){
   fixture.keyRetired=true;
   fixture.finishStream.countDown();
   assertTrue(fixture.streamFinished.await(2,TimeUnit.SECONDS));
   // Allow the client to observe the asynchronous EOF, but never depend on a fixed sleep for it.
   long deadline=System.nanoTime()+Duration.ofSeconds(2).toNanos();
   while(true){
    try {witness.verify();}
    catch(IOException expected){break;}
    assertTrue(System.nanoTime()<deadline,"Retirement witness accepted a closed stream");
   }
   witness.close();
   assertThrows(IOException.class,witness::verify);
  }
 }
 @Test void firstReleaseTimesOutIfWithdrawalCannotBeVerified() throws Exception {
  try(var fixture=retirementFixture(401);var witness=fixture.witness(Duration.ofSeconds(1))){
   fixture.pauseDeniedPost=true;
   fixture.keyRetired=true;
   long before=System.nanoTime();
   assertThrows(java.net.http.HttpTimeoutException.class,witness::verify);
   assertTrue(System.nanoTime()-before<Duration.ofSeconds(4).toNanos());
   assertEquals(1,fixture.retiredPost.get());
  }
 }
 private static Fixture retirementFixture(int denialStatus) throws IOException {
  var fixture=new Fixture(PREFIX+"/messages?session=fixture-A",REVISION,REVISION,false,denialStatus);
  fixture.holdOpen=true;
  return fixture;
 }

 private static final class Fixture implements AutoCloseable {
  final HttpServer server;
  final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
  final BlockingQueue<String> events=new LinkedBlockingQueue<>(),messages=new LinkedBlockingQueue<>();
  final AtomicInteger other=new AtomicInteger(),deniedGet=new AtomicInteger(),deniedPost=new AtomicInteger(),retiredPost=new AtomicInteger();
  final AtomicInteger deniedWithoutStream=new AtomicInteger();
  final CountDownLatch finishStream=new CountDownLatch(1),streamFinished=new CountDownLatch(1);
  volatile boolean acceptRetiredPost,keyRetired,holdOpen,pauseDeniedPost,sessionActive;
  final URI origin;
  Fixture(String endpoint,String getRevision,String postRevision,boolean wrongId) throws IOException {
   this(endpoint,getRevision,postRevision,wrongId,401);
  }
  Fixture(String endpoint,String getRevision,String postRevision,boolean wrongId,int insecurePostStatus) throws IOException {
   server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
   server.setExecutor(executor);
   server.createContext(PREFIX+"/sse",ex->{
    boolean ownsStream=false;
    try(ex){
     if(!authorized(ex)||!"GET".equals(ex.getRequestMethod())){deniedGet.incrementAndGet();ex.sendResponseHeaders(401,-1);return;}
     ownsStream=true;sessionActive=true;
     ex.getResponseHeaders().add("Content-Type","text/event-stream; charset=utf-8");
     ex.getResponseHeaders().add("X-Platform-Revision",getRevision);
     ex.sendResponseHeaders(200,0);
     var out=ex.getResponseBody();
     if(endpoint!=null)event(out,"endpoint",endpoint);
     for(int i=0;i<2;i++){
      String data=events.poll(5,TimeUnit.SECONDS);
      if(data==null)return;
      event(out,"message",data);
     }
     if(holdOpen)finishStream.await(10,TimeUnit.SECONDS);
    }catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
    finally {if(ownsStream){sessionActive=false;streamFinished.countDown();}}
   });
   server.createContext(PREFIX+"/messages",ex->{
    try(ex){
     if(!authorized(ex)||!"POST".equals(ex.getRequestMethod())||!"session=fixture-A".equals(ex.getRequestURI().getRawQuery())){
      String header=ex.getRequestHeaders().getFirst("Authorization");
      boolean retired=("Bearer "+RETIRED).equals(header)||keyRetired&&("Bearer "+KEY).equals(header);
      if(retired)retiredPost.incrementAndGet();
      if(!sessionActive)deniedWithoutStream.incrementAndGet();
      deniedPost.incrementAndGet();
      if(pauseDeniedPost)finishStream.await(10,TimeUnit.SECONDS);
      ex.sendResponseHeaders(retired&&acceptRetiredPost?202:insecurePostStatus,-1);return;
     }
     var call=JSON.readTree(ex.getRequestBody());
     String method=call.path("method").asText();messages.add(method);
     ex.getResponseHeaders().add("X-Platform-Revision",postRevision);
     ex.sendResponseHeaders(202,-1);
     switch(method){
      case "initialize" -> events.add(JSON.writeValueAsString(Map.of("jsonrpc","2.0","id",call.get("id"),"result",
        Map.of("protocolVersion","2024-11-05","serverInfo",Map.of("name","local-fixture","version","1"),"capabilities",Map.of("tools",Map.of())))));
      case "tools/list" -> events.add(JSON.writeValueAsString(Map.of("jsonrpc","2.0","id",wrongId?"another-call":call.get("id"),
        "result",Map.of("tools",List.of(Map.of("name","test"))))));
      default -> { }
     }
    }catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
   });
   server.createContext("/",ex->{try(ex){other.incrementAndGet();ex.sendResponseHeaders(404,-1);}});
   server.start();
  }
  boolean authorized(HttpExchange ex){return !keyRetired&&("Bearer "+KEY).equals(ex.getRequestHeaders().getFirst("Authorization"));}
  static void event(OutputStream out,String event,String data) throws IOException {
   out.write((": keepalive\r\nevent: "+event+"\r\ndata: "+data+"\r\n\r\n").getBytes(StandardCharsets.UTF_8));out.flush();
  }
  int probe() throws Exception{return probe(Duration.ofSeconds(3));}
  int probe(Duration timeout) throws Exception{return new LegacyMcpReadiness(NativeGatewayConnection.client(null),timeout)
   .check(origin,PREFIX,"/sse",KEY,REVISION);}
  void protectedProbe() throws Exception{new LegacyMcpReadiness(NativeGatewayConnection.client(null),Duration.ofSeconds(3))
   .verifyProtected(origin,PREFIX,"/sse",KEY,REVISION);}
  void retiredProbe() throws Exception{new LegacyMcpReadiness(NativeGatewayConnection.client(null),Duration.ofSeconds(3))
   .verifyRetired(origin,PREFIX,"/sse",KEY,REVISION,RETIRED);}
  LegacyMcpReadiness.RetirementWitness witness(Duration deadline) throws Exception {
   return new LegacyMcpReadiness(NativeGatewayConnection.client(null),deadline)
    .prepareRetirement(origin,PREFIX,"/sse",KEY,REVISION);
  }
  @Override public void close(){finishStream.countDown();server.stop(0);executor.shutdownNow();}
 }
}
