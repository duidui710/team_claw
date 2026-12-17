package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Scoped observers give each authorized operation its own interface and revision in call records. */
final class OperationCaptureNative {
    private static final String PREFIX = "platform-operation-record-";
    private final CapabilityNativeAdapter adapter;

    OperationCaptureNative(CapabilityNativeAdapter adapter) {
        this.adapter = adapter;
    }

    void verify(Snapshot snapshot) {
        var selected = snapshot.interfaces().stream().filter(iface -> iface.operation()!=null).toList();
        if (!selected.isEmpty()) verifiedSource(requiresCacheAttribution(selected));
    }

    private static boolean requiresCacheAttribution(List<Interface> selected) {
        return selected.stream().anyMatch(iface -> iface.responseCache()!=null);
    }

    private Map<String,Object> verifiedSource(boolean cacheAttribution) {
        var source = adapter.request(adapter.wasm + adapter.connection.capturePlugin, "GET", null);
        if (source == null) throw new ApiException(503, "NATIVE_CAPTURE_UNAVAILABLE", "统一采集插件缺失");
        var labels = adapter.map(adapter.map(source.get("metadata")).get("labels"));
        if (!adapter.connection.managedBy.equals(labels.get("platform.ciic.com/managed-by")))
            throw new ApiException(409, "NATIVE_CAPTURE_OWNERSHIP_CONFLICT", "统一采集插件不属于平台");
        var spec = adapter.map(source.get("spec"));
        verifyArtifact(spec, cacheAttribution, adapter::nativeCaptureVerificationUrl);
        return spec;
    }

    static void verifyArtifact(Map<String,Object> spec, boolean cacheAttribution) {
        verifyArtifact(spec,cacheAttribution,java.util.function.UnaryOperator.identity());
    }

    private static void verifyArtifact(Map<String,Object> spec, boolean cacheAttribution,
                                       java.util.function.UnaryOperator<String> verificationUrl) {
        try {
            String url = Objects.toString(spec.get("url"), "");
            if (spec.containsKey("sha256")) {
                String sha = Objects.toString(spec.get("sha256"), "");
                String path = java.net.URI.create(url).getPath();
                if (!sha.matches("[a-f0-9]{64}") || path == null || !path.endsWith("/" + sha + ".wasm"))
                    throw new IllegalArgumentException();
            }
            new TrialPluginArtifact().verify(verificationUrl.apply(url), cacheAttribution
                ? "native-route-scope-v1,native-route-cache-v1" : "native-route-scope-v1");
        } catch (ApiException | IllegalArgumentException failure) {
            throw new ApiException(503, "OPERATION_CAPTURE_ARTIFACT_INVALID", "采集插件不支持按操作路由记录，或未通过固定摘要校验");
        }
    }

    static boolean rotationCandidate(Map<String,Object> job, String wasm, String path, String stepKey) {
        if (!"RELEASE".equals(job.get("kind")) || !path.startsWith(wasm+PREFIX)) return false;
        String name = path.substring(wasm.length());
        return name.substring(PREFIX.length()).matches("[a-f0-9]{32}")
            && (stepKey==null || stepKey.equals("operation-capture:"+name));
    }

    static boolean rotationRetirementCandidate(Map<String,Object> job, String wasm, String path, String stepKey) {
        return rotationCandidate(job,wasm,path,null)
            && ("operation-capture-remove:"+path.substring(wasm.length())).equals(stepKey);
    }

    boolean previouslyScheduled(Map<String,Object> job, String path) {
        if (!(job.get("previous_revision_id") instanceof String revision)) return false;
        var rows = adapter.catalog.db.queryForList(
            "SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
            String.class,revision,job.get("capability_id"));
        return rows.size()==1 && scheduledFor(decode(rows.getFirst()),path);
    }

    boolean scheduledFor(Snapshot snapshot, String path) {
        for (var iface : snapshot.interfaces()) if (iface.operation()!=null) {
            var routes = adapter.formalNames(iface);
            for (int start=0; start<routes.size(); start+=8)
                if (path.equals(adapter.wasm+name(iface,start))) return true;
        }
        return false;
    }

