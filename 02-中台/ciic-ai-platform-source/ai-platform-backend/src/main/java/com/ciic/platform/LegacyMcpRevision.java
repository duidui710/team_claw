package com.ciic.platform;

import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;

/** Joins a business revision to its frozen, non-public old-protocol publication intent. */
final class LegacyMcpRevision {
    static final String PUBLICATION_UNAVAILABLE="LEGACY_MCP_PUBLICATION_UNAVAILABLE";
    private static final String PREFIX="/mcp-servers/";
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final CapabilityCatalog catalog;

    LegacyMcpRevision(CapabilityCatalog catalog) { this.catalog=catalog; }

    record Entry(String interfaceId, LegacyMcpPublication.BoundPlan binding) {}
    record Intent(List<Entry> entries) {
        Intent { entries=List.copyOf(entries); }
        static Intent empty() { return new Intent(List.of()); }
        List<LegacyMcpRoute> mounts() { return entries.stream().map(e->e.binding().route().publicRoute()).toList(); }
        String digest(KeyVault vault,Snapshot snapshot) {
            return vault.fingerprint(entries.isEmpty()?encode(snapshot):encode(List.of("legacy-mcp-intent-v1",snapshot,this)));
        }
        String seal(KeyVault vault,String revision) {
            return entries.isEmpty()?null:vault.encrypt(encode(this),context(revision));
        }
    }

    static boolean isLegacy(CapturePlans.Protocol protocol) { return protocol==CapturePlans.Protocol.MCP_LEGACY_HTTP_SSE; }
    static boolean hasLegacy(Snapshot snapshot) { return snapshot.interfaces().stream().anyMatch(i->isLegacy(i.protocol())); }
    static Snapshot exact(Snapshot snapshot) {
        return hasLegacy(snapshot)?new Snapshot(snapshot.interfaces().stream().filter(i->!isLegacy(i.protocol())).toList()):snapshot;
    }

    static void validateDraft(InterfaceInput input) {
        if(!isLegacy(input.protocol()))return;
        name(input.path());
        if(!LegacyMcpRoute.safePath(input.upstreamPath()) || input.upstreamPath().endsWith("/"))throw invalid("请填写上游建立 SSE 连接的完整路径，例如 /service/sse");
        if(input.aiRouting()!=null || input.operation()!=null || input.restMcp()!=null || input.pathRewrite()!=null)
            throw invalid("旧版 MCP 使用一个已登记上游和整段连接路径，不能混用模型部署、单操作授权、REST 转换或路径改写");
        if(input.probe()!=null && !probeMarker().equals(input.probe()))
            throw invalid("旧版 MCP 使用内置双端点上线检查，不接受自定义探测请求");
    }

    // Stored for the existing snapshot contract; the old protocol worker must perform the full handshake instead.
    static Probe probeMarker() { return new Probe("GET","",200,true); }

    Intent freeze(Snapshot snapshot) {
        if(!hasLegacy(snapshot))return Intent.empty();
        var publication=publication();
        var legacy=snapshot.interfaces().stream().filter(i->isLegacy(i.protocol())).toList();
        legacy.stream().map(Interface::upstreamId).distinct().sorted().forEach(catalog::lockSelectableUpstream);
        var entries=new ArrayList<Entry>();
        for(var i:legacy) {
            var binding=GatewaySourceRuntime.binding(catalog,i.upstreamId(),true);
            if(binding.get("ai_provider")!=null)throw invalid("旧版 MCP 需要登记为普通服务来源，不能使用 AI 提供者地址");
            entries.add(new Entry(i.interfaceId(),publication.freezeBound(name(i.path()),i.upstreamPath(),i.upstreamId(),binding,catalog.vault)));
        }
        return new Intent(entries);
    }

    Intent load(String revision,Snapshot snapshot) {
        if(!hasLegacy(snapshot))return Intent.empty();
        var row=catalog.revisionRow("SELECT legacy_mcp_intent,config_digest FROM capability_revision WHERE id=?",revision);
        return open(revision,snapshot,row);
    }

    void verifyIfConfigured(String revision,Map<String,Object> row) {
        var snapshot=decode((String)row.get("snapshot_json"));
        if(!hasLegacy(snapshot))return;
        verify(snapshot,open(revision,snapshot,row));
    }

    void verify(Snapshot snapshot,Intent intent) {
        var publication=publication();
        var legacy=snapshot.interfaces().stream().filter(i->isLegacy(i.protocol())).toList();
        legacy.stream().map(Interface::upstreamId).distinct().sorted().forEach(catalog::lockSelectableUpstream);
        for(int idx=0;idx<legacy.size();idx++) {
            String id=legacy.get(idx).upstreamId();
            var binding=GatewaySourceRuntime.binding(catalog,id,true);
            if(binding.get("ai_provider")!=null)throw incompatible();
            publication.verifyBound(intent.entries().get(idx).binding(),id,binding,catalog.vault);
        }
    }

