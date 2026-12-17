package com.ciic.platform;

import java.io.IOException;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One independent guard process owns both listeners and dispatch. The stock translator is only a conduit:
 * neither its headers nor its configured destination, request body, or connection authorizes business I/O. */
final class RestMcpGuardedCall {
    static final String PROOF_HEADER = "X-Platform-Rest-Mcp-Proof";
    static final int MAX_BODY = 64 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    /** Verified deployment data, never reconstructed from an HTTP caller's headers. Changing the native
     * destination, trust roots, fixed credential or receiver identity invalidates targetVersion. */
    record Binding(String receiver, String targetVersion, String sourceId, String ingress,
                   String protectedAuthority, String protectedPath, URI businessOrigin) {
        Binding {
            if (receiver == null || !receiver.matches("[0-9a-f]{64}") || targetVersion == null
                || !targetVersion.matches("[0-9a-f]{64}") || sourceId == null || !sourceId.matches("[A-Za-z0-9_-]{1,64}")
                || ingress == null || !ingress.matches("platform-mcpmember-[0-9a-f]{24}")
                || !LegacyMcpGuardedExchange.authority(protectedAuthority) || !LegacyMcpRoute.safePath(protectedPath)
                || !LegacyMcpRoute.origin(businessOrigin)) throw new IllegalArgumentException("Invalid REST MCP target binding");
        }
    }

    @FunctionalInterface interface CurrentBinding {
        // Must be a current independent binding for this exact frozen decision, or empty on missing/drifted data.
        Optional<Binding> read(RestMcpCommittedAccess.Decision decision);
    }

    @FunctionalInterface interface Business<T> {
        // Execute exactly this approved POST. Do not forward input headers, override the target, follow redirects, or retry.
        T post(Binding target, URI uri, byte[] body) throws IOException, InterruptedException;
    }

    private record Pending(RestMcpCommittedAccess.Decision decision, Binding target, String fingerprint,
                           byte[] approvedBody, long deadline) {}

    private final RestMcpCommittedAccess access;
    private final RestMcpCommittedAccess.Mount mount;
    private final CurrentBinding binding;
    private final String receiver;
    private final LongSupplier clock;
    private final long ttl;
    private final int capacity;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Pending> pending = new HashMap<>();

    RestMcpGuardedCall(RestMcpCommittedAccess access, RestMcpCommittedAccess.Mount mount,
                       CurrentBinding binding, String receiver) {
        this(access, mount, binding, receiver, System::nanoTime, Duration.ofSeconds(8), 128);
    }

    RestMcpGuardedCall(RestMcpCommittedAccess access, RestMcpCommittedAccess.Mount mount,
                       CurrentBinding binding, String receiver, LongSupplier clock, Duration ttl, int capacity) {
        if (receiver == null || !receiver.matches("[0-9a-f]{64}") || ttl.isZero() || ttl.isNegative()
            || ttl.compareTo(Duration.ofSeconds(30)) > 0 || capacity < 1 || capacity > 128)
            throw new IllegalArgumentException("Invalid REST MCP proof settings");
        this.access = Objects.requireNonNull(access);
        this.mount = Objects.requireNonNull(mount);
        this.binding = Objects.requireNonNull(binding);
        this.receiver = receiver;
        this.clock = Objects.requireNonNull(clock);
        this.ttl = ttl.toNanos();
        this.capacity = capacity;
    }

    /** Only the configured public entry listener calls this after parsing a single tools/call. The raw
     * application key never appears in the proof, pending store, target-facing request or business request. */
    Optional<String> issue(String key, String tool, byte[] args) {
        var fingerprint = access.fingerprint(key);
        var body = object(args);
        if (fingerprint.isEmpty() || body == null) return Optional.empty();
        var decision = access.recheck(mount, fingerprint.get(), tool);
        if (decision.isEmpty() || !validArguments(decision.get(), body)) return Optional.empty();
        var target = current(decision.get());
        if (target.isEmpty()) return Optional.empty();
        // Serialize the approved parse, not a caller-owned byte array or a translator's later body.
        byte[] approved = JSON.writeValueAsBytes(body);
        if (approved.length > MAX_BODY) return Optional.empty();
        synchronized (pending) {
            long now = clock.getAsLong();
            pending.values().removeIf(entry -> now - entry.deadline() >= 0);
            if (pending.size() >= capacity) return Optional.empty();
            byte[] bytes = new byte[32];
            String proof;
            do { random.nextBytes(bytes); proof = HexFormat.of().formatHex(bytes); }
            while (pending.containsKey(proof));
            pending.put(proof, new Pending(decision.get(), target.get(), fingerprint.get(), approved, now + ttl));
            return Optional.of(proof);
        }
    }

