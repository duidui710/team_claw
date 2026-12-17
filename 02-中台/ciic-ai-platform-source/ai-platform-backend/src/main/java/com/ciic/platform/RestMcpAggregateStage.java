package com.ciic.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.ciic.platform.CapabilityModels.Interface;
import static com.ciic.platform.CapabilityModels.decode;

/** Stages market-owned resources for a hidden entry. No public ingress or activation is performed here. */
final class RestMcpAggregateStage {
    private static final String PREFIX = "mcp-rest-stage:";
    private static final String PROTECTED_PREFIX = "mcp-rest-stage-protected:";
    private static final String FORMATTER = "platform-mcpstage-format-";
    private static final String ROUTER = "platform-mcpstage-router-";
    private static final String CLAIM = """
        FROM capability_job j
          JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=j.capability_id
          JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
         WHERE j.id=? AND j.capability_id=? AND j.revision_id=? AND j.lease_token=?
           AND j.lease_until>CURRENT_TIMESTAMP(6) AND j.execution_profile=?
           AND j.kind='RELEASE' AND j.state='EXECUTING' AND j.phase=?
           AND r.state='RELEASING' AND c.status='PUBLISHING'
           AND (c.active_revision_id <=> j.previous_revision_id)
        """;

    record Prepared(RestMcpAggregateProjection.Plan plan, String formatter, String router) {}

    /** Private handoff to the deployer, not a customer response or an attestation of deployment. */
    record DeploymentRequest(String jobId, String publicPath, String stableEntry, RestMcpDeploymentBindings.Enrollment enrollment) {
        @Override public String toString() { return "REST MCP deployment request for " + jobId; }
    }

    /** Derive the deployment manifest from the same frozen, claimed release and sources as preparation.
     * A deployer must not invent an entry, reuse another job's registration, or read credentials from this handoff. */
    static DeploymentRequest deploymentRequest(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId, Runnable lease) {
        var release = readRelease(n, job, interfaceId, lease);
        var targets = new VerifiedSources(n, lease);
        var tools = release.plan().members().stream().map(member -> {
            var source = targets.target(member.sourceId());
            var origin = source.origin();
            if (!"https".equals(origin.getScheme()))
                throw new ApiException(422, "REST_MCP_TARGET_INVALID", "私有 MCP 核销服务要求工具使用 HTTPS 上游。");
            return new RestMcpDeploymentBindings.Tool(member.ingress(), member.wireToolName(), member.sourceId(),
                origin.toASCIIString(), member.tool().path(), source.credential() != null);
        }).toList();
        // Release of the claim or a changed frozen revision during native reads invalidates the handoff.
        if (!release.equals(readRelease(n, job, interfaceId, lease))) throw drift();
        return new DeploymentRequest((String) job.get("id"), release.iface().path(), n.stable(release.iface()),
            new RestMcpDeploymentBindings.Enrollment(release.scope(), tools));
    }

