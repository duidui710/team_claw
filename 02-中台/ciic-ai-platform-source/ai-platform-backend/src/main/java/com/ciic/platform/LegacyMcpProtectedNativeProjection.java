package com.ciic.platform;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Pure Market-side projection. Nothing here installs transport, authorizes a write or
 * proves delivery. The executor must attest the separate, exact mTLS wiring on all replicas. */
final class LegacyMcpProtectedNativeProjection {
    static final String EXT_AUTH_SHA="8b111ecd101183e285eecf631b3b25378f75b110c5302fa2517f0a5614b2f71a";
    private static final String MCP_ROOT="/mcp-servers/";
    private static final String REWRITE="higress.io/rewrite-path";
    private static final String MCP_REWRITE="higress.io/mcp-server-path-rewrite-prefix";
    private final NativeGatewayConnection connection;
    private final URI artifact;

    /** Artifact address is deployment input, not a capability or market form field. */
    LegacyMcpProtectedNativeProjection(NativeGatewayConnection connection,URI artifact) {
        this.connection=Objects.requireNonNull(connection);
        if (artifact==null || !"https".equals(artifact.getScheme()) || artifact.getHost()==null
            || artifact.getRawUserInfo()!=null || artifact.getRawQuery()!=null || artifact.getRawFragment()!=null
            || artifact.getPort()==0 || artifact.getPort()>65535
            || !LegacyMcpRoute.safePath(artifact.getRawPath()) || !artifact.getRawPath().endsWith(".wasm"))
            throw new IllegalArgumentException("A deployment-owned HTTPS mirror for the pinned ext-auth Wasm is required");
        this.artifact=artifact;
    }

    NativeGatewayConnection connection() { return connection; }

    record Mount(String name, LegacyMcpRoute publicRoute, String targetPrefix, Map<String,Object> resource) {
        @Override public String toString(){return "Legacy MCP protected ingress projection";}
    }
    record Projection(Mount formal, Mount probe, String pluginName, Map<String,Object> withProbe,
                      Map<String,Object> withoutProbe) {
        @Override public String toString(){return "Legacy MCP protected native projection";}
    }

    Projection project(LegacyMcpProtectedReleaseBinding binding) {
        var owner=binding.owner();
        var job=binding.job();
        var plan=binding.approved().route();
        var route=plan.publicRoute();
        if (connection.mode!=NativeGatewayConnection.Mode.KUBERNETES
            || !route.publicPrefix().startsWith(MCP_ROOT)
            || LegacyMcpReleaseProbeExchange.publicProbe(route.publicPrefix())
            || route.sseSuffix().startsWith("/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX)
            || !route.sseSuffix().equals(plan.nativeSuffix().path())) throw conflict();
        var slug=route.publicPrefix().substring(MCP_ROOT.length());
        var name="mcp-server-"+slug+".internal";
        var probeName=LegacyMcpRevision.previewName(job.jobId());
        var probe=plan.preview(probeName);
        var probePrefix=LegacyMcpReleaseProbeExchange.targetPrefix(owner,job.jobId());
        if (!route.publicPrefix().equals(LegacyMcpIngress.mountForNativeName(name))
            || !probe.publicPrefix().equals(LegacyMcpIngress.mountForNativeName(probeName))
            || !LegacyMcpRoute.safePath(probePrefix+probe.sseSuffix())) throw conflict();
        var formal=mount(binding,route,name,owner.targetPrefix(),false);
        var temporary=mount(binding,probe,probeName,probePrefix,true);
        var pluginName="mcp-"+slug+"-ext-auth.internal";
        return new Projection(formal,temporary,pluginName,
            plugin(binding,pluginName,List.of(name,probeName)),plugin(binding,pluginName,List.of(name)));
    }

    private Mount mount(LegacyMcpProtectedReleaseBinding binding,LegacyMcpRoute route,String name,String rewrite,
                       boolean probe) {
        var labels=new LinkedHashMap<>(labels(binding));
        labels.put("higress.io/resource-definer","higress");
        labels.put("higress.io/internal","true");
        labels.put("higress.io/domain_higress-default-domain","true");
        if (!probe) {
            labels.put("higress.io/biz-type","mcp-server");
            labels.put("higress.io/mcp-server-type","DIRECT_ROUTE");
        }
        var annotations=new LinkedHashMap<>(route.annotations(List.of()));
        annotations.put(MCP_REWRITE,rewrite);
        annotations.put(REWRITE,rewrite);
        var target=binding.owner().target();
        annotations.put("higress.io/destination",target.host()+":"+target.port());
        annotations.put("higress.io/upstream-vhost",target.host());
        annotations.put("higress.io/proxy-next-upstream","off");
        annotations.put("higress.io/resource-description",probe?"市场发布内部验收（旧版 MCP）":"由市场发布，经过独立授权（旧版 MCP）");
        if (!probe) annotations.put(CallGuidePublication.RESPONSE_HEADER,"X-Platform-Revision "+binding.job().revisionId());
        // The native DIRECT_ROUTE form uses a McpBridge resource reference, but its
        // explicit destination must be the enrolled Service FQDN in the private owner
        // namespace (ordinary Ingress Service references cannot cross namespaces).
        // The destination/Host are not proof that independent mTLS is present.
        if (connection.namespace.equals(target.namespace())) throw conflict();
        var bridge=Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",connection.bridgeName);
        var path=Map.of("path",route.publicPrefix(),"pathType","Prefix","backend",Map.of("resource",bridge));
        var spec=Map.of("ingressClassName",connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(path)))));
        var resource=Map.<String,Object>of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",
            Map.of("name",name,"namespace",connection.namespace,"labels",Map.copyOf(labels),"annotations",Map.copyOf(annotations)),
            "spec",spec);
        return new Mount(name,route,rewrite,resource);
    }

    private Map<String,Object> plugin(LegacyMcpProtectedReleaseBinding binding,String name,List<String> ingress) {
        var owner=binding.owner();
        var signer=owner.signer();
        var endpoint=Map.of("service_name",signer.host(),"service_host",signer.host(),"service_port",signer.port(),
            "request_method","GET","path",owner.signerPath());
        var request=Map.of("with_request_body",false);
        var response=Map.of("allowed_upstream_headers",List.of(Map.of("exact",
            LegacyMcpGuardedExchange.PROOF_HEADER.toLowerCase(Locale.ROOT))),
            "allowed_client_headers",List.of(Map.of("exact","content-type")));
        var http=Map.of("endpoint_mode","forward_auth","timeout",3000,"endpoint",endpoint,
            "authorization_request",request,"authorization_response",response);
        var config=Map.of("failure_mode_allow",false,"status_on_error",503,"http_service",http);
        var spec=Map.of("url",artifact.toASCIIString(),"sha256",EXT_AUTH_SHA,"phase","AUTHN","priority",400,
            "failStrategy","FAIL_CLOSE","defaultConfigDisable",true,
            "matchRules",List.of(Map.of("ingress",ingress,"configDisable",false,"config",config)));
        return Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of(
            "name",name,"namespace",connection.namespace,"labels",labels(binding),"annotations",Map.of(
                "higress.io/resource-description","市场发布授权（旧版 MCP，官方 ext-auth）")),"spec",spec);
    }

    private Map<String,String> labels(LegacyMcpProtectedReleaseBinding binding) {
        return Map.of("platform.ciic.com/managed-by",connection.managedBy,
            "platform.ciic.com/capability",binding.job().capabilityId());
    }
    private static ApiException conflict(){return LegacyMcpProtectedReleaseBinding.conflict();}
}