    /** Called by the guard's protected target listener with its actual authority/path and a single proof
     * header; not forwarded routing metadata. Spending precedes re-evaluation and cannot be retried. */
    <T> Optional<T> execute(String authority, String path, String method, String proof, byte[] translatedBody,
                            Business<T> business) throws IOException, InterruptedException {
        if (!"POST".equals(method) || proof == null || !proof.matches("[0-9a-f]{64}")) return Optional.empty();
        Pending call;
        synchronized (pending) { call = pending.remove(proof); }
        if (call == null || expired(call) || !call.target().protectedAuthority().equals(authority)
            || !call.target().protectedPath().equals(path) || !same(object(call.approvedBody()), object(translatedBody))) return Optional.empty();
        var live = access.recheck(mount, call.fingerprint(), call.decision().member().wireToolName());
        if (live.isEmpty() || !live.get().equals(call.decision())) return Optional.empty();
        var target = current(live.get());
        if (target.isEmpty() || !target.get().equals(call.target()) || expired(call)) return Optional.empty();
        var uri = target.get().businessOrigin().resolve(live.get().member().tool().path());
        return Optional.of(business.post(target.get(), uri, call.approvedBody().clone()));
    }

    String receiver() { return receiver; }
    String publicPath() { return mount.path(); }

    /** Discovery does not issue a proof and must not depend on a client-selected tool name. */
    boolean permitsDiscovery(String key, String deploymentTool) {
        return access.authorize(mount, key, deploymentTool).flatMap(this::current).isPresent();
    }

    private boolean expired(Pending call) { return clock.getAsLong() - call.deadline() >= 0; }

    private Optional<Binding> current(RestMcpCommittedAccess.Decision decision) {
        return binding.read(decision).filter(value -> receiver.equals(value.receiver())
            && decision.member().ingress().equals(value.ingress()) && decision.member().sourceId().equals(value.sourceId()));
    }

    static JsonNode object(byte[] data) {
        if (data == null || data.length == 0 || data.length > MAX_BODY) return null;
        try {
            var value = JSON.readTree(data);
            return value != null && value.isObject() && bounded(value, 0) ? value : null;
        } catch (tools.jackson.core.JacksonException invalid) { return null; }
    }

    private static boolean bounded(JsonNode value, int depth) {
        if (depth > 48) return false;
        for (var item : value) if (!bounded(item, depth + 1)) return false;
        return true;
    }

    // JSON object order and number representation vary across Java and the official Go formatter.
    // Never accept numeric rounding, extra keys, array reordering, or a changed argument type.
    private static boolean same(JsonNode approved, JsonNode translated) {
        if (approved == null || translated == null) return false;
        if (approved.isNumber()) return translated.isNumber() && approved.decimalValue().compareTo(translated.decimalValue()) == 0;
        if (approved.isObject()) {
            return translated.isObject() && approved.size() == translated.size()
                && approved.properties().stream().allMatch(p -> same(p.getValue(), translated.get(p.getKey())));
        }
        if (approved.isArray()) {
            if (!translated.isArray() || approved.size() != translated.size()) return false;
            for (int i = 0; i < approved.size(); i++) if (!same(approved.get(i), translated.get(i))) return false;
            return true;
        }
        return approved.equals(translated);
    }

    private static boolean validArguments(RestMcpCommittedAccess.Decision decision, JsonNode body) {
        int supplied = 0;
        for (var field : decision.member().tool().arguments()) {
            var value = body.get(field.name());
            if (value == null) {
                if (Boolean.TRUE.equals(field.required())) return false;
                continue;
            }
            boolean typeMatches = switch (field.type()) {
                case "string" -> value.isTextual();
                case "integer" -> value.isIntegralNumber();
                case "number" -> value.isNumber();
                case "boolean" -> value.isBoolean();
                case "object" -> value.isObject();
                case "array" -> value.isArray();
                default -> false;
            };
            if (!typeMatches) return false;
            supplied++;
        }
        return supplied == body.size();
    }
}
