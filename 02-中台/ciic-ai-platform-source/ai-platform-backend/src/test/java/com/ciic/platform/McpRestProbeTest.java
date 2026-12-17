package com.ciic.platform;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class McpRestProbeTest {
 @Test @org.junit.jupiter.api.Timeout(15) void businessResponseIsBoundedAndOnlyBusinessProbeCredentialIsSent()throws Exception{
  var auth=new AtomicReference<String>();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",18322),0);
  server.createContext("/",e->{auth.set(e.getRequestHeaders().getFirst("Authorization"));e.getRequestBody().readAllBytes();byte[] body=(e.getRequestURI().getPath().equals("/large")?"x".repeat(20000):"{\"ok\":true}").getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,body.length);try(var out=e.getResponseBody()){out.write(body);}catch(java.io.IOException ignored){}});server.start();
  try{var adapter=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),true,"http://127.0.0.1:18874","http://127.0.0.1:"+server.getAddress().getPort());var response=adapter.connection.probeContent("/small","POST","{}","probe-fixture");assertEquals(200,response.status());assertEquals("{\"ok\":true}",response.body());assertTrue("Bearer probe-fixture".equals(auth.get()));assertThrows(java.io.IOException.class,()->adapter.connection.probeContent("/large","POST","{}","probe-fixture"));assertThrows(ApiException.class,()->adapter.connection.probeContent("/../outside","POST","{}","probe-fixture"));}
  finally{server.stop(0);}
 }
}
