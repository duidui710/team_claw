package com.ciic.platform;

import java.util.*;
import java.net.URI;
import java.util.regex.Pattern;

import static com.ciic.platform.CapabilityModels.Interface;
import static com.ciic.platform.GatewayInventory.map;

/** Release journal for the standard Higress data-plane resources backing one market interface. */
final class NativeModelFailoverPublication {
    static final String MAPPER="model-mapper.internal", STATISTICS="ai-statistics-2.0.3";
    private static final String OWNED="platform-ai-native-[a-f0-9]{24}";
    private static final String LABEL="higress.io/wasm-plugin-name";
    private final CapabilityNativeAdapter n;
    NativeModelFailoverPublication(CapabilityNativeAdapter n) { this.n=n; }

    static boolean resourceName(String name) { return name!=null&&name.matches(OWNED); }
    static boolean stockName(String name) { return MAPPER.equals(name)||STATISTICS.equals(name); }
    static boolean eligible(Interface iface) {
        return MarketNativeAiRoute.usesNativeModel(iface) && "POST".equals(iface.probe().method())
                && iface.nativeModelTargets()!=null && iface.nativeModelTargets().size()>=2;
    }
    boolean declared(Interface iface) {
        if (!eligible(iface)) return false;
        if (selected(iface)) return true;
        // An operator disabling the setup flag does not unpublish a live route.
        // Continue including any still-bound branches in grant and capture scope.
        return Boolean.TRUE.equals(n.catalog.db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM capability_native_binding WHERE resource_path=?)",
            Boolean.class,n.wasm+names(iface).resourceName));
    }
    static void requireProviderWithoutRetry(Object raw) {
        // Higress ai-proxy 2.0.3 defaults to off and reads retryOnFailure.enabled.
        // Market-created providers may also contain the legacy literal false.
        if (raw instanceof Map<?,?> fields) {
            var retry=fields.get("retryOnFailure");
            if (!fields.containsKey("retryOnFailure") || Boolean.FALSE.equals(retry)
                    || retry instanceof Map<?,?> options && (!options.containsKey("enabled")
                        || Boolean.FALSE.equals(options.get("enabled")))) return;
        }
        throw new ApiException(409,"MODEL_DISPATCH_PROVIDER_RETRY_CONFLICT",
                "同服务模型分流不允许自动重放推理请求，请关闭原生 AI 服务的失败重试后重新发布");
    }

    boolean selected(Interface iface) { return eligible(iface)&&!n.nativeModelBalancerUrl.isBlank(); }
    List<String> routes(Interface iface) { return names(iface).routes(); }
    private static NativeModelFailoverPlan names(Interface iface) { return NativeModelFailoverPlan.from(iface,443); }

    static void requireOfficialBalancer(String url,String namespace) {
        // Unlike custom artifacts, the stock plugin server uses versioned paths.
        // Pin the server, version, and separately the Wasm digest in the resource.
        try {
            var u=URI.create(url);
            if((!"http".equals(u.getScheme())&&!"https".equals(u.getScheme())) ||
                !("higress-plugin-server."+namespace+".svc").equals(u.getRawAuthority()) ||
                !"/plugins/ai-load-balancer/2.0.3/plugin.wasm".equals(u.getRawPath()) ||
                u.getRawQuery()!=null || u.getRawFragment()!=null) throw new IllegalArgumentException();
        } catch(IllegalArgumentException e) { throw new ApiException(503,"NATIVE_MODEL_BALANCER_INVALID","未配置受支持的官方 AI 负载均衡插件产物"); }
    }

    void requireCompatibleRevision(Interface before,Interface after,Runnable lease) {
        if(!mounted(before,lease)||after==null)return;
        if(!selected(after)||!sameTopology(before,after))
            throw new ApiException(409,"NATIVE_MODEL_TOPOLOGY_CHANGED","请先下线现有接口，再变更原生模型分流的路径或目标");
    }

    static boolean sameTopology(Interface before,Interface after) {
        return Objects.equals(before.path(),after.path()) && Objects.equals(before.operation(),after.operation())
            && Objects.equals(before.probe().method(),after.probe().method())
            && Objects.equals(before.nativeAiProvider(),after.nativeAiProvider())
            && before.nativeModelTargets().stream().map(t->t.model()).toList()
                .equals(after.nativeModelTargets().stream().map(t->t.model()).toList());
    }

    void preflight(Interface iface,Runnable lease) {
        if(!selected(iface))return;
        if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!n.sharedNativeAuth)throw unavailable();
        requireOfficialBalancer(n.nativeModelBalancerUrl,n.connection.namespace);
        if(!n.nativeModelGatewayLabel.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,62}"))throw unavailable();
        // Do not copy policies with request-side effects onto an internal redirect.
        if(iface.localRateLimit()!=null || iface.trafficLimits()!=null || iface.responseCache()!=null || TokenQuotaNative.enabled(iface)
                || iface.requestBlocking()!=null || iface.dataMasking()!=null || iface.messageTransform()!=null
                || iface.trafficTag()!=null || iface.staticResponse()!=null || iface.errorResponse()!=null || iface.pathRewrite()!=null)
            throw new ApiException(409,"NATIVE_MODEL_POLICY_UNSUPPORTED","此接口的插件尚未验证可与原生模型降级一起使用，未切换路由");
        lease.run();
        n.request(n.connection.envoyFilters()+names(iface).resourceName,"GET",null);
        stock(n.request(n.wasm+MAPPER,"GET",null),MAPPER);
        stock(n.request(n.wasm+STATISTICS,"GET",null),STATISTICS);
        witness().nativeListenerPrerequisites(lease);
    }

    void prepare(Map<String,Object> job,Interface iface,Runnable lease) {
        var plan=plan(iface,canonical(iface));
        stockRules(job,iface,plan,lease);
        String cap=job.get("capability_id").toString();
        var fallback=n.resource("networking.istio.io/v1alpha3","EnvoyFilter",plan.resourceName,cap,
                plan.fallbackSpec(Map.of("app","higress-gateway","higress",n.nativeModelGatewayLabel)),Map.of());
        ownedStep(job,"fallback",n.connection.envoyFilters()+plan.resourceName,fallback,lease);
        for(var branch:plan.branchResources(canonical(iface),n.connection.namespace,n.connection.managedBy,cap,n.connection.ingressClass)) {
            String name=map(branch.get("metadata")).get("name").toString();
            if(!name.equals(plan.sticky))ownedStep(job,name,n.ingress+name,branch,lease);
        }
        witness().nativeFallback(plan,lease);
    }

    void activate(Map<String,Object> job,Interface iface,Runnable lease) {
        var ingress=canonical(iface);var plan=plan(iface,ingress);
        String cap=job.get("capability_id").toString();
        var balancer=n.resource("extensions.higress.io/v1alpha1","WasmPlugin",plan.resourceName,cap,
                plan.balancerSpec(n.nativeModelBalancerUrl),Map.of());
        ownedStep(job,"balancer",n.wasm+plan.resourceName,balancer,lease);
        var sticky=plan.branchResources(ingress,n.connection.namespace,n.connection.managedBy,cap,n.connection.ingressClass)
                .stream().filter(b->plan.sticky.equals(map(b.get("metadata")).get("name"))).findFirst().orElseThrow();
        ownedStep(job,plan.sticky,n.ingress+plan.sticky,sticky,lease);
        witness().nativeActive(plan,lease);
    }

    boolean mounted(Interface iface,Runnable lease) {
        if(!eligible(iface)||n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return false;
        lease.run();
        return n.request(n.wasm+names(iface).resourceName,"GET",null)!=null;
    }

    void remove(Map<String,Object> job,Interface iface,Runnable lease) {
        if(!eligible(iface)||n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return;
        var plan=names(iface);
        if(!mounted(iface,lease)&&!n.hasPublicationStep(job,"native-failover-remove:balancer:"+plan.resourceName))return;
        retire(job,"balancer",n.wasm+plan.resourceName,plan,lease);
        witness().detached(plan.resourceName,lease);
        for(var name:plan.routes().subList(1,plan.routes().size()))retire(job,name,n.ingress+name,plan,lease);
        witness().nativeRetired(plan,lease);
        retire(job,"fallback",n.connection.envoyFilters()+plan.resourceName,plan,lease);
        editRules(job,iface,plan,MAPPER,List.of(),"remove",lease);
        editRules(job,iface,plan,STATISTICS,List.of(),"remove",lease);
    }

    private void ownedStep(Map<String,Object> job,String part,String path,Map<String,Object> resource,Runnable lease) {
        // All generated objects have a deterministic name and an individual ownership receipt.
        String name=map(resource.get("metadata")).get("name").toString();
        n.step(job,"native-failover:"+part+":"+name,path,old->resource,false,lease);
    }
    private void retire(Map<String,Object> job,String part,String path,NativeModelFailoverPlan plan,Runnable lease) {
        n.step(job,"native-failover-remove:"+part+":"+plan.resourceName,path,old->null,false,lease);
    }
    private Map<String,Object> canonical(Interface iface) {
        try {
            var route=new GatewayInventory(n.connection,null).get(n.ingress+n.stable(iface),true);
            if(route==null)throw unavailable();return route;
        } catch (ApiException ex) {throw ex;}
        catch (InterruptedException ex) {Thread.currentThread().interrupt();throw unavailable();}
        catch (Exception ex) {throw unavailable();}
    }
    static NativeModelFailoverPlan plan(Interface iface,Map<String,Object> canonical) {
        var annotation=map(map(canonical.get("metadata")).get("annotations"));
        String destination=Objects.toString(annotation.get("higress.io/destination"),"");
        var match=Pattern.compile(":([0-9]{1,5})$").matcher(destination);
        if(!match.find())throw unavailable();
        var plan=NativeModelFailoverPlan.from(iface,Integer.parseInt(match.group(1)));
        var actual=new HashSet<>(List.of(destination.split("\\R")));
        if(!actual.equals(new HashSet<>(List.of(plan.destinations().split("\\R")))))throw unavailable();
        return plan;
    }

    private void stockRules(Map<String,Object> job,Interface iface,NativeModelFailoverPlan plan,Runnable lease) {
        var mapper=plan.mapperRules().stream().map(r->{
            var copy=new LinkedHashMap<>(r);copy.put("ingress",plan.routes().subList(1,plan.routes().size()));
            return Map.copyOf(copy);
        }).toList();
        editRules(job,iface,plan,MAPPER,mapper,"set",lease);
        editRules(job,iface,plan,STATISTICS,List.of(Map.of("ingress",plan.routes().subList(1,plan.routes().size()),
                "configDisable",false,"config",Map.of("use_default_response_attributes",true))),"set",lease);
    }
    private void editRules(Map<String,Object> job,Interface iface,NativeModelFailoverPlan plan,String plugin,
                           List<Map<String,Object>> wanted,String action,Runnable lease) {
        Set<String> branch=Set.copyOf(plan.routes().subList(1,plan.routes().size()));
        n.step(job,"native-failover-rules:"+action+":"+plugin+":"+iface.interfaceId(),n.wasm+plugin,current->{
            stock(current,plugin);
            var target=n.copy(current);var spec=map(target.get("spec"));
            var rules=replaceBranchRules((List<?>)spec.getOrDefault("matchRules",List.of()),branch,wanted);
            spec.put("matchRules",rules);return target;
        },true,lease);
    }

    static List<Object> replaceBranchRules(List<?> current,Set<String> branch,List<Map<String,Object>> wanted) {
        var result=new ArrayList<Object>();
        for(var raw:current) {
            var rule=map(raw);
            if(rule.get("ingress") instanceof List<?> ingress && ingress.stream().anyMatch(branch::contains)) {
                if(!ingress.stream().allMatch(branch::contains))throw NativeSharedRouteRules.conflict();
            } else result.add(raw);
        }
        result.addAll(wanted);return result;
    }

    static boolean stockResource(String name,Map<String,Object> value,String namespace) {
        if(!stockName(name)||value==null)return false;
        var meta=map(value.get("metadata"));var labels=map(meta.get("labels"));
        return "WasmPlugin".equals(value.get("kind"))&&name.equals(meta.get("name"))&&namespace.equals(meta.get("namespace"))
                && "true".equals(labels.get("higress.io/wasm-plugin-built-in"))&&"higress".equals(labels.get("higress.io/resource-definer"))
                && (MAPPER.equals(name)?"model-mapper":"ai-statistics").equals(labels.get(LABEL));
    }
    private void stock(Map<String,Object> value,String name) {
        if(!stockResource(name,value,n.connection.namespace)||!Boolean.TRUE.equals(map(value.get("spec")).get("defaultConfigDisable")))
            throw unavailable();
    }
    private ModelDispatchReplicaWitness witness() { return new ModelDispatchReplicaWitness(n.modelDispatchReplicaAdmins,n.connection.namespace); }
    static ApiException unavailable() {
        return new ApiException(503,"NATIVE_MODEL_FAILOVER_UNAVAILABLE","尚未确认网关原生模型分流和降级配置，未继续切换");
    }
}
