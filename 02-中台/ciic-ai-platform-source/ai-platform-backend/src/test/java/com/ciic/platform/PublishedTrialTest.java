package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PublishedTrialTest {
 @Test void requiresTheTrialIdentityOnTheExactFormalRoute() {
  var doc=Map.of("spec",Map.of("matchRules",List.of(
   MarketNativeAiRoute.authRule(List.of("ai-route-market-model-other.internal"),List.of("platform-market-trial")),
   MarketNativeAiRoute.authRule(List.of("ai-route-market-model-current.internal"),List.of("platform-deny-ungranted")),
   MarketNativeAiRoute.authRule(List.of("platform-route-interface-business"),List.of("platform-market-trial")))));
  assertFalse(PublishedTrial.permits(doc,"ai-route-market-model-current.internal","platform-market-trial"));
  assertFalse(PublishedTrial.permits(doc,"platform-probe-credentials","platform-market-trial"));
  assertTrue(PublishedTrial.permits(doc,"ai-route-market-model-other.internal","platform-market-trial"));
  assertTrue(PublishedTrial.permits(doc,"platform-route-interface-business","platform-market-trial"));
 }
 @Test void refusesInternalTrialAndPreflightPaths() {
  assertDoesNotThrow(()->PublishedTrial.path("/v1/chat/completions"));
  assertDoesNotThrow(()->PublishedTrial.path("/v1/embeddings"));
  for(String path:List.of("/_platform_trial","/_platform_trial/test","/_platform_preflight/test","//external.example","/v1/chat?url=x"))
   assertThrows(ApiException.class,()->PublishedTrial.path(path));
 }
}
