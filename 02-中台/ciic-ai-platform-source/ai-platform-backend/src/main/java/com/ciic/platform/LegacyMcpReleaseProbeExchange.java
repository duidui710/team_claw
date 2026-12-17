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

/** Internal counterpart of the app-key exchange. Listeners must establish their own private
 * mTLS peer identities before invoking this module. No app-key fallback in either direction. */
final class LegacyMcpReleaseProbeExchange {
    private static final String ROOT="/mcp-servers/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX;
    private static final String MESSAGE="/messages?session_id=";
    private static final String HEX32="[a-f0-9]{32}";
    private static final String HEX64="[a-f0-9]{64}";
    private static final long TTL=Duration.ofSeconds(5).toNanos();
    private static final int CAPACITY=32;
    private final LegacyMcpProtectedReleaseBinding.Owner owner;
    private final LegacyMcpReleaseProbePermit permits;
    private final LegacyMcpReleaseProbeSessions sessions;
    private final LongSupplier clock;
    private final String sseSuffix;
    private final String targetGeneration;
    private final SecureRandom random=new SecureRandom();
    private final Map<String,Proof> proofs=new HashMap<>();

    LegacyMcpReleaseProbeExchange(LegacyMcpProtectedReleaseBinding.Owner owner,LegacyMcpReleaseProbePermit permits,
                                   LongSupplier clock) {
        this(owner,permits,clock,null);
    }

