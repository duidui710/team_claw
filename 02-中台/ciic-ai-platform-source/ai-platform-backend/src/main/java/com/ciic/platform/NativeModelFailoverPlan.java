package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static com.ciic.platform.CapabilityModels.Interface;
import static com.ciic.platform.GatewayInventory.map;

/** Builds stock Higress 2.2.5 configuration; never writes a gateway resource itself. */
final class NativeModelFailoverPlan {
    static final int REPLAY_BYTES = 4 * 1024 * 1024;
    static final String SESSION = "x-platform-session-id";
    // Preconditions: the stock HCM must sanitize both headers on EVERY external listener.
    // The fallback marker by itself does not establish that a redirect is internal.
    static final String SELECTED = "x-envoy-original-url";
    static final String REDIRECTED = "x-envoy-internal-route";
    static final String FALLBACK_FROM = "x-higress-fallback-from";
    static final String LB_SHA = "e668c800ed7694257c08de71cfc4cffb24e19b40ac2d374b9eb8062edcf33c05";
    static final String BRANCH_LABEL = "platform.ciic.com/native-model-branch";
    private static final String BRANCH_NAME = "platform-route-[a-z0-9-]{1,17}-[a-f0-9]{24}-(?:9-s|1-m-[1-8]|0-b-[1-8])";
    static boolean branchName(String name) { return name!=null && name.matches(BRANCH_NAME); }
    static final String CUSTOM_RESPONSE = "envoy.filters.http.custom_response";
    private static final String HIGRESS = "higress.io/";
    private static final String EXACT = HIGRESS + "exact-match-header-";
    private static final String REGEXP = HIGRESS + "regexp-match-header-";
    private static final String FILTER_NAMESPACE = "envoy.extensions.filters.http.custom_response.v3.CustomResponse";
    private static final String REDIRECT_TYPE = "envoy.extensions.http.custom_response.redirect_policy.v3.RedirectPolicy";

    record Slot(String service, int port, int weight, String model, String main, String backup) {
        String cluster() { return "outbound|" + port + "||" + service; }
        String destination() { return service + ":" + port; }
    }

    final String entry;
    final String sticky;
    final String resourceName;
    final String publicModel;
    final String path;
    final List<Slot> slots;

    private NativeModelFailoverPlan(String entry, String sticky, String resourceName, String publicModel, String path, List<Slot> slots) {
        this.entry = entry;
        this.sticky = sticky;
        this.resourceName = resourceName;
        this.publicModel = publicModel;
        this.path = path;
        this.slots = List.copyOf(slots);
    }

