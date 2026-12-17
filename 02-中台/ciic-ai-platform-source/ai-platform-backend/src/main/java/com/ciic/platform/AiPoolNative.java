package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Revision-scoped deployment translation, outside the gateway request path. */
final class AiPoolNative {
    private final CapabilityNativeAdapter nativeApi;
    AiPoolNative(CapabilityNativeAdapter nativeApi){this.nativeApi=nativeApi;}
    String service(Map<String,Object> job,Interface i,AiDeployment d){
        return AiCallDeployment.service((String)job.get("revision_id"),i.interfaceId(),d.deploymentId());
    }
    String target(Map<String,Object> job,Interface i,AiDeployment d,Map<String,Object> upstream){
        return service(job,i,d)+"."+upstream.getOrDefault("discovery_type","dns");
    }
    String plugin(Map<String,Object> job,Interface i){
        return "platform-ai-proxy-"+nativeApi.hashing.digest(List.of(job.get("revision_id"),i.interfaceId())).substring(0,32);
    }
    Map<String,Object> upstream(Interface i,AiDeployment d){return GatewaySourceRuntime.upstream(nativeApi,d.upstreamId(),i.interfaceId(),d.deploymentId());}
    void registries(Map<String,Object> job,Interface i,List<Object> registries){
        for(var d:i.aiRouting().deployments()){
            var u=upstream(i,d);String name=service(job,i,d);
            var entry=GatewaySourceRuntime.registry(nativeApi,d.upstreamId(),name,u,i.interfaceId(),d.deploymentId());
            var old=registries.stream().map(nativeApi::map).filter(r->name.equals(r.get("name"))).findFirst();
            if(old.isPresent()&&!nativeApi.hashing.digest(old.get()).equals(nativeApi.hashing.digest(entry)))throw new ApiException(409,"NATIVE_REGISTRY_CONFLICT","AI部署来源被修改");
            if(old.isEmpty())registries.add(entry);
        }
    }
    Map<String,Object> route(Map<String,Object> job,Interface i,boolean probe){
        var destinations=new ArrayList<String>();
        for(var d:i.aiRouting().deployments()){
            var upstream=upstream(i,d);
            destinations.add(d.weight()+"% "+target(job,i,d,upstream)+":"+upstream.get("port"));
        }
        var a=new LinkedHashMap<String,Object>();
        a.put("higress.io/destination",String.join("\n",destinations));
        a.put("higress.io/enable-rewrite","true");a.put("higress.io/rewrite-path",i.aiRouting().deployments().getFirst().upstreamPath());
        a.put("higress.io/ignore-path-case","false");a.put("higress.io/proxy-next-upstream","off");
        a.put("higress.io/response-header-control-update","X-Platform-Revision "+job.get("revision_id"));
        if("HTTPS".equals(upstream(i,i.aiRouting().deployments().getFirst()).get("scheme")))a.put("higress.io/backend-protocol","HTTPS");
        if(!probe)RouteCors.annotations(i.cors(),a);
        var path=Map.of("path",probe?nativeApi.hiddenPath(job,i):i.path(),"pathType","Exact","backend",Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",nativeApi.connection.bridgeName)));
        return nativeApi.resource("networking.k8s.io/v1","Ingress",probe?nativeApi.hidden(job,i):nativeApi.stable(i),(String)job.get("capability_id"),Map.of("ingressClassName",nativeApi.connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(path))))),a);
    }
    void prepare(Map<String,Object> job,Interface i,Runnable lease){
        if(nativeApi.aiProxyPluginUrl.isBlank())throw new ApiException(503,"AI_PROXY_ARTIFACT_UNCONFIGURED","AI代理插件固定产物地址未配置");
        var rules=new ArrayList<Object>();
        for(var d:i.aiRouting().deployments()){
            var u=upstream(i,d);
            String credential=nativeApi.catalog.vault.decrypt((String)u.get("encrypted_credential"),d.upstreamId());
            var provider=Map.of("type","openai","apiTokens",List.of(credential.substring(7)),"modelMapping",Map.of(i.aiRouting().logicalModel(),d.upstreamModel()));
            rules.add(Map.of("service",List.of(target(job,i,d,u)),"config",Map.of("provider",provider)));
        }
        Map<String,Object> spec=Map.of("url",nativeApi.aiProxyPluginUrl,"priority",100,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",rules);
        nativeApi.step(job,"ai-proxy:"+i.interfaceId(),nativeApi.wasm+plugin(job,i),current->nativeApi.resource("extensions.higress.io/v1alpha1","WasmPlugin",plugin(job,i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
    }
    /** Retire revision-scoped provider VMs only after their routes stop referencing the services.
     * Journaled deletions participate in normal compensation; rollback can rebuild old VMs.
     */
    void retireUnused(Map<String,Object> job,Runnable lease){
        if(nativeApi.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return;
        try{
            var inventory=new GatewayInventory(nativeApi.connection,null);
            var routes=inventory.list(nativeApi.ingress.substring(0,nativeApi.ingress.length()-1));
            retireUnused(job,routes,lease);
        }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"AI_CLEANUP_UNAVAILABLE","AI历史配置回收中断");}catch(Exception e){throw new ApiException(503,"AI_CLEANUP_UNAVAILABLE","暂时无法核对AI配置引用");}
    }
    void retireUnused(Map<String,Object> job,List<Map<String,Object>> routes,Runnable lease){
        String live=encode(routes);
        var unusedServices=new HashSet<String>();
        for(var row:nativeApi.catalog.db.queryForList("SELECT id,snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id"))){
            var historical=new HashMap<>(job);historical.put("revision_id",row.get("id"));
            for(var i:decode(row.get("snapshot_json").toString()).interfaces())if(i.aiRouting()!=null){
                var services=i.aiRouting().deployments().stream().map(d->service(historical,i,d)).toList();
                if(services.stream().anyMatch(name->live.contains(name+".dns")||live.contains(name+".static")))continue;
                String name=plugin(historical,i);
                nativeApi.step(job,"ai-retire:"+name,nativeApi.wasm+name,c->null,false,lease);
                unusedServices.addAll(services);
            }
        }
        if(!unusedServices.isEmpty())nativeApi.step(job,"ai-retire-sources",nativeApi.bridge,c->{
            if(c==null)throw new ApiException(503,"NATIVE_REGISTRY_UNAVAILABLE","AI来源缺失");
            var target=nativeApi.copy(c);var spec=nativeApi.map(target.get("spec"));
            var entries=new ArrayList<Object>((List<?>)spec.getOrDefault("registries",List.of()));
            entries.removeIf(value->unusedServices.contains(nativeApi.map(value).get("name")));
            spec.put("registries",entries);return target;
        },true,lease);
    }

}
