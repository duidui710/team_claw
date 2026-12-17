package com.ciic.platform;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class ConsoleExternalBusinessWriteDatabaseTest {
 CapabilityDatabaseTest fixture;GatewayConsoleOperations ops;NativeConsolePassthrough passthrough;ConsoleResourceConfigurations resources;HttpServer server;
 Map<String,Object> nativeValue,lastWrite;List<Map<String,Object>> routes,plugins;int writes;String lastPath;boolean simulateNativeAuthWrite;
 String app,appId,cap;

 @BeforeEach void setup()throws Exception{
  fixture=new CapabilityDatabaseTest();fixture.setup();appId=KeyVault.id("app");app=NativeCredentialGateway.consumer(appId);cap="nativecap_"+UUID.randomUUID().toString().replace("-","");
  server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/",x->{String path=x.getRequestURI().getPath();Object data;
   if(path.equals("/user/info"))data=Map.of("name","fixture");
   else if(path.equals("/v1/consumers"))data=List.of(Map.of("name","old"),Map.of("name",app));
   else if(x.getRequestMethod().equals("PUT")){writes++;lastPath=path;lastWrite=GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));if(simulateNativeAuthWrite){String kind=path.contains("ai/routes")?"MODEL":path.contains("mcpServer")?"MCP":"HTTP";var auth=GatewayInventory.map(lastWrite.get(kind.equals("MCP")?"consumerAuthInfo":"authConfig"));changeAllowed(kind,GatewayConsoleOperations.strings(auth.get("allowedConsumers")));}data=lastWrite;}
   else if(path.equals("/v1/ai/routes")||path.equals("/v1/mcpServer"))data=List.of(nativeValue);
   else data=nativeValue;
   byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",data)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});server.start();
  var connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.DISABLED,"","","","","","","","","","","",""));
  var inventory=new GatewayInventory(connection,fixture.catalog.access){@Override List<Map<String,Object>> list(String path){return path.contains("wasmplugins")?plugins:routes;}};
  var client=new NativeConsoleClient("http://127.0.0.1:"+server.getAddress().getPort(),"fixture","fixture");client.cookie="_hi_sess=fixture";
  var adapter=new CapabilityNativeAdapter(fixture.catalog,new NativeCaptureConfiguration(false,""),connection);ops=new GatewayConsoleOperations(client,inventory,fixture.catalog,adapter.hashing,adapter);
  var ai=new ConsoleAiRoutes(ops);var mcp=new ConsoleMcpRoutes(ops);resources=new ConsoleResourceConfigurations(ops,ai,mcp,new ConsoleManagedPlugins(ops));passthrough=new NativeConsolePassthrough(ops);
 }
 @AfterEach void close(){if(server!=null)server.stop(0);if(fixture!=null&&cap!=null){fixture.db.update("DELETE FROM capability_grant WHERE capability_id=?",cap);fixture.db.update("DELETE FROM native_capability_business_identity WHERE capability_id=?",cap);fixture.db.update("DELETE FROM capability WHERE id=?",cap);fixture.db.update("DELETE FROM application WHERE id=?",appId);}}
 void configure(String kind,List<String> allowed){String physical=kind.equals("HTTP")?"sample":(kind.equals("MODEL")?"ai-route-":"mcp-server-")+"sample.internal";routes=List.of(Map.of("metadata",Map.of("name",physical,"uid","uid-sample")));plugins=List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false),"matchRules",List.of(Map.of("ingress",List.of(physical),"config",Map.of("allow",allowed))))));nativeValue=new LinkedHashMap<>(Map.of("name","sample","version","7"));if(!kind.equals("MCP"))nativeValue.put("authConfig",Map.of("enabled",true,"allowedConsumers",List.of("old")));else{nativeValue.put("type","DIRECT_ROUTE");nativeValue.put("consumerAuthInfo",Map.of("enable",true,"type","key-auth","allowedConsumers",List.of("old")));}}
 void changeAllowed(String kind,List<String> allowed){var old=nativeValue;configure(kind,allowed);nativeValue=old;}
 String activeGrant(String kind){String grant=KeyVault.id("grant"),routeKind=kind.equals("MODEL")?"ai-routes":kind.equals("MCP")?"mcp-servers":"routes",routeName=kind.equals("HTTP")?"sample":(kind.equals("MODEL")?"ai-route-":"mcp-server-")+"sample.internal";
  fixture.db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'application')",appId,fixture.actor);
  fixture.db.update("INSERT INTO capability(id,owner_id,name,type,visibility,status) VALUES(?,?,'sample',?,'PLATFORM','PUBLISHED')",cap,fixture.actor,kind);
  fixture.db.update("INSERT INTO native_capability_business_identity(capability_id,route_kind,route_name,route_uid) VALUES(?,?,?,'uid-sample')",cap,routeKind,routeName);
  fixture.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,'[]','ACTIVE')",grant,appId,cap);return grant;
 }

 @Test void staleNativeModelFormIsRejectedAndFreshWritePreservesCurrentAuthorization(){
  configure("MODEL",List.of("old"));var stale=ops.externalBusiness("ai-routes",nativeValue);changeAllowed("MODEL",List.of("old",app));
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->passthrough.execute(fixture.actor,"_hi_sess=fixture","PUT","/v1/ai/routes/sample",stale)).code);assertEquals(0,writes);
  var fresh=ops.externalBusiness("ai-routes",nativeValue);passthrough.execute(fixture.actor,"_hi_sess=fixture","PUT","/v1/ai/routes/sample",fresh);
  assertEquals(1,writes);assertEquals("7",lastWrite.get("version"));assertEquals(List.of("old",app),GatewayInventory.map(lastWrite.get("authConfig")).get("allowedConsumers"));
 }
 @Test void marketModelEditorRejectsStaleViewAndWritesTheCurrentRule(){
  configure("MODEL",List.of("old"));var stale=resources.read(fixture.actor,"ai-routes","GLOBAL","","sample");changeAllowed("MODEL",List.of("old",app));
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->resources.update(fixture.actor,"ai-routes","GLOBAL","","sample",stale.get("configurationVersion").toString(),"stale",GatewayInventory.map(stale.get("editableConfiguration")))).code);assertEquals(0,writes);
  var fresh=resources.read(fixture.actor,"ai-routes","GLOBAL","","sample");resources.update(fixture.actor,"ai-routes","GLOBAL","","sample",fresh.get("configurationVersion").toString(),"fresh",GatewayInventory.map(fresh.get("editableConfiguration")));
  assertEquals("7",lastWrite.get("version"));assertEquals(List.of("old",app),GatewayInventory.map(lastWrite.get("authConfig")).get("allowedConsumers"));
 }
 @Test void mcpConsumerDeltaUsesCurrentAuthorizationAndKeepsUnrelatedConsumer(){
  configure("MCP",List.of("old",app));passthrough.execute(fixture.actor,"_hi_sess=fixture","DELETE","/v1/mcpServer/consumers",Map.of("mcpServerName","sample","consumers",List.of(app)));
  assertEquals("/v1/mcpServer",lastPath);assertEquals("7",lastWrite.get("version"));assertEquals(List.of("old"),GatewayInventory.map(lastWrite.get("consumerAuthInfo")).get("allowedConsumers"));
 }
 @Test void nativeAdministratorRemovalUpdatesTheAssociatedApplicationGrant(){
  configure("MODEL",List.of("old",app));simulateNativeAuthWrite=true;String grant=activeGrant("MODEL");
  var desired=ops.externalBusiness("ai-routes",nativeValue);var auth=new LinkedHashMap<>(GatewayInventory.map(desired.get("authConfig")));auth.put("allowedConsumers",List.of("old"));desired.put("authConfig",auth);
  passthrough.execute(fixture.actor,"_hi_sess=fixture","PUT","/v1/ai/routes/sample",desired);
  assertEquals("REVOKED",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));
  var ref=new MarketCapabilities.NativeReference(cap,"ai-routes","sample","ai-route-sample.internal","uid-sample","MODEL","sample","PLATFORM");String iface="nativeiface_"+fixture.vault.fingerprint(cap+":0").substring(0,32);
  assertEquals("REQUESTED",new NativeCapabilityRequests(fixture.catalog,null,null).reserve(fixture.actor,appId,List.of(iface),"reapply",null,null,ref).get("state"));
 }
 @Test void marketAdministratorRemovalUpdatesTheAssociatedMcpGrant(){
  configure("MCP",List.of("old",app));simulateNativeAuthWrite=true;String grant=activeGrant("MCP");var view=resources.read(fixture.actor,"mcp-servers","GLOBAL","","sample");var desired=GatewayInventory.map(view.get("editableConfiguration"));var auth=new LinkedHashMap<>(GatewayInventory.map(desired.get("consumerAuthInfo")));auth.put("allowedConsumers",List.of("old"));desired.put("consumerAuthInfo",auth);
  resources.update(fixture.actor,"mcp-servers","GLOBAL","","sample",view.get("configurationVersion").toString(),"remove",desired);
  assertEquals("REVOKED",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));
 }
 @Test void unrelatedNativeEditDoesNotRevokeAnApplicationWhichStillHasAccess(){
  configure("MODEL",List.of("old",app));simulateNativeAuthWrite=true;String grant=activeGrant("MODEL");var desired=ops.externalBusiness("ai-routes",nativeValue);
  passthrough.execute(fixture.actor,"_hi_sess=fixture","PUT","/v1/ai/routes/sample",desired);
  assertEquals("ACTIVE",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));
 }
 @Test void ordinaryHttpAdministratorRemovalAlsoUpdatesTheApplicationGrant(){
  configure("HTTP",List.of("old",app));simulateNativeAuthWrite=true;String grant=activeGrant("HTTP");var view=ops.route(fixture.actor,"sample");var desired=GatewayInventory.map(view.get("configuration"));var auth=new LinkedHashMap<>(GatewayInventory.map(desired.get("authConfig")));auth.put("allowedConsumers",List.of("old"));desired.put("authConfig",auth);
  ops.configure(fixture.actor,"sample",view.get("configurationVersion").toString(),"remove-http",desired);
  assertEquals("REVOKED",fixture.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,grant));
 }
 @Test void nativeAndMarketRouteWritesDoNotReorderDomainOrServiceAuthentication(){
  configure("HTTP",List.of("old"));var plugin=plugins.getFirst();var spec=new LinkedHashMap<>(GatewayInventory.map(plugin.get("spec")));
  var rules=new ArrayList<Object>((List<?>)spec.get("matchRules"));rules.add(Map.of("domain",List.of("sample.example"),"config",Map.of("allow",List.of("other"))));rules.add(Map.of("service",List.of("sample.dns"),"config",Map.of("allow",List.of("other"))));spec.put("matchRules",rules);plugins=List.of(Map.of("metadata",plugin.get("metadata"),"spec",spec));
  String before=CapabilityModels.encode(plugins);var view=ops.route(fixture.actor,"sample");
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->ops.configure(fixture.actor,"sample",view.get("configurationVersion").toString(),"safe-edit",GatewayInventory.map(view.get("configuration")))).code);
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->passthrough.execute(fixture.actor,"_hi_sess=fixture","POST","/v1/routes",Map.of("name","new-sample"))).code);
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->resources.create(fixture.actor,"routes","safe-create","new-sample",Map.of("authConfig",Map.of("enabled",false)),null)).code);
  assertEquals(0,writes);assertEquals(before,CapabilityModels.encode(plugins));
 }
 @Test void nativeAndMarketWritesCannotChangeFailClosedToFailOpen(){
  configure("HTTP",List.of("old"));var plugin=plugins.getFirst();var spec=new LinkedHashMap<>(GatewayInventory.map(plugin.get("spec")));spec.put("failStrategy","FAIL_CLOSE");plugins=List.of(Map.of("metadata",plugin.get("metadata"),"spec",spec));
  String before=CapabilityModels.encode(plugins);var view=ops.route(fixture.actor,"sample");
  assertEquals("NATIVE_AUTH_FAILURE_STRATEGY_CONFLICT",assertThrows(ApiException.class,()->ops.configure(fixture.actor,"sample",view.get("configurationVersion").toString(),"safe-edit",GatewayInventory.map(view.get("configuration")))).code);
  assertEquals("NATIVE_AUTH_FAILURE_STRATEGY_CONFLICT",assertThrows(ApiException.class,()->passthrough.execute(fixture.actor,"_hi_sess=fixture","POST","/v1/routes",Map.of("name","new-sample"))).code);
  assertEquals(0,writes);assertEquals(before,CapabilityModels.encode(plugins));
 }
 Map<String,Object> requestBlock(String version,boolean globalDisabled){return Map.of("metadata",Map.of("name","request-block-2.0.0","uid","block-uid","resourceVersion",version,"labels",Map.of("higress.io/wasm-plugin-name","request-block")),"spec",Map.of("defaultConfigDisable",globalDisabled,"matchRules",List.of(Map.of("ingress",List.of("sample"),"config",Map.of("block_urls",List.of("old"))))));}
 @Test void requestBlockBusinessEditorChecksFullScopeAgainUnderTheWriterLeaseAndKeepsOtherRules(){
  configure("HTTP",List.of("old"));plugins=List.of(requestBlock("1",true));nativeValue=new LinkedHashMap<>(Map.of("pluginName","request-block","pluginVersion","2.0.0","scope","ROUTE","target","sample","version","1","enabled",true,"rawConfigurations","block_urls: [old]\nblock_headers: [protected]\nblocked_code: 451\n"));
  var view=resources.requestBlockRead(fixture.actor,"sample");String version=view.get("configurationVersion").toString();var fields=new LinkedHashMap<String,Object>();fields.put("enabled",true);fields.put("urls",List.of());fields.put("statusCode",null);fields.put("caseSensitive",null);
  plugins=List.of(requestBlock("2",false));assertEquals("REQUEST_BLOCK_SCOPE_COMPLEX",assertThrows(ApiException.class,()->resources.requestBlockUpdate(fixture.actor,"sample",version,"complex",fields)).code);assertEquals(0,writes);
  plugins=List.of(requestBlock("2",true));assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->resources.requestBlockUpdate(fixture.actor,"sample",version,"stale",fields)).code);assertEquals(0,writes);
  view=resources.requestBlockRead(fixture.actor,"sample");var result=resources.requestBlockUpdate(fixture.actor,"sample",view.get("configurationVersion").toString(),"fresh",fields);assertEquals("SUCCEEDED",result.get("state"));assertEquals(1,writes);
  var saved=ConsoleResourceConfigurations.settings(lastWrite.get("rawConfigurations"));assertEquals(List.of("protected"),saved.get("block_headers"));assertFalse(saved.containsKey("block_urls"));assertFalse(saved.containsKey("blocked_code"));
 }
 @Test void exactUrlWithoutSubstringIsRejectedBeforeSubmittingAnyNativeWrite(){
  configure("HTTP",List.of("old"));plugins=List.of(requestBlock("1",true));nativeValue=new LinkedHashMap<>(Map.of("pluginName","request-block","pluginVersion","2.0.0","scope","ROUTE","target","sample","version","1","enabled",true,"rawConfigurations","block_urls: [old]\nblock_headers: [protected]\n"));
  var view=resources.requestBlockRead(fixture.actor,"sample");
  var fields=Map.<String,Object>of("enabled",true,"urls",List.of(),"exactUrls",List.of("/private"));
  var e=assertThrows(ApiException.class,()->resources.requestBlockUpdate(fixture.actor,"sample",view.get("configurationVersion").toString(),"exact-only",fields));
  assertEquals("NATIVE_EXACT_BLOCK_UNSUPPORTED",e.code);assertEquals(0,writes);
  assertEquals(view.get("configurationVersion"),resources.requestBlockRead(fixture.actor,"sample").get("configurationVersion"));
 }
 @Test void ipBusinessEditorChecksLiveScopeAndWritesTheNativeRoutePlugin(){
  configure("HTTP",List.of("old"));plugins=List.of(Map.of("metadata",Map.of("name","ip-restriction-2.0.3","uid","ip-uid","resourceVersion","1","labels",Map.of("higress.io/wasm-plugin-name","ip-restriction")),"spec",Map.of("defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.of("sample"),"config",Map.of("allow",List.of("192.0.2.1")))))));nativeValue=new LinkedHashMap<>(Map.of("pluginName","ip-restriction","pluginVersion","2.0.3","scope","ROUTE","target","sample","version","1","enabled",true,"rawConfigurations","allow: [192.0.2.1]\nstatus: 403\n"));
  var view=resources.ipRestrictionRead(fixture.actor,"sample");var fields=new LinkedHashMap<String,Object>();fields.put("enabled",true);fields.put("sourceType","header");fields.put("headerName","X-Client-IP");fields.put("allow",List.of("192.0.2.2"));fields.put("deny",List.of());fields.put("statusCode",403);fields.put("message",null);
  var result=resources.ipRestrictionUpdate(fixture.actor,"sample",view.get("configurationVersion").toString(),"ip-edit",fields);assertEquals("SUCCEEDED",result.get("state"));assertEquals(1,writes);var saved=ConsoleResourceConfigurations.settings(lastWrite.get("rawConfigurations"));assertEquals(List.of("192.0.2.2"),saved.get("allow"));assertEquals("header",saved.get("ip_source_type"));
 }
 @Test void nativeIpEditorCannotSaveEnabledEmptyOrConflictingLists(){configure("HTTP",List.of("old"));String path="/v1/routes/sample/plugin-instances/ip-restriction";assertThrows(ApiException.class,()->passthrough.execute(fixture.actor,"_hi_sess=fixture","PUT",path,Map.of("enabled",true,"rawConfigurations","status: 451\n")));assertThrows(ApiException.class,()->passthrough.execute(fixture.actor,"_hi_sess=fixture","PUT",path,Map.of("enabled",true,"rawConfigurations","allow: [192.0.2.1]\ndeny: [192.0.2.2]\n")));assertEquals(0,writes);}
}
