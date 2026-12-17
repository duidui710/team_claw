package com.ciic.platform;

import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;

import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

class RestMcpAggregateProjectionTest {
    private static final String FORMATTER = "https://assets.test/" + McpRestNative.SHA + ".wasm";
    private static final String ROUTER = "https://assets.test/" + RestMcpAggregateProjection.ROUTER_SHA + ".wasm";
    private static final RestMcpTool FIRST = new RestMcpTool("find", "Find appointment", "/v1/find",
        List.of(new RestMcpArgument("name", "string", "Name", true)));
    private static final RestMcpTool SECOND = new RestMcpTool("estimate", "Estimate price", "/v1/estimate",
        List.of(new RestMcpArgument("count", "integer", "Count", true)), "pricing");

    private static Interface iface(RestMcpTool... tools) {
        return new Interface("iface-1", "tools", "/mcp/tools", CapturePlans.Protocol.MCP_STREAMABLE_HTTP,
            "appointments", null, McpRestNative.probeDefinition()).withRestMcp(new RestMcp(null, null, null, List.of(tools)));
    }
    private static RestMcpAggregateProjection.Target target(String id) {
        return switch (id) {
            case "appointments" -> new RestMcpAggregateProjection.Target(id, URI.create("http://appointments.test:80"),
                "appointments.dns:80", AuthMode.GATEWAY_ONLY, null, null);
            case "pricing" -> new RestMcpAggregateProjection.Target(id, URI.create("https://pricing.test:443"),
                "pricing.dns:443", AuthMode.FIXED_UPSTREAM_CREDENTIAL, "fixture-credential", "pricing.test");
            default -> fail("Unexpected lookup: " + id);
        };
    }

    private static RestMcpAggregateProjection.ProtectedTarget receiver(RestMcpAggregateProjection.Member member) {
        var binding = new RestMcpGuardedCall.Binding("1".repeat(64), "2".repeat(64), member.sourceId(),
            member.ingress(), "receiver.test", "/redeem" + member.path(), target(member.sourceId()).origin());
        return new RestMcpAggregateProjection.ProtectedTarget(binding, "rest-proof-receiver", 8443, "higress/client-tls");
    }

    @Test void protectedProjectionForcesOneTimeProofThroughMtlsWithoutBusinessAddressOrCredential() {
        var plan = RestMcpAggregateProjection.compile(iface(FIRST, SECOND), "r1", "entry");
        var stage = plan.renderProtected(FORMATTER, ROUTER, "higress", RestMcpAggregateProjectionTest::receiver);
        var rules = (List<?>) stage.formatter().get("matchRules");
        for (int index = 0; index < plan.members().size(); index++) {
            var m = plan.members().get(index);
            var r = stage.members().get(index);
            assertEquals(m.ingress(), r.ingress());
            var backend = Map.of("service", Map.of("name", "rest-proof-receiver", "port", Map.of("number", 8443)));
            var path = Map.of("path", m.path(), "pathType", "Exact", "backend", backend);
            assertEquals(Map.of("ingressClassName", "higress", "rules", List.of(Map.of("http", Map.of("paths", List.of(path))))), r.spec());
            assertEquals(Map.of(
                "higress.io/backend-protocol", "HTTPS",
                "higress.io/proxy-ssl-server-name", "on",
                "higress.io/proxy-ssl-name", "receiver.test",
                "higress.io/proxy-ssl-verify", "on",
                "higress.io/proxy-ssl-secret", "higress/client-tls",
                "higress.io/proxy-next-upstream", "off",
                "higress.io/exact-match-header-x-envoy-internal-route", "true",
                "higress.io/request-header-control-remove", "Authorization,Content-Length",
                "higress.io/ignore-path-case", "false",
                "higress.io/enable-rewrite", "false"), r.annotations());
            var spec = (Map<?,?>) ((Map<?,?>) rules.get(index)).get("config");
            var server = (Map<?,?>) spec.get("server");
            assertEquals(m.server(), server.get("name"));
            assertEquals(List.of(Map.of("id", "proof-in", "name", RestMcpGuardedCall.PROOF_HEADER, "in", "header", "type", "apiKey"),
                Map.of("id", "proof-out", "name", RestMcpGuardedCall.PROOF_HEADER, "in", "header", "type", "apiKey")), server.get("securitySchemes"));
            assertEquals(Map.of("id", "proof-in", "passthrough", true), server.get("defaultDownstreamSecurity"));
            assertEquals(Map.of("id", "proof-out"), server.get("defaultUpstreamSecurity"));
            var tool = (Map<?,?>) ((List<?>) spec.get("tools")).getFirst();
            assertEquals(m.tool().name(), tool.get("name"));
            assertEquals(m.tool().description(), tool.get("description"));
            assertEquals(m.tool().arguments().getFirst().type(), ((Map<?,?>) ((List<?>) tool.get("args")).getFirst()).get("type"));
            assertEquals(Map.of("url", "https://receiver.test/redeem" + m.path(), "method", "POST", "argsToJsonBody", true,
                "headers", List.of(Map.of("key", "Authorization", "value", ""))), tool.get("requestTemplate"));
        }
        var wire = stage.formatter().toString() + stage.members().stream().map(r -> r.spec().toString() + r.annotations()).toList();
        for (var value : List.of("appointments.test", "pricing.test", "fixture-credential", "/v1/find", "/v1/estimate"))
            assertFalse(wire.contains(value));
        assertEquals(plan.stagedRouter(ROUTER), stage.router());
        assertEquals(stage.formatter().get("failStrategy"), "FAIL_CLOSE");
    }

