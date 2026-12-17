package com.ciic.platform;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.impl.NoConnectionReuseStrategy;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Inbound receipts alone are not trusted: query both actual, separately pinned TLS listeners with one nonce. */
final class RestMcpOwnerAttestation {
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    private static final int MAX_RESPONSE = 4096;
    private static final SecureRandom RANDOM = new SecureRandom();

    record Endpoint(String authority, InetAddress ip, String leafPin) {
        Endpoint {
            if (!LegacyMcpGuardedExchange.authority(authority) || ip == null || ip.isAnyLocalAddress() || ip.isMulticastAddress()
                || !pin(leafPin)) throw new IllegalArgumentException("Invalid private REST MCP endpoint");
        }
        HttpHost host() {
            var uri = URI.create("https://"+authority);
            return new HttpHost("https",ip,uri.getHost(),uri.getPort());
        }
    }
    record Verified(String jobId,String interfaceId,String configDigest,String manifestDigest,String generation,String ownerConfigDigest,
                    String issuerPin,String targetPin,Set<String> gatewayPins,String issuePath,
                    RestMcpDeploymentWitness.IssuerRoute issuerRoute) {
        Verified withIssuerRoute(RestMcpDeploymentWitness.IssuerRoute route) {
            return new Verified(jobId,interfaceId,configDigest,manifestDigest,generation,ownerConfigDigest,issuerPin,targetPin,gatewayPins,issuePath,route);
        }
    }

    static Verified verify(RestMcpDeploymentStore.Claimed claim, SSLContext observer, Endpoint issuer, Endpoint target,
                           Set<String> peers) throws IOException {
        if (issuer.leafPin().equals(target.leafPin()) || peers == null || peers.isEmpty() || peers.size() > 16
            || peers.stream().anyMatch(p -> !pin(p) || p.equals(issuer.leafPin()) || p.equals(target.leafPin()))) throw unavailable();
        var nonceBytes = new byte[32];
        RANDOM.nextBytes(nonceBytes);
        var nonce = HexFormat.of().formatHex(nonceBytes);
        var first = read(observer,issuer,nonce);
        var second = read(observer,target,nonce);
        var release = claim.request().enrollment().release();
        for (var reply : new RestMcpOwnerProcess.Receipt[]{first,second}) {
            if (reply == null || !nonce.equals(reply.nonce()) || !claim.request().jobId().equals(reply.jobId())
                || !release.interfaceId().equals(reply.interfaceId()) || !release.configurationDigest().equals(reply.configurationDigest())
                || !claim.manifestDigest().equals(reply.manifestDigest()) || !pin(reply.generation()) || !pin(reply.ownerConfigDigest())
                || !issuer.leafPin().equals(reply.issuerPin()) || !target.leafPin().equals(reply.targetPin())
                || !peers.equals(reply.gatewayPins()) || !LegacyMcpRoute.safePath(reply.issuePath())) throw unavailable();
        }
        if (!"issuer".equals(first.listener()) || !"target".equals(second.listener())
            || !first.generation().equals(second.generation()) || !first.ownerConfigDigest().equals(second.ownerConfigDigest())
            || !first.issuePath().equals(second.issuePath())) throw unavailable();
        return new Verified(first.jobId(),first.interfaceId(),first.configurationDigest(),first.manifestDigest(),first.generation(),
            first.ownerConfigDigest(),first.issuerPin(),first.targetPin(),Set.copyOf(peers),first.issuePath(),null);
    }

    private static RestMcpOwnerProcess.Receipt read(SSLContext observer, Endpoint endpoint, String nonce) throws IOException {
        var timer = new ScheduledThreadPoolExecutor(1, Thread.ofVirtual().factory());
        var limit = Timeout.ofSeconds(3);
        var tls = ClientTlsStrategyBuilder.create().setSslContext(observer).setTlsVersions("TLSv1.3","TLSv1.2")
            .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH).buildClassic();
        var manager = PoolingHttpClientConnectionManagerBuilder.create().setTlsSocketStrategy(tls)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(limit).setSocketTimeout(limit).build()).build();
        try (var client = HttpClients.custom().setConnectionManager(manager).setConnectionReuseStrategy(NoConnectionReuseStrategy.INSTANCE)
            .disableRedirectHandling().disableAutomaticRetries().disableAuthCaching().disableContentCompression().disableCookieManagement()
            .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(limit).setConnectionRequestTimeout(limit)
                .setAuthenticationEnabled(false).setProtocolUpgradeEnabled(false).setHardCancellationEnabled(true).build()).build()) {
            var context=HttpClientContext.create();
            var request=new HttpGet(RestMcpPrivateHttp.READINESS_PREFIX+nonce);
            request.setHeader("Host",endpoint.authority());
            var abort=timer.schedule((Runnable)request::cancel,4,TimeUnit.SECONDS);
            try {
                var response=CloseableHttpResponse.adapt(client.executeOpen(endpoint.host(),request,context));
                try {
                    var actual = context.getSSLSession();
                    if (actual == null || !MessageDigest.isEqual(HexFormat.of().parseHex(endpoint.leafPin()),
                        MessageDigest.getInstance("SHA-256").digest(actual.getPeerCertificates()[0].getEncoded()))) throw unavailable();
                    var types=response.getHeaders("Content-Type");
                    var entity=response.getEntity();
                    if (response.getCode()!=200 || types.length != 1 || !"application/json".equals(types[0].getValue())
                        || response.containsHeader("Content-Encoding") || entity == null
                        || entity.getContentLength()>MAX_RESPONSE) throw unavailable();
                    byte[] bytes=entity.getContent().readNBytes(MAX_RESPONSE+1);
                    if (bytes.length==0 || bytes.length>MAX_RESPONSE) throw unavailable();
                    return JSON.readValue(bytes,RestMcpOwnerProcess.Receipt.class);
                } finally { response.close(CloseMode.IMMEDIATE); }
            } finally { abort.cancel(false); }
        } catch (Exception failure) { throw unavailable(); }
        finally { timer.shutdownNow(); }
    }

    private static boolean pin(String candidate) { return candidate != null && candidate.matches("[0-9a-f]{64}"); }
    private static IOException unavailable() { return new IOException("Private REST MCP deployment attestation unavailable or mismatched"); }
}