    /** Accept only a verified binary rotation of an otherwise unchanged, committed scoped recorder. */
    boolean matchesCommittedRotation(Map<String,Object> job, String path, Map<String,Object> binding,
                                     Map<String,Object> live) {
        String uid = adapter.uid(live);
        if (uid==null || uid.isBlank() || !uid.equals(binding.get("resource_uid"))) return false;
        String capability = job.get("capability_id").toString();
        adapter.owned(live, capability);
        String key = "operation-capture:"+path.substring(adapter.wasm.length());
        var history = adapter.catalog.db.queryForList("""
            SELECT s.job_id,s.encrypted_target,s.desired_digest
            FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
            WHERE j.capability_id=? AND j.state='SUCCEEDED'
              AND s.resource_path=? AND s.step_key=? AND s.shared_resource=FALSE
              AND s.applied_uid=? AND s.state='APPLIED'
            ORDER BY s.sequence_id DESC LIMIT 1
            """,capability,path,key,uid);
        if (history.isEmpty()) return false;
        var receipt = history.getFirst();
        if (!Objects.equals(binding.get("spec_digest"),receipt.get("desired_digest"))) return false;
        var before = adapter.json.readValue(adapter.catalog.vault.decrypt((String)receipt.get("encrypted_target"),
                receipt.get("job_id")+":"+key),Map.class);
        if (before==null || !adapter.digest(before).equals(receipt.get("desired_digest"))) return false;
        return binaryRotationMatches(adapter,before,live,verifiedSource(false));
    }

    /** A cancelled first publication may delete its own recorder after a verified artifact rotation. */
    boolean matchesUnpublishedRotation(Map<String,Object> job, Map<String,Object> row,
                                       Map<String,Object> live) {
        String path = (String)row.get("resource_path"), key = (String)row.get("step_key");
        if (!rotationCandidate(job,adapter.wasm,path,key) || !"APPLIED".equals(row.get("state"))
                || row.get("resource_uid")!=null || row.get("applied_uid")==null
                || !row.get("applied_uid").equals(adapter.uid(live))
                || !(Boolean.FALSE.equals(row.get("shared_resource")) || Objects.equals(row.get("shared_resource"),0)))
            return false;
        adapter.owned(live, job.get("capability_id").toString());
        var written = adapter.json.readValue(adapter.catalog.vault.decrypt((String)row.get("encrypted_target"),
                job.get("id")+":"+key), Map.class);
        return written!=null && adapter.digest(written).equals(row.get("desired_digest"))
            && binaryRotationMatches(adapter,written,live,verifiedSource(false));
    }

    static boolean binaryRotationMatches(CapabilityNativeAdapter adapter, Map<String,Object> before,
                                         Map<String,Object> live, Map<String,Object> verifiedSourceSpec) {
        var spec = adapter.map(live.get("spec"));
        for (String key : List.of("url","sha256"))
            if (!(spec.get(key) instanceof String value) || value.isBlank()
                    || !value.equals(verifiedSourceSpec.get(key))) return false;
        var expected = adapter.copy(before);
        var expectedSpec = adapter.map(expected.get("spec"));
        for (String key : List.of("url","sha256")) expectedSpec.put(key,spec.get(key));
        return adapter.digest(expected).equals(adapter.digest(live));
    }

    void sync(Map<String,Object> job, Snapshot snapshot, Runnable lease) {
        var selected = "UNPUBLISH".equals(job.get("kind")) ? List.<Interface>of()
            : snapshot.interfaces().stream().filter(iface -> iface.operation()!=null).toList();
        install(job,selected,lease);
        // Keep the recorder on mounts the old release can still be using.
        if (!"RELEASE".equals(job.get("kind"))) retireObsolete(job,snapshot,lease);
    }

