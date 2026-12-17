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

/** Owns the mapping created by an admitted SSE connection, on the instance that owns that
 * connection. A peer instance or a restarted process has no authority over the old mapping.
 * The reverse proxy must keep the registration only while the upstream SSE connection is live. */
final class LegacyMcpSessions {
    private static final String MESSAGES = "/messages?session_id=";
    private static final int TOKEN_BYTES = 32;
    private final LongSupplier nanoTime;
    private final long lifetimeNanos;
    private final SecureRandom entropy = new SecureRandom();
    private final int limit;
    private final Map<String, Entry> active = new HashMap<>();

    private record Entry(LegacyMcpCommittedAccess.Mount mount, LegacyMcpCommittedAccess.Decision owner,
                         URI target, long expiresAt) {}

    LegacyMcpSessions(LongSupplier nanoTime, Duration lifetime, int limit) {
        this.nanoTime = Objects.requireNonNull(nanoTime);
        if (lifetime.isNegative() || lifetime.isZero() || lifetime.compareTo(Duration.ofHours(24)) > 0
                || limit < 1 || limit > 100_000) throw new IllegalArgumentException("Invalid legacy MCP session limits");
        this.limit = limit;
        this.lifetimeNanos = lifetime.toNanos();
    }

    final class Registration implements LegacyMcpSseRelay.Endpoint {
        private final String path;
        private final Entry entry;

        private Registration(String path, Entry entry) { this.path = path; this.entry = entry; }
        @Override public String publicMessagePath() { return path; }

        @Override public void close() {
            synchronized (LegacyMcpSessions.this) { active.remove(path, entry); }
        }
    }

    /** Accept the endpoint event from an admitted, already-open upstream response. Neither this
     * endpoint nor the upstream origin may be taken from the external client's request. */
    synchronized Registration register(LegacyMcpCommittedAccess.Mount mount, LegacyMcpCommittedAccess.Decision owner,
                                       URI configuredOrigin, String endpointEvent) {
        if (!owner.route().publicPrefix().equals(mount.path())) throw invalid();
        String base = owner.route().upstreamPrefix().equals("/") ? "" : owner.route().upstreamPrefix();
        var target = LegacyMcpRoute.messageTarget(configuredOrigin, base, base + owner.route().sseSuffix(), endpointEvent);
        long now = nanoTime.getAsLong();
        active.values().removeIf(entry -> now - entry.expiresAt() >= 0);
        if (active.size() >= limit) throw new IllegalStateException("Legacy MCP session limit reached");
        String path;
        byte[] token = new byte[TOKEN_BYTES];
        do {
            entropy.nextBytes(token);
            path = mount.path() + MESSAGES + HexFormat.of().formatHex(token);
        } while (active.containsKey(path));
        var entry = new Entry(mount, owner, target, now + lifetimeNanos);
        active.put(path, entry);
        return new Registration(path, entry);
    }

    /** The caller must supply a fresh committed decision for this exact POST, not the GET's
     * earlier decision. Empty is a denial. No probe should re-create a retired connection. */
    synchronized Optional<URI> target(LegacyMcpCommittedAccess.Mount mount, LegacyMcpCommittedAccess.Decision caller,
                                      String exactMessageTarget) {
        if (exactMessageTarget == null || exactMessageTarget.length() != mount.path().length() + MESSAGES.length() + TOKEN_BYTES * 2
                || !exactMessageTarget.startsWith(mount.path() + MESSAGES)) return Optional.empty();
        var entry = active.get(exactMessageTarget);
        if (entry == null) return Optional.empty();
        if (nanoTime.getAsLong() - entry.expiresAt() >= 0) {
            active.remove(exactMessageTarget, entry);
            return Optional.empty();
        }
        return entry.mount().equals(mount) && entry.owner().equals(caller) ? Optional.of(entry.target()) : Optional.empty();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Legacy MCP message endpoint is not in the trusted upstream mount");
    }
}