    Intent open(String revision,Snapshot snapshot,Map<String,Object> row) {
        return open(catalog.vault,revision,snapshot,row.get("legacy_mcp_intent"),row.get("config_digest"));
    }

    static Intent open(KeyVault vault,String revision,Snapshot snapshot,Object sealedValue,Object digest) {
        if(!(sealedValue instanceof String sealed))throw incompatible();
        Intent intent;
        try { intent=JSON.readValue(vault.decrypt(sealed,context(revision)),Intent.class); }
        catch(RuntimeException malformed) { throw incompatible(); }
        if(intent==null || !intent.digest(vault,snapshot).equals(digest)
            || !intent.entries().stream().map(Entry::interfaceId).toList().equals(snapshot.interfaces().stream()
                .filter(i->isLegacy(i.protocol())).map(Interface::interfaceId).toList()))throw incompatible();
        return intent;
    }

    record ReleaseMounts(Interface iface,LegacyMcpIngress.Routes routes) {}

    // Stock route names and the temporary key-auth identity share this exact scope.
    static String previewName(Object jobId) {
        if(!(jobId instanceof String id)||!id.matches("release-[0-9a-f]{32}"))throw incompatible();
        return LegacyMcpIngress.PREVIEW_NAME_PREFIX+id.substring("release-".length());
    }

    void requireSealedJob(Map<String,Object> job, LegacyMcpIngress.Routes routes, java.util.function.Supplier<ApiException> conflict) {
        var persisted=catalog.db.queryForList("""
            SELECT id,capability_id,revision_id,previous_revision_id,kind,encrypted_context FROM capability_job WHERE id=?
            """,job.get("id"));
        if(persisted.isEmpty()||!persisted.getFirst().entrySet().stream().allMatch(e->Objects.equals(job.get(e.getKey()),e.getValue()))
            ||!releaseMounts(job).routes().equals(routes))throw conflict.get();
    }

    /** Historical direct route projection used only in the disabled flow and isolated checks. */
    ReleaseMounts releaseMounts(Map<String,Object> job) {
        return withReleaseIntent(job, (iface,plan,upstream,binding,cap,revision)->new ReleaseMounts(iface,
            publication().render(plan,iface.upstreamId(),binding,catalog.vault,upstream,cap,revision,previewName(job.get("id")))));
    }

    /** Read-only: fix the owner to this job and sealed source before the dedicated executor can prepare any route. */
    LegacyMcpProtectedReleaseBinding protectedReleaseBinding(Map<String,Object> job,LegacyMcpProtectedReleaseBinding.Owner owner) {
        return verifyProtected(releaseInputs(job),owner);
    }

    /** Market-only snapshot. No private HTTPS or native reads take place while loading it. */
    record ReleaseInputs(LegacyMcpProtectedReleaseBinding.Scope scope, Interface iface,
                         LegacyMcpPublication.BoundPlan plan, Map<String,Object> upstream, Map<String,Object> source) {
        ReleaseInputs forJob(String jobId) {
            return new ReleaseInputs(new LegacyMcpProtectedReleaseBinding.Scope(jobId,scope.capabilityId(),scope.revisionId(),
                scope.previousRevisionId(),scope.interfaceId()),iface,plan,upstream,source);
        }
        @Override public String toString(){return "Legacy MCP frozen release inputs";}
    }

    LegacyMcpProtectedReleaseBinding verifyProtected(ReleaseInputs inputs, LegacyMcpProtectedReleaseBinding.Owner owner) {
        return publication().bindProtected(inputs.plan(),inputs.iface().upstreamId(),inputs.source(),catalog.vault,
            inputs.upstream(),inputs.scope(),owner);
    }

    ReleaseInputs releaseInputs(Map<String,Object> job) {
        return withReleaseIntent(job,(iface,plan,upstream,binding,cap,revision)->new ReleaseInputs(
            new LegacyMcpProtectedReleaseBinding.Scope((String)job.get("id"),cap,revision,
                (String)job.get("previous_revision_id"),iface.interfaceId()),iface,plan,
            Collections.unmodifiableMap(upstream),Collections.unmodifiableMap(binding)));
    }

    @FunctionalInterface private interface ReleaseProjection<T> {
        T project(Interface iface,LegacyMcpPublication.BoundPlan plan,Map<String,Object> upstream,
                  Map<String,Object> binding,String cap,String revision);
    }

