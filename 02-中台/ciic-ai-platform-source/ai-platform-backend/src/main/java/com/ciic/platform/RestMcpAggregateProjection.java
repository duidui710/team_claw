package com.ciic.platform;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

import static com.ciic.platform.CapabilityModels.*;

/** Compiles only a declaration. It does not attest a listener, authorize a write or activate a route. */
final class RestMcpAggregateProjection {
    static final String ROUTER_SHA = "88aafcca6b3ef1eef3652b0f1b6638b386fa25c2d6c791cba96ee7b264bd42a2";
    private static final String MEMBER_PREFIX = "platform-mcpmember-";

    record Member(String ingress, String path, String server, String sourceId, RestMcpTool tool) {
        String wireToolName() { return server + "___" + tool.name(); }
    }

    record MemberRoute(String ingress, Map<String,Object> spec, Map<String,Object> annotations) {
        @Override public String toString() { return "REST→MCP member route " + ingress; }
    }
    record Staged(List<MemberRoute> members, Map<String,Object> formatter, Map<String,Object> router) {
        @Override public String toString() { return "Staged REST→MCP aggregate (" + members.size() + " members)"; }
    }

    record Plan(String entryIngress, String server, List<Member> members) {
        Plan { members = List.copyOf(members); }

        Map<String, Object> stagedRouter(String url) {
            var servers = members.stream().map(m -> Map.of("name", m.server(), "path", m.path())).toList();
            // Stock router loads the global table before its exact route override can be enabled.
            return Map.of("url", artifact(url, ROUTER_SHA), "sha256", ROUTER_SHA,
                "phase", "UNSPECIFIED_PHASE", "priority", 1000, "failStrategy", "FAIL_CLOSE",
                "defaultConfigDisable", false, "defaultConfig", Map.of("servers", servers),
                "matchRules", List.of(rule(entryIngress, Map.of("enable", false))));
        }

        /** Production-shaped projection: the translator can reach only the operator-owned proof receiver.
         * The resolver supplies verified deployment data per member, never an upstream configured by a caller. */
        Staged renderProtected(String formatterUrl, String routerUrl, String ingressClass,
                               Function<Member, ProtectedTarget> resolve) {
            return renderMembers(formatterUrl, routerUrl, m -> {
                var target = resolve.apply(m);
                if (target == null || !m.ingress().equals(target.binding().ingress())
                    || !m.sourceId().equals(target.binding().sourceId())
                    || !("/redeem" + m.path()).equals(target.binding().protectedPath())) throw invalidTarget();
                return new Projection(target.endpoint().memberRoute(m.ingress(), ingressClass), protectedConfig(m, target.binding()));
            });
        }

        // Direct-upstream projection is a diagnostic baseline, not a production staging contract.
        Staged render(String formatterUrl, String routerUrl, String ingressClass, String bridge,
                      Function<String, Target> resolve) {
            var targets = new HashMap<String, Target>();
            return renderMembers(formatterUrl, routerUrl, m -> {
                var t = targets.computeIfAbsent(m.sourceId(), id -> {
                    var target = resolve.apply(id);
                    if (target == null || !id.equals(target.sourceId())) throw invalidTarget();
                    return target;
                });
                return new Projection(memberRoute(m, t, ingressClass, bridge), Map.of("server", Map.of("name", m.server()),
                    "tools", List.of(McpRestNative.nativeTool(m.tool(), t.origin().toASCIIString(), t.headers()))));
            });
        }

        private Staged renderMembers(String formatterUrl, String routerUrl, Function<Member, Projection> project) {
            artifact(formatterUrl, McpRestNative.SHA);
            var router = stagedRouter(routerUrl);
            var routes = new ArrayList<MemberRoute>();
            var rules = new ArrayList<Map<String, Object>>();
            for (var member : members) {
                var projection = project.apply(member);
                routes.add(projection.route());
                rules.add(rule(member.ingress(), projection.config()));
            }
            var selection = members.stream().map(m -> Map.of("serverName", m.server(), "tools", List.of(m.tool().name()))).toList();
            rules.add(rule(entryIngress, Map.of("toolSet", Map.of("name", server, "serverTools", selection))));
            Map<String,Object> formatter = Map.of("url", formatterUrl, "sha256", McpRestNative.SHA,
                "phase", "UNSPECIFIED_PHASE", "priority", 999, "failStrategy", "FAIL_CLOSE",
                "defaultConfigDisable", true, "matchRules", List.copyOf(rules));
            return new Staged(List.copyOf(routes), formatter, router);
        }
    }

