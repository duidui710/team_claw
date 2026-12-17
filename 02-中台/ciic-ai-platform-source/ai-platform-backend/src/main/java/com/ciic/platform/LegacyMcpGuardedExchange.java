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

/** The auth listener and protected target listener for one trusted deployment mount must use the
 * same instance. The caller supplies actual HTTP request target/authority at the target, not
 * forwarded headers. Only the independently rechecked admission may be used to contact the business. */
final class LegacyMcpGuardedExchange {
    static final String PROOF_HEADER = "X-Platform-Legacy-Mcp-Proof";
    private static final String MESSAGE = "/messages?session_id=";
    private static final String TICKET = "[0-9a-f]{64}";
    private static final String APPLICATION_AUTH = "Bearer sk-[A-Za-z0-9_-]{43}";

    record Deployment(LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route,
                      String publicAuthority, String targetAuthority, String targetPrefix, URI businessOrigin) {
        Deployment {
            if (mount == null || route == null || !mount.path().equals(route.publicPrefix())
                || !LegacyMcpRoute.read(mount.path(), route.upstreamPrefix(),
                    businessBase(route.upstreamPrefix()) + route.sseSuffix()).filter(route::equals).isPresent()
                || !authority(publicAuthority) || !authority(targetAuthority)
                || !LegacyMcpRoute.safePath(targetPrefix) || !LegacyMcpRoute.safePath(targetPrefix + route.sseSuffix())
                || targetPrefix.endsWith("/") || !LegacyMcpRoute.origin(businessOrigin)) {
                throw new IllegalArgumentException("Invalid protected legacy MCP deployment");
            }
        }
    }

    @FunctionalInterface interface CurrentAccess {
        Optional<LegacyMcpCommittedAccess.Decision> authorize(LegacyMcpCommittedAccess.Mount mount, String key);
    }

    record Admission(URI businessTarget, LegacyMcpCommittedAccess.Decision decision) {
        @Override public String toString() { return "Legacy MCP forwarding admission"; }
    }

    private record Ticket(String method, String protectedTarget, String publicTarget,
                          LegacyMcpCommittedAccess.Decision owner, long expiresAt) {}
    private record Target(String protectedTarget, String publicTarget) {}

    private final CurrentAccess access;
    private final LegacyMcpSessions sessions;
    private final Deployment deployment;
    private final LongSupplier clock;
    private final long ttl;
    private final int capacity;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Ticket> pending = new HashMap<>();

    LegacyMcpGuardedExchange(LegacyMcpCommittedAccess access, LegacyMcpSessions sessions, Deployment deployment) {
        this(access::authorize, sessions, deployment, System::nanoTime, Duration.ofSeconds(8), 4096);
    }

    LegacyMcpGuardedExchange(CurrentAccess access, LegacyMcpSessions sessions, Deployment deployment,
                             LongSupplier clock, Duration ttl, int capacity) {
        if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofSeconds(30)) > 0 || capacity < 1 || capacity > 10_000)
            throw new IllegalArgumentException("Invalid legacy MCP proof limits");
        this.access = Objects.requireNonNull(access);
        this.sessions = Objects.requireNonNull(sessions);
        this.deployment = Objects.requireNonNull(deployment);
        this.clock = Objects.requireNonNull(clock);
        this.ttl = ttl.toNanos();
        this.capacity = capacity;
    }

    /** Called only by the private auth listener. The caller must accept a single value per header. */
    Optional<String> issue(String authority, String scheme, String method, String publicTarget, String authorization) {
        if (!deployment.publicAuthority().equals(authority) || !"https".equals(scheme)) return Optional.empty();
        var target = fromPublic(method, publicTarget);
        if (target == null) return Optional.empty();
        var owner = current(authorization);
        if (owner.isEmpty() || businessTarget(method, target.publicTarget(), owner.get()).isEmpty()) return Optional.empty();
        synchronized (pending) {
            long now = clock.getAsLong();
            pending.values().removeIf(entry -> now - entry.expiresAt() >= 0);
            if (pending.size() >= capacity) return Optional.empty();
            byte[] nonce = new byte[32];
            String token;
            do { random.nextBytes(nonce); token = HexFormat.of().formatHex(nonce); }
            while (pending.containsKey(token));
            pending.put(token, new Ticket(method, target.protectedTarget(), target.publicTarget(), owner.get(), now + ttl));
            return Optional.of(token);
        }
    }

    /** The token is spent before rechecking current committed state, including on state-source failure.
     * Authorization is used only locally and is never returned to the business transport. */
    Optional<Admission> consume(String authority, String method, String rawTarget, String authorization, String proof) {
        if (!deployment.targetAuthority().equals(authority) || proof == null || !proof.matches(TICKET)) return Optional.empty();
        final Ticket ticket;
        synchronized (pending) { ticket = pending.remove(proof); }
        if (ticket == null || !ticket.method().equals(method) || !ticket.protectedTarget().equals(rawTarget)
            || clock.getAsLong() - ticket.expiresAt() >= 0) return Optional.empty();
        var owner = current(authorization).filter(ticket.owner()::equals);
        if (owner.isEmpty() || clock.getAsLong() - ticket.expiresAt() >= 0) return Optional.empty();
        return businessTarget(method, ticket.publicTarget(), owner.get()).map(path -> new Admission(path, owner.get()));
    }

    // Avoid forwarding any original headers, even those that look like platform identity. The transport
    // authenticates the already-fixed business origin separately, with deployment-owned credentials.
    private Optional<LegacyMcpCommittedAccess.Decision> current(String authorization) {
        if (authorization == null || !authorization.matches(APPLICATION_AUTH)) return Optional.empty();
        return access.authorize(deployment.mount(), authorization.substring("Bearer ".length()))
            .filter(owner -> deployment.route().equals(owner.route()));
    }

    private Target fromPublic(String method, String path) {
        if (path == null) return null;
        String prefix = deployment.mount().path();
        if ("GET".equals(method) && deployment.route().publicSsePath().equals(path)) {
            return new Target(deployment.targetPrefix() + deployment.route().sseSuffix(), path);
        }
        String messages = prefix + MESSAGE;
        if ("POST".equals(method) && path.length() == messages.length() + 64 && path.startsWith(messages)
            && path.substring(messages.length()).matches(TICKET)) {
            return new Target(deployment.targetPrefix() + path.substring(prefix.length()), path);
        }
        return null;
    }

    private Optional<URI> businessTarget(String method, String publicPath, LegacyMcpCommittedAccess.Decision owner) {
        if ("GET".equals(method)) {
            String path = businessBase(deployment.route().upstreamPrefix()) + deployment.route().sseSuffix();
            return Optional.of(deployment.businessOrigin().resolve(path));
        }
        return sessions.target(deployment.mount(), owner, publicPath);
    }

    private static String businessBase(String prefix) { return "/".equals(prefix) ? "" : prefix; }

    static boolean authority(String value) {
        if (value == null || value.length() > 259 || !value.matches("[a-z0-9.-]+(?::[1-9][0-9]{0,4})?")) return false;
        try { return LegacyMcpRoute.origin(URI.create("https://" + value)); }
        catch (IllegalArgumentException invalid) { return false; }
    }
}
