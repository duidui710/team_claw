package com.ciic.platform;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class MarketCapabilitiesTest {
 @Test void disabledAdapterDoesNotTryToReadExternalCatalog(){
  var connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(
      NativeGatewayConnection.Mode.DISABLED,"","","","","","","","","","","",""));
  var nativeApi=org.mockito.Mockito.mock(NativeConsoleClient.class);
  var market=new MarketCapabilities(null,null,new GatewayInventory(connection,null),nativeApi);
  assertEquals(List.of(),market.live());
  org.mockito.Mockito.verifyNoInteractions(nativeApi);
 }
 @Test void enabledButUnavailableAdapterDoesNotLookEmpty(){
  var connection=new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322"));
  var inventory=new GatewayInventory(connection,null){
   @Override List<Map<String,Object>> list(String path) throws java.io.IOException{throw new java.io.IOException("fixture read failed");}
  };
  var market=new MarketCapabilities(null,null,inventory,null);
  assertEquals("CATALOG_UNAVAILABLE",assertThrows(ApiException.class,market::live).code);
 }
 @Test void httpFamilyIncludesExistingOcrAndWorkflowLabels(){
  for(String type:List.of("HTTP","OCR","WORKFLOW"))assertTrue(MarketCapabilities.matches(Map.of("type",type),Map.of("type","HTTP_FAMILY")));
  assertFalse(MarketCapabilities.matches(Map.of("type","OCR"),Map.of("type","HTTP")));
  assertFalse(MarketCapabilities.matches(Map.of("type","MODEL"),Map.of("type","HTTP_FAMILY")));
 }
 @Test void externalModelProjectsActualEntryAndNeverReturnsCredentials(){var list=new ArrayList<Map<String,Object>>();var input=Map.<String,Object>of("name","chat","pathPredicate",Map.of("matchValue","/v1/chat/completions","matchType","PRE"),"modelPredicates",List.of(Map.of("matchType","EQUAL","matchValue","model-one")),"tokens",List.of("fixture-secret"));var physical=Map.<String,Map<String,Object>>of("ai-route-chat.internal",Map.of("metadata",Map.of("uid","u1","creationTimestamp","2026-10-01T00:00:00Z")));MarketCapabilities.addLive(list,"MODEL",input,physical);assertEquals(1,list.size());var row=list.getFirst();assertEquals("/v1/chat/completions",GatewayInventory.map(((List<?>)row.get("paths")).getFirst()).get("path"));assertEquals("ai-routes",row.get("kind"));assertEquals("u1",row.get("uid"));assertFalse(CapabilityModels.encode(row).contains("fixture-secret"));}
 @Test void alreadyPlatformManagedRoutesAreNeverDuplicated(){var rows=new ArrayList<Map<String,Object>>();var managed=Map.<String,Object>of("name","platform-route-ai-a","platformManaged",true);MarketCapabilities.addLive(rows,"MODEL",managed,Map.of());var physical=Map.<String,Map<String,Object>>of("ai-route-owned.internal",Map.of("metadata",Map.of("labels",Map.of("platform.ciic.com/capability","cap-test"))));MarketCapabilities.addLive(rows,"MODEL",Map.of("name","owned"),physical);assertTrue(rows.isEmpty());}
 @Test void searchAndManagedViewRespectCapabilities(){var row=Map.<String,Object>of("name","OCR服务","type","HTTP","status","PUBLISHED","visibility","PLATFORM","canManage",false);assertTrue(MarketCapabilities.matches(row,Map.of("q","ocr","type","HTTP")));assertFalse(MarketCapabilities.matches(row,Map.of("view","managed")));assertFalse(MarketCapabilities.matches(row,Map.of("type","MODEL")));}
 @Test void mcpCatalogIncludesPagesBeyondFirstHundred(){var rows=MarketCapabilities.readMcpPages(page->{var list=new ArrayList<Map<String,Object>>();int from=(page-1)*100;for(int i=from;i<Math.min(from+100,127);i++)list.add(Map.of("name","tool-"+i));return Map.of("data",list,"total",127);});assertEquals(127,rows.size());assertEquals("tool-126",rows.getLast().get("name"));}
 @Test void inconsistentMcpPaginationFailsInsteadOfReturningPartialCatalog(){assertThrows(ApiException.class,()->MarketCapabilities.readMcpPages(page->Map.of("data",List.of(Map.of("name","one")),"total",2)));}
 @Test void inheritedNamesDoNotExposeImplementationLabel(){assertEquals("chat",MarketCapabilities.displayName("chat（已有网关模型）"));assertEquals("OCR",MarketCapabilities.displayName("OCR（已有网关接口）"));}
 @Test void liveNativeNameWinsOverOldMarketAlias(){var live=Map.<String,Object>of("name","paddle-ocr-vl-160");var oldLink=Map.<String,Object>of("name","paddle-ocr-vl","route_name","paddle-ocr-vl-160");assertEquals("paddle-ocr-vl-160",MarketCapabilities.nativeDisplayName(live,oldLink));}
 @Test void independentProtocolEntriesDoNotInheritTheSameNamedIngressIdentityOrVisibility(){
  var physical=Map.<String,Map<String,Object>>of(
      "demo",Map.of("metadata",Map.of("uid","http-uid")),
      "ai-route-demo.internal",Map.of("metadata",Map.of("uid","ai-uid")),
      "mcp-server-demo.internal",Map.of("metadata",Map.of("uid","mcp-uid")));
  var rows=new ArrayList<Map<String,Object>>();
  for(String type:List.of("HTTP","MODEL","MCP"))MarketCapabilities.addLive(rows,type,Map.of("name","demo"),physical);
  assertEquals(List.of("http-uid","ai-uid","mcp-uid"),rows.stream().map(x->x.get("uid")).toList());
  MarketCapabilities.addLive(rows,"MODEL",Map.of("name","demo"),Map.of("demo",physical.get("demo")));
  assertEquals("",rows.getLast().get("uid"));
 }
 @Test void nativeMcpUsesTheActualInternalIngressIdentity(){
  var rows=new ArrayList<Map<String,Object>>();
  var nativeMcp=Map.<String,Object>of("name","sample-mcp","type","DIRECT_ROUTE","publicPath","/mcp-servers/sample-mcp","consumerAuthInfo",Map.of("enable",true,"type","key-auth"));
  var physical=Map.<String,Map<String,Object>>of("mcp-server-sample-mcp.internal",Map.of("metadata",Map.of("name","mcp-server-sample-mcp.internal","uid","mcp-uid")));
  MarketCapabilities.addLive(rows,"MCP",nativeMcp,physical);
  assertEquals("mcp-server-sample-mcp.internal",rows.getFirst().get("physicalName"));assertEquals("mcp-uid",rows.getFirst().get("uid"));assertEquals(true,rows.getFirst().get("applicationAuthEnabled"));
  var rule=Map.<String,Object>of("ingress",List.of("mcp-server-sample-mcp.internal"),"config",Map.of("allow",List.of("example")));
  var plugin=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",true,"matchRules",List.of(rule)));
  MarketCapabilities.applyLiveAuth(rows.getFirst(),physical,List.of(plugin));assertEquals(true,rows.getFirst().get("applicationAuthEnabled"));
  MarketCapabilities.applyLiveAuth(rows.getFirst(),physical,List.of());assertEquals(false,rows.getFirst().get("applicationAuthEnabled"));assertEquals("UNKNOWN",rows.getFirst().get("applicationAuthState"));
 }
 @Test void catalogUsesLiveAuthorizationAndDoesNotOfferApplicationsForAmbiguousRules(){
  String primary="ai-route-chat.internal",fallback="ai-route-chat.fallback.internal";var rows=new ArrayList<Map<String,Object>>();
  var physical=new HashMap<String,Map<String,Object>>();physical.put(primary,Map.of("metadata",Map.of("name",primary,"uid","u1")));
  MarketCapabilities.addLive(rows,"MODEL",Map.of("name","chat","pathPredicate",Map.of("matchValue","/v1/chat/completions"),"authConfig",Map.of("enabled",false)),physical);
  var rule=Map.<String,Object>of("ingress",List.of(primary),"configDisable",false,"config",Map.of("allow",List.of("old")));
  var plugin=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(rule)));
  var row=rows.getFirst();MarketCapabilities.applyLiveAuth(row,physical,List.of(plugin));
  assertEquals("RESTRICTED",row.get("applicationAuthState"));assertEquals(true,row.get("applicationAuthEnabled"));
  assertTrue(MarketCapabilities.nativeApplicationRequestAvailable(true,true,true,false,row,"CONNECTED"));
  var mixed=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(rule,Map.of("domain",List.of("other.invalid"),"config",Map.of("allow",List.of("other"))))));
  MarketCapabilities.applyLiveAuth(row,physical,List.of(mixed));assertEquals("RESTRICTED",row.get("applicationAuthState"));assertEquals(true,row.get("configurationEditBlocked"));
  assertTrue(MarketCapabilities.nativeApplicationRequestAvailable(true,true,true,false,row,"CONNECTED"));
  MarketCapabilities.applyLiveAuth(row,physical,null);assertEquals("UNKNOWN",row.get("applicationAuthState"));
  physical.put(fallback,Map.of("metadata",Map.of("name",fallback,"uid","u2")));
  var fallbackRule=Map.<String,Object>of("ingress",List.of(fallback),"config",Map.of("allow",List.of("different")));
  var mismatch=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(rule,fallbackRule)));
  MarketCapabilities.applyLiveAuth(row,physical,List.of(mismatch));assertEquals("UNKNOWN",row.get("applicationAuthState"));assertEquals(false,row.get("applicationAuthEnabled"));
 }
 @Test void selfServiceIsOffUntilSafeHttpRouteAndBothFeaturesAreEnabled(){
  var raw=new HashMap<String,Object>(Map.of("type","HTTP","uid","route-uid","paths",List.of(Map.of("path","/sample")),"applicationAuthEnabled",true));
  assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(false,true,false,false,raw,"CONNECTED"));
  assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,false,false,false,raw,"CONNECTED"));
  assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,false,raw,"REPLACED"));
  assertTrue(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,false,raw,"CONNECTED"));
  raw.put("applicationAuthEnabled",false);assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,false,raw,"CONNECTED"));
  raw.put("applicationAuthEnabled",true);raw.put("type","MODEL");assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,false,raw,"CONNECTED"));
  assertTrue(MarketCapabilities.nativeApplicationRequestAvailable(true,true,true,false,raw,"CONNECTED"));
  raw.put("type","MCP");raw.put("nativeMcpType","DIRECT_ROUTE");
  for(String transport:List.of("LEGACY_SSE","UNCONFIRMED")){
   raw.put("nativeMcpConnection",transport);
   assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,true,raw,"CONNECTED"));
   assertFalse(MarketCapabilities.nativeGrantTypeSupported(false,true,raw));
  }
  raw.put("nativeMcpConnection","STREAMABLE");
  assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,false,raw,"CONNECTED"));
  assertTrue(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,true,raw,"CONNECTED"));
  raw.put("nativeMcpType","AGGREGATE");assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,true,raw,"CONNECTED"));
  raw.put("type","HTTP");raw.put("uid","");assertFalse(MarketCapabilities.nativeApplicationRequestAvailable(true,true,false,false,raw,"CONNECTED"));
 }
}
