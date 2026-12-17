package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeModelSplitTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PATH = "/v1/chat/completions";
    private static final String SOURCE = "provider-source";
    private static final OperationScope PUBLIC = new OperationScope("POST", "model", "public-model");
    private static List<Map<String,Object>> targets(String b, int weight) {
        return List.of(Map.of("model","model-a","weight",50), Map.of("model",b,"weight",weight));
    }
    @Test void acceptsNativeDefaultAndExplicitlyDisabledRequestRetry() {
        for (var fields : List.of(Map.of(), Map.of("retryOnFailure",false),
                Map.of("retryOnFailure",Map.of("enabled",false,"maxRetries",2)),
                Map.of("retryOnFailure",Map.of("maxRetries",2))))
            assertDoesNotThrow(() -> NativeModelFailoverPublication.requireProviderWithoutRetry(fields));
    }

    @Test void rejectsEnabledOrUnrecognizedRequestRetryWithoutRewritingProvider() {
        for (var fields : List.of(Map.of("retryOnFailure",true), Map.of("retryOnFailure","false"),
                Map.of("retryOnFailure",Map.of("enabled",true)),
                Map.of("retryOnFailure",Map.of("enabled","false")), "invalid"))
            assertEquals("MODEL_DISPATCH_PROVIDER_RETRY_CONFLICT", assertThrows(ApiException.class,
                    () -> NativeModelFailoverPublication.requireProviderWithoutRetry(fields)).code);
        assertThrows(ApiException.class, () -> NativeModelFailoverPublication.requireProviderWithoutRetry(null));
    }

    private static InterfaceInput input(List<?> targets, String protocol) {
        return JSON.convertValue(Map.of("key","chat","path",PATH,"protocol",protocol,
                "upstreamId","upstream-a","upstreamPath",PATH,"nativeModelTargets",targets), InterfaceInput.class);
    }

    @Test void requiresModelScopeAndValidUniqueWeights() {
        var valid = input(targets("model-b",50),"MODEL");
        assertEquals(List.of(new NativeModelTarget("model-a",50),new NativeModelTarget("model-b",50)),
                NativeModelSplit.validate(valid,PUBLIC,SOURCE));
        assertThrows(ApiException.class,()->NativeModelSplit.validate(valid,null,SOURCE));
        assertThrows(ApiException.class,()->NativeModelSplit.validate(valid,PUBLIC,null));
        assertThrows(ApiException.class,()->NativeModelSplit.validate(input(targets("model-b",50),"HTTP"),PUBLIC,SOURCE));
        assertThrows(ApiException.class,()->NativeModelSplit.validate(input(targets("model-a",50),"MODEL"),PUBLIC,SOURCE));
        assertThrows(ApiException.class,()->NativeModelSplit.validate(input(targets("model-b",49),"MODEL"),PUBLIC,SOURCE));
        assertThrows(ApiException.class,()->NativeModelSplit.validate(input(targets("model-b",0),"MODEL"),PUBLIC,SOURCE));
    }

    @Test void projectionUsesSamePublicModelAndChecksBothWeightedDestinations() {
        var iface = JSON.convertValue(Map.of("interfaceId","interface-a","key","chat","path",PATH,"protocol","MODEL",
                "upstreamId","upstream-a","upstreamPath",PATH,"nativeAiProvider",SOURCE,"operation",PUBLIC,
                "nativeModelTargets",targets("model-b",50)),Interface.class);
        var copy = JSON.readValue(JSON.writeValueAsString(iface.withOperation(PUBLIC)),Interface.class);
        assertEquals(iface,copy);
        var alias=NativeModelSplit.provider(SOURCE,1);
        var upstreams=NativeModelSplit.upstreams(copy);
        assertEquals(List.of(Map.of("provider",SOURCE,"weight",50,"modelMapping",Map.of("public-model","model-a")),
                Map.of("provider",alias,"weight",50,"modelMapping",Map.of("public-model","model-b"))),upstreams);
        var spec=Map.<String,Object>of("upstreams",upstreams);
        String preferred="llm-"+SOURCE+".internal.dns:80", secondary="llm-"+alias+".internal.dns:80";
        assertTrue(MarketNativeAiRoute.matchesDestinations(spec,"50% "+secondary+"\n50% "+preferred));
        assertFalse(MarketNativeAiRoute.matchesDestinations(spec,"70% "+preferred+"\n30% "+secondary));
        assertFalse(MarketNativeAiRoute.matchesDestinations(spec,"50% "+preferred+"\n50% "+preferred));
        assertFalse(MarketNativeAiRoute.matchesDestinations(spec,"50% "+preferred));
        var single=Map.<String,Object>of("upstreams",List.of(Map.of("provider",SOURCE,"weight",100)));
        assertTrue(MarketNativeAiRoute.matchesDestinations(single,preferred));
    }

    @Test void generatedNativeProviderRetainsOriginalEndpointAndCredentialMode() {
        for(var mode : AuthMode.values()) {
            var token=mode==AuthMode.FIXED_UPSTREAM_CREDENTIAL?"fixture-token":null;
            var raw=new LinkedHashMap<String,Object>(Map.of("id",SOURCE,"openaiCustomUrl","https://example.test/llm/v1"));
            raw.put("apiTokens", token==null?null:List.of(token));
            if(mode==AuthMode.PASS_THROUGH)raw.put(NativeAiProviderAccess.MARKER,true);
            else raw.put(NativeAiProviderAccess.MARKET_AUTH,mode.name());
            var source=new LinkedHashMap<String,Object>(Map.of("name",SOURCE,"rawConfigs",raw));
            source.put("tokens",raw.get("apiTokens"));
            String alias=NativeModelSplit.provider(SOURCE,1);
            var projection=NativeModelSplit.alias(source,alias,2);
            var aliasRaw=GatewayInventory.map(projection.get("rawConfigs"));
            assertEquals(alias,aliasRaw.get("id"));
            assertEquals(raw.get("openaiCustomUrl"),aliasRaw.get("openaiCustomUrl"));
            assertEquals(source.get("tokens"),projection.get("tokens"));
            assertEquals(mode.name(),NativeAiProviderAccess.configuredMode(projection));
            assertEquals(SOURCE,raw.get("id"));
        }
    }
}
