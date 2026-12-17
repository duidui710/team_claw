package com.ciic.platform;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Deployment-side transport intent for stock Higress. This does not enroll Secrets, install a
 * rule, or attest live delivery. The Market publisher must not get EnvoyFilter/Secret writes. */
final class LegacyMcpProtectedNativeTransport {
    private static final String LABEL="[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final String CLUSTER_ID="[A-Za-z0-9][A-Za-z0-9._-]{0,127}";
    private static final Map<String,Object> ADS=Map.of("ads",Map.of(),"resource_api_version","V3");
    private static final String TLS="envoy.transport_sockets.tls";
    private final NativeGatewayConnection connection;
    private final SdsScope scope;

    /** Stock SDS cluster ID can differ from the Market adapter's logical cluster ID. These
     * deployment-owned names must first be attested against the enrolled gateway and materials. */
    record SdsScope(String clusterId,String signerSecret,String targetSecret) {
        SdsScope {
            if (clusterId==null || !clusterId.matches(CLUSTER_ID) || !label(signerSecret) || !label(targetSecret)
                || signerSecret.equals(targetSecret) || signerSecret.equals(targetSecret+"-cacert")
                || targetSecret.equals(signerSecret+"-cacert")) throw conflict();
        }
        @Override public String toString(){return "Legacy MCP separate gateway SDS identities";}
    }

    record Projection(String signerCluster,String targetCluster,Map<String,Object> envoyFilter) {
        @Override public String toString(){return "Legacy MCP private gateway transport projection";}
    }

    LegacyMcpProtectedNativeTransport(NativeGatewayConnection connection,SdsScope scope) {
        this.connection=Objects.requireNonNull(connection);
        this.scope=Objects.requireNonNull(scope);
    }

    Projection project(LegacyMcpProtectedReleaseBinding binding) {
        var owner=binding.owner();
        var path=binding.approved().route().publicRoute().publicPrefix();
        var root="/mcp-servers/";
        if (connection.mode!=NativeGatewayConnection.Mode.KUBERNETES
            || !path.startsWith(root) || !label(path.substring(root.length()))
            || LegacyMcpReleaseProbeExchange.publicProbe(path)
            || connection.namespace.equals(owner.signer().namespace())
            || !label(connection.namespace)) throw conflict();
        var signer=owner.signer();
        var target=owner.target();
        var signerCluster=cluster(signer);
        var targetCluster=cluster(target);
        var signerTransport=tls(signer,scope.signerSecret());
        var targetTransport=tls(target,scope.targetSecret());
        // No signer Ingress is needed: only the exact Wasm outbound cluster can call this listener.
        // Use the enrolled Service DNS, never a DB/customer URL, Pod IP, or a fallback cluster.
        var address=Map.of("socket_address",Map.of("address",signer.host(),"port_value",signer.port()));
        var load=Map.of("cluster_name",signerCluster,"endpoints",List.of(Map.of("lb_endpoints",List.of(Map.of("endpoint",Map.of("address",address))))));
        var signerConfig=Map.<String,Object>of("name",signerCluster,"type","STRICT_DNS","dns_lookup_family","V4_ONLY",
            "connect_timeout","1s","transport_socket",signerTransport,"load_assignment",load);
        var signerPatch=Map.of("applyTo","CLUSTER","match",Map.of("context","GATEWAY"),"patch",Map.of("operation","ADD","value",signerConfig));
        // Do not replace stock discovery; configure only this enrolled target's exact upstream cluster.
        var targetPatch=Map.of("applyTo","CLUSTER","match",Map.of("context","GATEWAY","cluster",Map.of("name",targetCluster)),
            "patch",Map.of("operation","MERGE","value",Map.of("transport_socket",targetTransport)));
        var spec=Map.of("workloadSelector",Map.of("labels",Map.of("app","higress-gateway")),
            "configPatches",List.of(targetPatch,signerPatch));
        var metadata=Map.of("name","mcp-"+path.substring(root.length())+"-mtls.internal","namespace",connection.namespace,
            "labels",Map.of("platform.ciic.com/managed-by",connection.managedBy,"platform.ciic.com/capability",binding.job().capabilityId()),
            "annotations",Map.of("higress.io/resource-description","市场发布私有双向 TLS（旧版 MCP）"));
        return new Projection(signerCluster,targetCluster,Map.of("apiVersion","networking.istio.io/v1alpha3",
            "kind","EnvoyFilter","metadata",metadata,"spec",spec));
    }

    private Map<String,Object> tls(LegacyMcpProtectedReleaseBinding.Peer peer,String secret) {
        var ref="kubernetes-ingress://"+scope.clusterId()+"/"+connection.namespace+"/"+secret;
        var checks=Map.of("match_typed_subject_alt_names",List.of(Map.of("san_type","DNS","matcher",Map.of("exact",peer.host()))));
        var validation=Map.of("validation_context_sds_secret_config",sds(ref+"-cacert"),"default_validation_context",checks);
        var common=Map.of("tls_certificate_sds_secret_configs",List.of(sds(ref)),"combined_validation_context",validation);
        return Map.of("name",TLS,"typed_config",Map.of("@type","type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.UpstreamTlsContext",
            "sni",peer.host(),"common_tls_context",common));
    }

    private static Map<String,Object> sds(String ref){return Map.of("name",ref,"sds_config",ADS);}
    private static String cluster(LegacyMcpProtectedReleaseBinding.Peer peer){return "outbound|"+peer.port()+"||"+peer.host();}
    private static boolean label(String value){return value!=null && value.matches(LABEL);}
    private static ApiException conflict(){return LegacyMcpProtectedReleaseBinding.conflict();}
}
