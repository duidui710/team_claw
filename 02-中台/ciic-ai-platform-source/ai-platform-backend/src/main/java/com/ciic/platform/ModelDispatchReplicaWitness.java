package com.ciic.platform;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Desktop publication check. Origins must be private, pinned to distinct gateway pods, never a Service. */
final class ModelDispatchReplicaWitness {
    private static final int MAX_BYTES=2<<20;
    private static final Pattern ADMIN=Pattern.compile("http://127\\.0\\.0\\.1:([1-9][0-9]{3,4})");
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final List<String> replicas;
    private final String prefix;

    ModelDispatchReplicaWitness(String configured, String namespace) {
        var origins=new LinkedHashSet<String>();
        if (!configured.isBlank()) for (String source:configured.split(",",-1)) {
            var value=source.strip(); var m=ADMIN.matcher(value);
            if(!m.matches() || Integer.parseInt(m.group(1))>65535 || !origins.add(value)) throw unavailable();
        }
        if(origins.size()<2||origins.size()>8) throw unavailable();
        replicas=List.copyOf(origins);
        prefix="extensions.istio.io/wasmplugin/"+namespace+".";
    }

    void preflight(Runnable lease) {
        for (String origin:replicas) {
            lease.run();
            if(!dump(origin,"dynamic_route_configs","").path("configs").isArray())throw unavailable();
        }
    }

    void detached(String name,Runnable lease) {
        String qualified=prefix+name;
        await(lease,origin->{
            var state=dump(origin,"ecds_filters",exactFilter(qualified)).path("configs");
            if(!state.isArray())return false;
            for(var row:state)if(qualified.equals(row.path("ecds_filter").path("name").asText()))return false;
            return true;
        });
    }

    void plugin(String name, String sha, String route, Map<String,Object> config,
                List<String> ordered, Runnable lease) {
        String qualified=prefix+name;
        await(lease,origin->{
            var state=dump(origin,"ecds_filters",exactFilter(qualified));
            if (!loaded(state,qualified,sha,route,config)) return false;
            var listeners=dump(origin,"dynamic_listeners","");
            return ordered(listeners,ordered.stream().map(p->prefix+p).toList());
        });
    }

    void route(String name, List<Map<String,Object>> destinations, Runnable lease) {
        var expected=new TreeMap<String,Integer>();
        var mappings=new TreeMap<String,Object>();
        for(var d:destinations){
            String host="llm-"+d.get("provider")+".internal.dns";
            expected.put(host,((Number)d.get("weight")).intValue());
            if(d.get("modelMapping")!=null)mappings.put(host,d.get("modelMapping"));
        }
        String mapper=prefix+"model-mapper.internal";
        await(lease,origin->matchesRoute(dump(origin,"dynamic_route_configs",""),name,expected)
                && mapped(dump(origin,"ecds_filters",exactFilter(mapper)),mapper,name,expected.keySet(),mappings));
    }

    void nativeListenerPrerequisites(Runnable lease) {
        await(lease,origin->nativeListeners(dump(origin,"dynamic_listeners","")));
    }

    // Stock Envoy classifies these requests at the first HCM. An upstream
    // forwarded address setting or an alternate data listener requires a new proof.
    static boolean nativeListeners(JsonNode state) {
        var seen=new HashSet<Integer>();
        for(var row:state.path("configs")) {
            if(row.has("warming_state"))return false;
            var listener=row.path("active_state").path("listener");
            int port=listener.path("address").path("socket_address").path("port_value").asInt(-1);
            var chains=new ArrayList<JsonNode>();
            listener.path("filter_chains").forEach(chains::add);
            if(listener.has("default_filter_chain"))chains.add(listener.path("default_filter_chain"));
            for(var chain:chains)for(var filter:chain.path("filters")) {
                var config=filter.path("typed_config");
                if(!config.path("http_filters").isArray())continue;
                if((port!=80&&port!=443)||!config.path("use_remote_address").asBoolean(false)||
                    config.path("xff_num_trusted_hops").asInt(-1)!=-1&&config.path("xff_num_trusted_hops").asInt()!=0 ||
                    config.has("internal_address_config")||config.has("original_ip_detection_extensions"))return false;
                boolean fallback=false;
                for(var http:config.path("http_filters"))
                    fallback|=NativeModelFailoverPlan.CUSTOM_RESPONSE.equals(http.path("name").asText());
                if(!fallback)return false;
                seen.add(port);
            }
        }
        return seen.equals(Set.of(80,443));
    }

