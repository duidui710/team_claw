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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import vip.mate.usercenter.configuration.CenterProperties;

/** Adapter for the company's OAuth authorization-code service documented by IAM. */
@Component
@ConditionalOnProperty(name = "user-center.company.enabled", havingValue = "true")
public class CompanyIdentityProvider implements UpstreamIdentityProvider {
    private static final String AUTHORIZE_PATH = "/idp/oauth2/authorize";
    private static final String TOKEN_PATH = "/idp/oauth2/getToken";
    private static final String USER_INFO_PATH = "/idp/oauth2/getUserInfo";

    private final CenterProperties.Company config;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final URI baseUri;
    private final String identityDomain;

    // Two constructors exist (the package-private one is used by tests); mark
    // the production one so Spring knows which to autowire when the bean is
    // enabled via user-center.company.enabled=true.
    @org.springframework.beans.factory.annotation.Autowired
    public CompanyIdentityProvider(CenterProperties properties, ObjectMapper mapper) {
        this(properties.company(), mapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    CompanyIdentityProvider(CenterProperties.Company config, ObjectMapper mapper, HttpClient client) {
        this.config = config;
        this.mapper = mapper;
        this.client = client;
        requireText(config.baseUrl(), "base URL");
        requireText(config.clientId(), "client id");
        requireText(config.clientSecret(), "client secret");
        requireText(config.redirectUri(), "redirect URI");
        this.baseUri = validateUri(config.baseUrl(), "Company authentication base URL");
        validateUri(config.redirectUri(), "Company authentication redirect URI");
        this.identityDomain = StringUtils.hasText(config.identityDomain())
                ? config.identityDomain().trim()
                : "company-oauth:" + baseUri.getAuthority().toLowerCase();
        if (identityDomain.length() > 200) {
            throw new IllegalArgumentException("Company authentication identity domain is too long");
        }
    }

    @Override public String id() { return "company"; }
    @Override public String identityDomain() { return identityDomain; }
    @Override public String displayName() { return "公司统一认证"; }

    @Override
    public String authorizeUrl(String state) {
        if (!StringUtils.hasText(state)) throw new IllegalArgumentException("OAuth state is required");
        return endpoint(AUTHORIZE_PATH) + "?client_id=" + encode(config.clientId())
                + "&redirect_uri=" + encode(config.redirectUri())
                + "&response_type=code&state=" + encode(state);
    }

    @Override
    public ExternalIdentity resolve(String code) {
        if (!StringUtils.hasText(code)) throw new IllegalArgumentException("Authorization code is required");
        Map<String, String> tokenForm = new LinkedHashMap<>();
        tokenForm.put("client_id", config.clientId());
        tokenForm.put("client_secret", config.clientSecret());
        tokenForm.put("code", code);
        tokenForm.put("grant_type", "authorization_code");
        JsonNode token = postForm(TOKEN_PATH, tokenForm);
        String accessToken = required(token, "access_token");
        String uid = required(token, "uid");

        String query = "?client_id=" + encode(config.clientId())
                + "&access_token=" + encode(accessToken);
        JsonNode user = send(HttpRequest.newBuilder(URI.create(endpoint(USER_INFO_PATH) + query)).GET());
        String loginName = required(user, "loginName");
        String displayName = optional(user, "displayName");
        if (!StringUtils.hasText(displayName)) displayName = loginName;
        return new ExternalIdentity(id(), identityDomain(), uid, null, displayName,
                optional(user, "mail"), null, loginName);
    }

    private JsonNode postForm(String path, Map<String, String> values) {
        String form = values.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        return send(HttpRequest.newBuilder(URI.create(endpoint(path)))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)));
    }

    private JsonNode send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = client.send(
                    request.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("Company authentication HTTP request failed");
            }
            JsonNode body = mapper.readTree(response.body());
            JsonNode error = body.get("errcode");
            if (error != null && !error.isNull() && !"0".equals(error.asText())) {
                throw new IllegalStateException("Company authentication rejected the request (code "
                        + error.asText() + ")");
            }
            return body;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Company authentication request interrupted");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Company authentication is temporarily unavailable");
        }
    }

    private String endpoint(String path) {
        String base = config.baseUrl().endsWith("/")
                ? config.baseUrl().substring(0, config.baseUrl().length() - 1)
                : config.baseUrl();
        return base + path;
    }

    private URI validateUri(String value, String label) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label + " is invalid");
        }
        boolean loopback = "localhost".equalsIgnoreCase(uri.getHost())
                || "127.0.0.1".equals(uri.getHost()) || "::1".equals(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(label + " has invalid host, user info, or fragment");
        }
        if (!("https".equalsIgnoreCase(uri.getScheme())
                || ("http".equalsIgnoreCase(uri.getScheme()) && loopback))) {
            if (config.allowInsecureUpstream()) {
                org.slf4j.LoggerFactory.getLogger(CompanyIdentityProvider.class)
                    .warn("{} {} is not HTTPS or loopback HTTP; allowed because allow-insecure-upstream=true", label, value);
            } else {
                throw new IllegalArgumentException(label + " must use HTTPS or loopback HTTP");
            }
        }
        return uri;
    }

    private static String required(JsonNode node, String key) {
        String value = optional(node, key);
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException("Company authentication response is missing " + key);
        }
        return value;
    }

    private static String optional(JsonNode node, String key) {
        return node != null && node.path(key).isTextual() ? node.path(key).textValue() : null;
    }

    private static void requireText(String value, String label) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException("Enabled company authentication requires " + label);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
