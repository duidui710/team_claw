package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class GovernanceRedisRegistryTest {
 @Test void onlyDnsHostnamesCompatibleWithGovernanceRegistryAreAccepted() {
  for (String good : new String[]{"redis.example", "redis-data.my-ns.svc.cluster.local", "Redis-1.Group.Test"}) {
   assertTrue(GovernanceRedisRegistry.validDnsHost(good), good);
  }
  for (String bad : new String[]{null, "", "10.12.0.5", "fd00::1", "redis", " redis.example", "redis.example.",
      "redis..example", "bad-.example", "redis.example:6379", "redis.1234", "a".repeat(64)+".example"}) {
   assertFalse(GovernanceRedisRegistry.validDnsHost(bad), bad);
  }
 }

 @Test void allPolicyPreflightsRejectInvalidHostBeforeAnyNativeOrArtifactCall() {
  var adapter = new CapabilityNativeAdapter(null, new NativeCaptureConfiguration(false, ""), false, "", "");
  adapter.limitRedisHost = "10.12.0.5";
  adapter.limitRedisPassword = "fixture-only";
  assertEquals("LIMIT_REDIS_UNCONFIGURED", assertThrows(ApiException.class,
      () -> new TrafficLimitNative(adapter).verifyConfiguration()).code);
  assertEquals("CACHE_REDIS_UNCONFIGURED", assertThrows(ApiException.class,
      () -> new ResponseCacheNative(adapter).verifyArtifact(null)).code);
  assertEquals("QUOTA_REDIS_UNCONFIGURED", assertThrows(ApiException.class,
      () -> new TokenQuotaNative(adapter).verifyArtifact()).code);
 }
}
