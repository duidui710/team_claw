package vip.mate.usercenter.authentication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vip.mate.usercenter.configuration.CenterProperties;

@Component
@org.springframework.context.annotation.Profile("feishu-lab")
@ConditionalOnProperty(name = "user-center.feishu.enabled", havingValue = "true")
public class FeishuIdentityProvider implements UpstreamIdentityProvider {
    private static final String BASE = "https://open.feishu.cn/open-apis";
    private final CenterProperties.Feishu config;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private String appToken;
    private Instant appTokenExpiry = Instant.EPOCH;

    public FeishuIdentityProvider(CenterProperties properties, ObjectMapper mapper) {
        this.config = properties.feishu(); this.mapper = mapper;
        if (config.appId() == null || config.appId().isBlank() || config.appSecret() == null || config.appSecret().isBlank()) {
            throw new IllegalArgumentException("Enabled Feishu provider requires app credentials");
        }
        URI redirect = URI.create(config.redirectUri());
        if (redirect.getHost() == null || redirect.getFragment() != null || redirect.getUserInfo() != null
                || !("https".equals(redirect.getScheme()) || ("http".equals(redirect.getScheme())
                && ("localhost".equals(redirect.getHost()) || "127.0.0.1".equals(redirect.getHost()))))) {
            throw new IllegalArgumentException("Feishu redirect must use HTTPS or loopback HTTP");
        }
    }
    @Override public String id() { return "feishu"; }
    @Override public String identityDomain() { return "feishu-app:"+config.appId(); }
    @Override public String displayName() { return "飞书"; }
    @Override public String authorizeUrl(String state) {
        return BASE + "/authen/v1/authorize?app_id=" + encode(config.appId())
                + "&redirect_uri=" + encode(config.redirectUri()) + "&response_type=code&state=" + encode(state);
    }
    @Override public ExternalIdentity resolve(String code) {
        JsonNode grant = post("/authen/v1/oidc/access_token",
                Map.of("grant_type", "authorization_code", "code", code), appToken()).path("data");
        String access = required(grant, "access_token");
        JsonNode user = send(HttpRequest.newBuilder(URI.create(BASE + "/authen/v1/user_info"))
                .header("Authorization", "Bearer " + access).GET()).path("data");
        return new ExternalIdentity(id(), identityDomain(), required(user, "open_id"),
                optional(user, "union_id"), required(user, "name"), optional(user, "email"), null);
        // The response does not prove a fresh interactive reauthentication time.
    }
    private synchronized String appToken() {
        if (appToken != null && Instant.now().isBefore(appTokenExpiry)) return appToken;
        JsonNode response = post("/auth/v3/app_access_token/internal",
                Map.of("app_id", config.appId(), "app_secret", config.appSecret()), null);
        appToken = required(response, "app_access_token");
        appTokenExpiry = Instant.now().plusSeconds(Math.max(0, response.path("expire").asLong(0) - 120));
        return appToken;
    }
    private JsonNode post(String path, Map<String, String> body, String bearer) {
        try {
            var builder = HttpRequest.newBuilder(URI.create(BASE + path)).header("Content-Type", "application/json");
            if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
            return send(builder.POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Invalid upstream request"); }
    }
    private JsonNode send(HttpRequest.Builder request) {
        try {
            var response = client.send(request.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException("Upstream HTTP request failed");
            JsonNode data = mapper.readTree(response.body());
            if (!data.has("code") || data.path("code").asInt(-1) != 0) {
                throw new IllegalStateException("Upstream rejected authentication (code " + data.path("code").asInt(-1) + ")");
            }
            return data;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("Upstream request interrupted");
        } catch (java.io.IOException e) { throw new IllegalStateException("Upstream authentication temporarily unavailable"); }
    }
    private static String required(JsonNode node, String key) {
        String value = optional(node, key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Upstream missing required identity field: " + key);
        return value;
    }
    private static String optional(JsonNode node, String key) {
        return node.path(key).isTextual() ? node.path(key).textValue() : null;
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
