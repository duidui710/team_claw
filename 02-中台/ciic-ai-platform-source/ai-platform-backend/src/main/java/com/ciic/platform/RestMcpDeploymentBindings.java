package com.ciic.platform;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Operator-mounted deployment registration shared by release preparation and the private guard.
 * This is expected deployment data, not proof that any listener or gateway replica is live or admitted. */
final class RestMcpDeploymentBindings implements RestMcpAggregateStage.ProtectedBindings, RestMcpGuardedCall.CurrentBinding {
    private static final int MAX_FILE = 512 * 1024;
    private static final int MAX_RELEASES = 32;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();

    record Release(String capabilityId, String revisionId, String interfaceId, String configurationDigest, String entryIngress) {
        Release {
            if (!matches(capabilityId, "cap-[0-9a-f]{32}") || !matches(revisionId, "revision-[0-9a-f]{32}")
                || !matches(interfaceId, "interface-[0-9a-f]{32}") || !digest(configurationDigest)
                || !matches(entryIngress, "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
                || entryIngress.startsWith("platform-mcpmember-")) throw invalid();
        }
    }

    record Document(String receiver, String authority, List<Enrollment> releases) {}
    record Enrollment(Release release, List<Tool> tools) {}
    record Tool(String ingress, String wireName, String sourceId, String businessOrigin, String businessPath,
                Boolean fixedAuthorization) {
        Tool(String ingress, String wireName, String sourceId, String businessOrigin, String businessPath) {
            this(ingress, wireName, sourceId, businessOrigin, businessPath, false);
        }
    }
    private record Registered(Tool tool, RestMcpGuardedCall.Binding binding) {
        RestMcpGuardedCall.Binding match(RestMcpAggregateProjection.Member member) {
            return tool.sourceId().equals(member.sourceId()) && tool.wireName().equals(member.wireToolName())
                && tool.businessPath().equals(member.tool().path()) && ("/" + tool.ingress()).equals(member.path())
                ? binding : null;
        }
    }

    private final Path file;
    private final String pin;

    RestMcpDeploymentBindings(Path file, String pin) {
        if (file == null || !file.isAbsolute() || !file.equals(file.normalize()) || !digest(pin)) throw invalid();
        this.file = file;
        this.pin = pin;
    }

    @Override public Function<RestMcpAggregateProjection.Member, RestMcpGuardedCall.Binding> forRelease(Release release) {
        var registered = read().getOrDefault(release, Map.of());
        return member -> {
            var entry = registered.get(member.ingress());
            return entry == null ? null : entry.match(member);
        };
    }

    @Override public Optional<RestMcpGuardedCall.Binding> read(RestMcpCommittedAccess.Decision decision) {
        var mount = decision.mount();
        var release = new Release(mount.capabilityId(), mount.revisionId(), mount.interfaceId(),
            decision.configurationDigest(), mount.entryIngress());
        return Optional.ofNullable(forRelease(release).apply(decision.member()));
    }

    private Map<Release, Map<String, Registered>> read() {
        try {
            if (!Files.isRegularFile(file)) return Map.of();
            byte[] bytes;
            try (var stream = Files.newInputStream(file)) { bytes = stream.readNBytes(MAX_FILE + 1); }
            // Hash and parse the exact same bytes, including when an atomic mount update races this read.
            if (bytes.length == 0 || bytes.length > MAX_FILE || !pin.equals(CallContents.sha(bytes))) return Map.of();
            return compile(JSON.treeToValue(JSON.readTree(bytes), Document.class), pin);
        } catch (IOException | RuntimeException invalid) {
            // No target or registration details in market errors or private responses.
            return Map.of();
        }
    }

    static RestMcpAggregateStage.ProtectedBindings protectedBindings(Enrollment enrollment, String peer, String authority, String generation) {
        var scope = enrollment.release();
        var entries = compile(new Document(peer, authority, List.of(enrollment)), generation).get(scope);
        return release -> member -> {
            var value = scope.equals(release) ? entries.get(member.ingress()) : null;
            return value == null ? null : value.match(member);
        };
    }

    static RestMcpGuardedCall.CurrentBinding frozen(Enrollment enrollment, String peer, String authority, String generation) {
        var bindings = protectedBindings(enrollment, peer, authority, generation);
        return decision -> {
            var mount = decision.mount();
            var observed = new Release(mount.capabilityId(), mount.revisionId(), mount.interfaceId(),
                decision.configurationDigest(), mount.entryIngress());
            return Optional.ofNullable(bindings.forRelease(observed).apply(decision.member()));
        };
    }

    static RestMcpGuardedCall.Binding newBinding(String peer, String authority, String generation, Tool tool) {
        if (!digest(generation)) throw invalid();
        var version = CallContents.sha(("rest-mcp-deployment-v1\n" + generation + "\n" + tool.ingress())
            .getBytes(StandardCharsets.US_ASCII));
        return new RestMcpGuardedCall.Binding(peer, version, tool.sourceId(), tool.ingress(), authority,
            "/redeem/" + tool.ingress(), URI.create(tool.businessOrigin()));
    }

    private static Map<Release, Map<String, Registered>> compile(Document document, String generation) {
        if (document == null || !digest(document.receiver()) || !LegacyMcpGuardedExchange.authority(document.authority())
            || document.releases() == null || document.releases().isEmpty() || document.releases().size() > MAX_RELEASES) throw invalid();
        var releases = new HashMap<Release, Map<String, Registered>>();
        var scopes = new HashSet<List<String>>();
        var ingressNames = new HashSet<String>();
        for (var enrollment : document.releases()) {
            var release = Objects.requireNonNull(enrollment.release());
            if (!scopes.add(List.of(release.capabilityId(), release.revisionId(), release.interfaceId()))) throw invalid();
            if (enrollment.tools() == null || enrollment.tools().size() < 2
                || enrollment.tools().size() > McpRestNative.MAX_TOOLS) throw invalid();
            var tools = new HashMap<String, Registered>();
            var wireNames = new HashSet<String>();
            var sources = new HashSet<String>();
            for (var tool : enrollment.tools()) {
                if (!matches(tool.ingress(), "platform-mcpmember-[0-9a-f]{24}") || !ingressNames.add(tool.ingress())
                    || !matches(tool.wireName(), "rest-[0-9a-f]{24}___[A-Za-z][A-Za-z0-9_.-]{0,63}")
                    || !wireNames.add(tool.wireName()) || !LegacyMcpRoute.safePath(tool.businessPath())
                    || tool.fixedAuthorization() == null) throw invalid();
                var binding = newBinding(document.receiver(), document.authority(), generation, tool);
                sources.add(tool.sourceId());
                tools.put(tool.ingress(), new Registered(tool, binding));
            }
            if (sources.size() < 2) throw invalid();
            releases.put(release, Map.copyOf(tools));
        }
        return Map.copyOf(releases);
    }

    private static boolean digest(String value) { return matches(value, "[0-9a-f]{64}"); }
    private static boolean matches(String value, String pattern) { return value != null && value.matches(pattern); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid REST MCP deployment registration"); }
}
