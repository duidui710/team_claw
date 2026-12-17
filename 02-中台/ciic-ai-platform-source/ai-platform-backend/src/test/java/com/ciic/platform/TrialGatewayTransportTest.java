package com.ciic.platform;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP/SSE socket fixture; deliberately not native Higress acceptance. */
class TrialGatewayTransportTest {
    HttpServer server;ExecutorService handlers;HttpClient client;URI origin;
    final String path="/_platform_trial/interface-fixture";
    final AtomicInteger calls=new AtomicInteger();
    @BeforeEach void setup()throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);handlers=Executors.newCachedThreadPool();server.setExecutor(handlers);
        origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());client=NativeGatewayConnection.client(null);
    }
    @AfterEach void cleanup(){server.stop(0);handlers.shutdownNow();client.shutdownNow();}
    TrialGatewayTransport transport(int count,long bytes,int ms){return new TrialGatewayTransport(client,origin,new TrialGatewayTransport.Limits(count,1024,bytes,Duration.ofMillis(ms)));}
    static final class Sink implements TrialGatewayTransport.Sink {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();final CountDownLatch first=new CountDownLatch(1);
        volatile int status;volatile Map<String,String> headers;
        public void headers(int status,Map<String,String> headers){this.status=status;this.headers=headers;}
        public synchronized void write(byte[] data,int offset,int count){bytes.write(data,offset,count);first.countDown();}
        synchronized byte[] bytes(){return bytes.toByteArray();}
    }
    void reply(HttpExchange x,int status,byte[] body)throws IOException{x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(status,body.length);x.getResponseBody().write(body);x.close();}
    TrialGatewayTransport.Session open(TrialGatewayTransport t,Sink sink){return t.open(path,"POST","application/json","{}".getBytes(StandardCharsets.UTF_8),Map.of("Authorization","Bearer synthetic-trial-only"),sink);}
    TrialGatewayTransport.Outcome result(TrialGatewayTransport.Session s)throws Exception{return s.completion().get(5,TimeUnit.SECONDS);}

    @Test void rawRequestAndResponseRemainByteExactWithoutCookieOrInternalResponseHeaders()throws Exception{
        byte[] raw="{\"file\":\"AAABBB==\",\"中文\":true}".getBytes(StandardCharsets.UTF_8);var request=new AtomicReference<byte[]>();var auth=new AtomicReference<String>();
        server.createContext(path,x->{calls.incrementAndGet();request.set(x.getRequestBody().readAllBytes());auth.set(x.getRequestHeaders().getFirst("Authorization"));assertNull(x.getRequestHeaders().getFirst("Cookie"));x.getResponseHeaders().set("Set-Cookie","secret-cookie=fixture");x.getResponseHeaders().set("X-Internal-Key","secret-fixture");reply(x,200,raw);});server.start();
        try(var t=transport(2,1024,3000)){var sink=new Sink();var s=t.open(path,"POST","application/json",raw,Map.of("Authorization","Bearer synthetic-trial-only"),sink);assertEquals("SUCCEEDED",result(s).state());assertArrayEquals(raw,request.get());assertArrayEquals(raw,sink.bytes());assertEquals("Bearer synthetic-trial-only",auth.get());assertEquals(Set.of("Content-Type"),sink.headers.keySet());assertEquals(0,t.active());}
    }
    @Test void publishedNativeChatSendsSessionToGatewayWithoutReplacingSignedAttribution()throws Exception{
        String chatPath="/v1/chat/completions";
        var wireSession=new AtomicReference<String>();
        var wireAuth=new AtomicReference<String>();
        server.createContext(chatPath,x->{
            wireSession.set(x.getRequestHeaders().getFirst("X-Platform-Session-Id"));
            wireAuth.set(x.getRequestHeaders().getFirst("Authorization"));
            x.getRequestBody().readAllBytes();reply(x,200,new byte[]{1});
        });server.start();
        var invocation=new TrialInvocation(null,null,null);
        invocation.publishedCaptureKey="01".repeat(32);
        var dispatch=dispatch(CapturePlans.Protocol.MODEL,chatPath,Map.of(
                "publishedRoute",true,"nativeChatRoute",true,"gatewayKey","fixture"));
        var headers=invocation.gatewayHeaders(dispatch,chatPath,"POST"," conv-12 ");
        var context=GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(Base64.getUrlDecoder().decode(headers.get("X-Platform-Trial-Context")),StandardCharsets.UTF_8)));
        assertEquals(" conv-12 ",context.get("sessionId"));
        assertNotNull(headers.get("X-Platform-Trial-Signature"));
        try(var t=transport(1,1024,3000)){
            assertEquals("SUCCEEDED",result(t.open(chatPath,"POST","application/json",new byte[]{1},headers,new Sink(),true)).state());
        }
        assertEquals("conv-12",wireSession.get());
        assertEquals("Bearer fixture",wireAuth.get());
    }
    @Test void irrelevantOrUnsafeSessionValuesRemainAttributionOnly(){
        String chatPath="/v1/chat/completions";
        var invocation=new TrialInvocation(null,null,null);
        invocation.publishedCaptureKey="01".repeat(32);
        var nativeChat=Map.<String,Object>of("publishedRoute",true,"nativeChatRoute",true,"gatewayKey","fixture");
        var chat=dispatch(CapturePlans.Protocol.MODEL,chatPath,nativeChat);
        for(String value:List.of("","   ","日".repeat(128),"ascii\u0085session"))
            assertFalse(invocation.gatewayHeaders(chat,chatPath,"POST",value).containsKey("X-Platform-Session-Id"));
        assertFalse(invocation.gatewayHeaders(chat,chatPath,"GET","session").containsKey("X-Platform-Session-Id"));
        var ordinary=dispatch(CapturePlans.Protocol.MODEL,chatPath,Map.of("publishedRoute",true,"gatewayKey","fixture"));
        assertFalse(invocation.gatewayHeaders(ordinary,chatPath,"POST","session").containsKey("X-Platform-Session-Id"));
        var http=dispatch(CapturePlans.Protocol.HTTP,chatPath,nativeChat);
        assertFalse(invocation.gatewayHeaders(http,chatPath,"POST","session").containsKey("X-Platform-Session-Id"));
        var legacy=dispatch(CapturePlans.Protocol.MODEL,path,Map.of("signingKey","01".repeat(32),"gatewayKey","fixture"));
        assertFalse(invocation.gatewayHeaders(legacy,path,"POST","session").containsKey("X-Platform-Session-Id"));
    }
    private static TrialInvocation.Dispatch dispatch(CapturePlans.Protocol protocol,String path,Map<String,Object> context){
        return new TrialInvocation.Dispatch(new TrialPermissions.Admission("fixture-call","now","permit","user","cap","interface","rev",path,protocol,1024),"fixture",context);
    }
    @Test void firstSseChunkArrivesBeforeFinalResponseAndCancellationDisconnectsSender()throws Exception{
        var broken=new CountDownLatch(1);var running=new AtomicBoolean(true);
        server.createContext(path,x->{try{x.getRequestBody().readAllBytes();x.getResponseHeaders().set("Content-Type","text/event-stream");x.sendResponseHeaders(200,0);while(running.get()){x.getResponseBody().write("data: {\"text\":\"partial\"}\n\n".getBytes(StandardCharsets.UTF_8));x.getResponseBody().flush();Thread.sleep(5);}}catch(IOException e){broken.countDown();}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{x.close();}});server.start();
        try(var t=transport(1,65536,3000)){var sink=new Sink();var s=open(t,sink);assertTrue(sink.first.await(2,TimeUnit.SECONDS));assertFalse(s.completion().isDone());s.close();assertEquals("CANCELLED",result(s).state());assertTrue(broken.await(3,TimeUnit.SECONDS));assertTrue(sink.bytes().length>0);assertEquals(0,t.active());}finally{running.set(false);}
    }
    @Test void cancellationBeforeResponseHeadersReleasesSlotWithoutWaitingForServer()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        server.createContext(path,x->{entered.countDown();try{release.await(4,TimeUnit.SECONDS);reply(x,200,new byte[]{1});}catch(InterruptedException e){Thread.currentThread().interrupt();}catch(IOException ignored){x.close();}});server.start();
        try(var t=transport(1,1024,3000)){var s=open(t,new Sink());assertTrue(entered.await(2,TimeUnit.SECONDS));s.close();var out=result(s);assertEquals("CANCELLED",out.state());assertNull(out.httpStatus());assertEquals(0,t.active());}finally{release.countDown();}
    }
    @Test void deadlineBeforeResponseHeadersIsClassifiedAsTimeoutNotUnknownFailure()throws Exception{
        var release=new CountDownLatch(1);server.createContext(path,x->{try{release.await(2,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{x.close();}});server.start();
        try(var t=transport(1,1024,200)){var out=result(open(t,new Sink()));assertEquals("TIMED_OUT",out.state());assertNull(out.httpStatus());assertEquals(0,t.active());}finally{release.countDown();}
    }
    @Test void totalDeadlineClosesStalledSseBodyAndCancelsRequest()throws Exception{
        var first=new CountDownLatch(1);var release=new CountDownLatch(1);
        server.createContext(path,x->{try{x.getResponseHeaders().set("Content-Type","text/event-stream");x.sendResponseHeaders(200,0);x.getResponseBody().write("data: first\n\n".getBytes());x.getResponseBody().flush();first.countDown();release.await(3,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}catch(IOException ignored){}finally{x.close();}});server.start();
        try(var t=transport(1,1024,500)){var sink=new Sink();var s=open(t,sink);assertTrue(first.await(2,TimeUnit.SECONDS));assertEquals("TIMED_OUT",result(s).state());assertEquals(0,t.active());}finally{release.countDown();}
    }
    @Test void downstreamWriteFailureDisconnectsSenderInsteadOfGeneratingInBackground()throws Exception{
        var broken=new CountDownLatch(1);
        server.createContext(path,x->{try{x.sendResponseHeaders(200,0);for(int n=0;n<1000;n++){x.getResponseBody().write(new byte[1024]);x.getResponseBody().flush();Thread.sleep(5);}}catch(IOException e){broken.countDown();}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{x.close();}});server.start();
        try(var t=transport(1,65536,3000)){var sink=new TrialGatewayTransport.Sink(){public void headers(int s,Map<String,String> h){}public void write(byte[] b,int o,int n)throws IOException{throw new IOException("private-client-data-not-output");}};var s=t.open(path,"POST","application/json",new byte[0],Map.of(),sink);assertEquals("DELIVERY_FAILED",result(s).state());assertTrue(broken.await(3,TimeUnit.SECONDS));assertEquals(0,t.active());}
    }
    @Test void concurrencyRejectedBeforeAnotherRequestAndCancellationAllowsNext()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        server.createContext(path,x->{calls.incrementAndGet();entered.countDown();try{release.await(3,TimeUnit.SECONDS);reply(x,200,new byte[]{1});}catch(InterruptedException e){Thread.currentThread().interrupt();}catch(IOException ignored){x.close();}});server.start();
        try(var t=transport(1,1024,3000)){var first=open(t,new Sink());assertTrue(entered.await(2,TimeUnit.SECONDS));assertEquals("TRIAL_CONCURRENCY_LIMIT",assertThrows(ApiException.class,()->open(t,new Sink())).code);assertEquals(1,calls.get());first.close();assertEquals("CANCELLED",result(first).state());release.countDown();assertEquals("SUCCEEDED",result(open(t,new Sink())).state());}
    }
    @Test void redirectNotFollowedAndLocationNeverPassedToBrowser()throws Exception{
        server.createContext(path,x->{calls.incrementAndGet();x.getResponseHeaders().set("Location",origin+"/secret");reply(x,302,new byte[]{1});});server.createContext("/secret",x->{calls.incrementAndGet();reply(x,200,new byte[]{2});});server.start();
        try(var t=transport(1,1024,3000)){var sink=new Sink();var out=result(open(t,sink));assertEquals("UPSTREAM_ERROR",out.state());assertEquals(302,out.httpStatus());assertEquals(1,calls.get());assertFalse(sink.headers.containsKey("Location"));}
    }
    @Test void responseLimitCancelsWithoutPassingOversizedBodyToSink()throws Exception{
        server.createContext(path,x->reply(x,200,new byte[1024]));server.start();
        try(var t=transport(1,8,3000)){var sink=new Sink();assertEquals("RESPONSE_LIMIT",result(open(t,sink)).state());assertTrue(sink.bytes().length<=8);assertEquals(0,t.active());}
    }
    @Test void unsafePathsHeadersMethodsOrRequestSizeAreRejectedBeforeSending(){
        server.createContext(path,x->{calls.incrementAndGet();reply(x,200,new byte[]{1});});server.start();
        try(var t=transport(1,1024,3000)){
            for(String p:List.of("http://evil.example","//evil.example","/_platform_trial/%2fprivate","/_platform_trial/../../private",path+"?url=x","/formal-model"))assertThrows(ApiException.class,()->t.open(p,"POST","application/json",new byte[0],Map.of(),new Sink()));
            for(String h:List.of("Cookie","X-Collector-Token","X-User-Id","Host","X-Kubernetes-Token"))assertThrows(ApiException.class,()->t.open(path,"POST","application/json",new byte[0],Map.of(h,"secret"),new Sink()));
            assertThrows(ApiException.class,()->t.open(path,"DELETE","application/json",new byte[0],Map.of(),new Sink()));assertThrows(ApiException.class,()->t.open(path,"GET","application/json",new byte[]{1},Map.of(),new Sink()));assertThrows(ApiException.class,()->t.open(path,"POST","application/json",new byte[0],Map.of("Authorization","Bearer x\r\nHost: evil"),new Sink()));
            assertEquals(413,assertThrows(ApiException.class,()->t.open(path,"POST","application/json",new byte[1025],Map.of(),new Sink())).status);assertEquals(0,calls.get());
        }
    }
    @Test void transportCloseCancelsActiveSessionAndPreventsReopening()throws Exception{
        var release=new CountDownLatch(1);server.createContext(path,x->{try{release.await(3,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{x.close();}});server.start();
        var t=transport(1,1024,3000);var s=open(t,new Sink());t.close();assertEquals("CANCELLED",result(s).state());assertEquals(0,t.active());assertEquals("TRIAL_TRANSPORT_CLOSED",assertThrows(ApiException.class,()->open(t,new Sink())).code);t.close();release.countDown();
    }
    @Test void proxyCookieAuthenticatorRedirectAndUnsafeOriginConfigurationsAreRejected(){
        var limits=new TrialGatewayTransport.Limits(1,1024,1024,Duration.ofSeconds(1));
        for(String u:List.of("http://gateway.internal","https://user@gateway.internal","https://gateway.internal/path","https://gateway.internal?secret=x","https://gateway.internal#x"))assertThrows(IllegalArgumentException.class,()->new TrialGatewayTransport(client,URI.create(u),limits));
        try(var redirected=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build()){assertThrows(IllegalArgumentException.class,()->new TrialGatewayTransport(redirected,origin,limits));}
        try(var proxied=HttpClient.newBuilder().proxy(ProxySelector.of(new InetSocketAddress("127.0.0.1",1))).build()){assertThrows(IllegalArgumentException.class,()->new TrialGatewayTransport(proxied,origin,limits));}
        try(var cookies=HttpClient.newBuilder().cookieHandler(new CookieManager()).build()){assertThrows(IllegalArgumentException.class,()->new TrialGatewayTransport(cookies,origin,limits));}
    }
    @Test void mcpProtocolHeadersAndOpaqueSessionReachOnlyTrustedTransport()throws Exception{
        var wire=new java.util.concurrent.atomic.AtomicReference<Map<String,String>>();
        server.createContext(path,x->{wire.set(Map.of("accept",x.getRequestHeaders().getFirst("Accept"),"version",x.getRequestHeaders().getFirst("MCP-Protocol-Version"),"session",x.getRequestHeaders().getFirst("Mcp-Session-Id")));x.getRequestBody().readAllBytes();x.getResponseHeaders().set("Mcp-Session-Id","synthetic-session-next");x.getResponseHeaders().set("Authorization","never-forwarded");reply(x,200,"{}".getBytes(StandardCharsets.UTF_8));});server.start();
        try(var t=transport(1,1024,3000)){var sink=new Sink();var out=result(t.open(path,"POST","application/json","{}".getBytes(StandardCharsets.UTF_8),Map.of("Accept","application/json, text/event-stream","MCP-Protocol-Version","2025-06-18","Mcp-Session-Id","synthetic-session"),sink));assertEquals("SUCCEEDED",out.state());assertEquals("application/json, text/event-stream",wire.get().get("accept"));assertEquals("synthetic-session",wire.get().get("session"));assertEquals("2025-06-18",wire.get().get("version"));assertEquals("synthetic-session-next",sink.headers.get("Mcp-Session-Id"));assertFalse(sink.headers.containsKey("Authorization"));}
    }
}