    @Test void protectedProjectionRejectsMissingOtherToolOrIncorrectRedemptionBinding() {
        var plan = RestMcpAggregateProjection.compile(iface(FIRST, SECOND), "r1", "entry");
        var other = receiver(plan.members().getLast());
        for (var resolve : List.<java.util.function.Function<RestMcpAggregateProjection.Member, RestMcpAggregateProjection.ProtectedTarget>>of(
            m -> null, m -> other, m -> {
                var b = receiver(m).binding();
                return new RestMcpAggregateProjection.ProtectedTarget(new RestMcpGuardedCall.Binding(b.receiver(), b.targetVersion(),
                    b.sourceId(), b.ingress(), b.protectedAuthority(), m.path(), b.businessOrigin()), "receiver", 8443, "higress/client-tls");
            })) assertEquals("REST_MCP_TARGET_INVALID", assertThrows(ApiException.class,
                () -> plan.renderProtected(FORMATTER, ROUTER, "higress", resolve)).code);
    }

    @Test void rendersExactPrivateMembersAndKeepsRouterInactiveAtTheOnlyEntry() {
        var plan = RestMcpAggregateProjection.compile(iface(FIRST, SECOND), "r1", "platform-route-example");
        var staged = plan.render(FORMATTER, ROUTER, "higress", "default", RestMcpAggregateProjectionTest::target);
        assertEquals(2, staged.members().size());
        var routes = plan.members();
        for (int index = 0; index < routes.size(); index++) {
            var declaration = staged.members().get(index);
            assertEquals(routes.get(index).ingress(), declaration.ingress());
            assertEquals(Map.of("ingressClassName", "higress", "rules", List.of(Map.of("http", Map.of("paths", List.of(Map.of(
                "path", routes.get(index).path(), "pathType", "Exact", "backend", Map.of("resource", Map.of(
                    "apiGroup", "networking.higress.io", "kind", "McpBridge", "name", "default")))))))), declaration.spec());
            assertEquals("true", declaration.annotations().get("higress.io/exact-match-header-x-envoy-internal-route"));
            assertEquals("off", declaration.annotations().get("higress.io/proxy-next-upstream"));
            assertEquals(target(routes.get(index).sourceId()).destination(), declaration.annotations().get("higress.io/destination"));
        }
        assertEquals("Authorization,Content-Length", staged.members().getFirst().annotations().get("higress.io/request-header-control-remove"));
        assertEquals("Authorization fixture-credential", staged.members().getLast().annotations().get("higress.io/request-header-control-update"));
        assertEquals("HTTPS", staged.members().getLast().annotations().get("higress.io/backend-protocol"));
        assertEquals("pricing.test", staged.members().getLast().annotations().get("higress.io/upstream-vhost"));
        assertFalse(staged.members().getFirst().annotations().containsKey("higress.io/upstream-vhost"));
        assertEquals(Map.of("servers", routes.stream().map(r -> Map.of("name", r.server(), "path", r.path())).toList()), staged.router().get("defaultConfig"));
        assertEquals(List.of(Map.of("ingress", List.of(plan.entryIngress()), "configDisable", false, "config", Map.of("enable", false))),
            staged.router().get("matchRules"));
        assertEquals(1000, staged.router().get("priority"));
        assertEquals(999, staged.formatter().get("priority"));
        assertEquals("UNSPECIFIED_PHASE", staged.router().get("phase"));
        assertEquals("UNSPECIFIED_PHASE", staged.formatter().get("phase"));
        assertEquals(true, staged.formatter().get("defaultConfigDisable"));
        assertEquals(false, staged.router().get("defaultConfigDisable"));
        assertFalse(staged.toString().contains("fixture-credential"));
    }

