package com.ciic.platform;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.ciic.platform.CapabilityModels.encode;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** Exact objects for the separate protected release writer. The generic native writer's scope is unchanged.
 * This class validates request shape and observed identity; the job journal decides when writes are authorized. */
final class LegacyMcpProtectedNativeObjects {
    enum Resource { FORMAL, INTERNAL, EXTENSION }
    enum Form { MOUNTED, RETIRED }
    private static final Set<String> OBJECT_KEYS=Set.of("apiVersion","kind","metadata","spec","status");
    private static final Set<String> SERVER_METADATA=Set.of("uid","resourceVersion","creationTimestamp","generation","managedFields");
    private final NativeGatewayConnection connection;
    private final LegacyMcpProtectedNativeProjection.Projection projection;

    LegacyMcpProtectedNativeObjects(NativeGatewayConnection connection,LegacyMcpProtectedNativeProjection renderer,
                                    LegacyMcpProtectedReleaseBinding binding) {
        if (renderer.connection()!=connection) throw conflict();
        this.connection=connection;
        this.projection=renderer.project(binding);
    }

    record Identity(String uid,String version) {
        Identity {
            if (uid==null || uid.isBlank() || version==null || version.isBlank()) throw conflict();
        }
        @Override public String toString(){return "Protected native object identity";}
    }

    record Write(String path,String method,String body) {
        @Override public String toString(){return "Protected native conditional write";}
    }

    String path(Resource resource) {
        return switch(resource) {
            case FORMAL -> connection.ingress()+projection.formal().name();
            case INTERNAL -> connection.ingress()+projection.probe().name();
            case EXTENSION -> connection.wasm()+projection.pluginName();
        };
    }

    LegacyMcpProtectedNativeProjection.Mount mount(Resource resource) {
        return switch(resource) {
            case FORMAL -> projection.formal();
            case INTERNAL -> projection.probe();
            case EXTENSION -> throw conflict();
        };
    }

    Map<String,Object> document(Resource resource,Form form) {
        return switch(resource) {
            case FORMAL -> projection.formal().resource();
            case INTERNAL -> {
                if (form!=Form.MOUNTED) throw conflict();
                yield projection.probe().resource();
            }
            case EXTENSION -> form==Form.MOUNTED?projection.withProbe():projection.withoutProbe();
        };
    }

    Identity require(Resource resource,Form form,Map<String,Object> live,String expectedUid) {
        var expected=document(resource,form);
        if (live==null || !OBJECT_KEYS.containsAll(live.keySet())
                || !Objects.equals(live.get("apiVersion"),expected.get("apiVersion"))
                || !Objects.equals(live.get("kind"),expected.get("kind"))
                || !Objects.equals(live.get("spec"),expected.get("spec"))) throw conflict();
        var source=GatewayInventory.map(live.get("metadata"));
        var meta=new HashMap<>(source);
        SERVER_METADATA.forEach(meta::remove);
        if (!Objects.equals(meta,expected.get("metadata"))
                || !(source.get("uid") instanceof String uid) || !(source.get("resourceVersion") instanceof String version)
                || expectedUid!=null && !expectedUid.equals(uid)) throw conflict();
        return new Identity(uid,version);
    }

    Write create(Resource resource) {
        String collection=resource==Resource.EXTENSION?connection.wasm():connection.ingress();
        return new Write(collection.substring(0,collection.length()-1),"POST",encode(document(resource,Form.MOUNTED)));
    }

    Write retireExtension(Map<String,Object> live,String expectedUid) {
        requireConfirmed(expectedUid);
        var identity=require(Resource.EXTENSION,Form.MOUNTED,live,expectedUid);
        var target=new HashMap<>(document(Resource.EXTENSION,Form.RETIRED));
        var metadata=new HashMap<>(GatewayInventory.map(target.get("metadata")));
        metadata.put("uid",identity.uid());
        metadata.put("resourceVersion",identity.version());
        target.put("metadata",metadata);
        return new Write(path(Resource.EXTENSION),"PUT",encode(target));
    }

    Write deleteInternal(Map<String,Object> live,String expectedUid) {
        requireConfirmed(expectedUid);
        var identity=require(Resource.INTERNAL,Form.MOUNTED,live,expectedUid);
        return deleteConfirmed(Resource.INTERNAL,identity);
    }

    Write deleteConfirmed(Resource resource,Identity identity) {
        return new Write(path(resource),"DELETE",encode(Map.of("apiVersion","v1","kind","DeleteOptions",
            "preconditions",Map.of("uid",identity.uid(),"resourceVersion",identity.version()))));
    }

    void requireConnection(NativeGatewayConnection other) {
        if (other!=connection) throw conflict();
    }

    private static void requireConfirmed(String expectedUid) {
        if (expectedUid==null || expectedUid.isBlank()) throw conflict();
    }
}