    LegacyMcpReleaseProbeExchange(LegacyMcpProtectedReleaseBinding.Owner owner,LegacyMcpReleaseProbePermit permits,
                                   LongSupplier clock,String targetGeneration) {
        if (targetGeneration!=null && !LegacyMcpPrivateHttp.validGeneration(targetGeneration))
            throw new IllegalArgumentException("Invalid legacy MCP preview owner generation");
        this.targetGeneration=targetGeneration;
        this.owner=Objects.requireNonNull(owner);
        this.permits=Objects.requireNonNull(permits);
        this.clock=Objects.requireNonNull(clock);
        var mount=owner.mount();
        this.sseSuffix=LegacyMcpRoute.read(mount.publicPath(),mount.upstreamPrefix(),mount.upstreamSsePath())
            .orElseThrow().sseSuffix();
        if (sseSuffix.startsWith("/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX)
                || publicProbe(mount.publicPath())) throw new IllegalArgumentException("Legacy MCP probe path overlaps formal mount");
        this.sessions=new LegacyMcpReleaseProbeSessions(mount.businessOrigin(),clock);
    }

    static boolean publicProbe(String rawTarget) {
        return rawTarget != null && rawTarget.startsWith(ROOT);
    }

    boolean privateProbe(String rawTarget) {
        return rawTarget != null && rawTarget.startsWith(owner.targetPrefix()+"/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX);
    }

    private record Target(String prefix,String publicTarget,String privateTarget) {}
    private record Proof(String method,Target target,LegacyMcpReleaseProbePermit.Decision decision,long expiresAt) {
        @Override public String toString(){return "Legacy MCP internal probe proof";}
    }
    record Open(URI target,LegacyMcpReleaseProbePermit.Decision decision) {
        @Override public String toString(){return "Legacy MCP internal probe stream admission";}
    }

    /** Both projection and verification must use this exact private rewrite for the reserved job. */
    static String targetPrefix(LegacyMcpProtectedReleaseBinding.Owner owner,String jobId) {
        var prefix=owner.targetPrefix()+"/"+LegacyMcpRevision.previewName(jobId);
        if (!LegacyMcpRoute.safePath(prefix)) throw LegacyMcpProtectedReleaseBinding.conflict();
        return prefix;
    }

    Optional<String> issue(String authority,String scheme,String method,String publicTarget,String authorization) {
        if (!owner.publicAuthority().equals(authority) || !"https".equals(scheme)) return Optional.empty();
        var target=fromPublic(method,publicTarget);
        if (target==null) return Optional.empty();
        var decision=current(target,authorization);
        if (decision.isEmpty() || ("POST".equals(method) && !sessions.hasSession(decision.get(),publicTarget)))
            return Optional.empty();
        synchronized(proofs){
            var now=clock.getAsLong();
            proofs.values().removeIf(p->now-p.expiresAt()>=0);
            if (proofs.size()>=CAPACITY) return Optional.empty();
            var nonce=new byte[32];
            String token;
            do { random.nextBytes(nonce); token=HexFormat.of().formatHex(nonce); }
            while(proofs.containsKey(token));
            proofs.put(token,new Proof(method,target,decision.get(),now+TTL));
            return Optional.of(token);
        }
    }

    Optional<Open> consumeGet(String targetAuthority,String privateTarget,String authorization,String proof) {
        return consume(targetAuthority,"GET",privateTarget,authorization,proof).map(p->new Open(
            owner.mount().businessOrigin().resolve(owner.mount().upstreamSsePath()),p.decision()));
    }

    /** The caller closes the registration with the upstream SSE and must check its permit while
     * relaying the internal response, terminating on expiry, revocation, or failed state reads. */
    LegacyMcpReleaseProbeSessions.Registration register(Open admitted,String endpointEvent) {
        return sessions.register(admitted.decision(),endpointEvent);
    }

    boolean stillOpen(Open admitted,String authorization) {
        var decision=admitted.decision();
        return authorize(decision.route().publicPrefix(),authorization)
            .filter(decision::equals).isPresent();
    }

    boolean wasWithdrawn(Open admitted) { return permits.wasWithdrawn(owner,admitted.decision()); }

    boolean recoveryPermitClosed(String jobId,String attempt) {
        return targetGeneration==null ? permits.recoveryClosed(owner,jobId,attempt)
            : permits.recoveryClosed(owner,jobId,attempt,targetGeneration);
    }

    boolean sessionsEmpty() { return sessions.isEmpty(); }

    Optional<LegacyMcpReleaseProbeSessions.Post> consumePost(String targetAuthority,String privateTarget,
                                                              String authorization,String proof,byte[] body) {
        return consume(targetAuthority,"POST",privateTarget,authorization,proof)
            .flatMap(p->sessions.authorizePost(p.decision(),p.target().publicTarget(),body));
    }

    private Optional<Proof> consume(String targetAuthority,String method,String privateTarget,String authorization,String token) {
        if (!targetAuthority().equals(targetAuthority) || token==null || !token.matches(HEX64)) return Optional.empty();
        final Proof proof;
        synchronized(proofs){proof=proofs.remove(token);}
        if (proof==null || !proof.method().equals(method) || !proof.target().privateTarget().equals(privateTarget)
                || clock.getAsLong()-proof.expiresAt()>=0) return Optional.empty();
        return current(proof.target(),authorization).filter(proof.decision()::equals)
            .filter(ignored->clock.getAsLong()-proof.expiresAt()<0).map(ignored->proof);
    }

    private Optional<LegacyMcpReleaseProbePermit.Decision> current(Target t,String authorization) {
        return authorize(t.prefix(),authorization);
    }

    private Optional<LegacyMcpReleaseProbePermit.Decision> authorize(String prefix,String authorization) {
        return targetGeneration==null ? permits.authorize(owner,owner.publicAuthority(),prefix,authorization)
            : permits.authorize(owner,owner.publicAuthority(),prefix,authorization,targetGeneration);
    }

    private Target fromPublic(String method,String path) {
        int cut=ROOT.length()+32;
        if (path==null || path.length()>256+MESSAGE.length()+64 || path.length()<=cut || !path.startsWith(ROOT) || !path.substring(ROOT.length(),cut).matches(HEX32))
            return null;
        var suffix=path.substring(cut);
        boolean get="GET".equals(method) && sseSuffix.equals(suffix);
        boolean post="POST".equals(method) && suffix.length()==MESSAGE.length()+64 && suffix.startsWith(MESSAGE) && suffix.substring(MESSAGE.length()).matches(HEX64);
        if (!get && !post) return null;
        var prefix=targetPrefix(owner,"release-"+path.substring(ROOT.length(),cut));
        if (get && !LegacyMcpRoute.safePath(prefix+suffix)) return null;
        return new Target(path.substring(0,cut),path,prefix+suffix);
    }

    private String targetAuthority(){return owner.target().host();}
}