    static NativeModelFailoverPlan from(Interface iface, int nativePort) {
        if (nativePort < 1 || nativePort > 65535) throw new IllegalArgumentException("Expected a verified native service port");
        if (!MarketNativeAiRoute.usesNativeModel(iface) || iface.nativeModelTargets() == null
                || iface.nativeModelTargets().size() < 2 || iface.nativeModelTargets().size() > 8)
            throw new IllegalArgumentException("Expected a validated native model split interface");
        String slug = iface.operation().jsonValue().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) slug = "model";
        if (slug.length() > 17) slug = slug.substring(0,17).replaceFirst("-+$", "");
        String base = "platform-route-" + slug + "-" + shortId(iface.interfaceId());
        var slots = new ArrayList<Slot>();
        var targets = NativeModelSplit.destinations(iface);
        for (int index=0; index<targets.size(); index++) {
            var target = targets.get(index);
            // The backup outranks the corresponding main route by adding two exact predicates.
            slots.add(new Slot(target.service(), nativePort, target.weight(), target.model(), base + "-1-m-" + (index+1),
                    base + "-0-b-" + (index+1)));
        }
        return new NativeModelFailoverPlan(CapabilityNativeAdapter.stableName(iface), base + "-9-s",
                "platform-ai-native-" + shortId(iface.interfaceId()), iface.operation().jsonValue(), MarketNativeAiRoute.exactPath(iface.path()), slots);
    }

    List<String> routes() {
        var out = new ArrayList<String>();
        out.add(entry);
        out.add(sticky);
        for (var slot : slots) { out.add(slot.main()); out.add(slot.backup()); }
        return List.copyOf(out);
    }

    String destinations() {
        return String.join("\n", slots.stream().map(s -> s.weight()+"% "+s.destination()).toList());
    }

    /** All branches inherit the exact public path, method and model predicate of the canonical AI route. */
    Map<String,Map<String,String>> branchAnnotations(Map<String,String> entryAnnotations) {
        if (!publicModel.equals(entryAnnotations.get(MarketNativeAiRoute.NATIVE_MODEL_MATCH))
                || !"POST".equals(entryAnnotations.get(MarketNativeAiRoute.NATIVE_METHOD_MATCH))
                || !"true".equals(entryAnnotations.get(HIGRESS+"full-path-regex")))
            throw new IllegalArgumentException("Expected the verified exact POST/public-model AI mount");
        // Refuse configurations where the adapter could overwrite an existing routing predicate.
        for (String header : List.of(SESSION,SELECTED,REDIRECTED,FALLBACK_FROM))
            for (String prefix : List.of(EXACT,REGEXP,"higress.io/prefix-match-header-"))
                if (entryAnnotations.containsKey(prefix+header))
                    throw new IllegalArgumentException("AI mount already has an internal routing predicate");
        var base = new LinkedHashMap<>(entryAnnotations);
        base.put(HIGRESS+"enable-proxy-next-upstream", "false");
        base.put(HIGRESS+"proxy-next-upstream", "off");
        var branches = new LinkedHashMap<String,Map<String,String>>();
        var session = new LinkedHashMap<>(base);
        session.put(REGEXP+SESSION,".+");
        session.put(HIGRESS+"destination",destinations());
        session.put(HIGRESS+"comment",publicModel+" · 按会话选模型");
        branches.put(sticky,Map.copyOf(session));
        for (int index=0; index<slots.size(); index++) {
            var slot = slots.get(index);
            var main = new LinkedHashMap<>(base);
            main.put(EXACT+SELECTED,slot.cluster());
            main.put(HIGRESS+"destination",slot.destination());
            main.put(HIGRESS+"comment",publicModel+" · 转发到 "+slot.model());
            branches.put(slot.main(),Map.copyOf(main));
            var failover = new LinkedHashMap<>(main);
            var next = slots.get((index+1)%slots.size());
            failover.put(EXACT+REDIRECTED,"true");
            failover.put(EXACT+FALLBACK_FROM,slot.main());
            failover.put(HIGRESS+"destination",next.destination());
            failover.put(HIGRESS+"comment",publicModel+" · "+slot.model()+" 降级到 "+next.model());
            branches.put(slot.backup(),Map.copyOf(failover));
        }
        return Collections.unmodifiableMap(branches);
    }

    /** Use the Console-owned Ingress only as an authoritative match/host template. */
    List<Map<String,Object>> branchResources(Map<String,Object> consoleMount, String namespace, String managedBy,
                                             String capability, String ingressClass) {
        var metadata = map(consoleMount.get("metadata"));
        var labels = map(metadata.get("labels"));
        var spec = map(consoleMount.get("spec"));
        if (!"networking.k8s.io/v1".equals(consoleMount.get("apiVersion")) || !"Ingress".equals(consoleMount.get("kind"))
                || !entry.equals(metadata.get("name")) || !namespace.equals(metadata.get("namespace"))
                || !managedBy.equals(labels.get("platform.ciic.com/managed-by"))
                || !capability.equals(labels.get("platform.ciic.com/capability"))
                || !"true".equals(labels.get(HIGRESS+"internal")) || !ingressClass.equals(spec.get("ingressClassName"))
                || !exactPaths(spec))
            throw new IllegalArgumentException("The canonical AI mount does not match the interface binding");
        var annotations = new LinkedHashMap<String,String>();
        for (var item : map(metadata.get("annotations")).entrySet()) {
            if (item.getKey().startsWith(HIGRESS) && item.getValue() instanceof String value)
                annotations.put(item.getKey(),value);
        }
        var ownership = new LinkedHashMap<String,Object>();
        // Retain Higress' domain label, but never copy object identity or Console owners.
        for (var label : labels.entrySet()) if (label.getKey().startsWith(HIGRESS+"domain_"))
            ownership.put(label.getKey(),label.getValue());
        ownership.put(HIGRESS+"internal","true");
        ownership.put(BRANCH_LABEL,"true");
        ownership.put("platform.ciic.com/managed-by",managedBy);
        ownership.put("platform.ciic.com/capability",capability);
        return branchAnnotations(annotations).entrySet().stream().map(branch -> Map.<String,Object>of(
                "apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",Map.of(
                        "name",branch.getKey(),"namespace",namespace,"labels",Map.copyOf(ownership),"annotations",branch.getValue()),
                "spec",spec)).toList();
    }

    private boolean exactPaths(Map<String,Object> spec) {
        if (spec.containsKey("defaultBackend") || !(spec.get("rules") instanceof List<?> rules) || rules.isEmpty()) return false;
        for (Object raw : rules) {
            if (!(map(map(raw).get("http")).get("paths") instanceof List<?> paths) || paths.size()!=1
                    || !path.equals(map(paths.getFirst()).get("path")) || !"Prefix".equals(map(paths.getFirst()).get("pathType")))
                return false;
        }
        return true;
    }

    Map<String,Object> balancerSpec(String url) {
        var clusters = slots.stream().map(s -> Map.of("cluster",s.cluster(),"weight",s.weight())).toList();
        return Map.of("url",url,"sha256",LB_SHA,"phase","AUTHN","priority",880,"failStrategy","FAIL_CLOSE",
                "defaultConfigDisable",true,"matchRules",List.of(selectorRule(entry,"x-request-id",clusters),
                        selectorRule(sticky,SESSION,clusters)));
    }

    private static Map<String,Object> selectorRule(String route, String header, List<?> clusters) {
        return Map.of("ingress",List.of(route),"configDisable",false,"config",Map.of("lb_type","cluster",
                "lb_policy","cluster_hash","lb_config",Map.of("hash_header",header,"cluster_header",SELECTED,"clusters",clusters)));
    }

    /** Same native policy as Console's stock template, scoped only to the primary destination routes. */
    Map<String,Object> fallbackSpec(Map<String,String> gatewayLabels) {
        if (gatewayLabels.isEmpty()) throw new IllegalArgumentException("A gateway workload selector is required");
        return Map.of("workloadSelector",Map.of("labels",Map.copyOf(gatewayLabels)),
                "configPatches",slots.stream().map(s -> fallbackPatch(s.main())).toList());
    }

    static boolean permitsFallbackSpec(String resource,Map<String,Object> spec) {
        if(!spec.keySet().equals(Set.of("workloadSelector","configPatches")))return false;
        var selector=map(spec.get("workloadSelector"));var labels=map(selector.get("labels"));
        if(!selector.keySet().equals(Set.of("labels")) || !labels.keySet().equals(Set.of("app","higress"))
                || !"higress-gateway".equals(labels.get("app"))
                || !(labels.get("higress") instanceof String value) || !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,62}")
                || !(spec.get("configPatches") instanceof List<?> rows) || rows.size()<2 || rows.size()>8)return false;
        String id=resource.substring("platform-ai-native-".length());
        String prefix=null;
        for(int i=0;i<rows.size();i++) {
            var config=map(map(rows.get(i)).get("match"));
            String name=Objects.toString(map(map(map(config.get("routeConfiguration")).get("vhost")).get("route")).get("name"),"");
            String suffix="-"+id+"-1-m-"+(i+1);
            if(!name.matches("platform-route-[a-z0-9-]{1,20}"+suffix) || !fallbackPatch(name).equals(rows.get(i)))return false;
            String base=name.substring(0,name.length()-suffix.length());
            if(prefix!=null&&!prefix.equals(base))return false;
            prefix=base;
        }
        return true;
    }

    private static Map<String,Object> fallbackPatch(String main) {
        var marker = List.of(Map.of("append",false,"header", Map.of("key", FALLBACK_FROM,"value",main)));
        var redirect = Map.of("keep_original_response_code",false,"max_internal_redirects",1,
                "only_redirect_upstream_code",false,"use_original_request_body",true,"use_original_request_uri",true,
                "request_headers_to_add",marker,"response_headers_to_add",marker);
        var matcher = Map.of("on_match",Map.of("action",Map.of("name","action","typed_config",typed(REDIRECT_TYPE,redirect))),
                "predicate",Map.of("single_predicate",Map.of("input",Map.of("name","5xx_response","typed_config",Map.of(
                        "@type","type.googleapis.com/envoy.type.matcher.v3.HttpResponseStatusCodeClassMatchInput")),
                        "value_match",Map.of("exact","5xx"))));
        var filter = typed(FILTER_NAMESPACE,Map.of("with_request_body",Map.of("max_request_bytes",REPLAY_BYTES),
                "custom_response_matcher",Map.of("matcher_list",Map.of("matchers",List.of(matcher)))));
        return Map.of("applyTo","HTTP_ROUTE","match",Map.of("context","GATEWAY","routeConfiguration",
                        Map.of("vhost",Map.of("route",Map.of("name",main)))),
                "patch",Map.of("operation","MERGE","value",Map.of("typed_per_filter_config",Map.of(CUSTOM_RESPONSE,filter))));
    }

    /** The native model mapper has one rule per effective service, including the switch to a backup. */
    List<Map<String,Object>> mapperRules() {
        return slots.stream().map(slot -> Map.<String,Object>of("ingress",routes(),"service",List.of(slot.service()),
                "configDisable",false,"config",Map.of("modelMapping",Map.of(publicModel,slot.model())))).toList();
    }

    private static Map<String,Object> typed(String name, Map<String,Object> fields) {
        return Map.of("@type","type.googleapis.com/udpa.type.v1.TypedStruct","type_url","type.googleapis.com/"+name,"value",fields);
    }

    private static String shortId(String id) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest,0,12);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
