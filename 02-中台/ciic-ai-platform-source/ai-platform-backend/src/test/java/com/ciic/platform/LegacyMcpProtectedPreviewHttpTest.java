package com.ciic.platform;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpProtectedPreviewHttpTest {
    @TempDir Path work;
    private static final String HOST="market.fixture.invalid", AUTH="Bearer mp-"+"a".repeat(43);
    private static final String ROOT="/mcp-servers/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX+"e".repeat(32);
    private static final String GET=ROOT+"/sse", POST=ROOT+"/messages?session_id="+"b".repeat(64);

    @Test void reachesEachExactSocketWithPublicSniAndHostAndDoesNotFollowRedirects() throws Exception {
        var tls=LegacyMcpPrivateHttpTest.fixtureTls(work,HOST);
        try(var first=new Replica(tls.inbound());var second=new Replica(tls.inbound());
            var http=new LegacyMcpProtectedPreviewHttp(HOST,List.of(first.origin(),second.origin()),tls.noPeer())) {
            try(var reply=http.send(first.origin(),GET,AUTH,null)){assertEquals(302,reply.status());}
            assertEquals(1,first.gets.get());assertEquals(0,second.gets.get());
            try(var reply=http.send(second.origin(),GET,AUTH,null)){assertEquals(302,reply.status());}
            try(var reply=http.send(first.origin(),POST,AUTH,LegacyMcpProbeMessages.list(UUID.randomUUID().toString()))){assertEquals(202,reply.status());}
            try(var reply=http.send(second.origin(),POST,AUTH,LegacyMcpProbeMessages.list(UUID.randomUUID().toString()))){assertEquals(202,reply.status());}
            assertEquals(1,first.gets.get());assertEquals(1,second.gets.get());
            assertEquals(1,first.posts.get());assertEquals(1,second.posts.get());
            assertEquals(0,first.unexpected.get()+second.unexpected.get());
        }
    }

    @Test void rejectsUnconfiguredSocketWrongCertificateAuthorityAndNonProbeBodyOrPath() throws Exception {
        var tls=LegacyMcpPrivateHttpTest.fixtureTls(work,HOST);
        try(var first=new Replica(tls.inbound());var second=new Replica(tls.inbound());var alternate=new Replica(tls.inbound());
            var http=new LegacyMcpProtectedPreviewHttp(HOST,List.of(first.origin(),second.origin()),tls.noPeer());
            var wrong=new LegacyMcpProtectedPreviewHttp("other.fixture.invalid",List.of(first.origin(),second.origin()),tls.noPeer())) {
            assertThrows(IllegalArgumentException.class,()->http.send(alternate.origin(),GET,AUTH,null));
            assertThrows(IllegalArgumentException.class,()->http.send(first.origin(),ROOT+"/../wrong",AUTH,null));
            assertThrows(IllegalArgumentException.class,()->http.send(first.origin(),POST,AUTH,Map.of("method","tools/call")));
            assertThrows(IllegalArgumentException.class,()->http.send(first.origin(),GET,"Bearer wrong",null));
            assertThrows(IOException.class,()->wrong.send(first.origin(),GET,AUTH,null));
            assertThrows(IllegalArgumentException.class,()->new LegacyMcpProtectedPreviewHttp(HOST,
                List.of(first.origin(),URI.create("https://[::ffff:7f00:1]:"+first.origin().getPort())),tls.noPeer()));
            assertEquals(0,first.gets.get()+first.posts.get()+first.unexpected.get());
            assertEquals(0,second.gets.get()+alternate.gets.get());
        }
    }

    @Test void onlyFramedCompleteBodiesEndNormallyAndPrivateHeadersAreRejected() throws Exception {
        var tls=LegacyMcpPrivateHttpTest.fixtureTls(work,HOST);
        String headers="HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n";
        try(var second=new Replica(tls.inbound())) {
            for(var scenario:List.of("complete","no-terminator","unframed","private-header")) {
                String bytes=switch(scenario) {
                    case "complete" -> headers+"Transfer-Encoding: chunked\r\n\r\n1\r\nx\r\n0\r\n\r\n";
                    case "no-terminator" -> headers+"Transfer-Encoding: chunked\r\n\r\n1\r\nx\r\n";
                    case "unframed" -> headers+"\r\nx";
                    default -> headers+LegacyMcpGuardedExchange.PROOF_HEADER+": synthetic\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n";
                };
                try(var first=new RawStream(tls.inbound(),bytes,false);
                    var transport=new LegacyMcpProtectedPreviewHttp(HOST,List.of(first.origin(),second.origin()),tls.noPeer())) {
                    if (scenario.equals("complete")||scenario.equals("no-terminator")) {
                        try(var reply=transport.send(first.origin(),GET,AUTH,null)) {
                            assertEquals('x',reply.body().read());
                            if (scenario.equals("complete")) assertEquals(-1,reply.body().read());
                            else assertThrows(IOException.class,()->reply.body().read());
                        }
                    } else assertThrows(IOException.class,()->transport.send(first.origin(),GET,AUTH,null));
                    first.confirmClosed();
                }
            }
        }
    }

    @Test void abandoningTheBoundedProbeClosesTheStalledTlsSocket() throws Exception {
        var tls=LegacyMcpPrivateHttpTest.fixtureTls(work,HOST);
        var partial="HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nx\r\n";
        try(var first=new RawStream(tls.inbound(),partial,true);var second=new Replica(tls.inbound())) {
            try(var transport=new LegacyMcpProtectedPreviewHttp(HOST,List.of(first.origin(),second.origin()),tls.noPeer());
                var reply=transport.send(first.origin(),GET,AUTH,null)) {
                assertEquals('x',reply.body().read());
                assertThrows(java.net.http.HttpTimeoutException.class,
                    ()->LegacyMcpReadiness.bounded(()->reply.body().read(),java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(160)));
            }
            first.confirmClosed();
        }
    }

    private static final class RawStream implements AutoCloseable {
        private final javax.net.ssl.SSLServerSocket server;
        private final java.util.concurrent.FutureTask<Boolean> peer;
        RawStream(SSLContext tls,String bytes,boolean waitForClose) throws IOException {
            server=(javax.net.ssl.SSLServerSocket)tls.getServerSocketFactory().createServerSocket();
            server.bind(new InetSocketAddress("127.0.0.1",0));server.setSoTimeout(3500);
            peer=new java.util.concurrent.FutureTask<>(()->{
                try(var client=server.accept()) {
                    client.setSoTimeout(2500);
                    var input=new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(),java.nio.charset.StandardCharsets.US_ASCII));
                    for(int n=0;n<32;n++) {
                        var line=input.readLine();
                        if(line==null) return false;
                        if(line.isEmpty()) {
                            client.getOutputStream().write(bytes.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                            client.getOutputStream().flush();
                            if(!waitForClose)return true;
                            try { return input.read()==-1; }
                            catch(java.net.SocketException disconnected) {return true;}
                        }
                    }
                    return false;
                }
            });
            Thread.ofVirtual().start(peer);
        }
        URI origin(){return URI.create("https://127.0.0.1:"+server.getLocalPort());}
        void confirmClosed() throws Exception { assertTrue(peer.get(3,java.util.concurrent.TimeUnit.SECONDS)); }
        @Override public void close() throws IOException {server.close();peer.cancel(true);}
    }

    static final class Replica implements AutoCloseable {
        private final HttpsServer http;
        final AtomicInteger gets=new AtomicInteger(),posts=new AtomicInteger(),unexpected=new AtomicInteger();
        Replica(SSLContext tls) throws IOException {
            http=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),4);
            http.setHttpsConfigurator(new HttpsConfigurator(tls));
            http.createContext("/",request->{
                try(request){
                    var sni=((ExtendedSSLSession)((HttpsExchange)request).getSSLSession()).getRequestedServerNames();
                    String path=request.getRequestURI().toString();
                    boolean verified=List.of(new SNIHostName(HOST)).equals(sni) && HOST.equals(request.getRequestHeaders().getFirst("Host"))
                        && AUTH.equals(request.getRequestHeaders().getFirst("Authorization"));
                    if(verified&&"GET".equals(request.getRequestMethod())&&path.equals(GET)){
                        gets.incrementAndGet();
                        request.getResponseHeaders().set("Location",origin()+"/never-follow");
                        request.sendResponseHeaders(302,-1);
                    } else if(verified&&"POST".equals(request.getRequestMethod())&&path.equals(POST)
                        &&LegacyMcpProbeMessages.canonicalize(request.getRequestBody().readNBytes(LegacyMcpProbeMessages.MAX_BYTES+1)).isPresent()){
                        posts.incrementAndGet();request.sendResponseHeaders(202,-1);
                    } else {unexpected.incrementAndGet();request.sendResponseHeaders(400,-1);}
                }
            });
            http.start();
        }
        URI origin(){return URI.create("https://127.0.0.1:"+http.getAddress().getPort());}
        @Override public void close(){http.stop(0);}
    }
}
