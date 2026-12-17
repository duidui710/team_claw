package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpRouteTest {
 @Test void roundTripsTheOfficialMountAndAConfiguredMultiSegmentSuffix() {
  var route=LegacyMcpRoute.forPublication("research-tools","/team/service/events/sse","/events/sse");
  assertEquals("/mcp-servers/research-tools",route.publicPrefix());
  assertEquals("/mcp-servers/research-tools/events/sse",route.publicSsePath());
  assertEquals("/team/service",route.upstreamPrefix());
  var labels=route.annotations(List.of("one.internal","two.internal"));
  assertEquals("true",labels.get("higress.io/mcp-server"));
  assertEquals("false",labels.get("higress.io/ignore-path-case"));
  assertEquals("prefix",labels.get("higress.io/mcp-server-match-rule-type"));
  assertEquals(route.publicPrefix(),labels.get("higress.io/mcp-server-match-rule-value"));
  assertEquals("one.internal,two.internal",labels.get("higress.io/mcp-server-match-rule-domains"));
  assertEquals("sse",labels.get("higress.io/mcp-server-upstream-type"));
  assertEquals("sse",labels.get("higress.io/mcp-server-upstream-transport-type"));
  assertEquals("true",labels.get("higress.io/mcp-server-enable-path-rewrite"));
  assertEquals("true",labels.get("higress.io/enable-rewrite"));
  assertEquals(route.upstreamPrefix(),labels.get("higress.io/rewrite-path"));
  assertEquals(route,LegacyMcpRoute.read(route.publicPrefix(),labels.get("higress.io/mcp-server-path-rewrite-prefix"),
   "/team/service/events/sse").orElseThrow());
 }
 @Test void upstreamMountedAtRootHasARealSlashRewrite() {
  var route=LegacyMcpRoute.forPublication("tools","/sse","/sse");
  assertEquals("/",route.upstreamPrefix());
  assertEquals("/mcp-servers/tools/sse",route.publicSsePath());
  assertEquals("*",route.annotations(List.of()).get("higress.io/mcp-server-match-rule-domains"));
 }
 @Test void rejectsInvalidServerNamesSuffixesAndNonCanonicalUpstreamPaths() {
  for(String name:List.of("", "A", "a/b", "bad-", "bad.name"))
   assertThrows(ApiException.class,()->LegacyMcpRoute.forPublication(name,"/up/sse","/sse"));
  for(String suffix:List.of("", "sse", "/", "/stream", "/../sse"))
   assertThrows(ApiException.class,()->LegacyMcpRoute.forPublication("tools","/up/sse",suffix));
  for(String endpoint:List.of("/up/sse?abc", "/up/%20/sse", "/up//sse", "/up/../sse", "/upsse"))
   assertThrows(ApiException.class,()->LegacyMcpRoute.forPublication("tools",endpoint,"/sse"));
  assertTrue(LegacyMcpRoute.read("/mcp-servers/tools","/up","/up-other/sse").isEmpty());
 }
}