    void nativeFallback(NativeModelFailoverPlan plan,Runnable lease) {
        await(lease,origin->{
            var rds=dump(origin,"dynamic_route_configs","");
            for(int i=0;i<plan.slots.size();i++) {
                var slot=plan.slots.get(i); var next=plan.slots.get((i+1)%plan.slots.size());
                if(!nativeRoute(rds,slot.main(),slot.cluster(),true)||!nativeRoute(rds,slot.backup(),next.cluster(),false))return false;
            }
            String mapper=prefix+NativeModelFailoverPublication.MAPPER;
            var ecds=dump(origin,"ecds_filters",exactFilter(mapper));
            for(int i=0;i<plan.slots.size();i++) {
                var slot=plan.slots.get(i);var next=plan.slots.get((i+1)%plan.slots.size());
                if(!mapped(ecds,mapper,slot.main(),Set.of(slot.service()),Map.of(slot.service(),Map.of(plan.publicModel,slot.model())))
                    ||!mapped(ecds,mapper,slot.backup(),Set.of(next.service()),Map.of(next.service(),Map.of(plan.publicModel,next.model()))))return false;
            }
            return true;
        });
    }

    void nativeActive(NativeModelFailoverPlan plan,Runnable lease) {
        var destinations=new TreeMap<String,Integer>();plan.slots.forEach(s->destinations.put(s.service(),s.weight()));
        String name=prefix+plan.resourceName;
        var expect=new ArrayList<Object>();
        for(var raw:(List<?>)plan.balancerSpec("not-read").get("matchRules")) {
            var spec=GatewayInventory.map(raw);
            var rule=new LinkedHashMap<>(GatewayInventory.map(spec.get("config")));
            rule.put("_match_route_",spec.get("ingress"));expect.add(rule);
        }
        await(lease,origin->{
            var rds=dump(origin,"dynamic_route_configs","");
            if(!matchesRoute(rds,plan.entry,destinations)||!matchesRoute(rds,plan.sticky,destinations))return false;
            var state=dump(origin,"ecds_filters",exactFilter(name));int seen=0;
            for(var item:state.path("configs")) {
                var ecds=item.path("ecds_filter");if(!name.equals(ecds.path("name").asText()))continue;
                seen++;
                var wasm=ecds.path("typed_config").path("config");
                if(wasm.path("fail_open").asBoolean(false)||!wasm.path("vm_config").path("code").path("local")
                    .path("filename").asText().endsWith("/"+NativeModelFailoverPlan.LB_SHA+".wasm"))return false;
                try {
                    var expected=JSON.valueToTree(expect);
                    var got=JSON.readTree(wasm.path("configuration").path("value").asText()).path("_rules_");
                    var configured=new HashSet<JsonNode>();got.forEach(configured::add);
                    if(!got.isArray()||got.size()!=expect.size()||!configured.contains(expected.get(0))||!configured.contains(expected.get(1)))return false;
                }catch(tools.jackson.core.JacksonException ex) {return false;}
            }
            return seen==1&&ordered(dump(origin,"dynamic_listeners",""),List.of(prefix+"model-router.internal",name,
                prefix+NativeModelFailoverPublication.MAPPER,prefix+"key-auth.internal"));
        });
    }
    void nativeRetired(NativeModelFailoverPlan plan,Runnable lease) {
        await(lease,origin->{
            var rds=dump(origin,"dynamic_route_configs","");
            return plan.routes().subList(1,plan.routes().size()).stream().allMatch(r->matchesRoute(rds,r,Map.of()));
        });
    }

