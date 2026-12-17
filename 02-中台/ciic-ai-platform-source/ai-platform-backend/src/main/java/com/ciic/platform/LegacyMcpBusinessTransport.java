package com.ciic.platform;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import javax.net.ssl.SSLContext;

/** Business leg only. The listener supplies an already admitted target, never request headers.
 * The listener must close opened streams and enforce an end-to-end streaming deadline. */
final class LegacyMcpBusinessTransport implements AutoCloseable {
    static final int MAX_JSON_BYTES = 1024 * 1024;
    private final URI origin;
    private final LegacyMcpRoute route;
    private final String upstreamBase;
    private final String upstreamSse;
    private final HttpClient client;
    private final String businessAuthorization;
    private final Duration responseTimeout;

    LegacyMcpBusinessTransport(LegacyMcpGuardedExchange.Deployment deployment, SSLContext businessTrust,
                               String bearer, Duration responseTimeout) {
        this.origin = deployment.businessOrigin();
        this.route = deployment.route();
        // Do not send the deployment-owned credential over plaintext or via a system proxy.
        if (!"https".equals(origin.getScheme()) || bearer == null || !bearer.matches("[A-Za-z0-9_~+./=-]{20,2048}")
                || responseTimeout.isNegative() || responseTimeout.isZero()
                || responseTimeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid legacy MCP business transport settings");
        }
        this.upstreamBase = "/".equals(route.upstreamPrefix()) ? "" : route.upstreamPrefix();
        this.upstreamSse = upstreamBase + route.sseSuffix();
        this.businessAuthorization = "Bearer " + bearer;
        this.responseTimeout = responseTimeout;
        this.client = HttpClient.newBuilder().sslContext(Objects.requireNonNull(businessTrust))
            .proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(responseTimeout).build();
    }

    InputStream open(LegacyMcpGuardedExchange.Admission admission) throws IOException, InterruptedException {
        var target = origin.resolve(upstreamSse);
        if (!route.equals(admission.decision().route()) || !target.equals(admission.businessTarget())) throw rejected();
        return openSse(target);
    }

    InputStream openProbe(LegacyMcpReleaseProbeExchange.Open admission) throws IOException, InterruptedException {
        var target = origin.resolve(upstreamSse);
        if (!target.equals(admission.target())) throw rejected();
        return openSse(target);
    }

    private InputStream openSse(URI target) throws IOException, InterruptedException {
        var response = send(request(target).header("Accept", "text/event-stream").GET().build());
        var types = response.headers().allValues("Content-Type");
        if (response.statusCode() != 200 || types.size() != 1 || !eventStream(types.getFirst())
                || !response.headers().allValues("Content-Encoding").isEmpty()) {
            response.body().close();
            throw unavailable();
        }
        return response.body();
    }

    /** The legacy protocol carries JSON-RPC responses on the associated SSE stream. Do not
     * expose arbitrary business response headers or response bodies on the POST leg. */
    void post(LegacyMcpGuardedExchange.Admission admission, byte[] json) throws IOException, InterruptedException {
        if (!route.equals(admission.decision().route()) || json == null || json.length == 0 || json.length > MAX_JSON_BYTES)
            throw rejected();
        sendMessage(admission.businessTarget(),json);
    }

    void postProbe(LegacyMcpReleaseProbeSessions.Post admission) throws IOException, InterruptedException {
        sendMessage(admission.target(),admission.body());
    }

    private void sendMessage(URI destination, byte[] json) throws IOException, InterruptedException {
        URI safe;
        try { safe = LegacyMcpRoute.messageTarget(origin, upstreamBase, upstreamSse, destination.toASCIIString()); }
        catch (IllegalArgumentException e) { throw rejected(); }
        var response = send(request(safe).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json)).build());
        try (var ignored = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) throw unavailable();
        }
    }

    private HttpRequest.Builder request(URI target) {
        return HttpRequest.newBuilder(target).timeout(responseTimeout).header("Authorization", businessAuthorization);
    }

    private HttpResponse<InputStream> send(HttpRequest request) throws IOException, InterruptedException {
        try { return client.send(request, HttpResponse.BodyHandlers.ofInputStream()); }
        catch (IOException e) { throw unavailable(); } // no upstream path, query or credential in outward diagnostics
    }

    private static boolean eventStream(String media) {
        return media.strip().matches("(?i)text/event-stream(?:\\s*;\\s*charset\\s*=\\s*(?:UTF-8|\"UTF-8\"))?");
    }

    private static IOException rejected() { return new IOException("Invalid legacy MCP business request"); }
    private static IOException unavailable() { return new IOException("Legacy MCP business service unavailable"); }

    @Override public void close() { client.shutdownNow(); }
}