    void prepareNewMounts(Map<String,Object> job, Snapshot snapshot, Snapshot previous, Runnable lease) {
        var existing=previous.interfaces().stream().map(Interface::interfaceId).collect(java.util.stream.Collectors.toSet());
        install(job,snapshot.interfaces().stream().filter(i->i.operation()!=null&&MarketNativeAiRoute.uses(i)
            &&!existing.contains(i.interfaceId())).toList(),lease);
    }

    private void install(Map<String,Object> job, List<Interface> selected, Runnable lease) {
        if (!selected.isEmpty()) {
            var sourceSpec = verifiedSource(requiresCacheAttribution(selected));
            var config = adapter.map(sourceSpec.get("defaultConfig"));
            var consumers = new TreeMap<String,Object>();
            for (var grant : adapter.grants(job))
                consumers.put(NativeCredentialGateway.consumer(grant.get("app_id").toString()),grant.get("app_id"));
            for (var iface : selected) {
                var groups = routeGroups(adapter.formalNames(iface));
                for (int group=0; group<groups.size(); group++) {
                    var names = groups.get(group);
                    String name = name(iface, group * MAX_ROUTES_PER_RECORDER);
                    String path = adapter.wasm+name;
                    var resource = resource(job,iface,name,names,sourceSpec,config,consumers);
                    adapter.step(job,"operation-capture:"+name,path,current -> resource,false,lease);
                }
            }
        }
    }

    void retireObsolete(Map<String,Object> job, Snapshot snapshot, Runnable lease) {
        var existing = adapter.catalog.db.queryForList(
            "SELECT resource_path FROM capability_native_binding WHERE capability_id=? AND resource_uid IS NOT NULL AND resource_path LIKE ?",
            String.class,job.get("capability_id"),adapter.wasm+PREFIX+"%");
        var desired = new HashSet<String>();
        if (!"UNPUBLISH".equals(job.get("kind"))) for (var iface : snapshot.interfaces()) {
            if (iface.operation()==null) continue;
            int count=adapter.formalNames(iface).size();
            for(int start=0;start<count;start+=MAX_ROUTES_PER_RECORDER)desired.add(adapter.wasm+name(iface,start));
        }
        for (String path : existing) if (!desired.contains(path))
            adapter.step(job,"operation-capture-remove:"+path.substring(adapter.wasm.length()),path,current -> null,false,lease);
    }

    private String name(Interface iface, int start) {
        return PREFIX+adapter.hashing.digest(List.of(iface.interfaceId(),start)).substring(0,32);
    }

    private static final int MAX_ROUTES_PER_RECORDER = 8;

    static List<List<String>> routeGroups(List<String> routes) {
        var groups = new ArrayList<List<String>>();
        for (int start=0; start<routes.size(); start+=MAX_ROUTES_PER_RECORDER)
            groups.add(List.copyOf(routes.subList(start, Math.min(start+MAX_ROUTES_PER_RECORDER,routes.size()))));
        return List.copyOf(groups);
    }

    void advanceRevision(Map<String,Object> job, Interface iface, Runnable lease) {
        var groups = routeGroups(adapter.formalNames(iface));
        for (int group=0; group<groups.size(); group++) {
            String name = name(iface, group * MAX_ROUTES_PER_RECORDER);
            var expected = groups.get(group);
            adapter.step(job, "operation-capture:" + name, adapter.wasm + name, current -> {
                if (current == null) throw revisionDrift();
                return advanceBindings(adapter.copy(current),expected,iface.interfaceId(),job);
            }, false, lease);
        }
    }

