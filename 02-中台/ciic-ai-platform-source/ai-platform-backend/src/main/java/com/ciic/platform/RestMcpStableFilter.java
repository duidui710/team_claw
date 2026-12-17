package com.ciic.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ciic.platform.RestMcpStablePluginJournal.conflict;

/** Only the three scoped release filters can leave and re-enter their stable match. */
final class RestMcpStableFilter {
    enum Role {
        ROUTER("router"), FORMATTER("format"), AUTHORIZER("auth");
        final String prefix;
        Role(String kind) { prefix="platform-mcpstage-"+kind+"-"; }
        String name(String batch) { return prefix+batch; }
    }
    private static final Set<String> SERVER=Set.of("uid","resourceVersion","creationTimestamp","generation","managedFields");
    private final NativeGatewayConnection connection;
    private final Map<String,Object> active, retired;
    final String name, path;

    RestMcpStableFilter(NativeGatewayConnection connection,Role role,String batch,String cap,String stable,String hidden,Map<String,Object> saved) {
        if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES || connection.restMcpReceiver==null || cap==null || cap.isBlank()
            || batch==null || !batch.matches("[0-9a-f]{24}") || stable==null || !stable.matches("platform-route-[a-z0-9]{1,48}")
            || hidden==null || !hidden.matches("platform-probe-[a-z0-9-]+") || saved==null)throw conflict();
        this.connection=connection;
        name=role.name(batch);
        path=connection.wasm()+name;
        if(!Set.of("spec","metadata","apiVersion","kind","status").containsAll(saved.keySet())
            || !"extensions.higress.io/v1alpha1".equals(saved.get("apiVersion")) || !"WasmPlugin".equals(saved.get("kind")))throw conflict();
        var meta=new LinkedHashMap<>(GatewayInventory.map(saved.get("metadata")));
        normalizeMetadata(meta);
        var labels=GatewayInventory.map(meta.get("labels"));
        if(!name.equals(meta.get("name")) || !connection.namespace.equals(meta.get("namespace"))
            || !Set.of("namespace","name","labels","annotations").containsAll(meta.keySet())
            || !connection.managedBy.equals(labels.get("platform.ciic.com/managed-by")) || !cap.equals(labels.get("platform.ciic.com/capability")))throw conflict();
        var spec=GatewayInventory.map(saved.get("spec"));
        if(!(spec.get("matchRules") instanceof List<?> rows) || rows.isEmpty())throw conflict();
        var last=GatewayInventory.map(rows.getLast());
        if(!last.keySet().equals(Set.of("ingress","configDisable","config")) || !List.of(stable).equals(last.get("ingress"))
            || !Boolean.FALSE.equals(last.get("configDisable")))throw conflict();
        for(var item:rows.subList(0,rows.size()-1)){
            if(!(GatewayInventory.map(item).get("ingress") instanceof List<?> entries) || entries.contains(stable))throw conflict();
        }
        var shadow=new LinkedHashMap<>(last);
        shadow.put("ingress",List.of(hidden));
        if(role==Role.ROUTER){
            if(!(last.get("config") instanceof Map<?,?> config) || config.size()!=1 || !(config.get("enable") instanceof Boolean))throw conflict();
            shadow.put("config",Map.of("enable",false));
        }
        var privateRules=new ArrayList<Object>(rows);
        privateRules.set(privateRules.size()-1,Map.copyOf(shadow));
        var privateSpec=new LinkedHashMap<>(spec);
        privateSpec.put("matchRules",List.copyOf(privateRules));
        if(role==Role.AUTHORIZER){
            var config=GatewayInventory.map(last.get("config"));
            var endpoint=GatewayInventory.map(GatewayInventory.map(config.get("http_service")).get("endpoint"));
            if(!(endpoint.get("service_host") instanceof String authority) || !LegacyMcpGuardedExchange.authority(authority)
                || connection.restMcpReceiver.authority().equals(authority) || !(endpoint.get("service_name") instanceof String host)
                || !(endpoint.get("service_port") instanceof Integer port) || !(spec.get("url") instanceof String url))throw conflict();
            var issuer=new RestMcpDeploymentWitness.IssuerRoute(new RestMcpDeploymentWitness.Listener(authority,null,null),
                new RestMcpDeploymentWitness.Cluster(host,port));
            if(!spec.equals(RestMcpStableEntry.extAuth(url,stable,issuer)))throw conflict();
        } else if(!"FAIL_CLOSE".equals(spec.get("failStrategy"))
            || !Boolean.valueOf(role==Role.FORMATTER).equals(spec.get("defaultConfigDisable"))
            || !(role==Role.ROUTER?RestMcpAggregateProjection.ROUTER_SHA:McpRestNative.SHA).equals(spec.get("sha256"))
            || !RestMcpAggregateProjection.protectedExtension(privateSpec,role==Role.ROUTER,connection.restMcpReceiver))throw conflict();
        active=Map.of("apiVersion",saved.get("apiVersion"),"kind",saved.get("kind"),"metadata",Map.copyOf(meta),"spec",Map.copyOf(spec));
        retired=Map.of("apiVersion",saved.get("apiVersion"),"kind",saved.get("kind"),"metadata",Map.copyOf(meta),"spec",Map.copyOf(privateSpec));
    }

    private static void normalizeMetadata(Map<String,Object> meta) {
        SERVER.forEach(meta::remove);
        if(!meta.containsKey("annotations"))return;
        // Kubernetes omits an empty ObjectMeta annotation map on read-back. Treat
        // only that representation difference as equal to the saved write intent.
        if(!(meta.get("annotations") instanceof Map<?,?> annotations)
            || annotations.entrySet().stream().anyMatch(entry->!(entry.getKey() instanceof String) || !(entry.getValue() instanceof String)))throw conflict();
        if(annotations.isEmpty())meta.remove("annotations");
    }

    boolean uses(NativeGatewayConnection candidate) { return connection==candidate; }
    Map<String,Object> target(boolean retiring) { return retiring?retired:active; }

    RestMcpStableNativeObjects.Identity require(Map<String,Object> live,boolean retiring) {
        if(live==null || !Set.of("apiVersion","kind","metadata","spec","status").containsAll(live.keySet()))throw conflict();
        var expected=target(retiring);
        var meta=new LinkedHashMap<>(GatewayInventory.map(live.get("metadata")));
        if(!(meta.get("uid") instanceof String uid) || !(meta.get("resourceVersion") instanceof String version))throw conflict();
        normalizeMetadata(meta);
        if(!expected.get("apiVersion").equals(live.get("apiVersion")) || !expected.get("kind").equals(live.get("kind"))
            || !expected.get("spec").equals(live.get("spec")) || !expected.get("metadata").equals(meta))throw conflict();
        return new RestMcpStableNativeObjects.Identity(uid,version);
    }

    Map<String,Object> write(boolean retiring,RestMcpStableNativeObjects.Identity current) {
        var target=new LinkedHashMap<>(target(retiring));
        var meta=new LinkedHashMap<>(GatewayInventory.map(target.get("metadata")));
        meta.put("uid",current.uid());
        meta.put("resourceVersion",current.version());
        target.put("metadata",Map.copyOf(meta));
        return Map.copyOf(target);
    }
}
