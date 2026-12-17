package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConsoleNativeConsumerAvailabilityTest {
 @Test void originalConsumerDirectoryDoesNotInventPlatformCredentials(){
  var document=Map.<String,Object>of("data",List.of(Map.of("name","existing-native")));
  var names=ConsoleConsumers.nativeNames(document);assertEquals(Set.of("existing-native"),names);assertFalse(names.contains("platform-app"));
  assertThrows(ApiException.class,()->ConsoleConsumers.nativeNames(Map.of("data","unexpected")));
 }
 @Test void onlyNewRouteConsumersRequireNativeAvailability(){
  var current=Map.<String,Object>of("authConfig",Map.of("allowedConsumers",List.of("existing-native")));
  var same=Map.<String,Object>of("authConfig",Map.of("allowedConsumers",List.of("existing-native")));
  var changed=Map.<String,Object>of("authConfig",Map.of("allowedConsumers",List.of("existing-native","platform-app")));
  assertTrue(ConsoleNativeConsumerGuard.added(current,same,"authConfig").isEmpty());
  assertEquals(Set.of("platform-app"),ConsoleNativeConsumerGuard.added(current,changed,"authConfig"));
 }
 @Test void mcpUsesItsOwnAuthorizationFieldWithoutRecheckingUnchangedConsumers(){
  var before=Map.<String,Object>of("consumerAuthInfo",Map.of("allowedConsumers",List.of("existing")));
  var desired=Map.<String,Object>of("consumerAuthInfo",Map.of("allowedConsumers",List.of("existing","new")));
  assertEquals(Set.of("new"),ConsoleNativeConsumerGuard.added(before,desired,"consumerAuthInfo"));
 }
}
