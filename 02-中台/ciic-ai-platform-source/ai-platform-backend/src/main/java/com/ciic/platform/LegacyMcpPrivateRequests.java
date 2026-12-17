package com.ciic.platform;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Strict wire adapter for the separate private listeners. The listener must establish trustedPeer
 * from its deployment-authenticated transport, never from an HTTP header. It reads at most the
 * configured body limit before calling admit, so the final permission read follows body intake. */
final class LegacyMcpPrivateRequests implements LegacyMcpPrivateHttp.Requests {
    record Request(boolean trustedPeer, String method, String rawTarget, Map<String,List<String>> headers) {
        @Override public String toString() { return "Legacy MCP private HTTP request"; }
    }

    private final LegacyMcpGuardedExchange guard;
    private final LegacyMcpReleaseProbeExchange probe;
    private final String authorizerAuthority;
    private final String authorizerPath;

    LegacyMcpPrivateRequests(LegacyMcpGuardedExchange guard, String authorizerAuthority, String authorizerPath) {
        this(guard,authorizerAuthority,authorizerPath,null);
    }

    LegacyMcpPrivateRequests(LegacyMcpGuardedExchange guard, String authorizerAuthority, String authorizerPath,
                             LegacyMcpReleaseProbeExchange probe) {
        if (!LegacyMcpGuardedExchange.authority(authorizerAuthority) || !LegacyMcpRoute.safePath(authorizerPath)
                || "/".equals(authorizerPath)) throw new IllegalArgumentException("Invalid legacy MCP authorizer listener");
        this.guard = Objects.requireNonNull(guard);
        this.probe = probe;
        this.authorizerAuthority = authorizerAuthority;
        this.authorizerPath = authorizerPath;
    }

    @Override public Optional<String> issue(Request req) {
        if (!req.trustedPeer() || !"GET".equals(req.method()) || !authorizerPath.equals(req.rawTarget())
                || !bodyless(req)) return Optional.empty();
        try {
            if (!authorizerAuthority.equals(one(req,"host"))) return Optional.empty();
            String authority=one(req,"x-forwarded-host"), scheme=one(req,"x-forwarded-proto"),
                method=one(req,"x-forwarded-method"), target=one(req,"x-forwarded-uri"), auth=one(req,"authorization");
            if (LegacyMcpReleaseProbeExchange.publicProbe(target))
                return probe==null ? Optional.empty() : probe.issue(authority,scheme,method,target,auth);
            return guard.issue(authority,scheme,method,target,auth);
        } catch (AmbiguousHeader e) { return Optional.empty(); }
    }

    @Override public Optional<LegacyMcpGuardedExchange.Admission> admit(Request req, int boundedBodyLength) {
        if (isProbe(req)) return Optional.empty();
        try {
            if (!framed(req,boundedBodyLength,LegacyMcpBusinessTransport.MAX_JSON_BYTES)) return Optional.empty();
            // In particular, do not consult x-forwarded-host or x-forwarded-uri on this listener.
            return guard.consume(one(req,"host"),req.method(),req.rawTarget(),one(req,"authorization"),
                one(req,LegacyMcpGuardedExchange.PROOF_HEADER));
        } catch (AmbiguousHeader e) { return Optional.empty(); }
    }

    @Override public boolean isProbe(Request req) {
        return probe!=null && probe.privateProbe(req.rawTarget());
    }

    @Override public Optional<ProbeStream> admitProbeGet(Request req) {
        if (!isProbe(req) || !"GET".equals(req.method()) || !req.trustedPeer() || !bodyless(req)) return Optional.empty();
        try {
            String auth=one(req,"authorization");
            return probe.consumeGet(one(req,"host"),req.rawTarget(),auth,one(req,LegacyMcpGuardedExchange.PROOF_HEADER))
                .map(open->new ProbeStream(probe,open,auth));
        } catch (AmbiguousHeader e) { return Optional.empty(); }
    }

    @Override public Optional<LegacyMcpReleaseProbeSessions.Post> admitProbePost(Request req, byte[] body) {
        if (!isProbe(req) || !"POST".equals(req.method())) return Optional.empty();
        try {
            if (!framed(req,body.length,LegacyMcpProbeMessages.MAX_BYTES)) return Optional.empty();
            return probe.consumePost(one(req,"host"),req.rawTarget(),one(req,"authorization"),
                one(req,LegacyMcpGuardedExchange.PROOF_HEADER),body);
        } catch (AmbiguousHeader e) { return Optional.empty(); }
    }

    @Override public boolean recoveryPermitClosed(String jobId,String attempt) {
        return probe!=null && probe.recoveryPermitClosed(jobId,attempt);
    }

    @Override public boolean probeSessionsEmpty() { return probe!=null && probe.sessionsEmpty(); }

    record ProbeStream(LegacyMcpReleaseProbeExchange exchange, LegacyMcpReleaseProbeExchange.Open admission,
                       String authorization) {
        boolean current() { return exchange.stillOpen(admission,authorization); }
        boolean wasWithdrawn() { return exchange.wasWithdrawn(admission); }
        LegacyMcpSseRelay.Endpoint register(String event) { return exchange.register(admission,event); }
        @Override public String toString() { return "Legacy MCP internal probe stream"; }
    }

    private static boolean framed(Request req,int boundedBodyLength,int limit) {
        if (!req.trustedPeer() || present(req,"content-encoding")) return false;
        if ("GET".equals(req.method())) return boundedBodyLength==0 && bodyless(req);
        return "POST".equals(req.method()) && boundedBodyLength>0 && boundedBodyLength<=limit
            && json(one(req,"content-type")) && bodyFraming(req,boundedBodyLength);
    }

    private static boolean bodyless(Request req) {
        if (present(req,"transfer-encoding") || present(req,"content-encoding")) return false;
        try { return !present(req,"content-length") || "0".equals(one(req,"content-length")); }
        catch (AmbiguousHeader e) { return false; }
    }

    private static boolean bodyFraming(Request req, int length) {
        if (present(req,"transfer-encoding"))
            return !present(req,"content-length") && "chunked".equalsIgnoreCase(one(req,"transfer-encoding"));
        return Integer.toString(length).equals(one(req,"content-length"));
    }

    private static boolean json(String value) {
        return value != null && value.matches("(?i)application/json(?:\\s*;\\s*charset\\s*=\\s*(?:UTF-8|\"UTF-8\"))?");
    }

    private static boolean present(Request req, String name) {
        return req.headers().keySet().stream().anyMatch(name::equalsIgnoreCase);
    }

    private static String one(Request req, String name) {
        List<String> values = null;
        for (var field : req.headers().entrySet()) {
            if (!name.equalsIgnoreCase(field.getKey())) continue;
            if (values != null || field.getValue().size() != 1) throw new AmbiguousHeader();
            values = field.getValue();
        }
        if (values == null) return null;
        var value = values.getFirst();
        // Treat even a proxy-combined field as ambiguous. This wire format does not require commas.
        if (value == null || value.isEmpty() || value.length() > 2048 || value.chars().anyMatch(c -> c < 32 || c > 126 || c == ','))
            throw new AmbiguousHeader();
        return value;
    }

    private static final class AmbiguousHeader extends RuntimeException {}
}
