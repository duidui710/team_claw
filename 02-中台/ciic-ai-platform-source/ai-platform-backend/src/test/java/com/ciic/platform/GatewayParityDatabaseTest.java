package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true") class GatewayParityDatabaseTest {
 CapabilityDatabaseTest f;GatewayInventory inventory;GatewayCatalog links;Map<String,Object> nativeRoute;NativeGatewayConnection connection;String nativeName;List<Map<String,Object>> additionalRoutes=List.of();
 @BeforeEach void setup(){f=new CapabilityDatabaseTest();f.setup();connection=new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322"));nativeName="native-"+f.cap;nativeRoute=route(nativeName,"uid-1","/ocr");inventory=new GatewayInventory(connection,f.catalog.access){@Override List<Map<String,Object>> list(String path){if(!path.contains("ingresses"))return List.of();var result=new ArrayList<>(additionalRoutes);if(nativeRoute!=null)result.add(nativeRoute);return result;}};links=new GatewayCatalog(inventory,f.catalog);}
 Map<String,Object> route(String name,String uid,String path){return Map.of("metadata",Map.of("name",name,"uid",uid,"resourceVersion","1","annotations",Map.of("higress.io/destination","maas.dns:443","higress.io/match-method","POST")),"spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",path,"pathType","Exact")))))));}
 String user(){String id=KeyVault.id("user");f.db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",id,id,"no-login");return id;}
 @Test void linkingDoesNotForgePlatformPublicationOrChangeNative(){var before=CapabilityModels.encode(nativeRoute);int caps=f.db.queryForObject("SELECT COUNT(*) FROM capability",Integer.class);var r=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"OCR","HTTP","PLATFORM"));assertEquals("CONNECTED",r.get("state"));assertEquals(false,r.get("platformGrantManaged"));assertEquals(caps,f.db.queryForObject("SELECT COUNT(*) FROM capability",Integer.class));assertEquals(before,CapabilityModels.encode(nativeRoute));assertTrue(links.list(user()).stream().anyMatch(x->r.get("capabilityId").equals(x.get("capabilityId"))));}
 @Test void nativeChangesAreReadLiveButDeletionAndReplacementAreNeverCalledHealthy(){var linked=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"live","HTTP","PLATFORM"));String id=linked.get("capabilityId").toString();nativeRoute=route(nativeName,"uid-1","/changed");assertTrue(CapabilityModels.encode(links.get(f.actor,id).get("paths")).contains("/changed"));nativeRoute=route(nativeName,"uid-2","/changed");assertEquals("REPLACED",links.get(f.actor,id).get("state"));nativeRoute=null;assertEquals("MISSING",links.get(f.actor,id).get("state"));}
 @Test void aRebuiltIngressDoesNotExposeReplacementConfigurationFromTheOldMarketLink(){
  var input=new GatewayCatalog.Registration(nativeName,"live","HTTP","PLATFORM");
  String id=links.register(f.actor,input).get("capabilityId").toString();
  nativeRoute=route(nativeName,"uid-2","/replacement-only");
  var view=links.get(f.actor,id);
  assertEquals("REPLACED",view.get("state"));assertEquals(List.of(),view.get("paths"));
  assertFalse(view.containsKey("configuration"));assertFalse(view.containsKey("destination"));
  assertEquals("NATIVE_IDENTITY_CHANGED",assertThrows(ApiException.class,()->links.register(f.actor,input)).code);
  assertEquals("uid-1",f.db.queryForObject("SELECT route_uid FROM gateway_catalog_link WHERE id=?",String.class,id));
 }
 private MarketCapabilities market(Map<String,Object> http,List<Map<String,Object>> ai,List<Map<String,Object>> mcp){
  var console=org.mockito.Mockito.mock(NativeConsoleClient.class);
  org.mockito.Mockito.when(console.call("GET","/v1/routes",null)).thenReturn(new NativeConsoleClient.Reply(200,Map.of("data",http==null?List.of():List.of(http))));
  org.mockito.Mockito.when(console.call("GET","/v1/ai/routes",null)).thenReturn(new NativeConsoleClient.Reply(200,Map.of("data",ai)));
  org.mockito.Mockito.when(console.call("GET","/v1/mcpServer?pageNum=1&pageSize=100",null)).thenReturn(new NativeConsoleClient.Reply(200,Map.of("data",mcp,"total",mcp.size())));
  return new MarketCapabilities(f.catalog,new PagedQueries(f.db,f.catalog.vault,f.catalog.access),inventory,console);
 }
 private Map<String,Object> http(String path){return Map.of("name",nativeName,"path",Map.of("matchValue",path));}
 @Test void marketKeepsSameNamedHttpAiAndMcpSeparateWithoutBorrowingLegacyVisibility(){
  var link=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"private HTTP","HTTP","PRIVATE"));
  String id=link.get("capabilityId").toString();
  additionalRoutes=List.of(route("ai-route-"+nativeName+".internal","ai-uid","/ai"),route("mcp-server-"+nativeName+".internal","mcp-uid","/mcp"));
  var market=market(http("/ocr"),List.of(Map.of("name",nativeName)),List.of(Map.of("name",nativeName,"type","DIRECT_ROUTE","publicPath","/mcp")));
  var admin=market.nativeReferences(f.actor);
  assertEquals(Set.of("HTTP","MODEL","MCP"),new HashSet<>(admin.stream().map(MarketCapabilities.NativeReference::type).toList()));
  assertEquals("uid-1",market.nativeReference(f.actor,id).uid());
  String viewer=user();var available=market.nativeReferences(viewer);
  assertEquals(Set.of("ai-uid","mcp-uid"),new HashSet<>(available.stream().map(MarketCapabilities.NativeReference::uid).toList()));
  assertEquals(2,market.nativeEntries(viewer).size());
  assertEquals(404,assertThrows(ApiException.class,()->market.get(viewer,id)).status);
  assertEquals(404,assertThrows(ApiException.class,()->market.nativeReference(viewer,id)).status);
 }
 @Test void wrongLegacyTypeIsQuarantinedAndMissingUidCannotBeEditedOrUsed(){
  String id=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"legacy","HTTP","PLATFORM")).get("capabilityId").toString();
  f.db.update("UPDATE gateway_catalog_link SET capability_type='MODEL' WHERE id=?",id);
  var market=market(http("/ocr"),List.of(Map.of("name",nativeName)),List.of());
  assertEquals("TYPE_MISMATCH",links.get(f.actor,id).get("state"));
  var registered=market.get(f.actor,id);
  assertEquals("TYPE_MISMATCH",registered.get("availabilityState"));
  assertTrue(registered.get("accessSummary").toString().contains("类型"));
  assertEquals(List.of(),registered.get("paths"));assertFalse(registered.containsKey("configurationResource"));
  assertEquals(false,registered.get("canApply"));assertEquals(false,registered.get("canEditConfiguration"));
  var detached=market.nativeEntries(f.actor).stream().filter(row->!id.equals(row.get("capabilityId"))).findFirst().orElseThrow();
  assertEquals("IDENTITY_UNAVAILABLE",detached.get("availabilityState"));
  assertFalse(detached.containsKey("configurationResource"));assertEquals(false,detached.get("trialSupported"));
  assertTrue(market.nativeReferences(f.actor).isEmpty());
  assertTrue(market.nativeEntries(user()).isEmpty());
  assertEquals("NATIVE_IDENTITY_CHANGED",assertThrows(ApiException.class,()->market.nativeReference(f.actor,id)).code);
 }
 @Test void marketDoesNotReissueAccessAgainstARecreatedRoute(){
  String id=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"public","HTTP","PLATFORM")).get("capabilityId").toString();
  String viewer=user();nativeRoute=route(nativeName,"uid-recreated","/new");var market=market(http("/new"),List.of(),List.of());
  var stale=market.get(f.actor,id);
  assertEquals("REPLACED",stale.get("availabilityState"));assertEquals(List.of(),stale.get("paths"));
  assertTrue(stale.get("accessSummary").toString().contains("同名的新资源"));
  assertFalse(stale.containsKey("configurationResource"));assertEquals(false,stale.get("grantManagementEnabled"));
  assertEquals(404,assertThrows(ApiException.class,()->links.get(viewer,id)).status);
  assertTrue(market.nativeEntries(viewer).isEmpty());assertTrue(market.nativeReferences(viewer).isEmpty());
  assertEquals("NATIVE_IDENTITY_CHANGED",assertThrows(ApiException.class,()->market.nativeReference(f.actor,id)).code);
  nativeRoute=null;var removed=market(null,List.of(),List.of()).get(f.actor,id);
  assertEquals("MISSING",removed.get("availabilityState"));assertTrue(removed.get("accessSummary").toString().contains("已不存在"));
 }
 @Test void legacyRegistrationDoesNotCreateTypedOrUnverifiableLinks(){
  assertEquals("NATIVE_LINK_TYPE_UNSUPPORTED",assertThrows(ApiException.class,()->links.register(f.actor,new GatewayCatalog.Registration(nativeName,"name","MODEL","PLATFORM"))).code);
  assertEquals("NATIVE_LINK_TYPE_UNSUPPORTED",assertThrows(ApiException.class,()->links.register(f.actor,new GatewayCatalog.Registration("ai-route-"+nativeName+".internal","name","HTTP","PLATFORM"))).code);
  nativeRoute=route(nativeName,"","/ocr");
  assertEquals("NATIVE_IDENTITY_UNAVAILABLE",assertThrows(ApiException.class,()->links.register(f.actor,new GatewayCatalog.Registration(nativeName,"name","HTTP","PLATFORM"))).code);
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM gateway_catalog_link WHERE route_name=?",Integer.class,nativeName));
 }
 @Test void privateLinkAndAdminRegistrationDoNotExpandOrdinaryUserAccess(){String other=user();var r=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"private","HTTP","PRIVATE"));assertFalse(links.list(other).stream().anyMatch(x->r.get("capabilityId").equals(x.get("capabilityId"))));assertEquals(404,assertThrows(ApiException.class,()->links.get(other,r.get("capabilityId").toString())).status);assertEquals(403,assertThrows(ApiException.class,()->links.register(other,new GatewayCatalog.Registration(nativeName,"bad","HTTP","PLATFORM"))).status);f.db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",f.actor);assertThrows(ApiException.class,()->links.list(f.actor));}
 @Test void ordinaryReadersReceiveNoOperationalRouteConfig(){String other=user();var r=links.register(f.actor,new GatewayCatalog.Registration(nativeName,"public","HTTP","PLATFORM"));assertFalse(links.get(other,r.get("capabilityId").toString()).containsKey("configuration"));}
 @Test void committedStateDetectsChangeAndAbsenceWithoutAdoptingIt(){var hash=new NativeCaptureConfiguration(false,"");String path=connection.ingress()+nativeName,digest=hash.digest(GatewayConsistency.document(nativeRoute));f.db.update("INSERT INTO capability_native_binding VALUES(?,?,?,?)",f.cap,path,"uid-1",digest);var service=new GatewayConsistency(inventory,f.catalog,new CapabilityNativeAdapter(f.catalog,hash,connection));assertEquals("IN_SYNC",service.state(f.actor,f.cap).get("state"));nativeRoute=route(nativeName,"uid-1","/externally-changed");assertEquals("DRIFTED",service.state(f.actor,f.cap).get("state"));assertEquals(digest,f.db.queryForObject("SELECT spec_digest FROM capability_native_binding WHERE capability_id=?",String.class,f.cap));nativeRoute=null;assertEquals("DRIFTED",service.state(f.actor,f.cap).get("state"));assertThrows(ApiException.class,()->service.state(user(),f.cap));}
 @Test void absentRetiredProbeIsInSync(){var hash=new NativeCaptureConfiguration(false,"");f.db.update("INSERT INTO capability_native_binding VALUES(?,?,NULL,?)",f.cap,connection.ingress()+"deleted",hash.digest(null));assertEquals("IN_SYNC",new GatewayConsistency(inventory,f.catalog,new CapabilityNativeAdapter(f.catalog,hash,connection)).state(f.actor,f.cap).get("state"));}
}
