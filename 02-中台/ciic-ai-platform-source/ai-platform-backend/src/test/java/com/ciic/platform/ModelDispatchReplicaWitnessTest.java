package com.ciic.platform;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelDispatchReplicaWitnessTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String NAME="extensions.istio.io/wasmplugin/test.guard";
    private static final String ROUTE="ai-route-test.internal";
    private static final Map<String,Object> GUARD=Map.of("field","model","value","public");
    private static final String SHA="a".repeat(64);

    private static JsonNode dump(Object... rows){return JSON.valueToTree(Map.of("configs",List.of(rows)));}
    private static Object ecds(String name,String filename,boolean failOpen,Object config){
        return Map.of("ecds_filter",Map.of("name",name,"typed_config",Map.of("config",Map.of(
            "fail_open",failOpen,"vm_config",Map.of("code",Map.of("local",Map.of("filename",filename))),
            "configuration",Map.of("value",JSON.valueToTree(config).toString())))));
    }
    private static Object lds(int port,String... filters){
        var chain=Map.of("filters",List.of(Map.of("typed_config",Map.of("http_filters",Arrays.stream(filters).map(f->Map.of("name",f)).toList()))));
        return Map.of("active_state",Map.of("listener",Map.of("address",Map.of("socket_address",Map.of("port_value",port)),
            "filter_chains",List.of(chain))));
    }
    private static Object rds(int port,Object... routes){
        return Map.of("route_config",Map.of("name","higress-rds-"+port+".*","virtual_hosts",List.of(Map.of("routes",List.of(routes)))));
    }

    @Test void onlyExactLoadedFailClosedPluginIsEvidence(){
        var rule=Map.of("_match_route_",List.of(ROUTE),"field","model","value","public");
        var cfg=Map.of("_rules_",List.of(rule));
        assertTrue(ModelDispatchReplicaWitness.loaded(dump(ecds(NAME,"/assets/"+SHA+".wasm",false,cfg)),NAME,SHA,ROUTE,GUARD));
        assertFalse(ModelDispatchReplicaWitness.loaded(dump(ecds(NAME,"/assets/"+SHA+".wasm",true,cfg)),NAME,SHA,ROUTE,GUARD));
        assertFalse(ModelDispatchReplicaWitness.loaded(dump(ecds(NAME,"/assets/"+SHA+".wasm",false,Map.of("_rules_",List.of(rule,rule)))),NAME,SHA,ROUTE,GUARD));
        assertFalse(ModelDispatchReplicaWitness.loaded(dump(ecds(NAME,"/assets/wrong.wasm",false,cfg)),NAME,SHA,ROUTE,GUARD));
    }
    @Test void checksBothListenersAndRejectsAuthAfterDispatch(){
        String mapper="test.model-mapper.internal";
        var expected=List.of("router","guard",mapper,"auth","dispatch");
        var good=new String[]{"router","guard",mapper,"auth","dispatch"};
        assertTrue(ModelDispatchReplicaWitness.ordered(dump(lds(80,good),lds(443,good)),expected));
        assertTrue(ModelDispatchReplicaWitness.ordered(dump(lds(80,good),lds(443,"router","guard","auth","dispatch")),expected));
        assertFalse(ModelDispatchReplicaWitness.ordered(dump(lds(80,good),lds(443,"router","guard","dispatch","auth")),expected));
        assertFalse(ModelDispatchReplicaWitness.ordered(dump(lds(80,good)),expected));
    }
    @Test void routeAndItsMapperConvergeIndependently(){
        String provider="llm-primary.internal.dns", alias="llm-alias.internal.dns";
        var main=Map.of("name",ROUTE,"route",Map.of("cluster","outbound|443||"+provider));
        var old=Map.of("name",ROUTE,"route",Map.of("cluster","outbound|443||"+alias));
        assertTrue(ModelDispatchReplicaWitness.matchesRoute(dump(rds(80,main),rds(443,main)),ROUTE,Map.of(provider,100)));
        assertFalse(ModelDispatchReplicaWitness.matchesRoute(dump(rds(80,main),rds(443,old)),ROUTE,Map.of(provider,100)));
        assertFalse(ModelDispatchReplicaWitness.matchesRoute(dump(rds(80),rds(443,main)),ROUTE,Map.of()));
        assertTrue(ModelDispatchReplicaWitness.matchesRoute(dump(rds(80),rds(443)),ROUTE,Map.of()));
        var model=Map.of("public","private");
        var mapping=Map.of("_match_route_",List.of(ROUTE),"_match_service_",List.of(provider),"modelMapping",model);
        var actual=dump(ecds(NAME,"/file",false,Map.of("_rules_",List.of(mapping))));
        assertTrue(ModelDispatchReplicaWitness.mapped(actual,NAME,ROUTE,Set.of(provider),Map.of(provider,model)));
        assertFalse(ModelDispatchReplicaWitness.mapped(actual,NAME,ROUTE,Set.of(provider,alias),Map.of(provider,model,alias,model)));
        var stale=Map.of("_match_route_",List.of(ROUTE),"_match_service_",List.of(alias),"modelMapping",Map.of("public","old-target"));
        var oldAlias=dump(ecds(NAME,"/file",false,Map.of("_rules_",List.of(mapping,stale))));
        assertTrue(ModelDispatchReplicaWitness.mapped(oldAlias,NAME,ROUTE,Set.of(provider),Map.of(provider,model)));
        assertFalse(ModelDispatchReplicaWitness.mapped(oldAlias,NAME,ROUTE,Set.of(provider,alias),Map.of(provider,model,alias,model)));
        var broad=Map.of("_match_route_",List.of(ROUTE),"modelMapping",model);
        var sole=dump(ecds(NAME,"/file",false,Map.of("_rules_",List.of(broad))));
        assertTrue(ModelDispatchReplicaWitness.mapped(sole,NAME,ROUTE,Set.of(provider),Map.of(provider,model)));
        assertFalse(ModelDispatchReplicaWitness.mapped(sole,NAME,ROUTE,Set.of(provider,alias),Map.of(provider,model)));
        assertFalse(ModelDispatchReplicaWitness.mapped(sole,NAME,ROUTE,Set.of(provider),Map.of()));
        assertTrue(ModelDispatchReplicaWitness.mapped(dump(),NAME,ROUTE,Set.of(provider),Map.of()));
        assertFalse(ModelDispatchReplicaWitness.mapped(JSON.missingNode(),NAME,ROUTE,Set.of(provider),Map.of()));
    }
    @Test void neverAcceptsServiceOrSharedOrigin(){
        for(String value:List.of("", "http://127.0.0.1:18101", "http://127.0.0.1:18101,http://127.0.0.1:18101",
            "http://127.0.0.1:18101,http://192.168.0.2:18102", "http://127.0.0.1:18101,http://127.0.0.1:18102/admin"))
            assertThrows(ApiException.class,()->new ModelDispatchReplicaWitness(value,"test"));
        assertDoesNotThrow(()->new ModelDispatchReplicaWitness("http://127.0.0.1:18101,http://127.0.0.1:18102","test"));
    }
}