    private record Projection(MemberRoute route, Map<String, Object> config) {}

    /** Operator-pinned address and names. It authorizes neither a receiver generation nor traffic. */
    record ReceiverEndpoint(String authority, String service, int port, String clientTlsSecret) {
        ReceiverEndpoint {
            if (!LegacyMcpGuardedExchange.authority(authority)
                || service == null || !service.matches("[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?")
                || port < 1 || port > 65535 || clientTlsSecret == null
                || !clientTlsSecret.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?/[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?"))
                throw invalidTarget();
        }

        static ReceiverEndpoint configured(String value, String namespace) {
            if (value == null || value.isEmpty()) return null;
            try {
                var fields = value.split(",", -1);
                if (fields.length != 4 || !fields[2].matches("[1-9][0-9]{0,4}") || !fields[3].startsWith(namespace + "/"))
                    throw new IllegalArgumentException();
                return new ReceiverEndpoint(fields[0], fields[1], Integer.parseInt(fields[2]), fields[3]);
            } catch (RuntimeException invalid) { throw NativeGatewayConnection.invalid(); }
        }

        MemberRoute memberRoute(String ingress, String ingressClass) {
            var host = URI.create("https://" + authority).getHost();
            var annotations = Map.<String,Object>of(
                "higress.io/backend-protocol", "HTTPS",
                "higress.io/proxy-ssl-server-name", "on",
                "higress.io/proxy-ssl-name", host,
                "higress.io/proxy-ssl-verify", "on",
                "higress.io/proxy-ssl-secret", clientTlsSecret,
                "higress.io/proxy-next-upstream", "off",
                "higress.io/exact-match-header-x-envoy-internal-route", "true",
                "higress.io/request-header-control-remove", "Authorization,Content-Length",
                "higress.io/ignore-path-case", "false",
                "higress.io/enable-rewrite", "false");
            var backend = Map.of("service", Map.of("name", service, "port", Map.of("number", port)));
            var path = Map.of("path", "/" + ingress, "pathType", "Exact", "backend", backend);
            var spec = Map.<String,Object>of("ingressClassName", ingressClass,
                "rules", List.of(Map.of("http", Map.of("paths", List.of(path)))));
            return new MemberRoute(ingress, spec, annotations);
        }
    }

    record ProtectedTarget(RestMcpGuardedCall.Binding binding, ReceiverEndpoint endpoint) {
        ProtectedTarget(RestMcpGuardedCall.Binding binding, String service, int port, String clientTlsSecret) {
            this(binding, new ReceiverEndpoint(binding == null ? null : binding.protectedAuthority(), service, port, clientTlsSecret));
        }
        ProtectedTarget {
            if (binding == null || endpoint == null || !endpoint.authority().equals(binding.protectedAuthority())) throw invalidTarget();
        }
        @Override public String toString() { return "Protected REST→MCP receiver for " + binding.ingress(); }
    }

    private static Map<String, Object> protectedConfig(Member m, RestMcpGuardedCall.Binding binding) {
        var server = proofServer(m.server());
        var tool = m.tool();
        var receiverTool = new RestMcpTool(tool.name(), tool.description(), binding.protectedPath(), tool.arguments());
        return Map.of("server", server, "tools", List.of(McpRestNative.nativeTool(receiverTool,
            "https://" + binding.protectedAuthority(), List.of(Map.of("key", "Authorization", "value", "")))));
    }

    private static Map<String,Object> proofServer(String server) {
        String proof = RestMcpGuardedCall.PROOF_HEADER;
        var security = List.of(Map.of("id", "proof-in", "type", "apiKey", "in", "header", "name", proof),
            Map.of("id", "proof-out", "type", "apiKey", "in", "header", "name", proof));
        return Map.of("name", server, "securitySchemes", security,
            "defaultDownstreamSecurity", Map.of("id", "proof-in", "passthrough", true),
            "defaultUpstreamSecurity", Map.of("id", "proof-out"));
    }

    /** Defense in depth at the native writer: only a proof receiver URL and no credential injection. */
    private static boolean receiverFormatter(Map<String,Object> spec, ReceiverEndpoint endpoint) {
        if (endpoint == null || !(spec.get("matchRules") instanceof List<?> rules)
            || rules.size() < 2 || rules.size() > McpRestNative.MAX_TOOLS + 1) return false;
        var selection = new ArrayList<Map<String,Object>>();
        var members = new HashSet<String>();
        var servers = new HashSet<String>();
        for (var raw : rules.subList(0, rules.size() - 1)) {
            var r = GatewayInventory.map(raw);
            if (!(r.get("ingress") instanceof List<?> names) || names.size() != 1 || !(names.getFirst() instanceof String ingress)
                || !ingress.matches("platform-mcpmember-[0-9a-f]{24}") || !members.add(ingress)) return false;
            var cfg = GatewayInventory.map(r.get("config"));
            var server = GatewayInventory.map(cfg.get("server"));
            if (!(server.get("name") instanceof String name) || !name.matches("rest-[0-9a-f]{24}") || !servers.add(name)
                || !server.equals(proofServer(name)) || !(cfg.get("tools") instanceof List<?> tools) || tools.size() != 1
                || !r.equals(rule(ingress, Map.of("server", server, "tools", tools)))) return false;
            var tool = GatewayInventory.map(tools.getFirst());
            if (!(tool.get("name") instanceof String toolName) || toolName.isBlank()
                || !tool.keySet().equals(Set.of("name", "description", "args", "requestTemplate", "responseTemplate"))
                || !Map.of().equals(tool.get("responseTemplate")) || !Map.of("url", "https://" + endpoint.authority() + "/redeem/" + ingress,
                    "method", "POST", "argsToJsonBody", true, "headers", List.of(Map.of("key", "Authorization", "value", "")))
                    .equals(tool.get("requestTemplate"))) return false;
            selection.add(Map.of("serverName", name, "tools", List.of(toolName)));
        }
        var entryRule = GatewayInventory.map(rules.getLast());
        var toolSet = GatewayInventory.map(GatewayInventory.map(entryRule.get("config")).get("toolSet"));
        return entryRule.get("ingress") instanceof List<?> entries && entries.size() == 1 && entries.getFirst() instanceof String entry
            && entry.matches("platform-probe-[a-z0-9-]+") && toolSet.get("name") instanceof String name
            && name.matches("platform-rest-[0-9a-f]{24}")
            && entryRule.equals(rule(entry, Map.of("toolSet", Map.of("name", name, "serverTools", selection))));
    }

    static boolean protectedExtension(Map<String,Object> spec, boolean router, ReceiverEndpoint endpoint) {
        if (!(spec.get("url") instanceof String url)) return false;
        artifact(url, router ? ROUTER_SHA : McpRestNative.SHA);
        if (!"UNSPECIFIED_PHASE".equals(spec.get("phase"))
            || !Integer.valueOf(router ? 1000 : 999).equals(spec.get("priority"))) return false;
        var keys = new HashSet<>(Set.of("url", "sha256", "phase", "priority", "failStrategy", "defaultConfigDisable", "matchRules"));
        if (router) keys.add("defaultConfig");
        if (!spec.keySet().equals(keys)) return false;
        if (!router) return receiverFormatter(spec, endpoint);
        if (!(spec.get("matchRules") instanceof List<?> rules) || rules.size() != 1) return false;
        var inactive = GatewayInventory.map(rules.getFirst());
        if (!(inactive.get("ingress") instanceof List<?> entries) || entries.size() != 1 || !(entries.getFirst() instanceof String entry)
            || !entry.matches("platform-probe-[a-z0-9-]+") || !inactive.equals(rule(entry, Map.of("enable", false)))) return false;
        var cfg = GatewayInventory.map(spec.get("defaultConfig"));
        if (!cfg.keySet().equals(Set.of("servers")) || !(cfg.get("servers") instanceof List<?> servers)
            || servers.size() < 2 || servers.size() > McpRestNative.MAX_TOOLS) return false;
        var names = new HashSet<String>();
        var paths = new HashSet<String>();
        for (var item : servers) {
            var server = GatewayInventory.map(item);
            if (!server.keySet().equals(Set.of("name", "path")) || !(server.get("name") instanceof String name)
                || !name.matches("rest-[0-9a-f]{24}") || !names.add(name) || !(server.get("path") instanceof String path)
                || !path.matches("/platform-mcpmember-[0-9a-f]{24}") || !paths.add(path)) return false;
        }
        return true;
    }

    // An explicit binding, never a default fallback. Do not render credential values in product previews or logs.
    record Target(String sourceId, URI origin, String destination, AuthMode authMode, String credential,
                  String virtualHost) {
        /** The caller supplies a verified source and its exact binding; this method neither discovers nor falls back. */
        static Target fromVerifiedSource(String sourceId, Map<String,Object> source, String destination, String credential) {
            if (sourceId == null || !sourceId.equals(source.get("id")) || source.get("ai_address_mode") != null
                || !(source.get("scheme") instanceof String scheme) || !Set.of("HTTP", "HTTPS").contains(scheme)
                || !(source.get("host") instanceof String host) || !(source.get("port") instanceof Number port)
                || !Integer.toString(port.intValue()).equals(port.toString())
                || !(source.get("auth_mode") instanceof String mode) || !Set.of("GATEWAY_ONLY", "FIXED_UPSTREAM_CREDENTIAL").contains(mode))
                throw invalidTarget();
            try {
                return new Target(sourceId, new URI(scheme.toLowerCase(Locale.ROOT), null, host, port.intValue(), "", null, null),
                    destination, AuthMode.valueOf(mode), credential, GatewaySourceRuntime.httpsVirtualHost(source).orElse(null));
            } catch (URISyntaxException e) {
                throw invalidTarget();
            }
        }
        Target {
            if (sourceId == null || origin == null || !httpOrigin(origin) || destination == null
                || !destination.matches("[A-Za-z0-9][A-Za-z0-9._-]*:" + origin.getPort()) || authMode == null
                || virtualHost != null && (!"https".equals(origin.getScheme()) || !Objects.equals(origin.getHost(), virtualHost)
                    || GatewaySourceRuntime.httpsVirtualHost(Map.of("scheme", "HTTPS", "host", virtualHost)).isEmpty())
                || authMode == AuthMode.PASS_THROUGH || (authMode == AuthMode.FIXED_UPSTREAM_CREDENTIAL
                    ? credential == null || credential.isBlank() || credential.indexOf('\r') >= 0 || credential.indexOf('\n') >= 0
                    : credential != null)) throw invalidTarget();
        }
        List<Map<String,Object>> headers() {
            return List.of(Map.of("key", "Content-Type", "value", "application/json"),
                Map.of("key", "Authorization", "value", credential == null ? "" : credential));
        }
        @Override public String toString() { return "REST→MCP target (credentials omitted)"; }
    }

    static Plan compile(Interface iface, String revision, String entryIngress) {
        if (revision == null || revision.isBlank() || iface.interfaceId() == null || iface.interfaceId().isBlank()
            || entryIngress == null || !entryIngress.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
            || entryIngress.startsWith(MEMBER_PREFIX) || !McpRestNative.perToolPaths(iface.restMcp())) throw McpRestNative.invalid();
        McpRestNative.validate(iface.restMcp(), iface.protocol(), iface.probe());
        var selected = new HashSet<String>();
        var ingressNames = new HashSet<String>();
        var serverNames = new HashSet<String>();
        var members = new ArrayList<Member>();
        for (var tool : iface.restMcp().tools()) {
            String source = tool.upstreamId() == null ? iface.upstreamId() : tool.upstreamId();
            if (source == null || !source.matches("[A-Za-z0-9_-]{1,64}")) throw invalidTarget();
            selected.add(source);
            // Use the business tool name as part of the binding, not list position or source. Separate route
            // identities for different staged revisions while keeping the tool's MCP name stable in this mode.
            String server = "rest-" + digest(iface.interfaceId(), tool.name());
            String ingress = MEMBER_PREFIX + digest(iface.interfaceId(), revision, entryIngress, tool.name());
            if (!ingressNames.add(ingress) || !serverNames.add(server)) throw McpRestNative.invalid();
            members.add(new Member(ingress, "/" + ingress, server, source, tool));
        }
        if (selected.size() < 2) throw McpRestNative.invalid();
        return new Plan(entryIngress, "platform-rest-" + digest(iface.interfaceId(), revision, entryIngress), members);
    }

    private static MemberRoute memberRoute(Member m, Target target, String ingressClass, String bridge) {
        var a = new LinkedHashMap<String,Object>();
        a.put("higress.io/destination", target.destination());
        a.put("higress.io/exact-match-header-x-envoy-internal-route", "true");
        a.put("higress.io/ignore-path-case", "false");
        a.put("higress.io/enable-rewrite", "false");
        a.put("higress.io/proxy-next-upstream", "off");
        if (target.authMode() == AuthMode.FIXED_UPSTREAM_CREDENTIAL) {
            a.put("higress.io/request-header-control-remove", "Content-Length");
            a.put("higress.io/request-header-control-update", "Authorization " + target.credential());
        } else a.put("higress.io/request-header-control-remove", "Authorization,Content-Length");
        if ("https".equals(target.origin().getScheme())) a.put("higress.io/backend-protocol", "HTTPS");
        if (target.virtualHost() != null) a.put("higress.io/upstream-vhost", target.virtualHost());
        var backend = Map.of("resource", Map.of("apiGroup", "networking.higress.io", "kind", "McpBridge", "name", bridge));
        var path = Map.of("path", m.path(), "pathType", "Exact", "backend", backend);
        var spec = Map.<String,Object>of("ingressClassName", ingressClass, "rules", List.of(Map.of("http", Map.of("paths", List.of(path)))));
        return new MemberRoute(m.ingress(), spec, Map.copyOf(a));
    }

    private static Map<String,Object> rule(String ingress, Map<String,Object> config) {
        return Map.of("ingress", List.of(ingress), "configDisable", false, "config", config);
    }

    private static String digest(String... parts) {
        return CallContents.sha(encode(List.of(parts)).getBytes(StandardCharsets.UTF_8)).substring(0, 24);
    }

    private static boolean httpOrigin(URI uri) {
        return ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null
            && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
            && "".equals(uri.getRawPath()) && uri.getPort() > 0 && uri.getPort() <= 65535;
    }

    static String artifact(String url, String sha) {
        try {
            var uri = URI.create(url);
            if (("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null
                && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                && uri.getRawPath().matches("/[A-Za-z0-9/._~-]*" + sha + "\\.wasm")
                && !uri.getRawPath().contains("//") && !Arrays.stream(uri.getRawPath().split("/")).anyMatch(Set.of(".", "..")::contains)
                && uri.getRawPath().endsWith("/" + sha + ".wasm")) return url;
        } catch (RuntimeException ignored) {
            // Never include an operator's supplied URL in the error.
        }
        throw new ApiException(503, "REST_MCP_ARTIFACT_UNCONFIGURED", "REST 转 MCP 缺少固定版本的官方插件地址。");
    }

    private static ApiException invalidTarget() {
        return new ApiException(422, "REST_MCP_TARGET_INVALID", "请为工具选择有效上游。聚合工具不支持将应用密钥转发到上游。");
    }
}
