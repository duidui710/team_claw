package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConsoleExternalBusinessAuthTest {
 final KeyVault vault=new KeyVault("a".repeat(64),"b".repeat(64));
 final String app="platform-"+"1".repeat(32);
 Map<String,Object> route(String name){return Map.of("metadata",Map.of("name",name,"uid","uid-"+name));}
 Map<String,Object> rule(String name,List<String> allowed){return Map.of("ingress",List.of(name),"configDisable",false,"config",Map.of("allow",allowed));}
 Map<String,Object> plugin(List<Object> rules){return Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false),"matchRules",rules));}
 Map<String,Object> project(String kind,Map<String,Object> raw,List<Map<String,Object>> routes,List<Map<String,Object>> plugins){return ConsoleExternalBusinessAuth.project(kind,raw,routes,plugins,vault);}

 @Test void modelReadUsesActualAuthorizationAndVersionChangesWithTheRule(){
  String name="ai-route-sample.internal";var raw=Map.<String,Object>of("name","sample","version","7","authConfig",Map.of("enabled",true,"allowedConsumers",List.of("old")));
  var routes=List.of(route(name));var first=project("ai-routes",raw,routes,List.of(plugin(List.of(rule(name,List.of("old"))))));
  var changed=project("ai-routes",raw,routes,List.of(plugin(List.of(rule(name,List.of("old",app))))));
  assertEquals(List.of("old",app),GatewayInventory.map(changed.get("authConfig")).get("allowedConsumers"));
  assertEquals(List.of("old"),GatewayInventory.map(raw.get("authConfig")).get("allowedConsumers"));
  assertNotEquals(first.get("version"),changed.get("version"));
 }
 @Test void mcpListWithoutNativeAuthIncludesLiveAuthorization(){
  String name="mcp-server-sample.internal";var raw=Map.<String,Object>of("name","sample","type","DIRECT_ROUTE","version","2");
  var out=project("mcp-servers",raw,List.of(route(name)),List.of(plugin(List.of(rule(name,List.of(app))))));var auth=GatewayInventory.map(out.get("consumerAuthInfo"));
  assertEquals(true,auth.get("enable"));assertEquals(List.of(app),auth.get("allowedConsumers"));
 }
 @Test void modelWithDifferentFallbackAuthorizationCannotBePresentedAsOneRule(){
  String primary="ai-route-sample.internal",fallback="ai-route-sample.fallback.internal";var raw=Map.<String,Object>of("name","sample","version","1");
  var failure=assertThrows(ApiException.class,()->project("ai-routes",raw,List.of(route(primary),route(fallback)),List.of(plugin(List.of(rule(primary,List.of(app)),rule(fallback,List.of("old")))))));
  assertEquals("NATIVE_AUTH_PARTIAL",failure.code);
 }
 @Test void ambiguousOrMissingActualRulesFailInsteadOfDisplayingStaleAuthorization(){
  String primary="ai-route-sample.internal";var raw=Map.<String,Object>of("name","sample","version","1");
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->project("ai-routes",raw,List.of(route(primary)),List.of(plugin(List.of(Map.of("domain",List.of("example.test"))))))).code);
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->project("ai-routes",raw,List.of(),List.of(plugin(List.of())))).code);
 }
 @Test void ambiguousListRowsRemainVisibleWithoutClaimingStaleAccess(){
  String primary="ai-route-sample.internal";var raw=Map.<String,Object>of("name","sample","version","1","authConfig",Map.of("enabled",false));
  var routes=List.of(route(primary));var plugins=List.of(plugin(List.of(Map.of("domain",List.of("example.test")))));
  var row=ConsoleExternalBusinessAuth.projectList("ai-routes",raw,routes,plugins,vault);
  assertEquals("sample",row.get("name"));assertEquals("UNKNOWN",row.get("platformAuthState"));assertFalse(row.containsKey("authConfig"));
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->project("ai-routes",raw,routes,plugins)).code);
  var mcp=Map.<String,Object>of("name","sample","type","DIRECT_ROUTE","consumerAuthInfo",Map.of("enable",false));
  var mcpRow=ConsoleExternalBusinessAuth.projectList("mcp-servers",mcp,List.of(route("mcp-server-sample.internal")),plugins,vault);
  assertEquals("UNKNOWN",mcpRow.get("platformAuthState"));assertFalse(mcpRow.containsKey("consumerAuthInfo"));
  var normal=ConsoleExternalBusinessAuth.projectList("ai-routes",raw,routes,List.of(plugin(List.of(rule(primary,List.of(app))))),vault);
  assertEquals(List.of(app),GatewayInventory.map(normal.get("authConfig")).get("allowedConsumers"));assertFalse(normal.containsKey("platformAuthState"));
 }
 @Test void modelAuthorizationDoesNotGuessWhenOtherScopesCanBeReordered(){
  String primary="ai-route-sample.internal";var raw=Map.<String,Object>of("name","sample","version","1");
  var route=rule(primary,List.of("old",app));var domain=Map.<String,Object>of("domain",List.of("example.test"),"config",Map.of("allow",List.of("other")));
  var allowed=project("ai-routes",raw,List.of(route(primary)),List.of(plugin(List.of(route,domain))));assertEquals(List.of("old",app),GatewayInventory.map(allowed.get("authConfig")).get("allowedConsumers"));
  assertEquals("NATIVE_AUTH_UNAVAILABLE",assertThrows(ApiException.class,()->project("ai-routes",raw,List.of(route(primary)),List.of(plugin(List.of(domain,route))))).code);
 }
 @Test void otherMcpKindsKeepTheirOriginalRepresentation(){
  var raw=Map.<String,Object>of("name","sample","type","REST_TO_MCP","version","3");assertEquals(raw,project("mcp-servers",raw,List.of(),List.of()));
 }
 @Test void staleFormCannotOverwriteNewAuthorizationAndFreshFormRestoresNativeVersion(){
  String name="ai-route-sample.internal";var raw=Map.<String,Object>of("name","sample","version","7","authConfig",Map.of("enabled",true,"allowedConsumers",List.of("old")));var routes=List.of(route(name));
  var old=project("ai-routes",raw,routes,List.of(plugin(List.of(rule(name,List.of("old"))))));
  var current=project("ai-routes",raw,routes,List.of(plugin(List.of(rule(name,List.of("old",app))))));
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->ConsoleExternalBusinessAuth.nativeWrite(old,raw,current)).code);
  var accepted=ConsoleExternalBusinessAuth.nativeWrite(current,raw,current);assertEquals("7",accepted.get("version"));assertEquals(List.of("old",app),GatewayInventory.map(accepted.get("authConfig")).get("allowedConsumers"));
 }
}
