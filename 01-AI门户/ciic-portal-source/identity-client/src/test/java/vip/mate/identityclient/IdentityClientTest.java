package vip.mate.identityclient;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class IdentityClientTest {
    @Test void statusCacheDoesNotSlideOrPermitStaleAccessDuringOutages() throws Exception {
        var count=new AtomicInteger();var status=new AtomicInteger(200);var time=new AtomicLong();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/oauth2/token",exchange->{
            byte[] body="{\"access_token\":\"fixture-service-token\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.createContext("/api/v1/identity/states:batch",exchange->{
            count.incrementAndGet();
            String data=status.get()==200?"[{\"id\":\"person\",\"effective\":true,\"credentialEpoch\":1,\"stateVersion\":1}]":"{}";
            byte[] body=data.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status.get(),body.length);
            exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        try {
            var client=new IdentityClient(URI.create("http://127.0.0.1:"+server.getAddress().getPort()),"fixture-client","fixture-secret",HttpClient.newHttpClient(),time::get);
            client.require("person",1);assertThat(count).hasValue(1);
            time.set(Duration.ofSeconds(14).toNanos());client.require("person",1);assertThat(count).hasValue(1);
            status.set(503);time.set(Duration.ofSeconds(15).toNanos());
            assertThatThrownBy(()->client.require("person",1)).isInstanceOf(IdentityClient.Unavailable.class);
            assertThatThrownBy(()->client.require("person",1)).isInstanceOf(IdentityClient.Unavailable.class);
            status.set(200);time.set(Duration.ofSeconds(16).toNanos());
            assertThatThrownBy(()->client.require("person",0)).isInstanceOf(IdentityClient.Rejected.class);
            assertThat(client.state("missing",true).effective()).isFalse();
        } finally { server.stop(0); }
    }
    @Test void plaintextRemoteIssuersAreRejectedBeforeSendingAnyCredentials() {
        assertThatThrownBy(()->new IdentityClient(URI.create("http://example.invalid"),"client","secret"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