    @Test void exactToolSourceIsResolvedOnceAndPluginDeclarationsAgreeOnNamesAndTypedArguments() {
        var third = new RestMcpTool("price_by___region", "Look up regional price", "/by-region", List.of(), "pricing");
        var plan = RestMcpAggregateProjection.compile(iface(FIRST, SECOND, third), "r1", "entry");
        var calls = new ArrayList<String>();
        var staged = plan.render(FORMATTER, ROUTER, "higress", "default", id -> { calls.add(id); return target(id); });
        assertEquals(List.of("appointments", "pricing"), calls);
        var rules = (List<?>) staged.formatter().get("matchRules");
        for (int index = 0; index < plan.members().size(); index++) {
            var member = plan.members().get(index);
            var rule = (Map<?,?>) rules.get(index);
            assertEquals(List.of(member.ingress()), rule.get("ingress"));
            assertEquals(Map.of("server", Map.of("name", member.server()), "tools", List.of(McpRestNative.nativeTool(
                member.tool(), target(member.sourceId()).origin().toString(), target(member.sourceId()).headers()))), rule.get("config"));
        }
        assertEquals(Map.of("ingress", List.of("entry"), "configDisable", false, "config", Map.of("toolSet", Map.of(
            "name", plan.server(), "serverTools", plan.members().stream().map(m -> Map.of(
                "serverName", m.server(), "tools", List.of(m.tool().name()))).toList()))), rules.getLast());
        assertEquals(third.name(), plan.members().getLast().wireToolName().split("___", 2)[1]);
        var next = RestMcpAggregateProjection.compile(iface(SECOND, FIRST), "r2", "preview");
        assertEquals(plan.members().get(1).wireToolName(), next.members().getFirst().wireToolName());
        assertNotEquals(plan.members().get(1).ingress(), next.members().getFirst().ingress());
        assertNotEquals(plan.server(), next.server());
    }

    @Test void missingOrWrongSourceIsRejectedWithoutFallbackAndPublicationRemainsGuarded() {
        var i = iface(FIRST, SECOND);
        var plan = RestMcpAggregateProjection.compile(i, "r1", "entry");
        for (var wrong : List.<java.util.function.Function<String, RestMcpAggregateProjection.Target>>of(
            id -> id.equals("appointments") ? target(id) : null, id -> target("appointments"))) {
            assertEquals("REST_MCP_TARGET_INVALID", assertThrows(ApiException.class,
                () -> plan.render(FORMATTER, ROUTER, "higress", "default", wrong)).code);
        }
        for (String url : List.of("https://assets.test/latest.wasm", ROUTER + "?tag=mutable", ROUTER.replace("assets.test/", "assets.test/../"))) {
            assertEquals("REST_MCP_ARTIFACT_UNCONFIGURED", assertThrows(ApiException.class, () -> plan.render(
                FORMATTER, url, "higress", "default", id -> fail("Must reject before resolving a source"))).code);
        }
        assertThrows(ApiException.class, () -> new RestMcpAggregateProjection.Target("pricing", URI.create("http://p.test:80"),
            "pricing.dns:80", AuthMode.PASS_THROUGH, null, null));
        assertEquals(McpRestNative.MULTI_SOURCE_UNVERIFIED, assertThrows(ApiException.class, () -> McpRestNative.requireSharedUpstream(i)).code);
    }