    /** Diagnostic direct projection. Do not use for formal execution. */
    static Prepared prepareFrozen(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                  String routerUrl, Runnable lease) {
        if (RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))) throw drift();
        return pinAndPrepare(n, job, interfaceId, () -> frozenIntent(n, job, interfaceId, routerUrl, lease, null, null), lease, false);
    }

    @FunctionalInterface interface ProtectedBindings {
        /** Read one generation of deployment data for the entire frozen plan. */
        Function<RestMcpAggregateProjection.Member, RestMcpGuardedCall.Binding> forRelease(RestMcpDeploymentBindings.Release release);
    }

    /** Formal prepare boundary: no fallback to direct business routing. Does not admit traffic or activate a route. */
    static Prepared prepareProtected(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                     String routerUrl, ProtectedBindings bindings, Runnable lease) {
        return prepareProtected(n, job, interfaceId, routerUrl, bindings, null, lease);
    }

    static Prepared prepareProtected(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                     String routerUrl, ProtectedBindings bindings, RestMcpStableEntry.Inputs stable, Runnable lease) {
        if (RestMcpReleaseHandoff.PROFILE.equals(profile(job)) && !RestMcpReleaseHandoff.VERIFIED.equals(job.get("phase")))
            throw drift();
        return pinAndPrepare(n, job, interfaceId, protectedReader(n, job, interfaceId, routerUrl, bindings, stable, lease), lease, true);
    }

    private static Supplier<Intent> protectedReader(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                                     String routerUrl, ProtectedBindings bindings, RestMcpStableEntry.Inputs stable, Runnable lease) {
        if (bindings == null || n.connection.restMcpReceiver == null)
            throw new ApiException(503, "REST_MCP_RECEIVER_UNCONFIGURED", "尚未配置 MCP 私有核销服务，未准备网关配置");
        return () -> frozenIntent(n, job, interfaceId, routerUrl, lease, bindings, stable);
    }

    private static Prepared pinAndPrepare(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                         Supplier<Intent> current, Runnable lease, boolean protect) {
        var intent = current.get();
        // Pin the entire batch before any native write, including members not yet attempted by this job.
        // A replay cannot change the target even if a user has legitimately re-confirmed a source since then.
        lease.run();
        n.catalog.db.update("""
            INSERT INTO capability_rest_mcp_stage_intent(job_id,interface_id,intent_digest)
            SELECT j.id,?,?
            """ + CLAIM + " AND r.config_digest=? ON DUPLICATE KEY UPDATE intent_digest=intent_digest",
            interfaceId, intent.digest(), job.get("id"), job.get("capability_id"), job.get("revision_id"),
            job.get("lease_token"), profile(job), phase(job), intent.frozenDigest());
        Runnable fenced = () -> {
            lease.run();
            requirePinned(n, job, interfaceId, intent);
        };
        fenced.run();
        // The heartbeat used inside the native journal is SQL-only. Recheck the independent receiver/source
        // binding at each resource boundary, and again before accepting the whole batch.
        Runnable check = protect ? () -> requireSameIntent(intent, current.get()) : () -> {};
        var prepared = createBatch(n, job, intent.prepared(), intent.batch(), protect, fenced, check);
        check.run();
        inspect(n, job, interfaceId, intent, lease);
        check.run();
        return prepared;
    }

    private static void requireSameIntent(Intent pinned, Intent actual) {
        if (!pinned.digest().equals(actual.digest()) || !pinned.frozenDigest().equals(actual.frozenDigest())) throw drift();
    }

    // Control-plane evidence only. A later gate must obtain independent, per-serving-replica
    // proof and re-read this identity after doing so. This value cannot authorize any write.
    record Preparation(String entry, List<ResourceReceipt> resources, String identity) {
        Preparation { resources = List.copyOf(resources); }
    }
    record ResourceReceipt(String name, String uid, String version) {}

    record DeliveryChallenge(String nonce, Preparation preparation) {}
    record DeliveryAcknowledgement(String nonce, String preparationIdentity) {}
    @FunctionalInterface interface DeliveryObserver {
        /** Trusted deployment-side observer: acknowledge only after checking the entire actual serving set. */
        DeliveryAcknowledgement observe(DeliveryChallenge challenge);
    }

    /** Bracket independent delivery observation with read-only checks. This is not traffic admission. */
    static void verifyFrozenDelivery(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                     String routerUrl, Runnable lease, DeliveryObserver observer) {
        verifyDelivery(() -> inspectFrozen(n, job, interfaceId, routerUrl, lease), lease, observer);
    }

    static void verifyProtectedDelivery(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                        String routerUrl, ProtectedBindings bindings, Runnable lease, DeliveryObserver observer) {
        verifyDelivery(() -> inspectProtected(n, job, interfaceId, routerUrl, bindings, lease), lease, observer);
    }

    private static void verifyDelivery(Supplier<Preparation> inspect, Runnable lease, DeliveryObserver observer) {
        var preparation = inspect.get();
        var challenge = new DeliveryChallenge(UUID.randomUUID().toString(), preparation);
        var expected = new DeliveryAcknowledgement(challenge.nonce(), preparation.identity());
        lease.run();
        var observed = observer.observe(challenge);
        lease.run();
        if (!expected.equals(observed)) throw new ApiException(503, "REST_MCP_STAGE_DELIVERY_PENDING",
            "暂未确认所有网关已加载本次配置，未开放 MCP 入口");
        if (!preparation.equals(inspect.get())) throw drift();
    }
    private record Intent(Prepared prepared, RestMcpAggregateProjection.Staged batch, String digest, String frozenDigest,
                          boolean protect, RestMcpStableEntry.Projection stable) {}
    private record Resource(String path, String name, Map<String,Object> target, boolean protect) {
        String stepKey() { return (protect ? PROTECTED_PREFIX : PREFIX) + name; }
    }

    static Preparation inspectFrozen(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                     String routerUrl, Runnable lease) {
        return inspect(n, job, interfaceId, frozenIntent(n, job, interfaceId, routerUrl, lease, null, null), lease);
    }

    static Preparation inspectProtected(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                        String routerUrl, ProtectedBindings bindings, Runnable lease) {
        return inspectProtected(n, job, interfaceId, routerUrl, bindings, null, lease).preparation();
    }

    record StablePreparation(Preparation preparation, RestMcpStableEntry.Projection projection) {}

    // Read-only recheck for the activation worker. The same fingerprint covers both stages; an
    // operator change in the issuer destination, artifact or ingress options cannot be silently accepted.
    static StablePreparation inspectProtected(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                              String routerUrl, ProtectedBindings bindings, RestMcpStableEntry.Inputs stable,
                                              Runnable lease) {
        var reader = protectedReader(n, job, interfaceId, routerUrl, bindings, stable, lease);
        var intent = reader.get();
        var result = inspect(n, job, interfaceId, intent, lease);
        requireSameIntent(intent, reader.get());
        return new StablePreparation(result,intent.stable());
    }

    private static Preparation inspect(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                       Intent intent, Runnable lease) {
        requirePinned(n, job, interfaceId, intent);
        var prepared = intent.prepared();
        requireNoEntry(n, prepared, lease);
        var receipts = new ArrayList<ResourceReceipt>();
        for (var resource : resources(n, job, prepared, intent.batch(), intent.protect())) {
            receipts.add(n.requireRestMcpStageReceipt(job, resource.stepKey(), resource.path(), resource.target(),
                prepared.plan().entryIngress(), intent.stable(), lease));
        }
        requireNoEntry(n, prepared, lease);
        requirePinned(n, job, interfaceId, intent);
        lease.run();
        var identity = ConfigurationVersion.of(n.catalog.vault, List.of(job.get("id"), interfaceId, intent.digest(),
            receipts.stream().map(r -> List.of(r.name(), r.uid(), r.version())).toList()));
        return new Preparation(prepared.plan().entryIngress(), receipts, identity);
    }

    private static void requirePinned(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId, Intent intent) {
        var rows = n.catalog.db.queryForList("""
            SELECT (SELECT p.intent_digest FROM capability_rest_mcp_stage_intent p
                     WHERE p.job_id=j.id AND p.interface_id=?) AS intent_digest
            """ + CLAIM + " AND r.config_digest=?", interfaceId, job.get("id"), job.get("capability_id"),
            job.get("revision_id"), job.get("lease_token"), profile(job), phase(job), intent.frozenDigest());
        if (rows.size() != 1 || !intent.digest().equals(rows.getFirst().get("intent_digest"))) throw drift();
    }

    private record FrozenRelease(Interface iface, RestMcpAggregateProjection.Plan plan, RestMcpDeploymentBindings.Release scope) {}

    private static FrozenRelease readRelease(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId, Runnable lease) {
        requireJob(n, job);
        lease.run();
        if (!(job.get("lease_token") instanceof String token) || token.isBlank()) throw drift();
        var rows = n.catalog.db.queryForList("""
            SELECT r.snapshot_json, r.legacy_mcp_intent, r.config_digest
            """ + CLAIM, job.get("id"), job.get("capability_id"), job.get("revision_id"), token, profile(job), phase(job));
        if (rows.size() != 1) throw drift();
        var row = rows.getFirst();
        var snapshot = decode((String) row.get("snapshot_json"));
        if (LegacyMcpRevision.hasLegacy(snapshot)) new LegacyMcpRevision(n.catalog).open((String) job.get("revision_id"), snapshot, row);
        else if (!LegacyMcpRevision.Intent.empty().digest(n.catalog.vault, snapshot).equals(row.get("config_digest"))) throw drift();
        var matches = snapshot.interfaces().stream().filter(i -> i.interfaceId().equals(interfaceId)).toList();
        if (matches.size() != 1) throw drift();
        var iface = matches.getFirst();
        var plan = plan(n, job, iface);
        return new FrozenRelease(iface, plan, new RestMcpDeploymentBindings.Release(
            (String) job.get("capability_id"), (String) job.get("revision_id"), interfaceId,
            (String) row.get("config_digest"), plan.entryIngress()));
    }

    private static final class VerifiedSources {
        private final CapabilityNativeAdapter n;
        private final NativeServiceSources sources;
        private final NativeServiceSources.Snapshot observed;
        private final Map<String,Object> identities = new LinkedHashMap<>();
        private final Map<String,RestMcpAggregateProjection.Target> cache = new java.util.HashMap<>();

        VerifiedSources(CapabilityNativeAdapter n, Runnable lease) {
            this.n = n;
            sources = new NativeServiceSources(n);
            lease.run();
            observed = sources.read();
        }

        RestMcpAggregateProjection.Target target(String id) { return cache.computeIfAbsent(id, this::resolve); }

        private RestMcpAggregateProjection.Target resolve(String id) {
            var binding = GatewaySourceRuntime.binding(n.catalog, id);
            if (!(binding.get("source_name") instanceof String name) || name.isBlank())
                throw NativeRegistryLink.conflict(NativeRegistryLink.State.UNVERIFIED);
            // Do not use upstream(): it can fall back to a saved, non-authoritative address.
            var entry = NativeRegistryLink.require(sources, observed, binding);
            if (!GatewaySourceRuntime.direct(entry) || binding.get("native_service_name") != null
                || binding.get("ai_provider") != null || binding.get("ai_address_mode") != null
                || !(entry.get("protocol") instanceof String protocol))
                throw new ApiException(422, "REST_MCP_TARGET_INVALID", "请为工具选择已核对的固定地址或域名上游。");
            var upstreams = n.catalog.db.queryForList("""
                SELECT u.id, u.auth_mode, u.encrypted_credential FROM upstream u
                 WHERE u.id=? AND NOT EXISTS (SELECT 1 FROM upstream_retirement a WHERE a.upstream_id=u.id)
                """, id);
            if (upstreams.size() != 1) throw NativeRegistryLink.conflict(NativeRegistryLink.State.MISSING);
            var upstream = new LinkedHashMap<>(upstreams.getFirst());
            upstream.put("scheme", protocol.toUpperCase(Locale.ROOT));
            upstream.put("host", GatewaySourceRuntime.address(entry));
            upstream.put("port", entry.get("port"));
            upstream.put("discovery_type", entry.get("type"));
            String credential = upstream.get("encrypted_credential") instanceof String encrypted
                ? n.catalog.vault.decrypt(encrypted, id) : null;
            identities.put(id, List.of(name, binding.get("native_target_digest"), binding.get("native_parent_uid"),
                binding.get("native_entry_scope"), binding.get("native_entry_version")));
            return RestMcpAggregateProjection.Target.fromVerifiedSource(id, upstream,
                name + "." + entry.get("type") + ":" + entry.get("port"), credential);
        }
    }

    private static Intent frozenIntent(CapabilityNativeAdapter n, Map<String,Object> job, String interfaceId,
                                       String routerUrl, Runnable lease, ProtectedBindings protectedBindings, RestMcpStableEntry.Inputs stable) {
        var release = readRelease(n, job, interfaceId, lease);
        var plan = release.plan();
        var digestOfFrozenRevision = release.scope().configurationDigest();
        var sources = new VerifiedSources(n, lease);
        var receivers = new LinkedHashMap<String,Object>();
        boolean protect = protectedBindings != null;
        var registered = protect ? protectedBindings.forRelease(release.scope()) : null;
        var batch = protect ? plan.renderProtected(n.mcpRestPluginUrl, routerUrl, n.connection.ingressClass, member -> {
            var authoritative = sources.target(member.sourceId());
            var binding = registered.apply(member);
            if (binding == null || !binding.businessOrigin().equals(authoritative.origin()))
                throw new ApiException(409, "REST_MCP_RECEIVER_BINDING_UNVERIFIED", "无法确认该工具的私有核销服务对应当前上游，未准备网关配置");
            receivers.put(member.ingress(), List.of(binding.receiver(), binding.targetVersion(), binding.sourceId(),
                binding.protectedAuthority(), binding.protectedPath(), authoritative.authMode().name(),
                ConfigurationVersion.of(n.catalog.vault, authoritative.credential())));
            return new RestMcpAggregateProjection.ProtectedTarget(binding, n.connection.restMcpReceiver);
        }) : plan.render(n.mcpRestPluginUrl, routerUrl, n.connection.ingressClass, n.connection.bridgeName, sources::target);
        var members = batch.members().stream().map(m -> List.of(m.ingress(), m.spec(), m.annotations())).toList();
        var projection = new java.util.ArrayList<Object>(List.of(job.get("capability_id"), job.get("revision_id"),
            digestOfFrozenRevision, plan.entryIngress(), sources.identities, members, batch.formatter(), batch.router()));
        if (protect) projection.add(List.of("protected-receiver-v1", n.connection.targetDigest(), receivers));
        RestMcpStableEntry.Projection stableProjection=null;
        if (stable!=null) {
            var request=stable.request();
            if (!protect || !release.scope().equals(request.enrollment().release()) || !job.get("id").equals(request.jobId())
                || !release.iface().path().equals(request.publicPath()) || !n.stable(release.iface()).equals(request.stableEntry()))
                throw RestMcpStableEntry.invalid();
            stableProjection=RestMcpStableEntry.compile(stable,plan,batch,n.connection.restMcpReceiver,n.connection.ingressClass);
            projection.add(List.of("stable-entry-v1",stableProjection.fingerprintFields()));
        }
        var digest = ConfigurationVersion.of(n.catalog.vault, projection);
        return new Intent(prepared(n, job, plan), batch, digest, digestOfFrozenRevision, protect, stableProjection);
    }

    static Prepared prepare(CapabilityNativeAdapter n, Map<String,Object> job, Interface iface,
                            String routerUrl, Function<String, RestMcpAggregateProjection.Target> sources,
                            Runnable lease) {
        if (RestMcpReleaseHandoff.PROFILE.equals(profile(job))) throw drift();
        var plan = plan(n, job, iface);
        var batch = plan.render(n.mcpRestPluginUrl, routerUrl, n.connection.ingressClass, n.connection.bridgeName, sources);
        return createBatch(n, job, prepared(n, job, plan), batch, false, lease, () -> {});
    }

    private static String profile(Map<String,Object> job) {
        if (job.get("execution_profile") == null || "ORDINARY".equals(job.get("execution_profile"))) return "ORDINARY";
        if (RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))) return RestMcpReleaseHandoff.PROFILE;
        throw drift();
    }

    private static String phase(Map<String,Object> job) {
        if ("PREPARE".equals(job.get("phase"))) return "PREPARE";
        if (RestMcpReleaseHandoff.PROFILE.equals(profile(job)) && RestMcpReleaseHandoff.VERIFIED.equals(job.get("phase")))
            return RestMcpReleaseHandoff.VERIFIED;
        // Read-only inspection may recheck the exact pinned preparation after it is claimed.
        if (RestMcpReleaseHandoff.PROFILE.equals(profile(job)) && RestMcpReleaseHandoff.PREPARED.equals(job.get("phase")))
            return RestMcpReleaseHandoff.PREPARED;
        throw drift();
    }

    private static void requireJob(CapabilityNativeAdapter n, Map<String,Object> job) {
        phase(job);
        if (n.connection.mode != NativeGatewayConnection.Mode.KUBERNETES || !"RELEASE".equals(job.get("kind"))
            || !(job.get("id") instanceof String id) || id.isBlank()
            || !(job.get("capability_id") instanceof String cap) || cap.isBlank()
            || !(job.get("revision_id") instanceof String revision) || revision.isBlank()) throw drift();
    }

    private static RestMcpAggregateProjection.Plan plan(CapabilityNativeAdapter n, Map<String,Object> job, Interface iface) {
        requireJob(n, job);
        return RestMcpAggregateProjection.compile(iface, (String) job.get("revision_id"), n.hidden(job, iface));
    }

    private static Prepared prepared(CapabilityNativeAdapter n, Map<String,Object> job, RestMcpAggregateProjection.Plan plan) {
        var suffix = batchSuffix(n,job,plan.entryIngress());
        return new Prepared(plan, FORMATTER + suffix, ROUTER + suffix);
    }

    static String batchSuffix(CapabilityNativeAdapter n,Map<String,Object> job,String hidden) {
        return n.hashing.digest(List.of(job.get("capability_id"),job.get("revision_id"),hidden)).substring(0,24);
    }

    private static void requireNoEntry(CapabilityNativeAdapter n, Prepared prepared, Runnable lease) {
        lease.run();
        if (n.request(n.ingress + prepared.plan().entryIngress(), "GET", null) != null) throw drift();
        lease.run();
    }

    private static Prepared createBatch(CapabilityNativeAdapter n, Map<String,Object> job, Prepared prepared,
                                        RestMcpAggregateProjection.Staged batch, boolean protect, Runnable lease, Runnable check) {
        // Neither creation nor inspection accepts a pre-existing hidden ingress.
        requireNoEntry(n, prepared, lease);
        for (var resource : resources(n, job, prepared, batch, protect)) {
            check.run();
            if (protect && RestMcpReleaseHandoff.PROFILE.equals(profile(job)))
                n.protectedRestMcpStageStep(job, resource.stepKey(), resource.path(), resource.target(), lease);
            else n.step(job, resource.stepKey(), resource.path(), ignored -> resource.target(), false, lease);
        }
        return prepared;
    }

    private static List<Resource> resources(CapabilityNativeAdapter n, Map<String,Object> job, Prepared prepared,
                                            RestMcpAggregateProjection.Staged batch, boolean protect) {
        String cap = (String) job.get("capability_id");
        var result = new ArrayList<Resource>();
        for (var m : batch.members()) result.add(new Resource(n.ingress + m.ingress(), m.ingress(),
            n.resource("networking.k8s.io/v1", "Ingress", m.ingress(), cap, m.spec(), m.annotations()), protect));
        result.add(new Resource(n.wasm + prepared.formatter(), prepared.formatter(),
            n.resource("extensions.higress.io/v1alpha1", "WasmPlugin", prepared.formatter(), cap, batch.formatter(), Map.of()), protect));
        result.add(new Resource(n.wasm + prepared.router(), prepared.router(),
            n.resource("extensions.higress.io/v1alpha1", "WasmPlugin", prepared.router(), cap, batch.router(), Map.of()), protect));
        return result;
    }

    static String protectedStep(String name) { return PROTECTED_PREFIX + name; }

    static boolean protectedKey(String key) { return key.startsWith(PROTECTED_PREFIX); }
    static boolean stageKey(String key) { return key.startsWith(PREFIX) || protectedKey(key); }

    static boolean stagePath(CapabilityNativeAdapter n, String key, String path) {
        return stagePath(n.connection, key, path);
    }

    static boolean stagePath(NativeGatewayConnection connection, String key, String path) {
        if (connection.mode != NativeGatewayConnection.Mode.KUBERNETES || !stageKey(key)) return false;
        String name = key.substring((protectedKey(key) ? PROTECTED_PREFIX : PREFIX).length());
        if (name.matches("platform-mcpmember-[0-9a-f]{24}")) return path.equals(connection.ingress() + name);
        return (formatterName(name) || routerName(name)) && path.equals(connection.wasm() + name);
    }

    static boolean formatterName(String name) { return name.matches(FORMATTER + "[0-9a-f]{24}"); }
    static boolean routerName(String name) { return name.matches(ROUTER + "[0-9a-f]{24}"); }

    static ApiException drift() {
        return new ApiException(409, "NATIVE_DRIFT", "无法确认本次准备的 MCP 网关资源未被改动，已停止准备。请管理员核对网关配置。");
    }
}
