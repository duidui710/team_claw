package com.ciic.platform;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Read-only console connectivity. A successful read never proves data-plane convergence. */
@Component
public final class HigressManagementProbe {
    private final String base, username, password;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    HigressManagementProbe(@Value("${platform.higress-console-url:}") String base,
                           @Value("${platform.higress-username:}") String username,
                           @Value("${platform.higress-password:}") String password) {
        this.base = base.replaceAll("/+$", "");
        this.username = username;
        this.password = password;
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).cookieHandler(cookies)
            .proxy(new ProxySelector() {
                public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                public void connectFailed(URI uri, SocketAddress address, java.io.IOException error) {}
            }).build();
    }

    public synchronized Map<String, Object> status() {
        if (base.isBlank()) return result("NOT_CONFIGURED", false);
        try {
            var login = HttpRequest.newBuilder(URI.create(base + "/session/login"))
                .timeout(Duration.ofSeconds(3)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                    Map.of("username", username, "password", password, "autoLogin", false)))).build();
            var session = http.send(login, HttpResponse.BodyHandlers.ofString());
            if (session.statusCode() < 200 || session.statusCode() >= 300) return result("AUTHENTICATION_FAILED", false);
            var request = HttpRequest.newBuilder(URI.create(base + "/v1/routes"))
                .timeout(Duration.ofSeconds(3)).GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return result("MANAGEMENT_READ_FAILED", false);
            var payload = json.readValue(response.body(), Map.class);
            if (!Objects.equals(payload.get("code"), "SUCCESS") && !Objects.equals(payload.get("code"), 0)
                && !Objects.equals(payload.get("code"), "00000")) {
                // Native versions may omit a code; require actual route data in that case.
                if (payload.get("code") != null || payload.get("data") == null)
                    return result("MANAGEMENT_RESPONSE_UNRECOGNIZED", false);
            }
            return result("MANAGEMENT_REACHABLE", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return result("INTERRUPTED", false);
        } catch (Exception e) {
            return result("MANAGEMENT_UNAVAILABLE", false);
        } finally {
            cookies.getCookieStore().removeAll();
        }
    }

    private Map<String, Object> result(String state, boolean reachable) {
        return Map.of("state", state, "managementReachable", reachable,
            "authorizationVerificationAvailable", false, "productionReadinessVerified", false);
    }
}
