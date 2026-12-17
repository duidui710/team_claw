package vip.mate.tool.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import vip.mate.system.model.SystemSettingsDTO;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 公司自有联网搜索接口。
 *
 * <p>凭据只从运行环境读取，避免进入数据库、日志或代码仓库：
 * {@code CIIC_SEARCH_APP_ID}、{@code CIIC_SEARCH_API_KEY}、
 * {@code CIIC_SEARCH_API_SECRET}。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CiicSearchProvider implements SearchProvider {

    static final String DEFAULT_BASE_URL =
            "https://cbm-search-api.cn-huabei-1.xf-yun.com/biz/search";
    static final String DEFAULT_PIPELINE = "pl_map_agg_search_biz";

    private static final List<String> TITLE_FIELDS = List.of(
            "title", "name", "doc_title", "document_title", "page_title");
    private static final List<String> URL_FIELDS = List.of(
            "url", "link", "webpage_url", "source_url", "doc_url", "href");
    private static final List<String> SNIPPET_FIELDS = List.of(
            "summary", "snippet", "description", "abstract", "content", "text");
    private static final List<String> SOURCE_FIELDS = List.of(
            "site_name", "source", "domain", "website");
    private static final List<String> DATE_FIELDS = List.of(
            "published_date", "publish_time", "published_at", "date", "update_time");

    private final Environment environment;
    private final ObjectMapper objectMapper;

    @PostConstruct
    void validateForcedMode() {
        if (!booleanProperty("CIIC_SEARCH_FORCE_ONLY", false)) return;
        if (!isAvailable(new SystemSettingsDTO())) {
            throw new IllegalStateException(
                    "CIIC_SEARCH_FORCE_ONLY=true，但公司联网搜索凭据不完整");
        }
        log.info("公司联网搜索独占模式已启用：provider=ciic, fallback=false");
    }

    @Override
    public String id() {
        return "ciic";
    }

    @Override
    public String label() {
        return "公司联网搜索";
    }

    @Override
    public boolean requiresCredential() {
        return true;
    }

    @Override
    public int autoDetectOrder() {
        return 10;
    }

    @Override
    public boolean isAvailable(SystemSettingsDTO config) {
        return hasText(property("CIIC_SEARCH_APP_ID"))
                && hasText(property("CIIC_SEARCH_API_KEY"))
                && hasText(property("CIIC_SEARCH_API_SECRET"));
    }

    @Override
    public List<SearchResult> search(String query, SystemSettingsDTO config) {
        return search(SearchQuery.of(query), config);
    }

    @Override
    public List<SearchResult> search(SearchQuery searchQuery, SystemSettingsDTO config) {
        if (!isAvailable(config)) {
            throw new CiicSearchException(CiicSearchException.Reason.CONFIGURATION);
        }

        String baseUrl = property("CIIC_SEARCH_BASE_URL", DEFAULT_BASE_URL);
        URI endpoint;
        try {
            endpoint = validateEndpoint(baseUrl);
        } catch (IllegalArgumentException e) {
            throw new CiicSearchException(CiicSearchException.Reason.CONFIGURATION);
        }
        String date = ZonedDateTime.now(ZoneOffset.UTC)
                .format(DateTimeFormatter.RFC_1123_DATE_TIME);
        URI authorizedUri = buildAuthorizedUri(
                endpoint,
                property("CIIC_SEARCH_API_KEY"),
                property("CIIC_SEARCH_API_SECRET"),
                date);

        JsonNode requestBody = objectMapper.createObjectNode()
                .put("appId", property("CIIC_SEARCH_APP_ID"))
                .put("limit", searchQuery.resolvedCount())
                .put("name", searchQuery.query())
                .put("pipeline_name", property("CIIC_SEARCH_PIPELINE_NAME", DEFAULT_PIPELINE))
                .put("sid", UUID.randomUUID().toString())
                .put("timestamp", String.valueOf(System.currentTimeMillis()))
                .put("uId", property("CIIC_SEARCH_USER_ID", "mateclaw-local"))
                .put("open_rerank", true)
                .put("full_text", true)
                .put("disable_crawler", booleanProperty("CIIC_SEARCH_DISABLE_CRAWLER", true))
                .put("disable_highlight", true);

        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build()) {
            HttpRequest request = HttpRequest.newBuilder(authorizedUri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
                    .build();

            HttpResponse<String> response = client.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw CiicSearchException.httpStatus(response.statusCode());
            }

            List<SearchResult> results = parseResponse(response.body(), searchQuery.resolvedCount());
            log.info("公司联网搜索完成: results={}", results.size());
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CiicSearchException(CiicSearchException.Reason.INTERRUPTED);
        } catch (java.net.http.HttpTimeoutException e) {
            throw new CiicSearchException(CiicSearchException.Reason.TIMEOUT);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new CiicSearchException(CiicSearchException.Reason.INVALID_RESPONSE);
        } catch (java.io.IOException e) {
            throw new CiicSearchException(CiicSearchException.Reason.NETWORK);
        } catch (Exception e) {
            if (e instanceof CiicSearchException companyError) throw companyError;
            throw new CiicSearchException(CiicSearchException.Reason.SERVICE);
        }
    }

    URI buildAuthorizedUri(URI endpoint, String apiKey, String apiSecret, String date) {
        String requestLine = "POST " + endpoint.getRawPath() + " HTTP/1.1";
        String signatureOrigin = "host: " + endpoint.getHost()
                + "\ndate: " + date
                + "\n" + requestLine;
        String signature = hmacSha256Base64(signatureOrigin, apiSecret);
        String authorizationOrigin = "api_key=\"" + apiKey
                + "\", algorithm=\"hmac-sha256\", headers=\"host date request-line\", signature=\""
                + signature + "\"";
        String authorization = Base64.getEncoder().encodeToString(
                authorizationOrigin.getBytes(StandardCharsets.UTF_8));

        String separator = endpoint.getRawQuery() == null ? "?" : "&";
        return URI.create(endpoint + separator
                + "host=" + encode(endpoint.getHost())
                + "&date=" + encode(date)
                + "&authorization=" + encode(authorization));
    }

    List<SearchResult> parseResponse(String body, int limit) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        validateBusinessStatus(root);

        List<JsonNode> candidates = new ArrayList<>();
        collectCandidates(root, candidates, new HashSet<>(), 0);

        List<SearchResult> results = new ArrayList<>();
        Set<String> dedupe = new LinkedHashSet<>();
        for (JsonNode item : candidates) {
            if (results.size() >= limit) break;
            String title = firstText(item, TITLE_FIELDS);
            String url = firstText(item, URL_FIELDS);
            String snippet = firstText(item, SNIPPET_FIELDS);
            if (!hasText(title) && !hasText(url) && !hasText(snippet)) continue;

            String key = hasText(url) ? url : (title + "\n" + snippet);
            if (!dedupe.add(key)) continue;
            results.add(SearchResult.builder()
                    .title(hasText(title) ? title : "搜索结果")
                    .url(url)
                    .snippet(snippet)
                    .source(firstText(item, SOURCE_FIELDS))
                    .date(firstText(item, DATE_FIELDS))
                    .providerId(id())
                    .build());
        }
        return results;
    }

    private void collectCandidates(JsonNode node, List<JsonNode> candidates,
                                   Set<JsonNode> visited, int depth) {
        if (node == null || node.isNull() || depth > 8 || !visited.add(node)) return;
        if (node.isTextual()) {
            String value = node.asText().strip();
            if ((value.startsWith("{") || value.startsWith("[")) && value.length() < 2_000_000) {
                try {
                    collectCandidates(objectMapper.readTree(value), candidates, visited, depth + 1);
                } catch (Exception ignored) {
                    // 普通文本片段，无需按 JSON 处理。
                }
            }
            return;
        }
        if (node.isArray()) {
            node.forEach(child -> collectCandidates(child, candidates, visited, depth + 1));
            return;
        }
        if (!node.isObject()) return;

        if (looksLikeResult(node)) candidates.add(node);
        Iterator<JsonNode> children = node.elements();
        while (children.hasNext()) {
            collectCandidates(children.next(), candidates, visited, depth + 1);
        }
    }

    private static boolean looksLikeResult(JsonNode node) {
        return hasAnyField(node, TITLE_FIELDS)
                || hasAnyField(node, URL_FIELDS)
                || hasAnyField(node, SNIPPET_FIELDS);
    }

    private static boolean hasAnyField(JsonNode node, Collection<String> names) {
        Iterator<String> fields = node.fieldNames();
        while (fields.hasNext()) {
            if (names.contains(fields.next().toLowerCase())) return true;
        }
        return false;
    }

    private static String firstText(JsonNode node, List<String> names) {
        for (String preferredName : names) {
            Iterator<String> fields = node.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (!preferredName.equalsIgnoreCase(field)) continue;
                JsonNode value = node.get(field);
                if (value != null && value.isValueNode() && hasText(value.asText())) {
                    return value.asText().strip();
                }
            }
        }
        return null;
    }

    private static void validateBusinessStatus(JsonNode root) {
        JsonNode success = root.path("success");
        if (success.isBoolean() && !success.asBoolean()) {
            String errorCode = root.path("err_code").asText("unknown");
            throw businessError(errorCode);
        }
        JsonNode code = root.path("code");
        if (code.isMissingNode() || code.isNull()) return;
        String value = code.asText();
        if ("0".equals(value) || "200".equals(value) || "success".equalsIgnoreCase(value)) return;
        throw businessError(value);
    }

    private static CiicSearchException businessError(String code) {
        return switch (code) {
            case "401", "403" -> new CiicSearchException(CiicSearchException.Reason.AUTHENTICATION);
            case "429" -> new CiicSearchException(CiicSearchException.Reason.RATE_LIMIT);
            default -> new CiicSearchException(CiicSearchException.Reason.SERVICE);
        };
    }

    private URI validateEndpoint(String rawUrl) {
        URI uri = URI.create(rawUrl);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !hasText(uri.getHost())) {
            throw new CiicSearchException(CiicSearchException.Reason.CONFIGURATION);
        }
        return uri;
    }

    private String property(String name) {
        return property(name, "");
    }

    private String property(String name, String defaultValue) {
        String value = environment.getProperty(name);
        return hasText(value) ? value.strip() : defaultValue;
    }

    private boolean booleanProperty(String name, boolean defaultValue) {
        String value = property(name);
        return hasText(value) ? Boolean.parseBoolean(value) : defaultValue;
    }

    private static String hmacSha256Base64(String value, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("公司联网搜索签名失败", e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
