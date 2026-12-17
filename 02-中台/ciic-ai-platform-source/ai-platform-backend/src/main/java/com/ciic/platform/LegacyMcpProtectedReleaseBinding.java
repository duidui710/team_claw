package com.ciic.platform;

import java.net.URI;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/** Joins the sealed business source to a distinct, independently enrolled owner for one job.
 * Sealing is not live enrollment or a data-plane witness. It never writes a route or grants access. */
record LegacyMcpProtectedReleaseBinding(Scope job, LegacyMcpPublication.BoundPlan approved,
                                         URI businessOrigin, Owner owner) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";

    record Scope(String jobId, String capabilityId, String revisionId, String previousRevisionId, String interfaceId) {
        Scope {
            if (!id(jobId,"release") || !id(capabilityId,"cap") || !id(revisionId,"revision")
                || previousRevisionId != null && (!id(previousRevisionId,"revision") || revisionId.equals(previousRevisionId))
                || !id(interfaceId,"interface")) throw conflict();
        }
    }

    record Peer(String name, String namespace, String serviceUid, int port) {
        Peer {
            if (!label(name) || !label(namespace) || !uid(serviceUid) || port<1 || port>65535) throw conflict();
        }
        String host() { return name+"."+namespace+".svc.cluster.local"; }
    }

    /** Non-secret values verified from the owner's immutable configuration, not inferred from
     * the release request. A healthy owner for another version or backend is not interchangeable. */
    record Mount(String capabilityId, String revisionId, String interfaceId, String publicPath,
                 String publicAuthority, String upstreamPrefix, String upstreamSsePath, URI businessOrigin) {
        Mount {
            if (!id(capabilityId,"cap") || !id(revisionId,"revision") || !id(interfaceId,"interface")
                || !LegacyMcpGuardedExchange.authority(publicAuthority)
                || !LegacyMcpRoute.origin(businessOrigin) || !"https".equals(businessOrigin.getScheme())
                || businessOrigin.getPort()<1 || LegacyMcpRoute.read(publicPath,upstreamPrefix,upstreamSsePath).isEmpty())
                throw conflict();
        }

        boolean agrees(Scope scope, LegacyMcpRoute route, URI origin) {
            String base = "/".equals(route.upstreamPrefix()) ? "" : route.upstreamPrefix();
            return capabilityId.equals(scope.capabilityId()) && revisionId.equals(scope.revisionId())
                && interfaceId.equals(scope.interfaceId()) && publicPath.equals(route.publicPrefix())
                && upstreamPrefix.equals(route.upstreamPrefix()) && upstreamSsePath.equals(base+route.sseSuffix())
                && businessOrigin.equals(origin);
        }
    }

    /** Identity must come from an independent deployment observation, never a market form. */
    record Owner(String workloadUid, String configSha256, Mount mount,
                 Peer signer, Peer target, String signerPath, String targetPrefix) {
        Owner {
            if (!uid(workloadUid) || !sha(configSha256) || signer==null || target==null
                || !signer.namespace().equals(target.namespace()) || signer.name().equals(target.name())
                || signer.serviceUid().equals(target.serviceUid()) || signer.port()==target.port()
                || workloadUid.equals(signer.serviceUid()) || workloadUid.equals(target.serviceUid())
                || mount==null || signer.host().equals(URI.create("https://"+mount.publicAuthority()).getHost())
                || target.host().equals(URI.create("https://"+mount.publicAuthority()).getHost())
                || !LegacyMcpRoute.safePath(signerPath) || signerPath.endsWith("/")
                || !LegacyMcpRoute.safePath(targetPrefix) || targetPrefix.endsWith("/")) throw conflict();
        }

        String publicAuthority() { return mount.publicAuthority(); }
    }

    LegacyMcpProtectedReleaseBinding {
        if (job==null || approved==null || approved.route()==null || approved.route().publicRoute()==null
            || approved.route().nativeSuffix()==null || approved.source()==null || approved.source().identity()==null
            || owner==null || !LegacyMcpRoute.origin(businessOrigin) || !"https".equals(businessOrigin.getScheme())
            || businessOrigin.getPort()<1 || businessOrigin.getHost().endsWith(".")
            || !owner.mount().agrees(job,approved.route().publicRoute(),businessOrigin)
            || URI.create("https://"+owner.publicAuthority()).getHost().equalsIgnoreCase(businessOrigin.getHost())
            || owner.signer().host().equalsIgnoreCase(businessOrigin.getHost())
            || owner.target().host().equalsIgnoreCase(businessOrigin.getHost())
            || !LegacyMcpRoute.safePath(owner.targetPrefix()+approved.route().publicRoute().sseSuffix())) throw conflict();
    }

    static LegacyMcpProtectedReleaseBinding freeze(Scope job, LegacyMcpPublication.BoundPlan approved,
                                                   LegacyMcpIngress.Target source, Owner owner) {
        // Only a verified explicit HTTPS DNS source can be used by the independent owner.
        if (approved==null || approved.source()==null || source==null || !source.tls() || source.dnsHost()==null || source.destination()==null
            || !label(approved.source().sourceName())
            || !source.destination().matches(approved.source().sourceName()+"\\.dns:[1-9][0-9]{0,4}")) throw conflict();
        int port = Integer.parseInt(source.destination().substring(source.destination().indexOf(':')+1));
        URI origin;
        try { origin = new URI("https",null,source.dnsHost(),port,null,null,null); }
        catch (java.net.URISyntaxException invalid) { throw conflict(); }
        return new LegacyMcpProtectedReleaseBinding(job,approved,origin,owner);
    }

    String seal(KeyVault vault) {
        return vault.encrypt(JSON.writeValueAsString(this), context(job));
    }

    /** Caller must re-read and reconstruct current source and owner identities, not reuse a prior observation. */
    void requireCurrent(KeyVault vault, String sealed) {
        if (!equals(open(vault,job,sealed))) throw conflict();
    }

    static LegacyMcpProtectedReleaseBinding open(KeyVault vault, Scope job, String sealed) {
        if (sealed==null || sealed.length()>24_576) throw conflict();
        final LegacyMcpProtectedReleaseBinding previous;
        try {
            previous=JSON.readValue(vault.decrypt(sealed,context(job)),LegacyMcpProtectedReleaseBinding.class);
        } catch (RuntimeException invalid) { throw conflict(); }
        if (previous==null || !job.equals(previous.job())) throw conflict();
        return previous;
    }

    private static String context(Scope job) { return "legacy-mcp-protected-release:v1:"+job.jobId(); }
    private static boolean label(String s) { return s!=null && s.matches(LABEL); }
    private static boolean uid(String s) { return s!=null && s.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"); }
    private static boolean sha(String s) { return s!=null && s.matches("[a-f0-9]{64}"); }
    private static boolean id(String s,String prefix) { return s!=null && s.matches(prefix+"-[a-f0-9]{32}"); }
    static ApiException conflict() {
        return new ApiException(409,"LEGACY_MCP_PROTECTED_BINDING_CHANGED",
            "无法确认此发布作业的业务来源或独立保护目标。未继续发布，请管理员核对部署与市场关联");
    }
    @Override public String toString() { return "Legacy MCP protected release binding"; }
}
