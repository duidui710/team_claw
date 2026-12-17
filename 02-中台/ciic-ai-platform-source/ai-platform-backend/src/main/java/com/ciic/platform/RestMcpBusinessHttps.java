package com.ciic.platform;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.impl.NoConnectionReuseStrategy;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** HTTPS dispatch for exact deployment-owned targets. Only the approved JSON arguments cross this seam.
 * Trust, address and business path are supplied by the owner, not resolved from the request or gateway. */
final class RestMcpBusinessHttps implements RestMcpGuardedCall.Business<RestMcpPrivateHttp.Response>, AutoCloseable {
    private static final int RESPONSE_LIMIT = 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();

    record Destination(RestMcpGuardedCall.Binding binding, String toolPath, InetAddress address, String authorization) {
        Destination(RestMcpGuardedCall.Binding binding, String toolPath, InetAddress address) {
            this(binding, toolPath, address, null);
        }
        Destination {
            if (binding == null || !"https".equals(binding.businessOrigin().getScheme())
                || !LegacyMcpRoute.safePath(toolPath) || address == null || address.isAnyLocalAddress()
                || address.isMulticastAddress() || authorization != null && !authorization.matches("[!-~](?:[ -~]{0,2046}[!-~])?")) throw new IllegalArgumentException("Invalid REST MCP HTTPS destination");
        }
        @Override public String toString() { return "Private REST MCP destination"; }
        URI uri() { return binding.businessOrigin().resolve(toolPath); }
        HttpHost host() {
            var origin = binding.businessOrigin();
            return new HttpHost("https", address, origin.getHost(), origin.getPort());
        }
    }

    private final Map<RestMcpGuardedCall.Binding, Destination> destinations;
    private final long maxNanos;
    private final CloseableHttpClient client;
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, work -> {
        var thread = new Thread(work, "rest-mcp-business-deadline");
        thread.setDaemon(true);
        return thread;
    });

    RestMcpBusinessHttps(List<Destination> verified, SSLContext trust, Duration timeout) {
        if (verified.isEmpty() || timeout.isNegative() || timeout.toMillis() < 1 || timeout.compareTo(Duration.ofSeconds(30)) > 0)
            throw new IllegalArgumentException("Invalid REST MCP business transport settings");
        var table = new HashMap<RestMcpGuardedCall.Binding, Destination>();
        for (var target : verified) if (table.putIfAbsent(target.binding(), target) != null)
            throw new IllegalArgumentException("Duplicate REST MCP HTTPS destination");
        destinations = Map.copyOf(table);
        maxNanos = timeout.toNanos();
        var limit = Timeout.ofMilliseconds(timeout.toMillis());
        var tls = ClientTlsStrategyBuilder.create().setSslContext(Objects.requireNonNull(trust))
            .setTlsVersions("TLSv1.3", "TLSv1.2").setHostVerificationPolicy(HostnameVerificationPolicy.BOTH).buildClassic();
        var sockets = PoolingHttpClientConnectionManagerBuilder.create().setTlsSocketStrategy(tls)
            .setConnectionFactory(ManagedHttpClientConnectionFactory.builder().http1Config(Http1Config.custom()
                .setMaxHeaderCount(64).setMaxLineLength(8192).build()).build())
            .setDnsResolver(new DnsResolver() {
                @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                    throw new UnknownHostException("REST MCP HTTPS dispatch has no DNS fallback");
                }
                @Override public String resolveCanonicalHostname(String host) { return host; }
            }).setMaxConnTotal(8).setMaxConnPerRoute(8)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(limit).setSocketTimeout(limit).build())
            .build();
        client = HttpClients.custom().setConnectionManager(sockets)
            .setConnectionReuseStrategy(NoConnectionReuseStrategy.INSTANCE)
            .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement().disableContentCompression()
            .disableAuthCaching().disableConnectionState()
            .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false).setProtocolUpgradeEnabled(false)
                .setHardCancellationEnabled(true).setResponseTimeout(limit).setConnectionRequestTimeout(limit).build()).build();
        deadlines.setRemoveOnCancelPolicy(true);
    }

    @Override public RestMcpPrivateHttp.Response post(RestMcpGuardedCall.Binding binding, URI uri, byte[] body)
        throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var destination = destinations.get(binding);
        if (destination == null || !destination.uri().equals(uri) || RestMcpGuardedCall.object(body) == null)
            throw new IOException("REST MCP business destination or arguments rejected");
        var request = new HttpUriRequestBase("POST", URI.create(destination.toolPath()));
        request.setHeader("Accept", "application/json");
        if (destination.authorization() != null) request.setHeader("Authorization", destination.authorization());
        request.setEntity(new ByteArrayEntity(body, ContentType.APPLICATION_JSON));
        long started = System.nanoTime();
        final java.util.concurrent.ScheduledFuture<?> abort;
        try { abort = deadlines.schedule((Runnable) request::cancel, maxNanos, TimeUnit.NANOSECONDS); }
        catch (java.util.concurrent.RejectedExecutionException closed) { throw unavailable(); }
        try {
            var raw = CloseableHttpResponse.adapt(client.executeOpen(destination.host(), request, null));
            try {
                var reply = read(raw);
                if (System.nanoTime() - started >= maxNanos) throw unavailable();
                return reply;
            } finally {
                // Do not drain a rejected or oversized response; close even when the peer keeps writing.
                raw.close(CloseMode.IMMEDIATE);
            }
        } catch (IOException | IllegalArgumentException | tools.jackson.core.JacksonException failed) {
            // Avoid exposing origin, certificates, bodies or tokens in surfaced errors.
            throw unavailable();
        } finally {
            abort.cancel(false);
        }
    }

    private static RestMcpPrivateHttp.Response read(CloseableHttpResponse raw) throws IOException {
        int status = raw.getCode();
        var entity = raw.getEntity();
        if (status < 200 || status >= 300 || raw.containsHeader("Content-Encoding")) throw unavailable();
        if (status == 204 || status == 205) {
            if (entity != null && entity.getContentLength() != 0) throw unavailable();
            return new RestMcpPrivateHttp.Response(status, new byte[0]);
        }
        var types = raw.getHeaders("Content-Type");
        if (entity == null || entity.getContentLength() > RESPONSE_LIMIT || types.length != 1 ||
            !types[0].getValue().strip().matches("(?i)application/json(?:\\s*;\\s*charset\\s*=\\s*(?:UTF-8|\"UTF-8\"))?"))
            throw unavailable();
        var bytes = entity.getContent().readNBytes(RESPONSE_LIMIT + 1);
        if (bytes.length == 0 || bytes.length > RESPONSE_LIMIT || JSON.readTree(bytes) == null) throw unavailable();
        return new RestMcpPrivateHttp.Response(status, bytes);
    }

    private static IOException unavailable() { return new IOException("REST MCP business HTTPS unavailable"); }

    @Override public void close() {
        client.close(CloseMode.IMMEDIATE);
        deadlines.shutdownNow();
    }
}
