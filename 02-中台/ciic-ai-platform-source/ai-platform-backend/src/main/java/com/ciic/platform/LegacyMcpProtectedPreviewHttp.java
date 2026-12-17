package com.ciic.platform;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.databind.json.JsonMapper;

/** Connect to the exact two endpoints supplied by the deployment witness while holding Host,
 * TLS server name and certificate verification on the single separately declared public identity.
 * Use one short-lived instance per observed replica pair. No lookup or load-balanced fallback. */
final class LegacyMcpProtectedPreviewHttp implements LegacyMcpProtectedPreviewStage.Transport {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final Timeout IO=Timeout.ofSeconds(4);
    private static final String PREFIX="/mcp-servers/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX+"[a-f0-9]{32}";
    private final String authority;
    private final Map<URI,HttpHost> targets;
    private final CloseableHttpClient client;

    LegacyMcpProtectedPreviewHttp(String authority,List<URI> replicas,SSLContext trust) {
        if (!LegacyMcpGuardedExchange.authority(authority)||authority.contains("@")||trust==null||replicas.size()!=2) throw invalid();
        this.authority=authority;
        var host=URI.create("https://"+authority).getHost();
        if(host.endsWith(".")||host.matches("[0-9.]+")) throw invalid();
        var peers=new HashMap<URI,HttpHost>();
        for(var replica:replicas){
            if(!LegacyMcpRoute.origin(replica)||!"https".equals(replica.getScheme())||replica.getPort()<1) throw invalid();
            var target=new HttpHost("https",literal(replica.getHost()),host,replica.getPort());
            if(peers.containsValue(target)||peers.putIfAbsent(replica,target)!=null) throw invalid();
        }
        targets=Map.copyOf(peers);
        var tls=ClientTlsStrategyBuilder.create().setSslContext(trust).setTlsVersions("TLSv1.3","TLSv1.2")
            .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH).buildClassic();
        var connections=PoolingHttpClientConnectionManagerBuilder.create().setTlsSocketStrategy(tls)
            .setDnsResolver(new DnsResolver(){
                @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                    throw new UnknownHostException("Protected preview does not use DNS routing");
                }
                @Override public String resolveCanonicalHostname(String host){return host;}
            }).setMaxConnPerRoute(4).setMaxConnTotal(8)
            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(IO).setSocketTimeout(IO).build()).build();
        client=HttpClients.custom().setConnectionManager(connections).disableAutomaticRetries().disableRedirectHandling()
            .disableCookieManagement().disableContentCompression().disableAuthCaching().disableConnectionState()
            .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false).setResponseTimeout(IO)
                .setConnectionRequestTimeout(IO).build()).build();
    }

    static InetAddress literal(String value) {
        try {
            if (value.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")) {
                var pieces=value.split("\\.");var address=new byte[4];
                for(int i=0;i<4;i++) { int n=Integer.parseInt(pieces[i]); if(n>255)throw invalid();address[i]=(byte)n; }
                return InetAddress.getByAddress(address);
            }
            if(value.matches("\\[[0-9a-fA-F:]*:[0-9a-fA-F:]+]")) return InetAddress.getByName(value);
        } catch (UnknownHostException invalid) { throw invalid(); }
        throw invalid();
    }

    @Override public LegacyMcpProtectedPreviewProbe.Reply send(URI replica,String path,String authorization,Map<String,Object> document)
        throws IOException,InterruptedException {
        var target=targets.get(replica);
        if (target==null||path==null||authorization==null||!authorization.matches("Bearer mp-[A-Za-z0-9_-]{43}")
            ||(document==null? !path.matches(PREFIX+"/[A-Za-z0-9/._~-]+")||!LegacyMcpRoute.safePath(path)
                : !path.matches(PREFIX+"/messages\\?session_id=[a-f0-9]{64}"))) throw invalid();
        var request=new HttpUriRequestBase(document==null?"GET":"POST",URI.create(path));
        request.setHeader("Host",authority);
        request.setHeader("Authorization",authorization);
        request.setHeader("Accept",document==null?"text/event-stream":"application/json");
        if(document!=null){
            var checked=LegacyMcpProbeMessages.canonicalize(JSON.writeValueAsBytes(document)).orElseThrow(LegacyMcpProtectedPreviewHttp::invalid);
            request.setEntity(new ByteArrayEntity(checked,ContentType.APPLICATION_JSON));
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        // If a response leaves the verifier early, abort it rather than consuming an unbounded error/SSE body.
        var raw=CloseableHttpResponse.adapt(client.executeOpen(target,request,null));
        try {
            if (raw.containsHeader(LegacyMcpGuardedExchange.PROOF_HEADER)) throw new IOException("Unexpected private response header");
            if (document==null && raw.getCode()==200) {
                // Do not treat the socket closing on a close-delimited response as a clean end of the stream.
                // The stock gateway's HTTP/1.1 stream has a terminal chunk for the decoder to verify.
                var framing=raw.getHeaders("Transfer-Encoding");
                if(framing.length!=1 || !"chunked".equalsIgnoreCase(framing[0].getValue().strip())
                    || raw.containsHeader("Content-Length")) throw new IOException("Protected preview requires framed streaming");
            }
            var body=raw.getEntity()==null?InputStream.nullInputStream():raw.getEntity().getContent();
            return new LegacyMcpProtectedPreviewProbe.Reply(raw.getCode(), Arrays.stream(raw.getHeaders("Content-Type"))
                .map(Header::getValue).toList(),new FilterInputStream(body){
                    @Override public void close() { raw.close(CloseMode.IMMEDIATE); }
                });
        } catch(IOException|RuntimeException failed){raw.close(CloseMode.IMMEDIATE);throw failed;}
    }

    @Override public void close(){client.close(CloseMode.IMMEDIATE);}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid protected preview transport scope");}
}
