package com.ciic.platform;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpProtectedNativeProjectionTest {
    private static final URI ARTIFACT=URI.create("https://plugins.example.invalid/ext-auth/2.0.3/plugin.wasm");
    private static final URI BUSINESS=URI.create("https://business.example.invalid:9443");
    private static final String GW_NS="higress-fixture";
    private static final String OWNER_NS="market-owner-fixture";
    private static final String UID="00000000-0000-0000-0000-00000000000";
    @TempDir Path files;
    private NativeGatewayConnection connection;
    private LegacyMcpProtectedNativeProjection projection;
    private final Scope job=new Scope(KeyVault.id("release"),KeyVault.id("cap"),KeyVault.id("revision"),null,KeyVault.id("interface"));

    @BeforeEach void setup() throws Exception {
        var store=KeyStore.getInstance("PKCS12");
        try (var in=Files.newInputStream(Path.of(System.getProperty("java.home"),"lib","security","cacerts"))) { store.load(in,null); }
        var ca=Files.write(files.resolve("ca.der"),store.getCertificate(store.aliases().nextElement()).getEncoded());
        var token=Files.writeString(files.resolve("identity"),"unit-test-no-network");
        connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
            "fixture","https://127.0.0.1:1","https://127.0.0.1:1",GW_NS,"higress","market-fixture","key-auth.internal","capture",
            "default",token.toString(),ca.toString(),""));
        projection=new LegacyMcpProtectedNativeProjection(connection,ARTIFACT);
    }

    @Test void bothStockPrefixMountsUseOnlyTheEnrolledTargetAndExactPrivatePaths() {
        var binding=binding("sales-tools","/legacy/events/sse","/events/sse",OWNER_NS,"/private/sales");
        var expected="/private/sales";
        var preview=LegacyMcpRevision.previewName(job.jobId());
        var result=projection.project(binding);
        assertEquals("mcp-server-sales-tools.internal",result.formal().name());
        assertEquals(preview,result.probe().name());
        assertEquals("/mcp-servers/sales-tools/events/sse",result.formal().publicRoute().publicSsePath());
        assertEquals("/mcp-servers/"+preview+"/events/sse",result.probe().publicRoute().publicSsePath());
        assertEquals(expected,result.formal().targetPrefix());
        assertEquals(expected+"/"+preview,result.probe().targetPrefix());
        assertEquals(LegacyMcpReleaseProbeExchange.targetPrefix(binding.owner(),job.jobId()),result.probe().targetPrefix());
        assertDoesNotThrow(()->new LegacyMcpGuardedExchange.Deployment(
            new LegacyMcpCommittedAccess.Mount(job.capabilityId(),job.revisionId(),job.interfaceId(),result.formal().publicRoute().publicPrefix()),
            result.formal().publicRoute(),binding.owner().publicAuthority(),binding.owner().target().host(),expected,BUSINESS));
        for (var mount:List.of(result.formal(),result.probe())) {
            var metadata=map(mount.resource(),"metadata");
            var annotations=map(metadata,"annotations");
            var labels=map(metadata,"labels");
            assertEquals(GW_NS,metadata.get("namespace"));
            assertEquals(job.capabilityId(),labels.get("platform.ciic.com/capability"));
            assertEquals("market-fixture",labels.get("platform.ciic.com/managed-by"));
            assertEquals(mount==result.formal()?"DIRECT_ROUTE":null,labels.get("higress.io/mcp-server-type"));
            assertEquals(mount==result.formal()?"mcp-server":null,labels.get("higress.io/biz-type"));
            assertEquals(mount.targetPrefix(),annotations.get("higress.io/rewrite-path"));
            assertEquals(mount.targetPrefix(),annotations.get("higress.io/mcp-server-path-rewrite-prefix"));
            assertEquals(binding.owner().target().host(),annotations.get("higress.io/upstream-vhost"));
            assertEquals(binding.owner().target().host()+":8443",annotations.get("higress.io/destination"));
            assertFalse(annotations.containsKey("higress.io/request-header-control-remove"));
            assertFalse(annotations.containsKey("higress.io/backend-protocol"));
            assertTrue(annotations.keySet().stream().noneMatch(k->k.contains("proxy-ssl")));
            assertEquals("off",annotations.get("higress.io/proxy-next-upstream"));
            assertEquals("false",annotations.get("higress.io/ignore-path-case"));
            var path=first(map(first(map(mount.resource(),"spec"),"rules"),"http"),"paths");
            assertEquals("Prefix",path.get("pathType"));
            assertEquals(mount.publicRoute().publicPrefix(),path.get("path"));
            assertEquals("McpBridge",map(map(path,"backend"),"resource").get("kind"));
            assertFalse(mount.resource().toString().contains(BUSINESS.getHost()));
            assertFalse(mount.resource().toString().contains(binding.owner().signer().host()));
            assertFalse(mount.toString().contains(binding.owner().target().host()));
        }
    }

    @Test void usesPinnedFailClosedOfficialPluginOnlyOnTheExactMountsAndCanRetireJustTheProbe() {
        var binding=binding("sales-tools","/legacy/sse","/sse",OWNER_NS,"/private/sales");
        var result=projection.project(binding);
        var full=result.withProbe();
        var formal=result.withoutProbe();
        assertEquals("mcp-sales-tools-ext-auth.internal",result.pluginName());
        assertEquals(full.get("metadata"),formal.get("metadata"));
        var spec=map(full,"spec");
        assertEquals(ARTIFACT.toString(),spec.get("url"));
        assertEquals(LegacyMcpProtectedNativeProjection.EXT_AUTH_SHA,spec.get("sha256"));
        assertEquals("FAIL_CLOSE",spec.get("failStrategy"));
        assertEquals("AUTHN",spec.get("phase"));
        assertEquals(true,spec.get("defaultConfigDisable"));
        assertFalse(spec.containsKey("defaultConfig"));
        var rule=first(spec,"matchRules");
        assertEquals(List.of(result.formal().name(),result.probe().name()),rule.get("ingress"));
        assertEquals(false,rule.get("configDisable"));
        var retained=first(map(formal,"spec"),"matchRules");
        assertEquals(List.of(result.formal().name()),retained.get("ingress"));
        assertEquals(rule.get("config"),retained.get("config"));
        var config=map(rule,"config");
        assertEquals(false,config.get("failure_mode_allow"));
        assertEquals(503,config.get("status_on_error"));
        var http=map(config,"http_service");
        assertEquals("forward_auth",http.get("endpoint_mode"));
        assertEquals(Map.of("with_request_body",false),http.get("authorization_request"));
        var signer=binding.owner().signer();
        assertEquals(Map.of("service_name",signer.host(),"service_host",signer.host(),"service_port",signer.port(),
            "request_method","GET","path",binding.owner().signerPath()),http.get("endpoint"));
        assertEquals(Map.of("allowed_upstream_headers",List.of(Map.of("exact","x-platform-legacy-mcp-proof")),
            "allowed_client_headers",List.of(Map.of("exact","content-type"))),http.get("authorization_response"));
        assertFalse(full.toString().contains(binding.owner().target().host()));
    }

    @Test void privateTransportUsesTwoExactSeparateStockClustersAndTlsIdentities() {
        var binding=binding("sales-tools","/legacy/events/sse","/events/sse",OWNER_NS,"/private/sales");
        var scope=new LegacyMcpProtectedNativeTransport.SdsScope("Stock-Kubernetes","mcp-signer-client","mcp-target-client");
        var transport=new LegacyMcpProtectedNativeTransport(connection,scope).project(binding);
        var owner=binding.owner();
        var meta=map(transport.envoyFilter(),"metadata");
        assertEquals("EnvoyFilter",transport.envoyFilter().get("kind"));
        assertEquals(GW_NS,meta.get("namespace"));
        assertEquals("mcp-sales-tools-mtls.internal",meta.get("name"));
        var spec=map(transport.envoyFilter(),"spec");
        assertEquals(Map.of("labels",Map.of("app","higress-gateway")),spec.get("workloadSelector"));
        var patches=(List<?>)spec.get("configPatches");
        assertEquals(2,patches.size());
        var target=GatewayInventory.map(patches.get(0));
        var signer=GatewayInventory.map(patches.get(1));
        assertEquals("outbound|8443||"+owner.target().host(),transport.targetCluster());
        assertEquals("outbound|9450||"+owner.signer().host(),transport.signerCluster());
        assertEquals(Map.of("context","GATEWAY","cluster",Map.of("name",transport.targetCluster())),target.get("match"));
        assertEquals(Map.of("context","GATEWAY"),signer.get("match"));
        assertEquals("CLUSTER",signer.get("applyTo"));
        assertEquals("CLUSTER",target.get("applyTo"));
        var tPatch=map(target,"patch");
        var sPatch=map(signer,"patch");
        assertEquals("MERGE",tPatch.get("operation"));
        assertEquals("ADD",sPatch.get("operation"));
        var targetValue=map(tPatch,"value");
        var signerValue=map(sPatch,"value");
        assertEquals(java.util.Set.of("transport_socket"),targetValue.keySet());
        assertEquals(transport.signerCluster(),signerValue.get("name"));
        assertEquals("STRICT_DNS",signerValue.get("type"));
        assertEquals("V4_ONLY",signerValue.get("dns_lookup_family"));
        var endpoint=map(first(first(map(signerValue,"load_assignment"),"endpoints"),"lb_endpoints"),"endpoint");
        assertEquals(Map.of("socket_address",Map.of("address",owner.signer().host(),"port_value",9450)),endpoint.get("address"));
        assertTransport(signerValue,owner.signer().host(),"mcp-signer-client");
        assertTransport(targetValue,owner.target().host(),"mcp-target-client");
        assertFalse(transport.envoyFilter().toString().contains(BUSINESS.getHost()));
        assertFalse(transport.toString().contains(owner.signer().host()));
    }

    @Test void protectedNativeRequestsAreSeparateAndUseTheFullObservedIdentity() {
        var projected=binding("sales-tools","/legacy/sse","/sse",OWNER_NS,"/private/sales");
        var objects=new LegacyMcpProtectedNativeObjects(connection,projection,projected);
        var extension=LegacyMcpProtectedNativeObjects.Resource.EXTENSION;
        var internal=LegacyMcpProtectedNativeObjects.Resource.INTERNAL;
        var mounted=LegacyMcpProtectedNativeObjects.Form.MOUNTED;
        var json=JsonMapper.builder().build();
        var create=objects.create(extension);
        assertEquals("POST",create.method());
        assertThrows(ApiException.class,()->connection.scope(objects.path(extension),"PUT"));
        assertThrows(ApiException.class,()->connection.scope(objects.path(extension),"DELETE"));
        assertThrows(ApiException.class,()->connection.validateWrite(create.path(),create.method(),create.body()));
        var live=json.readValue(create.body(),Map.class);
        assertEquals(objects.document(extension,mounted),live);
        var metadata=map(live,"metadata");
        metadata.put("uid","confirmed-uid");metadata.put("resourceVersion","42");
        var retire=objects.retireExtension(live,"confirmed-uid");
        assertEquals(objects.path(extension),retire.path());
        assertEquals("PUT",retire.method());
        var narrowed=json.readValue(retire.body(),Map.class);
        assertEquals("42",map(narrowed,"metadata").get("resourceVersion"));
        assertEquals(objects.document(extension,LegacyMcpProtectedNativeObjects.Form.RETIRED).get("spec"),narrowed.get("spec"));
        metadata.put("finalizers",List.of("operator.example/keep"));
        assertThrows(ApiException.class,()->objects.retireExtension(live,"confirmed-uid"));
        metadata.remove("finalizers");
        map(metadata,"annotations").put("operator.example/note","保持原生配置");
        assertThrows(ApiException.class,()->objects.retireExtension(live,"confirmed-uid"));
        var route=json.readValue(objects.create(internal).body(),Map.class);
        var routeMeta=map(route,"metadata");
        routeMeta.put("uid","route-uid");routeMeta.put("resourceVersion","93");
        var delete=objects.deleteInternal(route,"route-uid");
        assertEquals(objects.path(internal),delete.path());
        assertEquals("DELETE",delete.method());
        assertEquals(Map.of("uid","route-uid","resourceVersion","93"),map(json.readValue(delete.body(),Map.class),"preconditions"));
        assertThrows(ApiException.class,()->objects.deleteInternal(route,null));
        assertThrows(ApiException.class,()->objects.deleteInternal(route,"previous-uid"));
        routeMeta.put("deletionTimestamp","2026-12-11T00:00:00Z");
        assertThrows(ApiException.class,()->objects.deleteInternal(route,"route-uid"));
    }

    @Test void privateTransportRejectsIdentityCollisionsAndNonIsolatedOwners() {
        for (var pair:List.of(List.of("single","single"),List.of("signer","signer-cacert"),
            List.of("target-cacert","target"),List.of("other/secret","target"),List.of("signer","_target")))
            assertThrows(ApiException.class,()->new LegacyMcpProtectedNativeTransport.SdsScope("Kubernetes",pair.getFirst(),pair.getLast()));
        assertThrows(ApiException.class,()->new LegacyMcpProtectedNativeTransport.SdsScope("bad/namespace","signer","target"));
        var renderer=new LegacyMcpProtectedNativeTransport(connection,
            new LegacyMcpProtectedNativeTransport.SdsScope("Kubernetes","signer","target"));
        assertThrows(ApiException.class,()->renderer.project(binding("sales","/legacy/sse","/sse",GW_NS,"/private/sales")));
        assertThrows(ApiException.class,()->renderer.project(binding("platform-probe-test","/legacy/sse","/sse",OWNER_NS,"/private/sales")));
    }

    private static void assertTransport(Map<String,Object> cluster,String host,String secret) {
        var socket=map(cluster,"transport_socket");
        assertEquals("envoy.transport_sockets.tls",socket.get("name"));
        var config=map(socket,"typed_config");
        assertEquals(host,config.get("sni"));
        var common=map(config,"common_tls_context");
        var client=first(common,"tls_certificate_sds_secret_configs");
        var validation=map(common,"combined_validation_context");
        var san=first(map(validation,"default_validation_context"),"match_typed_subject_alt_names");
        assertEquals(Map.of("san_type","DNS","matcher",Map.of("exact",host)),san);
        var ref="kubernetes-ingress://Stock-Kubernetes/"+GW_NS+"/"+secret;
        var src=Map.of("ads",Map.of(),"resource_api_version","V3");
        assertEquals(Map.of("name",ref,"sds_config",src),client);
        assertEquals(Map.of("name",ref+"-cacert","sds_config",src),validation.get("validation_context_sds_secret_config"));
    }

    @Test void rejectsReservedNamesOverlapUntrustedArtifactOrSharedNamespace() {
        assertThrows(ApiException.class,()->projection.project(binding("platform-probe-other","/legacy/sse","/sse",OWNER_NS,"/private/sales")));
        assertThrows(ApiException.class,()->projection.project(binding("sales","/legacy/platform-probe-sse","/platform-probe-sse",OWNER_NS,"/private/sales")));
        assertThrows(ApiException.class,()->projection.project(binding("sales","/legacy/sse","/sse",GW_NS,"/private/sales")));
        assertThrows(ApiException.class,()->projection.project(binding("sales","/legacy/sse","/sse",OWNER_NS,"/"+"a".repeat(245))));
        for (String invalid:List.of("http://plugins.invalid/ext.wasm","https://user@plugins.invalid/ext.wasm",
            "https://plugins.invalid/ext.wasm#fragment","https://plugins.invalid/ext.wasm?bearer=x","https://plugins.invalid/../ext.wasm"))
            assertThrows(IllegalArgumentException.class,()->new LegacyMcpProtectedNativeProjection(connection,URI.create(invalid)));
    }

    @Test
    @EnabledIfSystemProperty(named="legacyMcpProjectionFixture",matches="[a-f0-9]{12}")
    void exportTwoIsolatedIngressProjections() throws Exception {
        var id=System.getProperty("legacyMcpProjectionFixture");
        var ownerNamespace="legacy-mtls-"+id;
        var resourceLabel=ownerNamespace;
        var isolated=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
            "kind-ai-platform-native-boundary","https://127.0.0.1:1","https://127.0.0.1:1","higress-boundary","higress",
            resourceLabel,"key-auth.internal","capture","default",files.resolve("identity").toString(),files.resolve("ca.der").toString(),""));
        var frozen=binding(ownerNamespace,"/legacy/events/sse","/events/sse",ownerNamespace,"/fixture/protected");
        Files.write(Path.of("target","legacy-mcp-projection-"+id+".json"),
            JsonMapper.builder().build().writeValueAsBytes(exportBundle(isolated, frozen,
                System.getProperty("legacyMcpStockSdsCluster","Kubernetes"))),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
    }

    static Map<String,Object> exportBundle(NativeGatewayConnection isolated, LegacyMcpProtectedReleaseBinding frozen,
                                            String stockSdsCluster) {
        var result=new LegacyMcpProtectedNativeProjection(isolated,ARTIFACT).project(frozen);
        var mounts=List.of(result.formal(),result.probe()).stream().map(mount->Map.of(
            "resource",mount.resource(),"publicPrefix",mount.publicRoute().publicPrefix(),"targetPrefix",mount.targetPrefix())).toList();
        var label=isolated.managedBy;
        var transport=new LegacyMcpProtectedNativeTransport(isolated,new LegacyMcpProtectedNativeTransport.SdsScope(
            stockSdsCluster,label+"-signer-client",label+"-target-client")).project(frozen);
        return Map.of("mounts",mounts,"plugin",result.withProbe(),"retiredPlugin",result.withoutProbe(),
            "transport",transport.envoyFilter(),"signerCluster",transport.signerCluster(),"targetCluster",transport.targetCluster());
    }

    @Test @EnabledIfSystemProperty(named="legacyMcpIsolatedControlFixture",matches="/private/tmp/market-protected-k8s-[a-z0-9_]+")
    void stockKubernetesConfirmsTheExactConditionalJavaWrites() throws Exception {
        var fixture=Path.of(System.getProperty("legacyMcpIsolatedControlFixture"));
        var namespace=Files.readString(fixture.resolve("namespace")).strip();
        assertTrue(namespace.matches("market-protected-api-[a-f0-9]{12}"));
        var api=Files.readString(fixture.resolve("api-origin")).strip();
        var gateway=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
            "isolated-protected-control-fixture",api,"https://127.0.0.1:1",namespace,namespace,namespace,
            "key-auth.internal","capture","default",fixture.resolve("token").toString(),fixture.resolve("ca.pem").toString(),""));
        var binding=binding(namespace,"/legacy/sse","/sse",OWNER_NS,"/private/sales");
        var objects=new LegacyMcpProtectedNativeObjects(gateway,new LegacyMcpProtectedNativeProjection(gateway,ARTIFACT),binding);
        var json=JsonMapper.builder().build();
        var mounted=LegacyMcpProtectedNativeObjects.Form.MOUNTED;
        var retired=LegacyMcpProtectedNativeObjects.Form.RETIRED;
        var ext=LegacyMcpProtectedNativeObjects.Resource.EXTENSION;
        var formal=LegacyMcpProtectedNativeObjects.Resource.FORMAL;
        var internal=LegacyMcpProtectedNativeObjects.Resource.INTERNAL;
        var identities=new java.util.EnumMap<LegacyMcpProtectedNativeObjects.Resource,String>(LegacyMcpProtectedNativeObjects.Resource.class);
        for (var kind:List.of(ext,formal,internal)) {
            assertEquals(404,gateway.protectedLegacyRead(objects,kind).statusCode());
            var created=gateway.protectedLegacyCreate(objects,kind);
            assertEquals(201,created.statusCode(),"named disposable object creation");
            var receipt=objects.require(kind,mounted,json.readValue(created.body(),Map.class),null);
            var read=gateway.protectedLegacyRead(objects,kind);
            assertEquals(200,read.statusCode(),"named disposable object readback");
            assertEquals(receipt,objects.require(kind,mounted,json.readValue(read.body(),Map.class),receipt.uid()));
            identities.put(kind,receipt.uid());
        }
        var inventory=new GatewayInventory(gateway,null);
        assertEquals(2,inventory.protectedLegacyMounts(job.capabilityId(),objects,identities).size());
        Map<String,Object> extension=json.readValue(gateway.protectedLegacyRead(objects,ext).body(),Map.class);
        var updated=gateway.protectedLegacyRetireExtension(objects,extension,identities.get(ext));
        assertEquals(200,updated.statusCode(),"conditional extension update");
        var narrowed=objects.require(ext,retired,json.readValue(updated.body(),Map.class),identities.get(ext));
        assertEquals(narrowed,objects.require(ext,retired,json.readValue(gateway.protectedLegacyRead(objects,ext).body(),Map.class),narrowed.uid()));
        assertEquals(409,gateway.protectedLegacyRetireExtension(objects,extension,identities.get(ext)).statusCode(),"stale update is rejected");
        Map<String,Object> before=json.readValue(gateway.protectedLegacyRead(objects,internal).body(),Map.class);
        assertEquals(200,gateway.protectedLegacyDeleteInternal(objects,before,identities.get(internal)).statusCode(),"conditional internal deletion");
        assertEquals(404,gateway.protectedLegacyRead(objects,internal).statusCode());
        var replacement=gateway.protectedLegacyCreate(objects,internal);
        assertEquals(201,replacement.statusCode());
        var replaced=objects.require(internal,mounted,json.readValue(replacement.body(),Map.class),null);
        assertNotEquals(identities.get(internal),replaced.uid());
        assertEquals(409,gateway.protectedLegacyDeleteInternal(objects,before,identities.get(internal)).statusCode(),"replacement survives stale delete");
        assertEquals(replaced,objects.require(internal,mounted,json.readValue(gateway.protectedLegacyRead(objects,internal).body(),Map.class),replaced.uid()));
        var adapter=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),gateway);
        var oldVersion=objects.require(ext,mounted,extension,identities.get(ext));
        assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,
            ()->adapter.protectedLegacyDeleteConfirmed(objects,ext,mounted,oldVersion)).code,"version CAS preserves the edited plugin");
        var originalInternal=objects.require(internal,mounted,before,identities.get(internal));
        assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,
            ()->adapter.protectedLegacyDeleteConfirmed(objects,internal,mounted,originalInternal)).code,"UID CAS preserves the replacement");
        var confirmedFormal=objects.require(formal,mounted,json.readValue(gateway.protectedLegacyRead(objects,formal).body(),Map.class),identities.get(formal));
        adapter.protectedLegacyDeleteConfirmed(objects,formal,mounted,confirmedFormal);
        assertEquals(404,gateway.protectedLegacyRead(objects,formal).statusCode());
        adapter.protectedLegacyDeleteConfirmed(objects,ext,retired,narrowed);
        assertEquals(404,gateway.protectedLegacyRead(objects,ext).statusCode());
        assertThrows(ApiException.class,()->adapter.protectedLegacyDeleteConfirmed(objects,formal,mounted,confirmedFormal),
            "an HTTP 404 is not a confirmed deletion");
    }

    private LegacyMcpProtectedReleaseBinding binding(String slug,String sse,String suffix,String namespace,String targetPrefix) {
        var route=LegacyMcpRoute.forPublication(slug,sse,suffix);
        var plan=new LegacyMcpPublication.Plan(route,new LegacyMcpPublication.NativeSuffix("stock-config",suffix));
        var approved=new LegacyMcpPublication.BoundPlan(plan,new LegacyMcpPublication.Source("upstream-1","business-origin","business-origin.dns",
            new NativeRegistryLink("a".repeat(64),"stock-bridge",NativeRegistryLink.SCOPE,"b".repeat(64))));
        var mount=new Mount(job.capabilityId(),job.revisionId(),job.interfaceId(),route.publicPrefix(),"market.example.invalid",
            route.upstreamPrefix(),sse,BUSINESS);
        var owner=new Owner(UID+"1","c".repeat(64),mount,new Peer("signer",namespace,UID+"2",9450),
            new Peer("protected",namespace,UID+"3",8443),"/private/authorize",targetPrefix);
        return new LegacyMcpProtectedReleaseBinding(job,approved,BUSINESS,owner);
    }

    private static Map<String,Object> map(Map<String,Object> parent,String key){return GatewayInventory.map(parent.get(key));}
    private static Map<String,Object> first(Map<String,Object> parent,String key){
        var values=(List<?>)parent.get(key);
        assertEquals(1,values.size());
        return GatewayInventory.map(values.getFirst());
    }
}
