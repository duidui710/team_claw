package com.ciic.platform;

import java.net.URI;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.*;

class LegacyMcpProtectedReleaseBindingTest {
    private final KeyVault vault = new KeyVault("21".repeat(32),"43".repeat(32));
    private final Scope scope = new Scope(KeyVault.id("release"),KeyVault.id("cap"),KeyVault.id("revision"),null,KeyVault.id("interface"));
    private final Peer signer = new Peer("signer","owner-ns","00000000-0000-0000-0000-000000000002",8443);
    private final Peer target = new Peer("target","owner-ns","00000000-0000-0000-0000-000000000003",8444);
    private final String uid = "00000000-0000-0000-0000-000000000001";
    private final Owner owner = owner(uid,"c".repeat(64),target,"/protected");
    private final LegacyMcpIngress.Target source = new LegacyMcpIngress.Target("example.dns:9443","origin.example.invalid",true);

    private Owner owner(String workload,String pin,Peer protectedTarget,String targetPrefix) {
        return ownerFor(mount(scope.capabilityId(),scope.revisionId(),scope.interfaceId(),"/mcp-servers/example",
            "market.example.invalid","/api","/api/sse","https://origin.example.invalid:9443"),workload,pin,protectedTarget,targetPrefix);
    }
    private Mount mount(String capability,String revision,String iface,String path,String authority,String prefix,String sse,String origin) {
        return new Mount(capability,revision,iface,path,authority,prefix,sse,URI.create(origin));
    }
    private Owner ownerFor(Mount mount,String workload,String pin,Peer protectedTarget,String targetPrefix) {
        return new Owner(workload,pin,mount,signer,protectedTarget,"/sign",targetPrefix);
    }

    private final LegacyMcpPublication.BoundPlan approved = approved("f".repeat(64));
    private LegacyMcpPublication.BoundPlan approved(String registryVersion) {
        return new LegacyMcpPublication.BoundPlan(
            new LegacyMcpPublication.Plan(LegacyMcpRoute.forPublication("example","/api/sse","/sse"),
                new LegacyMcpPublication.NativeSuffix("stock-config-uid","/sse")),
            new LegacyMcpPublication.Source("upstream-1","example","example.dns",
                new NativeRegistryLink("a".repeat(64),"stock-bridge-uid",NativeRegistryLink.SCOPE,registryVersion)));
    }

    @Test void roundTripsUnderOneJobWithoutPuttingEndpointsInLogs() {
        var frozen = freeze(scope,approved,source,owner);
        assertEquals(URI.create("https://origin.example.invalid:9443"),frozen.businessOrigin());
        String sealed=frozen.seal(vault);
        assertNotEquals(sealed,frozen.seal(vault));
        assertFalse(sealed.contains("origin.example.invalid"));
        assertFalse(frozen.toString().contains(owner.target().host()));
        assertDoesNotThrow(()->freeze(scope,approved,source,owner).requireCurrent(vault,sealed));
        assertThrows(ApiException.class,()->frozen.requireCurrent(vault,"not-a-seal"));
        assertThrows(ApiException.class,()->frozen.requireCurrent(vault,null));
    }

    @Test void aNewJobOrDifferentBusinessSourceCannotReuseASeal() {
        String sealed=freeze(scope,approved,source,owner).seal(vault);
        var otherJob=new Scope(KeyVault.id("release"),scope.capabilityId(),scope.revisionId(),null,scope.interfaceId());
        var priorChanged=new Scope(scope.jobId(),scope.capabilityId(),scope.revisionId(),KeyVault.id("revision"),scope.interfaceId());
        reject(freeze(otherJob,approved,source,owner),sealed);
        reject(freeze(priorChanged,approved,source,owner),sealed);
        reject(freeze(scope,approved("e".repeat(64)),source,owner),sealed);
        assertThrows(ApiException.class,()->freeze(scope,approved,new LegacyMcpIngress.Target("example.dns:9443","other.example.invalid",true),owner));
    }

    @Test void aHealthyOwnerForAnotherMountRevisionInterfaceOrUpstreamCannotBeAdmitted() {
        String cap=scope.capabilityId(),rev=scope.revisionId(),iface=scope.interfaceId();
        String path="/mcp-servers/example",auth="market.example.invalid",org="https://origin.example.invalid:9443";
        for (var wrong : new Mount[]{
            mount(KeyVault.id("cap"),rev,iface,path,auth,"/api","/api/sse",org),
            mount(cap,KeyVault.id("revision"),iface,path,auth,"/api","/api/sse",org),
            mount(cap,rev,KeyVault.id("interface"),path,auth,"/api","/api/sse",org),
            mount(cap,rev,iface,path+"-other",auth,"/api","/api/sse",org),
            mount(cap,rev,iface,path,auth,"/other","/other/sse",org),
            mount(cap,rev,iface,path,auth,"/api","/api/other-sse",org),
            mount(cap,rev,iface,path,auth,"/api","/api/sse","https://origin.example.invalid:9444")
        }) assertThrows(ApiException.class,()->freeze(scope,approved,source,ownerFor(wrong,uid,owner.configSha256(),target,"/protected")));
    }

    @Test void sameNamedReplacementAndConfigurationChangesAreNotInPlaceUpdates() {
        String sealed=freeze(scope,approved,source,owner).seal(vault);
        reject(freeze(scope,approved,source,owner(uid,"d".repeat(64),target,"/protected")),sealed);
        reject(freeze(scope,approved,source,owner(uid,"c".repeat(64),target,"/different")),sealed);
        var sameName = new Peer(target.name(),target.namespace(),"00000000-0000-0000-0000-000000000004",target.port());
        reject(freeze(scope,approved,source,owner(uid,"c".repeat(64),sameName,"/protected")),sealed);
        reject(freeze(scope,approved,source,owner(sameName.serviceUid(),"c".repeat(64),target,"/protected")),sealed);
    }

    @Test void onlyDistinctPrivateRolesAndTheVerifiedHttpsDnsSourceAreAccepted() {
        assertThrows(ApiException.class,()->owner(uid,"c".repeat(64),signer,"/protected"));
        assertThrows(ApiException.class,()->owner(uid,"c".repeat(64),target,"/"));
        var m=owner.mount();
        assertThrows(ApiException.class,()->ownerFor(mount(m.capabilityId(),m.revisionId(),m.interfaceId(),m.publicPath(),target.host()+":443",
            m.upstreamPrefix(),m.upstreamSsePath(),m.businessOrigin().toString()),uid,owner.configSha256(),target,"/protected"));
        for (var invalid : new LegacyMcpIngress.Target[]{
            new LegacyMcpIngress.Target("example.static:9443",source.dnsHost(),true),
            new LegacyMcpIngress.Target("example.dns:9443",source.dnsHost(),false),
            new LegacyMcpIngress.Target("other.dns:9443",source.dnsHost(),true),
            new LegacyMcpIngress.Target("example.dns:9443",target.host(),true),
            new LegacyMcpIngress.Target("example.dns:9443",owner.publicAuthority(),true),
            new LegacyMcpIngress.Target("example.dns:9443","user@origin.example.invalid",true),
            new LegacyMcpIngress.Target("example.dns:99999",source.dnsHost(),true)
        }) assertThrows(ApiException.class,()->freeze(scope,approved,invalid,owner));
    }

    private void reject(LegacyMcpProtectedReleaseBinding binding,String sealed) {
        var error=assertThrows(ApiException.class,()->binding.requireCurrent(vault,sealed));
        assertEquals("LEGACY_MCP_PROTECTED_BINDING_CHANGED",error.code);
    }
}