    static boolean nativeRoute(JsonNode state,String name,String cluster,boolean fallback) {
        var seen=new HashSet<String>();
        for(var row:state.path("configs")) {
            var config=row.path("route_config");
            for(var virtual:config.path("virtual_hosts"))for(var route:virtual.path("routes")) {
                if(!name.equals(route.path("name").asText()))continue;
                seen.add(config.path("name").asText());
                if(!cluster.equals(route.path("route").path("cluster").asText()))return false;
                var filter=route.path("typed_per_filter_config").path(NativeModelFailoverPlan.CUSTOM_RESPONSE);
                if(filter.isMissingNode()==fallback)return false;
                if(!fallback)continue;
                var value=filter.path("value");if(value.isMissingNode())value=filter;
                if(value.path("with_request_body").path("max_request_bytes").asInt()!=NativeModelFailoverPlan.REPLAY_BYTES)return false;
                var rule=value.path("custom_response_matcher").path("matcher_list").path("matchers");
                if(rule.size()!=1||!"5xx".equals(rule.path(0).path("predicate").path("single_predicate").path("value_match").path("exact").asText()))return false;
                var redirect=rule.path(0).path("on_match").path("action").path("typed_config");
                if(redirect.has("value"))redirect=redirect.path("value");
                if(redirect.path("max_internal_redirects").asInt()!=1||!redirect.path("use_original_request_body").asBoolean())return false;
            }
        }
        return seen.stream().anyMatch(c->c.startsWith("higress-rds-80."))&&seen.stream().anyMatch(c->c.startsWith("higress-rds-443."));
    }

    private static String exactFilter(String name) {
        return "&name_regex="+URLEncoder.encode("^"+Pattern.quote(name)+"$",StandardCharsets.UTF_8);
    }