    /** All matching aliases must still point at the same interface and previous revision. */
    static Map<String,Object> advanceBindings(Map<String,Object> target, List<String> expected, String interfaceId,
                                               Map<String,Object> job) {
        var spec = GatewayInventory.map(target.get("spec"));
        if (!(spec.get("matchRules") instanceof List<?> rules) || rules.size() != 1) throw revisionDrift();
        var rule = GatewayInventory.map(rules.getFirst());
        if (expected.isEmpty() || expected.size()>MAX_ROUTES_PER_RECORDER || !expected.equals(rule.get("ingress")))
            throw revisionDrift();
        var config = GatewayInventory.map(rule.get("config"));
        var routes = GatewayInventory.map(config.get("native_routes"));
        var names = new HashSet<>(expected);
        if (names.size()!=expected.size() || !routes.keySet().equals(names)) throw revisionDrift();
        for (String route : expected) {
            var binding = GatewayInventory.map(routes.get(route));
            if (!interfaceId.equals(binding.get("interface_id"))
                    || !Objects.equals(job.get("capability_id"), binding.get("capability_id"))
                    || !Objects.equals(job.get("previous_revision_id"), binding.get("revision_id"))) throw revisionDrift();
        }
        for (String route : expected) GatewayInventory.map(routes.get(route)).put("revision_id",job.get("revision_id"));
        return target;
    }

    private static ApiException revisionDrift() {
        return new ApiException(409, "NATIVE_DRIFT", "调用记录的版本标记已变化，请核对当前发布配置");
    }

    Map<String,Object> resource(Map<String,Object> job, Interface iface, String name, List<String> routes,
                                        Map<String,Object> sourceSpec, Map<String,Object> config, Map<String,Object> consumers) {
        var bindings = new TreeMap<String,Object>();
        String transport=iface.protocol().isHttp()||iface.protocol().fixedContract()?"HTTP":iface.protocol().name();
        var binding = Map.of("interface_id",iface.interfaceId(),"capability_id",job.get("capability_id"),
            "revision_id",job.get("revision_id"),"protocol",transport);
        routes.forEach(route -> bindings.put(route,binding));
        var scoped = new LinkedHashMap<String,Object>();
        for (String key : List.of("collector_cluster","collector_authority"))
            if (config.containsKey(key)) scoped.put(key,config.get(key));
        scoped.put("request_context",adapter.captureRequestContextEnabled);
        scoped.put("four_views",adapter.captureFourViewsEnabled);
        scoped.put("native_routes",bindings);
        scoped.put("consumers",consumers);
        if (iface.responseCache()!=null)
            scoped.put("response_cache_interface_details",Map.of(iface.interfaceId(),new ResponseCacheNative(adapter).detail(iface)));
        if (iface.staticResponse()!=null) scoped.put("no_upstream_interfaces",Map.of(iface.interfaceId(),true));
        int requestLimit = 0, responseLimit = 0;
        if (iface.messageTransform()!=null) {
            if (MessageTransformNative.requestBody(iface.messageTransform())) requestLimit=MessageTransformNative.limit(iface.messageTransform());
            if (MessageTransformNative.responseBody(iface.messageTransform())) responseLimit=MessageTransformNative.limit(iface.messageTransform());
        }
        if (iface.dataMasking()!=null) {
            int limit=DataMaskingNative.limit(iface.dataMasking());
            requestLimit=requestLimit==0?limit:Math.min(requestLimit,limit);
            responseLimit=responseLimit==0?limit:Math.min(responseLimit,limit);
        }
        if (iface.errorResponse()!=null) responseLimit=ErrorResponseNative.limit(iface.errorResponse());
        if (iface.staticResponse()!=null) requestLimit=StaticResponseNative.limit(iface.staticResponse());
        if (requestLimit>0) scoped.put("request_body_limits",Map.of(iface.interfaceId(),requestLimit));
        if (responseLimit>0) scoped.put("response_body_limits",Map.of(iface.interfaceId(),responseLimit));
        var spec = new LinkedHashMap<String,Object>();
        for (String key : List.of("url","sha256","vmConfig"))
            if (sourceSpec.containsKey(key)) spec.put(key,sourceSpec.get(key));
        spec.put("phase","AUTHN");
        spec.put("priority",850);
        spec.put("failStrategy","FAIL_OPEN");
        spec.put("defaultConfigDisable",true);
        spec.put("matchRules",List.of(Map.of("ingress",routes,"configDisable",false,"config",scoped)));
        return adapter.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,job.get("capability_id").toString(),spec,Map.of());
    }
}
