package com.ciic.platform;

import java.net.URI;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

final class OperationSelectorNative {
    static final String DISPATCH = "platform-operation-dispatch";
    // Built-in model-router runs at 900, before this check and native Key Auth.
    static final int NATIVE_MODEL_GUARD_PRIORITY = 890;
    private final CapabilityNativeAdapter adapter;

    OperationSelectorNative(CapabilityNativeAdapter adapter) {
        this.adapter = adapter;
    }

    static boolean usesSelector(Interface iface) {
        return iface.operation() != null && iface.operation().hasSelector();
    }

    Map<String,Object> route(Interface iface, Map<String,Object> resource) {
        var scope = iface.operation();
        if (scope == null) return resource;
        var target = adapter.copy(resource);
        var annotations = adapter.map(adapter.map(target.get("metadata")).get("annotations"));
        var spec = adapter.map(target.get("spec"));
        for (var rule : (List<?>) spec.getOrDefault("rules", List.of()))
            for (var path : (List<?>) adapter.map(adapter.map(rule).get("http")).getOrDefault("paths", List.of()))
                adapter.map(path).put("pathType", "Exact");
        annotations.put("higress.io/ignore-path-case", "false");
        annotations.remove("higress.io/use-regex");
        annotations.put(OperationScope.ANNOTATION, encode(scope));
        annotations.put(OperationScope.MATCH_METHOD, scope.method());
        if (scope.hasSelector()) {
            annotations.put(OperationScope.MATCH_HEADER, scope.dispatchValue());
            var remove = Objects.toString(annotations.get("higress.io/request-header-control-remove"), "");
            annotations.put("higress.io/request-header-control-remove", remove.isEmpty()
                ? OperationScope.HEADER : remove + "," + OperationScope.HEADER);
        }
        return target;
    }

    void verify(boolean formats) {
        new TrialPluginArtifact().verify(adapter.operationSelectorPluginUrl,
            formats ? "operation-selector-formats-v1" : "operation-selector-v1");
    }

    private Map<String,Object> pluginSpec(int priority, boolean disabled, String failureMode) {
        String path = URI.create(adapter.operationSelectorPluginUrl).getPath();
        var spec = new LinkedHashMap<String,Object>();
        spec.put("url", adapter.operationSelectorPluginUrl);
        spec.put("sha256", path.substring(path.length()-69, path.length()-5));
        spec.put("phase", "AUTHN");
        spec.put("priority", priority);
        spec.put("defaultConfigDisable", disabled);
        spec.put("failStrategy", failureMode);
        return spec;
    }

    private record Binding(String capability, String path, String method, String field, String source) {}

    void dispatch(Map<String,Object> job, Snapshot formal, List<Interface> probes, Runnable lease, String step) {
        String capability = job.get("capability_id").toString();
        adapter.step(job,step,adapter.wasm+DISPATCH,current -> {
            var bindings = new TreeMap<String,Binding>();
            var previousBindings = new HashMap<String,Binding>();
            if (current != null) {
                adapter.owned(current, "operation-selector");
                var data = adapter.map(adapter.map(current.get("spec")).get("defaultConfig"));
                adapter.map(data.get("bindings")).forEach((name,entry) -> {
                    var bound = adapter.json.readValue(encode(entry),Binding.class);
                    if (!capability.equals(bound.capability())) bindings.put(name,bound);
                    else previousBindings.put(name,bound);
                });
            }
            // Keep the old route's dispatcher until its native replacement has passed the formal checks.
            // A grant-only job never changes the route mapping, so preserve any existing binding there.
            boolean verifiedNativeSwitch="final-operation-dispatch".equals(step)
                    && !Set.of("GRANT","REVOKE").contains(job.get("kind"));
            for (var iface : formal.interfaces()) if (usesSelector(iface)) {
                String name=adapter.stable(iface);
                var previous = previousBindings.get(name);
                if(!MarketNativeAiRoute.usesNativeModel(iface))
                    add(bindings,name,capability,iface.path(),iface.operation());
                else if(!verifiedNativeSwitch && previous!=null) bindings.put(name,previous);
            }
            for (var iface : probes) if (usesSelector(iface) && !MarketNativeAiRoute.usesNativeModel(iface))
                add(bindings,adapter.hidden(job,iface),capability,adapter.hiddenPath(job,iface),iface.operation());
            if (bindings.isEmpty()) return null;
            var paths = new TreeMap<String,Map<String,Object>>();
            var stored = new TreeMap<String,Map<String,String>>();
            bindings.forEach((name,bound) -> {
                var methods = paths.computeIfAbsent(bound.path(), path -> new TreeMap<>());
                Object definition=bound.source()==null?bound.field():Map.of("field",bound.field(),"source",bound.source());
                Object prior = methods.putIfAbsent(bound.method(),definition);
                if (prior != null && !prior.equals(definition)) throw OperationClaims.conflict();
                var metadata=new TreeMap<>(Map.of("capability",bound.capability(),"path",bound.path(),
                    "method",bound.method(),"field",bound.field()));
                if(bound.source()!=null)metadata.put("source",bound.source());
                stored.put(name,metadata);
            });
            var spec = pluginSpec(910,false,"FAIL_OPEN");
            spec.put("defaultConfig",Map.of("dispatch",paths,"bindings",stored));
            return adapter.resource("extensions.higress.io/v1alpha1","WasmPlugin",DISPATCH,"operation-selector",spec,Map.of());
        },true,lease);
    }

    private static void add(Map<String,Binding> bindings, String name, String cap, String path, OperationScope scope) {
        bindings.put(name,new Binding(cap,path,scope.method(),scope.jsonField(),scope.source()));
    }

    private String guardName(Map<String,Object> job, Interface iface, boolean probe) {
        var identity = probe ? List.of(job.get("id"),iface.key()) : List.of(iface.interfaceId());
        return "platform-operation-check-" + adapter.hashing.digest(identity).substring(0,32);
    }

    private Map<String,Object> guardSpec(Map<String,Object> job, Interface iface, boolean probe) {
        var spec = pluginSpec(MarketNativeAiRoute.usesNativeModel(iface)?NATIVE_MODEL_GUARD_PRIORITY:909,true,"FAIL_CLOSE");
        var scope = iface.operation();
        var config = new LinkedHashMap<>(Map.of("field",scope.jsonField(),"value",scope.jsonValue()));
        if (scope.source()!=null) config.put("source",scope.source());
        var routeNames = probe ? List.of(adapter.hidden(job,iface)) : adapter.formalNames(iface);
        spec.put("matchRules",List.of(Map.of("ingress",routeNames,"configDisable",false,"config",config)));
        return spec;
    }

    void guard(Map<String,Object> job, Interface iface, boolean probe, Runnable lease) {
        if (!usesSelector(iface)) return;
        String name = guardName(job,iface,probe);
        var spec = guardSpec(job,iface,probe);
        adapter.step(job,"operation-check:"+name,adapter.wasm+name,c -> adapter.resource("extensions.higress.io/v1alpha1","WasmPlugin",
            name,job.get("capability_id").toString(),spec,Map.of()),false,lease);
    }

    void removeGuard(Map<String,Object> job, Interface iface, boolean probe, Runnable lease) {
        if (!usesSelector(iface)) return;
        String name = guardName(job,iface,probe);
        adapter.step(job,"operation-check-remove:"+name,adapter.wasm+name,c -> null,false,lease);
    }
}
