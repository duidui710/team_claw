package com.ciic.platform;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ciic.platform.LegacyMcpObserverTransport.*;

/** Read-only delivery check, scoped to the frozen market projection and the deployment's pinned pair. */
@Component
final class RestMcpStableObserver {
    static final String PATH = "/v1/rest-mcp-stable-stage";
    private static final String FORMATTER = "platform-mcpstage-format-";
    private final String cluster, namespace;
    private final LegacyMcpObserverTransport transport;
    private final Clock clock;

    @Autowired
    RestMcpStableObserver(NativeGatewayConnection connection,
       @Value("${platform.capability-native.rest-mcp-stable-observer-origin:}") String origin,
       @Value("${platform.capability-native.rest-mcp-stable-observer-ca-file:}") String ca,
       @Value("${platform.capability-native.rest-mcp-stable-observer-token-file:}") String token) {
        this(connection.clusterId, connection.namespace, new LegacyMcpObserverTransport(
            connection.mode==NativeGatewayConnection.Mode.KUBERNETES,connection.base,connection.gateway,origin,ca,token,PATH),Clock.systemUTC());
    }

    RestMcpStableObserver(String cluster,String namespace,LegacyMcpObserverTransport transport,Clock clock) {
        this.cluster=cluster;this.namespace=namespace;this.transport=transport;this.clock=clock;
    }

    boolean enabled() { return transport.enabled(); }

    List<String> verifyPublication(String jobId,String path,String formatter,RestMcpStableEntry.Projection projection,
                                  boolean enabled,Set<String> gatewayPins,Runnable lease) {
        return observe(publication(challenge(cluster,namespace,jobId,path,formatter,projection,enabled,
            nonce(),clock.instant().getEpochSecond()),gatewayPins),lease);
    }

    static Map<String,Object> publication(Map<String,Object> challenge,Set<String> gatewayPins) {
        if(gatewayPins==null || gatewayPins.isEmpty() || gatewayPins.size()>16
            || gatewayPins.stream().anyMatch(pin->pin==null || !HEX.matcher(pin).matches()))throw pending();
        var out=new LinkedHashMap<>(challenge);
        out.put("mode","publication");
        out.put("gatewayPins",gatewayPins.stream().sorted().toList());
        return Map.copyOf(out);
    }

    List<String> verifyRestored(String jobId,String path,String entry,String formatter,
        Map<String,Object> format,Map<String,Object> router,Map<String,Object> authorizer,Runnable lease) {
        return observe(challenge(cluster,namespace,jobId,path,entry,formatter,format,router,authorizer,true,
            nonce(),clock.instant().getEpochSecond()),lease);
    }

    List<String> verifyWithdrawal(String jobId,String path,String entry,Runnable lease) {
        var challenge=new LinkedHashMap<>(routeChallenge(cluster,namespace,jobId,path,entry,nonce(),clock.instant().getEpochSecond()));
        challenge.put("mode","withdrawal");
        return observe(Map.copyOf(challenge),lease);
    }

    List<String> verifyCandidateRetirement(String entry,String formatter,String hidden,Runnable lease) {
        return observe(retirementChallenge(cluster,namespace,entry,formatter,hidden,nonce(),clock.instant().getEpochSecond()),lease);
    }

    static Map<String,Object> retirementChallenge(String cluster,String namespace,String entry,String formatter,String hidden,
                                                   String nonce,long issuedAt) {
        if(entry==null || !entry.matches("platform-route-[a-z0-9]{1,48}") || formatter==null
            || !RestMcpAggregateStage.formatterName(formatter) || hidden==null || !hidden.matches("platform-probe-[a-z0-9-]{1,48}")
            || nonce==null || !HEX.matcher(nonce).matches() || issuedAt<=0 || issuedAt>=(1L<<53))throw RestMcpStableEntry.invalid();
        return Map.of("version",1,"cluster",cluster,"namespace",namespace,"nonce",nonce,"issuedAt",issuedAt,
            "mode","candidate-retirement","entry",entry,"batch",formatter.substring(FORMATTER.length()),"hidden",hidden);
    }

    private List<String> observe(Map<String,Object> challenge,Runnable lease) {
        lease.run();
        if(!enabled())throw pending();
        var response=transport.post(challenge,RestMcpStableObserver::pending,Duration.ofSeconds(22));
        lease.run();
        if(!jsonOk(response))throw pending();
        try{return RestMcpFormalObserver.validateReceipt(challenge,response.body());}
        catch(ApiException mismatch){throw pending();}
    }

