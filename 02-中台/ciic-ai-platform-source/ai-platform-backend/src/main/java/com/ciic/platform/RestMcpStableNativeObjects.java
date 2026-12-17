package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.ciic.platform.CapabilityModels.encode;
import static com.ciic.platform.RestMcpStableEntry.invalid;

/** Typed write scope for the closed public fallback and official issuer filter only. */
final class RestMcpStableNativeObjects {
    enum Resource { ENTRY, AUTHORIZER }
    record Identity(String uid,String version) {
        Identity {
            if (uid==null || uid.isBlank() || version==null || version.isBlank()) throw invalid();
        }
    }
    record Write(String path,String method,Map<String,Object> body) {
        @Override public String toString() { return "Stable MCP native " + method; }
    }
    private static final Set<String> SERVER_METADATA=Set.of("uid","resourceVersion","creationTimestamp","generation","managedFields");
    private static final String FORMATTER="platform-mcpstage-format-";
    private final NativeGatewayConnection connection;
    private final String capability, jobId, entry, authorizer, publicPath;
    private final Map<String,Object> route, auth;

    RestMcpStableNativeObjects(NativeGatewayConnection connection,String capability,String jobId,
                               RestMcpAggregateStage.StablePreparation checked) {
        if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES || connection.restMcpReceiver==null
            || capability==null || capability.isBlank() || jobId==null || !jobId.matches("release-[0-9a-f]{32}")
            || checked==null || checked.projection()==null) throw invalid();
        this.connection=connection;
        this.capability=capability;
        this.jobId=jobId;
        var projection=checked.projection();
        entry=projection.entry();
        var formats=checked.preparation().resources().stream().map(RestMcpAggregateStage.ResourceReceipt::name)
            .filter(RestMcpAggregateStage::formatterName).toList();
        if(formats.size()!=1 || entry==null || !entry.matches("platform-route-[a-z0-9]{1,48}")) throw invalid();
        var batch=formats.getFirst().substring(FORMATTER.length());
        if(checked.preparation().resources().stream().filter(r -> r.name().equals("platform-mcpstage-router-"+batch)).count()!=1)
            throw invalid();
        authorizer="platform-mcpstage-auth-"+batch;
        route=route(jobId,projection.ingress(),projection.ingressAnnotations());
        publicPath=routePath(projection.ingress());
        var receiver=connection.restMcpReceiver;
        var authSpec=projection.extAuth();
        if(!(authSpec.get("url") instanceof String url) || projection.issuer()==null
            || receiver.authority().equals(projection.issuer().listener().authority())
            || !authSpec.equals(RestMcpStableEntry.extAuth(url,entry,projection.issuer()))) throw invalid();
        auth=document("extensions.higress.io/v1alpha1","WasmPlugin",authorizer,Map.of(),authSpec);
    }

    /** The rollback worker needs only the encrypted, frozen entry target, never the failed issuer. */
    RestMcpStableNativeObjects(NativeGatewayConnection connection,String capability,String jobId,
                              String entry,String batch,String path,Map<String,Object> saved) {
        if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES || connection.restMcpReceiver==null
            || capability==null || capability.isBlank() || !RestMcpDeploymentStore.jobId(jobId)
            || entry==null || !entry.matches("platform-route-[a-z0-9]{1,48}") || batch==null || !batch.matches("[0-9a-f]{24}")
            || saved==null)throw invalid();
        this.connection=connection;
        this.capability=capability;
        this.jobId=jobId;
        this.entry=entry;
        authorizer=RestMcpStableFilter.Role.AUTHORIZER.name(batch);
        var spec=GatewayInventory.map(saved.get("spec"));
        var metadata=GatewayInventory.map(saved.get("metadata"));
        route=route(jobId,spec,GatewayInventory.map(metadata.get("annotations")));
        publicPath=routePath(spec);
        if(!route.equals(saved) || !publicPath.equals(path))throw invalid();
        auth=null;
    }

    private Map<String,Object> route(String owner,Map<String,Object> spec,Map<String,Object> suppliedAnnotations) {
        if(owner==null || !owner.matches("release-[0-9a-f]{32}"))throw invalid();
        var tls=one(spec.get("tls"));
        if(!(tls.get("secretName") instanceof String secret) || !secret.matches("[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?")) throw invalid();
        var path=routePath(spec);
        CapturePlans.validateRoute(path,CapturePlans.Protocol.MCP_STREAMABLE_HTTP);
        if(path.equals("/redeem") || path.startsWith("/redeem/") || path.startsWith("/_platform/")) throw invalid();
        var receiver=connection.restMcpReceiver;
        var backend=Map.of("service",Map.of("name",receiver.service(),"port",Map.of("number",receiver.port())));
        var expected=Map.of("ingressClassName",connection.ingressClass,"tls",List.of(Map.of("secretName",secret)),"rules",
            List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",path,"pathType","Exact","backend",backend))))));
        var annotations=new LinkedHashMap<>(receiver.memberRoute(entry,connection.ingressClass).annotations());
        annotations.remove("higress.io/exact-match-header-x-envoy-internal-route");
        annotations.remove("higress.io/request-header-control-remove");
        annotations.put(CallGuidePublication.RESPONSE_HEADER,RestMcpRouteWitness.HEADER+" "+RestMcpStableEntry.marker(owner,entry));
        if(!expected.equals(spec) || !annotations.equals(suppliedAnnotations)) throw invalid();
        return document("networking.k8s.io/v1","Ingress",entry,Map.copyOf(annotations),spec);
    }

    private static String routePath(Map<String,Object> spec) {
        var rule=one(spec.get("rules"));
        var selected=one(GatewayInventory.map(rule.get("http")).get("paths"));
        if(!(selected.get("path") instanceof String path))throw invalid();
        return path;
    }

    /** A versioned snapshot from the admitted job, on the same closed fallback only. */
    Map<String,Object> previousEntry(String owner,Map<String,Object> saved) {
        if(saved==null || jobId.equals(owner))throw invalid();
        var meta=GatewayInventory.map(saved.get("metadata"));
        var previous=route(owner,GatewayInventory.map(saved.get("spec")),GatewayInventory.map(meta.get("annotations")));
        require(previous,saved);
        return previous;
    }

    Write restoreEntry(String owner,Map<String,Object> saved,Identity existing) {
        var target=previousEntry(owner,saved);
        if(existing==null || !existing.uid().equals(require(target,saved).uid()))throw invalid();
        return conditionalEntry(target,existing);
    }

    private static Map<String,Object> one(Object value) {
        if(!(value instanceof List<?> list) || list.size()!=1 || !(list.getFirst() instanceof Map<?,?>)) throw invalid();
        return GatewayInventory.map(list.getFirst());
    }

    private Map<String,Object> document(String api,String kind,String name,Map<String,Object> annotations,Map<String,Object> spec) {
        var meta=new LinkedHashMap<String,Object>(Map.of("namespace",connection.namespace,"name",name,"labels",
            Map.of("platform.ciic.com/managed-by",connection.managedBy,"platform.ciic.com/capability",capability)));
        if(!annotations.isEmpty()) meta.put("annotations",annotations);
        return Map.of("apiVersion",api,"kind",kind,"metadata",Map.copyOf(meta),"spec",spec);
    }

    boolean uses(NativeGatewayConnection c) { return connection==c; }
    String capability() { return capability; }
    String publicPath() { return publicPath; }
    String jobId() { return jobId; }
    String entry() { return entry; }
    String path(Resource resource) { return resource==Resource.ENTRY?connection.ingress()+entry:connection.wasm()+authorizer; }
    Map<String,Object> target(Resource resource) {
        if(resource==Resource.AUTHORIZER && auth==null)throw invalid();
        return resource==Resource.ENTRY?route:auth;
    }

    Identity require(Resource resource,Map<String,Object> live) {
        return require(target(resource),live);
    }

    Identity require(Map<String,Object> expected,Map<String,Object> live) {
        if(live==null || !Set.of("apiVersion","kind","metadata","spec","status").containsAll(live.keySet())
            || !Objects.equals(live.get("apiVersion"),expected.get("apiVersion")) || !Objects.equals(live.get("kind"),expected.get("kind"))
            || !Objects.equals(live.get("spec"),expected.get("spec"))) throw invalid();
        var metadata=GatewayInventory.map(live.get("metadata"));
        var typed=new LinkedHashMap<>(metadata);
        SERVER_METADATA.forEach(typed::remove);
        if(!typed.equals(expected.get("metadata")) || !(metadata.get("uid") instanceof String uid)
            || !(metadata.get("resourceVersion") instanceof String version)) throw invalid();
        return new Identity(uid,version);
    }

    Write write(Resource resource,Identity existing) {
        if(auth==null)throw invalid(); // A recovery scope cannot activate or create any resource.
        if(existing==null) {
            String collection=resource==Resource.ENTRY?connection.ingress():connection.wasm();
            return new Write(collection.substring(0,collection.length()-1),"POST",target(resource));
        }
        if(resource!=Resource.ENTRY) throw invalid();
        return conditionalEntry(route,existing);
    }

    private Write conditionalEntry(Map<String,Object> target,Identity existing) {
        var document=new LinkedHashMap<>(target);
        var metadata=new LinkedHashMap<>(GatewayInventory.map(document.get("metadata")));
        metadata.put("uid",existing.uid());
        metadata.put("resourceVersion",existing.version());
        document.put("metadata",Map.copyOf(metadata));
        return new Write(path(Resource.ENTRY),"PUT",Map.copyOf(document));
    }

    Write withdrawEntry(Identity existing) {
        if(existing==null)throw invalid();
        return new Write(path(Resource.ENTRY),"DELETE",Map.of("apiVersion","v1","kind","DeleteOptions",
            "preconditions",Map.of("uid",existing.uid(),"resourceVersion",existing.version())));
    }

    String body(Write write) { return encode(write.body()); }
}
