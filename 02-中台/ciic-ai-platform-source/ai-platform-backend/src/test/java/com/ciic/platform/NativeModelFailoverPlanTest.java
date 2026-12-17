package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static com.ciic.platform.CapabilityModels.Interface;
import static com.ciic.platform.GatewayInventory.map;
import static org.junit.jupiter.api.Assertions.*;

class NativeModelFailoverPlanTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PATH = "/v1/chat/completions";
    private static final String MODEL = "public-model";
    private static final String EXACT = "higress.io/exact-match-header-";
    private static final Map<String,String> ANNOTATIONS = Map.of(
            "higress.io/full-path-regex","true", MarketNativeAiRoute.NATIVE_METHOD_MATCH,"POST",
            MarketNativeAiRoute.NATIVE_MODEL_MATCH,MODEL,"higress.io/proxy-next-upstream","error");

    @Test void acceptsOnlyThePinnedOfficialPluginLocation() {
        String url="http://higress-plugin-server.gateway.svc/plugins/ai-load-balancer/2.0.3/plugin.wasm";
        assertDoesNotThrow(()->NativeModelFailoverPublication.requireOfficialBalancer(url,"gateway"));
        for (String bad:List.of(url.replace("gateway.svc","other.svc"),url.replace("2.0.3","2.0.4"),
                url.replace("/plugins/","/x/../plugins/"),url+"?version=2",url.replace("http://","http://name@"),"file:/plugin.wasm"))
            assertThrows(ApiException.class,()->NativeModelFailoverPublication.requireOfficialBalancer(bad,"gateway"));
    }

    @Test void deepseekBranchesAreValidAndDoNotBlockAnotherPublicModelOnTheSamePath() {
        var plan=NativeModelFailoverPlan.from(iface("interface-a",2,"deepseek-v4-flash"),443);
        var mount=new LinkedHashMap<>(sampleMount(plan,PATH));
        var metadata=new LinkedHashMap<>(map(mount.get("metadata")));
        var annotations=new LinkedHashMap<>(ANNOTATIONS);
        annotations.put(MarketNativeAiRoute.NATIVE_MODEL_MATCH,plan.publicModel);
        annotations.put("higress.io/ignore-path-case","false");
        metadata.put("annotations",annotations); mount.put("metadata",metadata);
        var branches=plan.branchResources(mount,"gateway","market","cap-a","native-class");
        for(var branch:branches) {
            var name=map(branch.get("metadata")).get("name").toString();
            assertTrue(name.length()<=63);
            assertTrue(name.contains("deepseek-v4-flash"));
            assertTrue(NativeModelFailoverPlan.branchName(name));
        }
        var another=new GatewayInventory.RouteCheck(PATH,new OperationScope("POST","model","another-model"));
        var duplicate=new GatewayInventory.RouteCheck(PATH,new OperationScope("POST","model",plan.publicModel));
        assertDoesNotThrow(()->GatewayInventory.checkOperations(branches,"cap-b","market","native-class",List.of(another)));
        assertThrows(ApiException.class,()->GatewayInventory.checkOperations(branches,"cap-b","market","native-class",List.of(duplicate)));
    }

    @Test void keepsOnePublicOperationAndUsesTwoInternalDestinationsOnTheSamePort() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",2),443);
        var branches = plan.branchAnnotations(ANNOTATIONS);
        assertEquals(6,plan.routes().size());
        assertEquals(5,branches.size());
        assertEquals(Set.copyOf(plan.routes().subList(1,6)),branches.keySet());
        assertEquals(".+",branches.get(plan.sticky).get("higress.io/regexp-match-header-x-platform-session-id"));
        for (var branch : branches.values()) {
            assertEquals(MODEL,branch.get(MarketNativeAiRoute.NATIVE_MODEL_MATCH));
            assertEquals("POST",branch.get(MarketNativeAiRoute.NATIVE_METHOD_MATCH));
            assertEquals("off",branch.get("higress.io/proxy-next-upstream"));
            assertEquals("true",branch.get("higress.io/full-path-regex"));
        }
        for (int i=0;i<2;i++) {
            var slot = plan.slots.get(i);
            var other = plan.slots.get(1-i);
            var main = branches.get(slot.main());
            var backup = branches.get(slot.backup());
            assertEquals(slot.cluster(),main.get(EXACT+NativeModelFailoverPlan.SELECTED));
            assertEquals(slot.destination(),main.get("higress.io/destination"));
            assertEquals(slot.cluster(),backup.get(EXACT+NativeModelFailoverPlan.SELECTED));
            assertEquals(slot.main(),backup.get(EXACT+NativeModelFailoverPlan.FALLBACK_FROM));
            assertEquals("true",backup.get(EXACT+NativeModelFailoverPlan.REDIRECTED));
            assertEquals(other.destination(),backup.get("higress.io/destination"));
            var mapper = plan.mapperRules().get(i);
            assertEquals(plan.routes(),mapper.get("ingress"));
            assertEquals(List.of(slot.service()),mapper.get("service"));
            assertEquals(Map.of("modelMapping",Map.of(MODEL,slot.model())),mapper.get("config"));
        }
        assertEquals("error",ANNOTATIONS.get("higress.io/proxy-next-upstream"));
    }

    @Test void mixesNoConsoleIdentityIntoIndependentlyOwnedBranches() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",2),443);
        var mount = sampleMount(plan,PATH);
        var branches = plan.branchResources(mount,"gateway","market","cap-a","native-class");
        for (var branch : branches) {
            assertEquals(mount.get("spec"),branch.get("spec"));
            var metadata = map(branch.get("metadata"));
            assertNull(metadata.get("uid"));
            assertNull(metadata.get("ownerReferences"));
            assertEquals("true",map(metadata.get("labels")).get("higress.io/internal"));
            assertEquals("true",map(metadata.get("labels")).get("higress.io/domain_default"));
        }
        assertThrows(IllegalArgumentException.class,()->plan.branchResources(mount,"gateway","market","cap-b","native-class"));
        assertThrows(IllegalArgumentException.class,()->plan.branchResources(sampleMount(plan,"/other"),"gateway","market","cap-a","native-class"));
    }

    static Map<String,Object> sampleMount(NativeModelFailoverPlan plan, String path) {
        var backend=Map.of("service",Map.of("name","higress-console","port",Map.of("number",80)));
        return Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",Map.of(
                "namespace","gateway","name",plan.entry,"uid","console-uid","ownerReferences",List.of(),
                "annotations",ANNOTATIONS,"labels",Map.of("higress.io/internal","true","higress.io/domain_default","true",
                        "platform.ciic.com/managed-by","market","platform.ciic.com/capability","cap-a")),
                "spec",Map.of("ingressClassName","native-class","rules",List.of(Map.of("http",Map.of("paths",
                        List.of(Map.of("path",path,"pathType","Prefix","backend",backend)))))));
    }

    @Test void nativePoliciesOnlyBalanceOnEntryAndNeverRetryOnABackup() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",2),443);
        var lbRules = (List<?>)plan.balancerSpec("http://plugins.internal/ai-load-balancer/2.0.3/plugin.wasm").get("matchRules");
        assertEquals(List.of(plan.entry),map(lbRules.getFirst()).get("ingress"));
        assertEquals(List.of(plan.sticky),map(lbRules.getLast()).get("ingress"));
        assertEquals("x-request-id",hashHeader(lbRules.getFirst()));
        assertEquals(NativeModelFailoverPlan.SESSION,hashHeader(lbRules.getLast()));
        var patches = (List<?>)plan.fallbackSpec(Map.of("app","higress-gateway")).get("configPatches");
        assertEquals(2,patches.size());
        for (int i=0;i<patches.size();i++) {
            var patch = map(patches.get(i));
            assertEquals(plan.slots.get(i).main(),at(patch,"match","routeConfiguration","vhost","route").get("name"));
            var config = at(patch,"patch","value","typed_per_filter_config",NativeModelFailoverPlan.CUSTOM_RESPONSE,"value");
            assertEquals(4194304,map(config.get("with_request_body")).get("max_request_bytes"));
            var matchers = (List<?>)at(config,"custom_response_matcher","matcher_list").get("matchers");
            var matcher = map(matchers.getFirst());
            assertEquals("5xx",at(matcher,"predicate","single_predicate","value_match").get("exact"));
            var redirect = at(matcher,"on_match","action","typed_config","value");
            assertEquals(1,redirect.get("max_internal_redirects"));
            assertEquals(true,redirect.get("use_original_request_body"));
            assertEquals(true,redirect.get("use_original_request_uri"));
        }
    }

    @Test void maximumSizeCanBeGroupedWithoutCrossingRecorderLimitAndAllNamesAreStable() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",8),443);
        var groups=OperationCaptureNative.routeGroups(plan.routes());
        assertEquals(List.of(8,8,2),groups.stream().map(List::size).toList());
        assertEquals(plan.routes(),groups.stream().flatMap(List::stream).toList());
        assertEquals(plan.routes().size(),new HashSet<>(plan.routes()).size());
        assertEquals(plan.routes(),NativeModelFailoverPlan.from(iface("interface-a",8),80).routes());
        assertTrue(Collections.disjoint(plan.routes(),NativeModelFailoverPlan.from(iface("interface-b",8),443).routes()));
        for (var name : plan.routes().subList(1,plan.routes().size())) {
            assertTrue(name.matches("platform-route-public-model-[a-f0-9]{24}-[a-z0-9-]+"));
            assertTrue(name.length()<=63);
        }
    }

    @Test void rejectsAnExistingInternalMatcherAndAChangedPublicModel() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",2),443);
        var conflict = new HashMap<>(ANNOTATIONS);
        conflict.put(EXACT+NativeModelFailoverPlan.REDIRECTED,"true");
        assertThrows(IllegalArgumentException.class,()->plan.branchAnnotations(conflict));
        conflict.remove(EXACT+NativeModelFailoverPlan.REDIRECTED);
        conflict.put(MarketNativeAiRoute.NATIVE_MODEL_MATCH,"different-public-model");
        assertThrows(IllegalArgumentException.class,()->plan.branchAnnotations(conflict));
    }

    @Test void sharedAuthScopeCannotDropAnAliasOrIncludeADifferentCapability() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",2),443);
        var grant = MarketNativeAiRoute.authRule(plan.routes(),List.of("market-trial","app-alice"));
        var replacement = MarketNativeAiRoute.authRule(plan.routes(),List.of("market-trial"));
        var unrelated = MarketNativeAiRoute.authRule(List.of("unrelated-route"),List.of("app-bob"));
        assertEquals(List.of(grant),NativeSharedRouteRules.select(rules(grant,unrelated),Set.copyOf(plan.routes())));
        assertThrows(ApiException.class,()->NativeSharedRouteRules.select(rules(grant,unrelated),Set.of(plan.entry)));
        assertEquals(List.of(replacement),NativeSharedRouteRules.select(rules(replacement,unrelated),Set.copyOf(plan.routes())));
        assertEquals(Set.copyOf(plan.routes()),new HashSet<>((List<?>)replacement.get("ingress")));
    }

    @Test void advancingRecorderRevisionUpdatesEveryBranchAndRejectsMixedRevisionBeforeMutating() {
        var plan = NativeModelFailoverPlan.from(iface("interface-a",2),443);
        var change = Map.<String,Object>of("capability_id","cap-a","previous_revision_id","r1","revision_id","r2");
        var shard = new LinkedHashMap<String,Object>();
        for (String name : plan.routes()) shard.put(name,new HashMap<>(Map.of("interface_id","interface-a",
                "capability_id","cap-a","revision_id","r1")));
        var record = rules(Map.of("ingress",plan.routes(),"config",Map.of("native_routes",shard)));
        String standby = plan.slots.getFirst().backup();
        map(shard.get(standby)).put("revision_id","other");
        assertThrows(ApiException.class,()->OperationCaptureNative.advanceBindings(record,plan.routes(),"interface-a",change));
        assertEquals("r1",map(shard.get(plan.entry)).get("revision_id"));
        map(shard.get(standby)).put("revision_id","r1");
        OperationCaptureNative.advanceBindings(record,plan.routes(),"interface-a",change);
        assertTrue(shard.values().stream().allMatch(v -> "r2".equals(map(v).get("revision_id"))));
    }

    private static Map<String,Object> rules(Object... rules) { return Map.of("spec",Map.of("matchRules",List.of(rules))); }

    private static Object hashHeader(Object rule) { return at(map(rule),"config","lb_config").get("hash_header"); }

    private static Map<String,Object> at(Map<String,Object> object, String... path) {
        for (String part:path) object = map(object.get(part));
        return object;
    }

    private static Interface iface(String id,int n) { return iface(id,n,MODEL); }

    private static Interface iface(String id,int n,String model) {
        var targets = new ArrayList<Map<String,Object>>();
        for (int i=0;i<n;i++) targets.add(Map.of("model","upstream-"+(i+1),"weight",100/n+(i==0?100%n:0)));
        return JSON.convertValue(Map.of("interfaceId",id,"key","chat","path",PATH,"protocol","MODEL",
                "upstreamId","upstream-a","upstreamPath",PATH,"nativeAiProvider","provider-a",
                "operation",new OperationScope("POST","model",model),"nativeModelTargets",targets),Interface.class);
    }
}
