package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact stock resources expected at the public entry; compilation neither writes nor proves delivery. */
final class RestMcpStableEntry {
    static final String ISSUE_PATH = "/issue";
    record Inputs(RestMcpAggregateStage.DeploymentRequest request, RestMcpOwnerAttestation.Verified owner,
                  String extAuthUrl, String publicTlsSecret) { }
    record Projection(String entry, Map<String,Object> ingress, Map<String,Object> ingressAnnotations,
                      Map<String,Object> formatter, Map<String,Object> disabledRouter, Map<String,Object> enabledRouter,
                      Map<String,Object> extAuth, RestMcpDeploymentWitness.IssuerRoute issuer) {
        List<Object> fingerprintFields() {
            var listener=issuer.listener();
            return List.of(entry,ingress,ingressAnnotations,formatter,disabledRouter,enabledRouter,extAuth,
                List.of(listener.authority(),listener.address(),listener.leafSha256(),issuer.cluster().envoyName()));
        }
    }

    static String marker(String jobId, String entry) {
        return CallContents.sha(CapabilityModels.encode(List.of("rest-mcp-stable-entry-v1",jobId,entry)).getBytes(StandardCharsets.UTF_8));
    }

    static Projection compile(Inputs inputs, RestMcpAggregateProjection.Plan plan, RestMcpAggregateProjection.Staged staged,
                              RestMcpAggregateProjection.ReceiverEndpoint receiver, String ingressClass) {
        var request=inputs.request();
        var owner=inputs.owner();
        var release=request.enrollment().release();
        var issuer=owner.issuerRoute();
        String entry=request.stableEntry(), path=request.publicPath();
        CapturePlans.validateRoute(path,CapturePlans.Protocol.MCP_STREAMABLE_HTTP);
        if (!request.jobId().equals(owner.jobId()) || !release.interfaceId().equals(owner.interfaceId())
            || !release.configurationDigest().equals(owner.configDigest()) || !release.entryIngress().equals(plan.entryIngress())
            || entry==null || !entry.matches("platform-route-[a-z0-9]{1,48}") || entry.equals(plan.entryIngress())
            || issuer==null || !issuer.listener().leafSha256().equals(owner.issuerPin()) || !ISSUE_PATH.equals(owner.issuePath())
            || receiver.authority().equals(issuer.listener().authority())
            || inputs.publicTlsSecret()==null || !inputs.publicTlsSecret().matches("[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?")
            || path.equals("/redeem") || path.startsWith("/redeem/") || path.startsWith("/_platform/")
            || !membersMatch(request,plan,staged)
            || !RestMcpAggregateProjection.protectedExtension(staged.formatter(),false,receiver)
            || !staged.router().equals(plan.stagedRouter((String)staged.router().get("url")))) throw invalid();

        // Rebind only the entry selector. The tool-set name, servers and member names belong to the hidden plan.
        var format=new LinkedHashMap<>(staged.formatter());
        var rules=new ArrayList<Object>((List<?>)staged.formatter().get("matchRules"));
        var selection=GatewayInventory.map(rules.removeLast());
        if (!List.of(plan.entryIngress()).equals(selection.get("ingress"))) throw invalid();
        rules.add(rule(entry,GatewayInventory.map(selection.get("config"))));
        format.put("matchRules",List.copyOf(rules));

        var fallback=receiver.memberRoute(entry,ingressClass);
        var tls=new LinkedHashMap<>(fallback.annotations());
        tls.remove("higress.io/exact-match-header-x-envoy-internal-route");
        tls.remove("higress.io/request-header-control-remove");
        tls.put(CallGuidePublication.RESPONSE_HEADER,RestMcpRouteWitness.HEADER+" "+marker(request.jobId(),entry));
        // Without the exact filters, the only route is to the private redemption listener, which rejects this path.
        var backend=Map.of("service",Map.of("name",receiver.service(),"port",Map.of("number",receiver.port())));
        var ingress=Map.<String,Object>of("ingressClassName",ingressClass,
            "tls",List.of(Map.of("secretName",inputs.publicTlsSecret())),
            "rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",path,"pathType","Exact","backend",backend))))));
        return new Projection(entry,ingress,Map.copyOf(tls),Map.copyOf(format),router(staged,entry,false),router(staged,entry,true),
            extAuth(inputs.extAuthUrl(),entry,issuer),issuer);
    }

    private static boolean membersMatch(RestMcpAggregateStage.DeploymentRequest request,RestMcpAggregateProjection.Plan plan,
                                        RestMcpAggregateProjection.Staged staged) {
        var tools=request.enrollment().tools();
        if (tools.size()!=plan.members().size() || tools.size()!=staged.members().size()) return false;
        for (int i=0;i<tools.size();i++) {
            var t=tools.get(i);
            var m=plan.members().get(i);
            if (!t.ingress().equals(m.ingress()) || !t.sourceId().equals(m.sourceId()) || !t.wireName().equals(m.wireToolName())
                || !staged.members().get(i).ingress().equals(m.ingress())) return false;
        }
        return true;
    }

    private static Map<String,Object> router(RestMcpAggregateProjection.Staged staged,String entry,boolean enabled) {
        var spec=new LinkedHashMap<>(staged.router());
        spec.put("matchRules",List.of(rule(entry,Map.of("enable",enabled))));
        return Map.copyOf(spec);
    }

    static Map<String,Object> extAuth(String url,String entry,RestMcpDeploymentWitness.IssuerRoute issuer) {
        String sha=LegacyMcpProtectedNativeProjection.EXT_AUTH_SHA;
        var endpoint=Map.of("service_name",issuer.cluster().host(),"service_host",issuer.listener().authority(),
            "service_port",issuer.cluster().port(),"request_method","POST","path",ISSUE_PATH);
        var request=Map.of("with_request_body",true,"max_request_body_bytes",RestMcpGuardedCall.MAX_BODY,
            "allowed_headers",List.of(Map.of("exact","content-type"),Map.of("exact","content-encoding")));
        var response=Map.of("allowed_upstream_headers",List.of(Map.of("exact",RestMcpGuardedCall.PROOF_HEADER)),
            "allowed_client_headers",List.of(Map.of("exact","content-type")));
        var http=Map.of("endpoint_mode","forward_auth","timeout",3000,"endpoint",endpoint,
            "authorization_request",request,"authorization_response",response);
        var config=Map.of("failure_mode_allow",false,"status_on_error",503,"http_service",http);
        return Map.of("url",RestMcpAggregateProjection.artifact(url,sha),"sha256",sha,"phase","AUTHN","priority",400,
            "failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(rule(entry,config)));
    }

    private static Map<String,Object> rule(String entry, Map<String,?> config) {
        return Map.of("ingress",List.of(entry),"configDisable",false,"config",config);
    }

    static final String UNVERIFIED="REST_MCP_STABLE_ENTRY_UNVERIFIED";

    static ApiException invalid() {
        return new ApiException(409,UNVERIFIED,"无法确认 MCP 正式入口与本次发布对应，当前入口不变。");
    }
}
