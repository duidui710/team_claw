package com.ciic.platform;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewaySourceRuntimeTest {
 @Test
 void singleHttpsDnsHostIsUsedForVirtualHosting() {
  var upstream=Map.<String,Object>of("scheme","HTTPS","discovery_type","dns","host","maas.example.test");
  assertEquals(Optional.of("maas.example.test"),GatewaySourceRuntime.httpsVirtualHost(upstream));
 }

 @Test
 void ambiguousOrNonDnsSourcesKeepTheirOwnHostHandling() {
  assertTrue(GatewaySourceRuntime.httpsVirtualHost(Map.of("scheme","HTTPS","host","192.0.2.1")).isEmpty());
  assertTrue(GatewaySourceRuntime.httpsVirtualHost(Map.of("scheme","HTTPS","host","one.example.test,two.example.test")).isEmpty());
  assertTrue(GatewaySourceRuntime.httpsVirtualHost(Map.of("scheme","HTTPS","host","local.static","discovery_type","static")).isEmpty());
  assertTrue(GatewaySourceRuntime.httpsVirtualHost(Map.of("scheme","HTTPS","host","app.example.test","native_service_name","app.example.test")).isEmpty());
  assertTrue(GatewaySourceRuntime.httpsVirtualHost(Map.of("scheme","HTTP","host","app.example.test")).isEmpty());
 }
}
