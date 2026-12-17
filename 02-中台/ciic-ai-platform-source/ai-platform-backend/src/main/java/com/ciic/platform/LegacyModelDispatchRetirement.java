package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Detach historical dispatcher mounts and witness their journaled compensation. Never installs a new dispatcher. */
final class LegacyModelDispatchRetirement {
    private static final String TYPE="model-dispatch";
    private final CapabilityNativeAdapter gateway;
    private final PinnedRoutePlugin plugin;
    LegacyModelDispatchRetirement(CapabilityNativeAdapter gateway) {
        this.gateway=gateway;
        plugin=new PinnedRoutePlugin(gateway);
    }

    private ModelDispatchReplicaWitness replicas(){
        return new ModelDispatchReplicaWitness(gateway.modelDispatchReplicaAdmins,gateway.connection.namespace);
    }

    private Map<String,Object> mounted(String interfaceId){
        return gateway.request(gateway.wasm+plugin.name(TYPE,interfaceId),"GET",null);
    }

    boolean installed(Interface iface){
        return iface.nativeModelTargets()!=null && mounted(iface.interfaceId())!=null;
    }

    void requireDetached(String interfaceId,Runnable lease){
        replicas().detached(plugin.name(TYPE,interfaceId),lease);
    }

    void witnessMounted(String interfaceId,Map<String,Object> resource,Runnable lease){
        var spec=gateway.map(resource.get("spec"));
        if (!(spec.get("matchRules") instanceof List<?> rules) || rules.size()!=1)throw incompatible();
        var rule=gateway.map(rules.getFirst());
        if (!(rule.get("ingress") instanceof List<?> routes) || routes.size()!=1 ||
            !(routes.getFirst() instanceof String route) || !(spec.get("sha256") instanceof String sha))throw incompatible();
        var dispatch=plugin.name(TYPE,interfaceId);
        var guard="platform-operation-check-"+gateway.hashing.digest(List.of(interfaceId)).substring(0,32);
        replicas().plugin(dispatch,sha,route,gateway.map(rule.get("config")),List.of("model-router.internal",guard,
            "model-mapper.internal",gateway.connection.authPlugin,dispatch),lease);
    }

    void requireSettledRoute(Interface iface,List<Map<String,Object>> destinations,Runnable lease){
        replicas().route(gateway.stable(iface),destinations,lease);
    }

    void requireRollbackRoute(String resourcePath,Runnable lease){
        var live=new MarketNativeAiRoute(gateway).read(resourcePath);
        var expected=new ArrayList<Map<String,Object>>();
        if(live!=null){
            var upstreams=gateway.map(live.get("spec")).get("upstreams");
            if(!(upstreams instanceof List<?> list) || list.isEmpty())throw incompatible();
            for(var entry:list)expected.add(gateway.map(entry));
        }
        replicas().route(MarketNativeAiRoute.mount(resourcePath.substring(MarketNativeAiRoute.PATH.length())),expected,lease);
    }

    // An already installed compatibility filter cannot span a change of the
    // public matcher. The old route must be retired separately in that case.
    void requireCompatibleRevision(Interface before, Interface after,Runnable lease){
        var live=mounted(before.interfaceId());
        if (live==null) return;
        if(after!=null && (!gateway.stable(before).equals(gateway.stable(after)) ||
            !Objects.equals(before.operation(),after.operation()) || !Objects.equals(before.path(),after.path()) ||
            after.nativeModelTargets()==null || !sameModels(before,after))) throw incompatible();
        replicas().preflight(lease);
        if(after!=null)witnessMounted(before.interfaceId(),live,lease);
    }

    private static boolean sameModels(Interface before,Interface after){
        // A membership replacement across a loaded compatibility filter requires
        // a separate staged transition. Weight edits keep the same acceptable inputs.
        var old=new HashSet<String>();before.nativeModelTargets().forEach(t->old.add(t.model()));
        var next=new HashSet<String>();after.nativeModelTargets().forEach(t->next.add(t.model()));
        return old.equals(next);
    }

    private static ApiException incompatible() {
        return new ApiException(409,"MODEL_DISPATCH_TRANSITION_CONFLICT",
                "当前 AI 路由包含无法与新模型分流同时生效的模型映射，已保留现役配置");
    }

    boolean pendingRemoval(Map<String,Object> job, Interface iface) {
        return gateway.hasPublicationStep(job,TYPE+"-remove:"+iface.interfaceId());
    }

    void remove(Map<String,Object> job, Interface iface, Runnable lease) {
        if (pendingRemoval(job,iface) || mounted(iface.interfaceId())!=null) {
            plugin.remove(job,TYPE,iface.interfaceId(),lease);
            requireDetached(iface.interfaceId(),lease);
        }
    }

}