    static Map<String,Object> challenge(String cluster,String namespace,String jobId,String path,String formatter,
                                        RestMcpStableEntry.Projection projection,boolean enabled,String nonce,long issuedAt) {
        if(projection==null)throw RestMcpStableEntry.invalid();
        return challenge(cluster,namespace,jobId,path,projection.entry(),formatter,projection.formatter(),
            enabled?projection.enabledRouter():projection.disabledRouter(),projection.extAuth(),enabled,nonce,issuedAt);
    }

    private static Map<String,Object> challenge(String cluster,String namespace,String jobId,String path,String entry,String formatter,
        Map<String,Object> formatSpec,Map<String,Object> routerSpec,Map<String,Object> authorizerSpec,boolean enabled,String nonce,long issuedAt) {
        if(formatter==null||!RestMcpAggregateStage.formatterName(formatter))throw RestMcpStableEntry.invalid();
        var request=new LinkedHashMap<>(routeChallenge(cluster,namespace,jobId,path,entry,nonce,issuedAt));
        var format=projectPayload(formatSpec);
        var authorizer=projectPayload(authorizerSpec);
        var router=projectPayload(routerSpec);
        var rules=(List<?>)format.get("_rules_");
        var members=new ArrayList<String>();
        if(rules.size()<3||rules.size()>McpRestNative.MAX_TOOLS+1)throw RestMcpStableEntry.invalid();
        for(var raw:rules.subList(0,rules.size()-1)) {
            var route=(List<?>)GatewayInventory.map(raw).get("_match_route_");
            if(!(route.getFirst() instanceof String name)||!name.matches("platform-mcpmember-[0-9a-f]{24}")
                ||path.equals("/"+name)||members.contains(name))throw RestMcpStableEntry.invalid();
            members.add(name);
        }
        if(!List.of(entry).equals(GatewayInventory.map(rules.getLast()).get("_match_route_")))throw RestMcpStableEntry.invalid();
        request.put("batch",formatter.substring(FORMATTER.length()));
        request.put("members",List.copyOf(members));
        request.put("enabled",enabled);
        request.put("payloads",Map.of("formatter",RestMcpFormalObserver.stablePayloadDigest(format),
            "authorizer",RestMcpFormalObserver.stablePayloadDigest(authorizer),"router",RestMcpFormalObserver.stablePayloadDigest(router)));
        return Map.copyOf(request);
    }

    private static Map<String,Object> routeChallenge(String cluster,String namespace,String jobId,String path,String entry,String nonce,long issuedAt) {
        if(!RestMcpDeploymentStore.jobId(jobId)||entry==null||!entry.matches("platform-route-[a-z0-9]{1,48}")
            ||path==null||!path.matches("/[A-Za-z0-9._~/-]{1,511}")||path.contains("//")
            ||java.util.Arrays.stream(path.split("/")).anyMatch(Set.of(".","..")::contains)
            ||nonce==null||!HEX.matcher(nonce).matches()||issuedAt<=0||issuedAt>=(1L<<53))throw RestMcpStableEntry.invalid();
        return Map.of("version",1,"cluster",cluster,"namespace",namespace,"nonce",nonce,"issuedAt",issuedAt,
            "entry",entry,"path",path,"marker",RestMcpStableEntry.marker(jobId,entry));
    }

    // Stock Higress translates the WasmPlugin spec into an ECDS payload with _rules_ and _match_route_.
    static Map<String,Object> projectPayload(Map<String,Object> spec) {
        var payload=new LinkedHashMap<String,Object>();
        if(spec.get("defaultConfig")!=null)payload.putAll(GatewayInventory.map(spec.get("defaultConfig")));
        if(payload.containsKey("_rules_")||!(spec.get("matchRules") instanceof List<?> rules)||rules.isEmpty())throw RestMcpStableEntry.invalid();
        var output=new ArrayList<Map<String,Object>>();
        for(var obj:rules) {
            var match=GatewayInventory.map(obj);
            if(!match.keySet().equals(Set.of("ingress","configDisable","config"))||!Boolean.FALSE.equals(match.get("configDisable"))
                ||!(match.get("ingress") instanceof List<?> ingress)||ingress.size()!=1
                ||!(ingress.getFirst() instanceof String)||!(match.get("config") instanceof Map<?,?>))throw RestMcpStableEntry.invalid();
            var config=new LinkedHashMap<>(GatewayInventory.map(match.get("config")));
            if(config.containsKey("_match_route_"))throw RestMcpStableEntry.invalid();
            config.put("_match_route_",List.copyOf(ingress));
            output.add(Map.copyOf(config));
        }
        payload.put("_rules_",List.copyOf(output));
        return Map.copyOf(payload);
    }

    private static ApiException pending() {
        return new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","尚未确认两台网关加载了本次 MCP 设置，未开放新入口。");
    }
}
