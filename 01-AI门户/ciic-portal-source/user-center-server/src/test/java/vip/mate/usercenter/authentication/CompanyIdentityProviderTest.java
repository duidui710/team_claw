package vip.mate.usercenter.authentication;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vip.mate.usercenter.configuration.CenterProperties;

class CompanyIdentityProviderTest {
    private HttpServer server;
    private String baseUrl;
    private final Map<String, String> observed = new ConcurrentHashMap<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/idp/oauth2/getToken", exchange -> {
            observed.put("tokenContentType", exchange.getRequestHeaders().getFirst("Content-Type"));
            observed.putAll(parseForm(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            respond(exchange, "{\"access_token\":\"access-value\",\"expires_in\":\"1500\",\"uid\":\"iam-42\"}");
        });
        server.createContext("/idp/oauth2/getUserInfo", exchange -> {
            observed.putAll(parseForm(exchange.getRequestURI().getRawQuery()));
            respond(exchange, "{\"loginName\":\"employee01\",\"displayName\":\"测试人员\",\"mail\":\"employee@example.test\"}");
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void exchangesCodeAndMapsCompanyIdentityWithoutExposingCredentials() {
        var config = new CenterProperties.Company(true, baseUrl, "portal-client", "private-secret",
                "http://localhost:19090/login/upstream/company/callback", "company:test", false);
        var provider = new CompanyIdentityProvider(config, new ObjectMapper(), HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1)).build());

        assertThat(provider.authorizeUrl("state value"))
                .isEqualTo(baseUrl + "/idp/oauth2/authorize?client_id=portal-client"
                        + "&redirect_uri=http%3A%2F%2Flocalhost%3A19090%2Flogin%2Fupstream%2Fcompany%2Fcallback"
                        + "&response_type=code&state=state+value");

        var identity = provider.resolve("authorization-code");

        assertThat(identity.provider()).isEqualTo("company");
        assertThat(identity.domain()).isEqualTo("company:test");
        assertThat(identity.subject()).isEqualTo("iam-42");
        assertThat(identity.loginName()).isEqualTo("employee01");
        assertThat(identity.displayName()).isEqualTo("测试人员");
        assertThat(identity.email()).isEqualTo("employee@example.test");
        assertThat(observed).containsEntry("tokenContentType", "application/x-www-form-urlencoded")
                .containsEntry("client_id", "portal-client")
                .containsEntry("client_secret", "private-secret")
                .containsEntry("code", "authorization-code")
                .containsEntry("grant_type", "authorization_code")
                .containsEntry("access_token", "access-value");
    }

    private static Map<String, String> parseForm(String input) {
        if (input == null || input.isBlank()) return Map.of();
        return Arrays.stream(input.split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(parts -> decode(parts[0]),
                        parts -> parts.length == 1 ? "" : decode(parts[1])));
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