    private <T> T withReleaseIntent(Map<String,Object> job,ReleaseProjection<T> projection) {
        if(!"RELEASE".equals(job.get("kind")) || !(job.get("id") instanceof String jobId)
            || !jobId.matches("release-[0-9a-f]{32}") || !(job.get("capability_id") instanceof String cap)
            || !(job.get("revision_id") instanceof String revision))throw incompatible();
        return catalog.tx.execute(tx->{
            var row=catalog.revisionRow("""
                SELECT state,snapshot_json,legacy_mcp_intent,config_digest FROM capability_revision
                WHERE id=? AND capability_id=?
                """,revision,cap);
            if(!Set.of("READY","RELEASING","RELEASED").contains(row.get("state")))throw incompatible();
            var snapshot=decode((String)row.get("snapshot_json"));
            var iface=releaseInterface(snapshot);
            var plan=open(revision,snapshot,row).entries().getFirst().binding();
            if(job.get("previous_revision_id") instanceof String previous && !previous.equals(revision)) {
                var prior=catalog.revisionRow("""
                    SELECT state,snapshot_json,legacy_mcp_intent,config_digest FROM capability_revision
                    WHERE id=? AND capability_id=?
                    """,previous,cap);
                var priorSnapshot=decode((String)prior.get("snapshot_json"));
                var older=releaseInterface(priorSnapshot);
                if(!"RELEASED".equals(prior.get("state"))||!older.interfaceId().equals(iface.interfaceId())
                    ||!older.path().equals(iface.path()))throw new ApiException(409,"LEGACY_MCP_RELEASE_SCOPE_UNSUPPORTED",
                        "当前版本的旧版 MCP 接口或公开挂载与新版本不同，不能直接替换；未改动网关");
                open(previous,priorSnapshot,prior);
            }
            catalog.lockSelectableUpstream(iface.upstreamId());
            var upstream=catalog.db.queryForMap("SELECT id,port,scheme,auth_mode FROM upstream WHERE id=?",iface.upstreamId());
            var binding=GatewaySourceRuntime.binding(catalog,iface.upstreamId(),true);
            if(binding.get("ai_provider")!=null)throw invalid("旧版 MCP 需要登记为普通服务来源，不能使用 AI 提供者地址");
            return projection.project(iface,plan,upstream,binding,cap,revision);
        });
    }

    private static Interface releaseInterface(Snapshot snapshot) {
        if(snapshot.interfaces().size()!=1 || !isLegacy(snapshot.interfaces().getFirst().protocol()))
            throw new ApiException(409,"LEGACY_MCP_RELEASE_SCOPE_UNSUPPORTED",
                "当前验收范围只支持单独发布一个旧版 MCP 接口，不能和其他接口一并上线");
        var iface=snapshot.interfaces().getFirst();
        if(iface.upstreamId()==null || !iface.equals(new Interface(iface.interfaceId(),iface.key(),iface.path(),
            iface.protocol(),iface.upstreamId(),iface.upstreamPath(),probeMarker())))
            throw new ApiException(409,"LEGACY_MCP_RELEASE_POLICY_UNSUPPORTED",
                "此旧版 MCP 版本包含尚未验证的治理或探测配置，不能跳过这些配置发布");
        return iface;
    }

    static void requireExactWorkerCompatible(Snapshot snapshot) {
        if(hasLegacy(snapshot))throw new ApiException(409,PUBLICATION_UNAVAILABLE,
            "旧版 MCP 需要同时发布 SSE 连接和消息路径，当前还不能上线；未更改网关");
    }

    private LegacyMcpPublication publication() {
        if(catalog.legacyMcpInventory==null)throw new ApiException(503,"LEGACY_MCP_SSE_SETTING_UNAVAILABLE","暂时无法核对网关的旧版 MCP 配置");
        return new LegacyMcpPublication(catalog.legacyMcpInventory);
    }
    private static String name(String path) {
        if(path==null||!path.startsWith(PREFIX)||!path.substring(PREFIX.length()).matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))
            throw invalid("旧版 MCP 的公开挂载请填写 /mcp-servers/服务名；服务名只能使用小写字母、数字和连字符");
        String name=path.substring(PREFIX.length());
        if(name.startsWith(LegacyMcpIngress.PREVIEW_NAME_PREFIX))throw invalid("公开服务名不能以 platform-probe- 开头，这是平台的内部验收名称");
        return name;
    }
    private static String context(String revision) { return "legacy-mcp-intent:"+revision; }
    static ApiException incompatible() {
        return new ApiException(409,"LEGACY_MCP_INTENT_CONFLICT","找不到与此版本一致的旧版 MCP 发布确认，请核对上游后创建新版本");
    }
}