    private void await(Runnable lease, Predicate<String> witness) {
        long expires=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        do {
            boolean ready=true;
            for(String origin:replicas){lease.run();ready &= witness.test(origin);}
            if(ready){lease.run();return;}
            try {Thread.sleep(400);} catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}
        } while(System.nanoTime()<expires);
        throw unavailable();
    }

    private static JsonNode dump(String origin,String resource,String filter) {
        try {
            var req=HttpRequest.newBuilder(URI.create(origin+"/config_dump?resource="+resource+filter))
                    .timeout(Duration.ofSeconds(3)).GET().build();
            var response=HTTP.send(req,HttpResponse.BodyHandlers.ofInputStream());
            try(var payload=response.body()){
                if (response.statusCode()!=200) return JSON.missingNode();
                byte[] bytes=payload.readNBytes(MAX_BYTES+1);
                return bytes.length<=MAX_BYTES?JSON.readTree(bytes):JSON.missingNode();
            }
        } catch(IOException e){return JSON.missingNode();}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}
    }

    static boolean loaded(JsonNode state,String name,String sha,String route,Map<String,Object> config) {
        int seen=0;
        for(var row:state.path("configs")) {
            var filter=row.path("ecds_filter");
            if (!name.equals(filter.path("name").asText())) continue;
            seen++;
            var wasm=filter.path("typed_config").path("config");
            if(wasm.path("fail_open").asBoolean(false)||!wasm.path("vm_config").path("code").path("local").path("filename").asText().endsWith("/"+sha+".wasm"))return false;
            var rule=new LinkedHashMap<>(config);rule.put("_match_route_",List.of(route));
            try {
                var value=JSON.readTree(wasm.path("configuration").path("value").asText());
                if (!JSON.valueToTree(Map.of("_rules_",List.of(rule))).equals(value)) return false;
            } catch(tools.jackson.core.JacksonException e){return false;}
        }
        return seen==1;
    }

    static boolean ordered(JsonNode state,List<String> expected) {
        var listeners=new HashSet<Integer>();
        for(var row:state.path("configs")) {
            var listener=row.path("active_state").path("listener");
            int port=listener.path("address").path("socket_address").path("port_value").asInt(-1);
            if (port!=80 && port!=443) continue;
            listeners.add(port);
            int chains=0;
            for(var chain:listener.path("filter_chains")) for(var filter:chain.path("filters")){
                var list=filter.path("typed_config").path("http_filters");
                if(!list.isArray())continue;
                chains++;
                var names=new ArrayList<String>();for(var entry:list) names.add(entry.path("name").asText());
                int prior=-1;
                for(String name:expected){
                    int pos=names.indexOf(name);
                    // A deployment with no other model mappings need not have this filter yet.
                    if(pos<0&&name.endsWith(".model-mapper.internal"))continue;
                    if(pos<=prior||pos!=names.lastIndexOf(name))return false;
                    prior=pos;
                }
            }
            if(chains==0)return false;
        }
        return listeners.equals(Set.of(80,443));
    }

    static boolean mapped(JsonNode state,String filterName,String route,Set<String> destinations,Map<String,Object> expected){
        if(!state.path("configs").isArray())return false;
        var mappings=new TreeMap<String,JsonNode>();
        int seen=0;
        for(var row:state.path("configs")) {
            var ext=row.path("ecds_filter");
            if (!filterName.equals(ext.path("name").asText()))continue;
            seen++;
            try {
                var wasm=ext.path("typed_config").path("config");
                var settings=JSON.readTree(wasm.path("configuration").path("value").asText());
                for(var rule:settings.path("_rules_")){
                    boolean matches=false;
                    for(var r:rule.path("_match_route_"))if(route.equals(r.asText()))matches=true;
                    if(!matches)continue;
                    var services=rule.path("_match_service_");
                    if(services.isMissingNode()) {
                        // Higress uses a route-only mapping for one provider.
                        if(destinations.size()!=1 || mappings.put(destinations.iterator().next(),rule.path("modelMapping"))!=null)return false;
                        continue;
                    }
                    if(!services.isArray() || services.isEmpty())return false;
                    for(var service:services){
                        if(!service.isTextual())return false;
                        // Native updates can keep service-qualified rules for retired
                        // slots. The RDS witness already proves those slots are unreachable.
                        if(destinations.contains(service.asText()) &&
                            mappings.put(service.asText(),rule.path("modelMapping"))!=null)return false;
                    }
                }
            }catch(tools.jackson.core.JacksonException e){return false;}
        }
        return (seen==1 || seen==0 && expected.isEmpty()) && JSON.valueToTree(expected).equals(JSON.valueToTree(mappings));
    }

    static boolean matchesRoute(JsonNode state, String name,Map<String,Integer> expected) {
        var configs=new HashSet<String>();
        boolean sawRoute=false;
        for(var row:state.path("configs")){
            var scope=row.path("route_config");
            if(!scope.path("virtual_hosts").isArray())continue;
            configs.add(scope.path("name").asText());
            for(var host:scope.path("virtual_hosts"))for(var route:host.path("routes")){
                if(!name.equals(route.path("name").asText()))continue;
                sawRoute=true;
                var action=route.path("route");var actual=new TreeMap<String,Integer>();
                for(var slot:action.path("weighted_clusters").path("clusters")){
                    if(actual.put(cluster(slot.path("name")),slot.path("weight").asInt(-1))!=null)return false;
                }
                if(action.has("cluster"))actual.put(cluster(action.path("cluster")),100);
                if(!actual.equals(expected))return false;
            }
        }
        return configs.stream().anyMatch(c->c.startsWith("higress-rds-80."))
            && configs.stream().anyMatch(c->c.startsWith("higress-rds-443.")) && sawRoute==!expected.isEmpty();
    }

    private static String cluster(JsonNode n){String[] parts=n.asText().split("\\|",-1);return parts.length==4?parts[3]:"";}
    static ApiException unavailable(){return new ApiException(503,"MODEL_DISPATCH_REPLICA_NOT_READY",
            "尚未确认所有网关副本已加载模型分流配置，未继续切换");}
}