    @Test void verifiedSourceKeepsExistingHttpsHostRulesAndDoesNotAcceptFallbacks() {
        var source = new LinkedHashMap<String,Object>(Map.of("id", "pricing", "host", "price.example.test", "scheme", "HTTPS",
            "port", 8443, "auth_mode", "GATEWAY_ONLY", "discovery_type", "dns"));
        var resolved = RestMcpAggregateProjection.Target.fromVerifiedSource("pricing", source, "pricing.dns:8443", null);
        assertEquals(URI.create("https://price.example.test:8443"), resolved.origin());
        assertEquals("price.example.test", resolved.virtualHost());
        assertEquals("pricing.dns:8443", resolved.destination());
        source.put("native_service_name", "pricing.default.svc.cluster.local");
        assertNull(RestMcpAggregateProjection.Target.fromVerifiedSource("pricing", source, "pricing.default.svc.cluster.local:8443", null).virtualHost());
        source.remove("native_service_name");
        source.put("discovery_type", "static");
        assertNull(RestMcpAggregateProjection.Target.fromVerifiedSource("pricing", source, "pricing.static:8443", null).virtualHost());
        assertThrows(ApiException.class, () -> RestMcpAggregateProjection.Target.fromVerifiedSource("different", source, "pricing.static:8443", null));
        assertThrows(ApiException.class, () -> RestMcpAggregateProjection.Target.fromVerifiedSource("pricing", source, "pricing.static:443", null));
        assertThrows(ApiException.class, () -> RestMcpAggregateProjection.Target.fromVerifiedSource("pricing", source, "pricing.static:8443", "unexpected"));
        assertThrows(ApiException.class, () -> new RestMcpAggregateProjection.Target("pricing", URI.create("https://p.test:443"),
            "pricing.dns:443", AuthMode.GATEWAY_ONLY, null, "different.test"));
        source.put("host", "user@wrong.test");
        assertThrows(ApiException.class, () -> RestMcpAggregateProjection.Target.fromVerifiedSource("pricing", source, "pricing.static:8443", null));
    }

    @Test void stablePayloadDigestMatchesDeploymentObserverAndKeepsTypes() {
        var single=Map.<String,Object>of("tool","查🧪\n\u001f","status",503,"allow",false,"_match_route_",List.of("stable"));
        var config=Map.<String,Object>of("_rules_",List.of(single),"tags",Map.of("🧪","1","Ａ","2"));
        assertEquals("98f3477c0437e74a7e5456885227a00eb5f81d488965d5bda6a303e5dfb5fd49",RestMcpFormalObserver.stablePayloadDigest(config));
        assertNotEquals(RestMcpFormalObserver.stablePayloadDigest(Map.of("x",true)),RestMcpFormalObserver.stablePayloadDigest(Map.of("x",1)));
        assertThrows(ApiException.class,() -> RestMcpFormalObserver.stablePayloadDigest(Map.of("x",1.0)));
    }

