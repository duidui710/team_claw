package com.ciic.platform;

import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Process-local reverse index for the internal dialogue only. It cannot resolve an application
 * session. POST needs a fresh committed permit decision and an allowlisted, canonical message. */
final class LegacyMcpReleaseProbeSessions {
    private static final String MESSAGES = "/messages?session_id=";
    private static final long LIFETIME = Duration.ofSeconds(90).toNanos();
    private static final int MAX_SESSIONS = 8;
    private final URI origin;
    private final LongSupplier nanoTime;
    private final SecureRandom random = new SecureRandom();
    private final Map<String,LiveStream> streams = new HashMap<>();

    LegacyMcpReleaseProbeSessions(URI origin, LongSupplier nanoTime) {
        if (!LegacyMcpRoute.origin(origin) || !"https".equals(origin.getScheme())) throw invalid();
        this.origin=origin;
        this.nanoTime=Objects.requireNonNull(nanoTime);
    }

    private record LiveStream(LegacyMcpReleaseProbePermit.Decision permit, URI target, long expiresAt) {
        @Override public String toString() { return "Legacy MCP internal probe stream"; }
    }

    /** Only created for an already authorized GET with an open, verified upstream event stream. */
    synchronized Registration register(LegacyMcpReleaseProbePermit.Decision permit, String endpointEvent) {
        if (permit==null || !permit.jobId().matches("release-[0-9a-f]{32}")
                || !("/mcp-servers/"+LegacyMcpRevision.previewName(permit.jobId())).equals(permit.route().publicPrefix()))
            throw invalid();
        var route=permit.route();
        String base="/".equals(route.upstreamPrefix())?"":route.upstreamPrefix();
        var target=LegacyMcpRoute.messageTarget(origin,base,base+route.sseSuffix(),endpointEvent);
        long now=nanoTime.getAsLong();
        streams.values().removeIf(stream->now-stream.expiresAt()>=0);
        if (streams.size()>=MAX_SESSIONS) throw new IllegalStateException("Legacy MCP internal session limit reached");
        byte[] bytes=new byte[32];
        String path;
        do {
            random.nextBytes(bytes);
            path=route.publicPrefix()+MESSAGES+HexFormat.of().formatHex(bytes);
        } while (streams.containsKey(path));
        var stream=new LiveStream(permit,target,now+LIFETIME);
        streams.put(path,stream);
        return new Registration(path,stream);
    }

    /** Called after reading the bounded POST and rechecking the permitted job and owner in SQL.
     * A malformed message is not forwarded, even when the session is live. It may not be retried
     * against the application exchange. The caller must send the canonical body, never raw input. */
    synchronized Optional<Post> authorizePost(LegacyMcpReleaseProbePermit.Decision current, String path, byte[] message) {
        var stream=find(current,path);
        return stream==null ? Optional.empty() : LegacyMcpProbeMessages.canonicalize(message)
            .map(body->new Post(stream.target(),body));
    }

    synchronized boolean isEmpty() { return streams.isEmpty(); }

    synchronized boolean hasSession(LegacyMcpReleaseProbePermit.Decision current,String path) {
        return find(current,path)!=null;
    }

    private LiveStream find(LegacyMcpReleaseProbePermit.Decision current,String path) {
        if (current==null || path==null) return null;
        var stream=streams.get(path);
        if (stream==null || !stream.permit().equals(current)) return null;
        if (nanoTime.getAsLong()-stream.expiresAt()>=0) {
            streams.remove(path,stream);
            return null;
        }
        return stream;
    }

    record Post(URI target, byte[] body) {
        Post { body=body.clone(); }
        @Override public byte[] body() { return body.clone(); }
        @Override public String toString() { return "Legacy MCP internal probe POST"; }
    }

    final class Registration implements LegacyMcpSseRelay.Endpoint {
        private final String path;
        private final LiveStream stream;
        private Registration(String path,LiveStream stream) { this.path=path; this.stream=stream; }
        @Override public String publicMessagePath() { return path; }
        @Override public void close() {
            synchronized (LegacyMcpReleaseProbeSessions.this) { streams.remove(path,stream); }
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid legacy MCP internal probe stream");
    }
}