    @Test void stableEntryUsesFrozenHiddenMembersAndFailClosedStockRules() {
        var revision=KeyVault.id("revision");
        var id=KeyVault.id("release");
        var iface=KeyVault.id("interface");
        var hidden="platform-probe-rest-mcp-0abc13";
        var publicEntry="platform-route-restmcptest";
        var plan=RestMcpAggregateProjection.compile(iface(FIRST,SECOND),revision,hidden);
        var stage=plan.renderProtected(FORMATTER,ROUTER,"higress",RestMcpAggregateProjectionTest::receiver);
        var endpoint=receiver(plan.members().getFirst()).endpoint();
        var scope=new RestMcpDeploymentBindings.Release(KeyVault.id("cap"),revision,iface,"a".repeat(64),hidden);
        var manifest=new RestMcpAggregateStage.DeploymentRequest(id,"/mcp/tools",publicEntry,
            new RestMcpDeploymentBindings.Enrollment(scope,plan.members().stream().map(m -> new RestMcpDeploymentBindings.Tool(
                m.ingress(),m.wireToolName(),m.sourceId(),"https://origin.invalid:443",m.tool().path())).toList()));
        var issuer=new RestMcpDeploymentWitness.IssuerRoute(new RestMcpDeploymentWitness.Listener("issuer.test:9443","127.0.0.1","b".repeat(64)),
            new RestMcpDeploymentWitness.Cluster("issuer-cluster.test",9450));
        var verified=new RestMcpOwnerAttestation.Verified(id,iface,scope.configurationDigest(),"c".repeat(64),"d".repeat(64),
            "a".repeat(64),"b".repeat(64),"e".repeat(64),Set.of("f".repeat(64)),"/issue",issuer);
        var url="https://assets.test/"+LegacyMcpProtectedNativeProjection.EXT_AUTH_SHA+".wasm";
        var inputs=new RestMcpStableEntry.Inputs(manifest,verified,url,"default");
        var stable=RestMcpStableEntry.compile(inputs,plan,stage,endpoint,"higress");
        String formatPlugin="platform-mcpstage-format-"+"d".repeat(24);
        var active=RestMcpStableObserver.challenge("lab","higress",id,"/mcp/tools",formatPlugin,stable,true,"a".repeat(64),123);
        var disabled=RestMcpStableObserver.challenge("lab","higress",id,"/mcp/tools",formatPlugin,stable,false,"b".repeat(64),123);
        assertEquals("d".repeat(24),active.get("batch"));
        assertEquals(plan.members().stream().map(RestMcpAggregateProjection.Member::ingress).toList(),active.get("members"));
        assertNotEquals(active.get("payloads"),disabled.get("payloads"));
        assertFalse(active.toString().contains("origin.invalid"));
        assertFalse(active.toString().contains("issuer.test"));
        assertEquals(stable.enabledRouter().get("defaultConfig"),Map.of("servers",RestMcpStableObserver.projectPayload(stable.enabledRouter()).get("servers")));
        var reply=new LinkedHashMap<>(active);
        reply.put("replicas",List.of("1".repeat(64),"2".repeat(64)));
        assertEquals(List.of("1".repeat(64),"2".repeat(64)),RestMcpFormalObserver.validateReceipt(active,
            LegacyMcpObserverTransport.JSON.writeValueAsBytes(reply)));
        assertThrows(ApiException.class,() -> RestMcpFormalObserver.validateReceipt(disabled,LegacyMcpObserverTransport.JSON.writeValueAsBytes(reply)));
        var format=(List<?>)stable.formatter().get("matchRules");
        var hiddenRules=(List<?>)stage.formatter().get("matchRules");
        assertEquals(hiddenRules.subList(0,plan.members().size()),format.subList(0,plan.members().size()));
        assertEquals(Map.of("ingress",List.of(publicEntry),"configDisable",false,"config",((Map<?,?>)hiddenRules.getLast()).get("config")),format.getLast());
        assertEquals(stage.router().get("defaultConfig"),stable.enabledRouter().get("defaultConfig"));
        assertEquals(List.of(Map.of("ingress",List.of(publicEntry),"configDisable",false,"config",Map.of("enable",false))),stable.disabledRouter().get("matchRules"));
        assertEquals(List.of(Map.of("ingress",List.of(publicEntry),"configDisable",false,"config",Map.of("enable",true))),stable.enabledRouter().get("matchRules"));
        assertEquals("on",stable.ingressAnnotations().get("higress.io/proxy-ssl-verify"));
        var routeMarker=RestMcpStableEntry.marker(id,publicEntry);
        assertTrue(routeMarker.matches("[0-9a-f]{64}"));
        assertNotEquals(routeMarker,RestMcpStableEntry.marker(KeyVault.id("release"),publicEntry));
        assertEquals(RestMcpRouteWitness.HEADER+" "+routeMarker,stable.ingressAnnotations().get(CallGuidePublication.RESPONSE_HEADER));
        assertEquals(List.of(Map.of("http",Map.of("paths",List.of(Map.of("path","/mcp/tools","pathType","Exact",
            "backend",Map.of("service",Map.of("name","rest-proof-receiver","port",Map.of("number",8443)))))))),stable.ingress().get("rules"));
        assertEquals("FAIL_CLOSE",stable.extAuth().get("failStrategy"));
        var extRule=(Map<?,?>)((List<?>)stable.extAuth().get("matchRules")).getFirst();
        assertEquals(List.of(publicEntry),extRule.get("ingress"));
        var cfg=(Map<?,?>)extRule.get("config");
        assertEquals(false,cfg.get("failure_mode_allow"));
        var http=(Map<?,?>)cfg.get("http_service");
        assertEquals(Map.of("service_name","issuer-cluster.test","service_host","issuer.test:9443","service_port",9450,
            "request_method","POST","path","/issue"),http.get("endpoint"));
        assertEquals(Map.of("allowed_upstream_headers",List.of(Map.of("exact",RestMcpGuardedCall.PROOF_HEADER)),
            "allowed_client_headers",List.of(Map.of("exact","content-type"))),http.get("authorization_response"));
        assertThrows(ApiException.class,()->RestMcpStableEntry.compile(new RestMcpStableEntry.Inputs(manifest,verified.withIssuerRoute(null),url,"default"),
            plan,stage,endpoint,"higress"));
        assertThrows(ApiException.class,()->RestMcpStableEntry.compile(new RestMcpStableEntry.Inputs(manifest,verified,"https://assets.test/latest.wasm","default"),
            plan,stage,endpoint,"higress"));
        assertThrows(ApiException.class,()->RestMcpStableEntry.compile(inputs,
            RestMcpAggregateProjection.compile(iface(FIRST,SECOND),revision,publicEntry),stage,endpoint,"higress"));
    }

}
