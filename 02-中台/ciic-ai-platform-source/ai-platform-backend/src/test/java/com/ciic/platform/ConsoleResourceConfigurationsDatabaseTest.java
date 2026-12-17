package com.ciic.platform;
import java.util.*;import java.nio.charset.StandardCharsets;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true") class ConsoleResourceConfigurationsDatabaseTest {
 ConsoleAiRoutesDatabaseTest fixture;ConsoleResourceConfigurations resources;Map<String,Object> nativeValue,last;boolean failure;Object domainRoutePage=List.of();String lastDomainQuery;int writes;String lastMethod,lastPath;
 @BeforeEach void setup()throws Exception{fixture=new ConsoleAiRoutesDatabaseTest();fixture.setup();var ops=fixture.f.ops;resources=new ConsoleResourceConfigurations(ops,fixture.ai,new ConsoleMcpRoutes(ops),new ConsoleManagedPlugins(ops));}
 @AfterEach void close(){fixture.close();}
 void original(Map<String,Object> value){nativeValue=value==null?null:new LinkedHashMap<>(value);var server=fixture.f.server;server.removeContext("/");server.createContext("/",x->{String path=x.getRequestURI().getPath(),method=x.getRequestMethod();Object data=nativeValue;if(path.equals("/user/info"))data=Map.of("name","fixture");else if(method.equals("PUT")||method.equals("POST")){writes++;lastMethod=method;lastPath=path;last=GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));if(failure){x.sendResponseHeaders(503,-1);x.close();return;}nativeValue=new LinkedHashMap<>(last);nativeValue.put("version","5");data=nativeValue;}else if(method.equals("DELETE")){writes++;nativeValue=null;data=Map.of();}else if(path.equals("/v1/routes")&&x.getRequestURI().getRawQuery()!=null){lastDomainQuery=x.getRequestURI().getQuery();data=domainRoutePage;}else if(path.startsWith("/v1/routes/"))data=fixture.f.nativeRoute;else if(path.equals("/v1/ai/providers")||path.equals("/v1/domains")||path.equals("/v1/mcpServer"))data=nativeValue==null?List.of():List.of(nativeValue);if(data==null){x.sendResponseHeaders(404,-1);x.close();return;}byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",data)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});}
 String actor(){return fixture.f.f.actor;}
 @Test void marketDomainDeleteReportsGatewayReferencesAndNeverWritesOnUnknownReads(){
  String domain="*.domain-fixture.example.invalid";
  original(Map.of("name",domain,"version","11","enableHttps","off","certIdentifier",""));
  String version=resources.read(actor(),"domains","GLOBAL","",domain).get("configurationVersion").toString();
  domainRoutePage=List.of(Map.of("name","external-fixture-route"));
  var referenced=assertThrows(ApiException.class,()->resources.delete(actor(),"domains","GLOBAL","",domain,version,"remove-domain"));
  assertEquals(409,referenced.status);assertEquals("NATIVE_DOMAIN_IN_USE",referenced.code);
  assertEquals("domainName="+domain,lastDomainQuery);assertEquals(0,writes);
  domainRoutePage=Map.of();
  var unknown=assertThrows(ApiException.class,()->resources.delete(actor(),"domains","GLOBAL","",domain,version,"remove-domain"));
  assertEquals("NATIVE_RESOURCE_SHAPE_CHANGED",unknown.code);assertEquals(0,writes);
  domainRoutePage=List.of();
  assertEquals("SUCCEEDED",resources.delete(actor(),"domains","GLOBAL","",domain,version,"remove-domain").get("state"));
  assertEquals(1,writes);
 }

 @Test void missingPublishedRevisionDoesNotBreakOtherPolicyConfigurationReads(){
  var db=fixture.f.f.db;String missing=KeyVault.id("cap");
  db.update("INSERT INTO capability(id,owner_id,name,type,visibility,status,active_revision_id) VALUES(?,?,'fixture missing revision','HTTP','PLATFORM','PUBLISHED',?)",
    missing,actor(),KeyVault.id("revision"));
  try{
   original(Map.of("pluginName","fixture-plugin","version","4","scope","GLOBAL","enabled",true,"configurations",Map.of("limit",2)));
   assertTrue(Boolean.TRUE.equals(resources.read(actor(),"plugins","GLOBAL","","fixture-plugin").get("editable")));
  }finally{db.update("DELETE FROM capability WHERE id=?",missing);}
 }
 @Test void publishedRouteAllowsFirstIndependentPluginSaveAndRejectsStaleOrOwnedChanges() {
  var route=fixture.f.name;
  var path="/v1/routes/"+route+"/plugin-instances/geo-ip";
  var original=Map.<String,Object>of("pluginName","geo-ip","enabled",false,"scope","ROUTE","target",route);
  var form=Map.of("schema",Map.of("jsonSchema",Map.of("type","object","properties",Map.of("header",Map.of("type","string")))));
  var configPath="/v1/wasm-plugins/geo-ip/config";
  var untouched=Map.of("pluginName","geo-ip","enabled",true,"configurations",Map.of("header","other"));
  nativeValue=new LinkedHashMap<>(original);
  var server=fixture.f.server;
  server.removeContext("/");server.createContext("/",x->{
   var uri=x.getRequestURI().getPath();Object data;
   if(uri.equals("/user/info"))data=Map.of("name","fixture");
   else if(uri.equals("/v1/routes/"+route))data=fixture.f.nativeRoute;
   else if(uri.equals(configPath))data=form;
   else if(uri.equals(path)){
    if(x.getRequestMethod().equals("PUT")){
     writes++;lastPath=uri;last=GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
     nativeValue=new LinkedHashMap<>(last);nativeValue.put("scope","ROUTE");nativeValue.put("target",route);nativeValue.put("version",Integer.toString(writes));
    }
    data=nativeValue;
   }else if(uri.equals("/v1/routes/other/plugin-instances/geo-ip"))data=untouched;
   else if(uri.equals("/v1/routes/"+route+"/plugin-instances"))data=writes==0?List.of():List.of(nativeValue);
   else if(uri.equals("/v1/wasm-plugins"))data=List.of(Map.of("name","geo-ip","title","IP Geo"),Map.of("name","key-auth","title","Key"));
   else {x.sendResponseHeaders(404,-1);x.close();return;}
   byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",data)).getBytes(StandardCharsets.UTF_8);
   x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();
  });
  var rows=((List<?>)resources.list(actor(),"plugins","ROUTE",route).get("items")).stream().map(GatewayInventory::map).toList();
  var independent=rows.stream().filter(row->row.get("name").equals("geo-ip")).findFirst().orElseThrow();
  assertEquals(true,independent.get("editable"));assertEquals(false,independent.get("configured"));
  assertEquals(false,rows.stream().filter(row->row.get("name").equals("key-auth")).findFirst().orElseThrow().get("editable"));
  var initial=resources.read(actor(),"plugins","ROUTE",route,"geo-ip");
  assertEquals(true,initial.get("editable"));
  String stale=initial.get("configurationVersion").toString();
  assertEquals("SUCCEEDED",resources.update(actor(),"plugins","ROUTE",route,"geo-ip",stale,"first-geo",Map.of("enabled",true,"settings",Map.of("header","new"))).get("state"));
  assertEquals(path,lastPath);assertEquals(1,writes);assertFalse(last.containsKey("targets"));
  var saved=resources.read(actor(),"plugins","ROUTE",route,"geo-ip");
  assertEquals(Map.of("header","new"),GatewayInventory.map(saved.get("editableConfiguration")).get("settings"));
  assertEquals(Map.of("header","other"),GatewayInventory.map(resources.read(actor(),"plugins","ROUTE","other","geo-ip").get("editableConfiguration")).get("settings"));
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->resources.update(actor(),"plugins","ROUTE",route,"geo-ip",stale,"stale-geo",Map.of("enabled",false))).code);
  for(String owned:List.of("key-auth","key-auth.internal","platform-call-recorder"))
   assertEquals("CAPABILITY_FORM_REQUIRED",assertThrows(ApiException.class,()->resources.update(actor(),"plugins","ROUTE",route,owned,"any","owned-"+owned,Map.of("enabled",false))).code);
  assertEquals("SUCCEEDED",resources.update(actor(),"plugins","ROUTE",route,"geo-ip",saved.get("configurationVersion").toString(),"disable-geo",Map.of("enabled",false)).get("state"));
  assertEquals(2,writes);
  fixture.f.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor());
  assertEquals(403,assertThrows(ApiException.class,()->resources.update(actor(),"plugins","ROUTE",route,"geo-ip","any","not-admin",Map.of("enabled",true))).status);
  assertEquals(2,writes);
 }

 Map<String,Object> provider(){return Map.of("name","original-provider","version","4","type","openai","protocol","openai/v1","tokens",List.of("fixture-private-key"),"rawConfigs",Map.of("openaiCustomUrl","http://localhost/v1/chat/completions","retryOnFailure",false));}

 @Test void strictProviderStoresItsIntegrationKeyOutsideNativeProviderAndReplaysRegistration() {
  original(null);
  var catalog=fixture.f.ops.catalog;
  String label="集团MaaS平台-大模型";
  var input=Map.<String,Object>of("type","openai","protocol","openai/v1","rawConfigs",
      Map.of("openaiCustomUrl","https://maas.example.test/inference/v1/"));
  var first=resources.create(actor(),"ai-providers","register-strict",null,input,null,
      NativeAiProviderAccess.AddressMode.BASE_URL,CapabilityModels.AuthMode.PASS_THROUGH,"Bearer fixture-integration",label);
  String name=first.get("name").toString();
  String upstream=first.get("upstreamId").toString();
  try {
   assertTrue(name.matches("ai-provider-[a-f0-9]{32}"));
   assertEquals(name,last.get("name"));
   assertEquals(List.of(),last.get("tokens"));
   var raw=GatewayInventory.map(last.get("rawConfigs"));
   assertEquals(label,raw.get("platformDisplayName"));
   assertEquals("Authorization",raw.get("authHeaderKey"));
   assertEquals("https://maas.example.test/inference/v1",raw.get("openaiCustomUrl"));
   assertFalse(CapabilityModels.encode(last).contains("fixture-integration"));
   assertEquals("fixture-integration",NativeServiceCredentials.forUpstream(catalog,upstream));
   var attachment=catalog.upstreamGet(actor(),upstream);
   assertEquals(name,attachment.get("aiProvider"));
   assertEquals(label,attachment.get("name"));
   assertEquals("PASS_THROUGH",attachment.get("authMode"));
   assertDoesNotThrow(()->NativeAiProviderAccess.validateTarget(attachment,CapturePlans.Protocol.MODEL,
       "/inference/v1/chat/completions"));
   assertDoesNotThrow(()->NativeAiProviderAccess.validateTarget(attachment,CapturePlans.Protocol.OPENAI_EMBEDDINGS,
       "/inference/v1/embeddings"));
   assertThrows(ApiException.class,()->NativeAiProviderAccess.validateTarget(attachment,CapturePlans.Protocol.MODEL,
       "/different/v1/chat/completions"));
   assertEquals("AI_PROVIDER_MARKET_AUTH_REQUIRED",assertThrows(ApiException.class,
       ()->NativeAiProviderAccess.protectNativeRoute(catalog,Map.of("upstreams",List.of(Map.of("provider",name))))).code);
   var replay=resources.create(actor(),"ai-providers","register-strict",null,input,null,
       NativeAiProviderAccess.AddressMode.BASE_URL,CapabilityModels.AuthMode.PASS_THROUGH,"Bearer fixture-integration",label);
   assertEquals(name,replay.get("name"));
   assertEquals(upstream,replay.get("upstreamId"));
   assertEquals(1,writes);
   assertEquals("IDEMPOTENCY_CONFLICT",assertThrows(ApiException.class,
       ()->resources.create(actor(),"ai-providers","register-strict",null,input,null,
           NativeAiProviderAccess.AddressMode.BASE_URL,CapabilityModels.AuthMode.PASS_THROUGH,"Bearer fixture-new-key",label)).code);
   assertEquals("IDEMPOTENCY_CONFLICT",assertThrows(ApiException.class,
       ()->resources.create(actor(),"ai-providers","register-strict",null,input,null,
           NativeAiProviderAccess.AddressMode.BASE_URL,CapabilityModels.AuthMode.PASS_THROUGH,"Bearer fixture-integration","其他提供者")).code);
   var view=resources.read(actor(),"ai-providers","GLOBAL","",name);
   assertEquals(label,view.get("displayName"));
   assertTrue(CapabilityModels.encode(resources.list(actor(),"ai-providers","GLOBAL","")).contains(label));
   assertFalse(CapabilityModels.encode(view).contains("fixture-integration"));
   resources.delete(actor(),"ai-providers","GLOBAL","",name,view.get("configurationVersion").toString(),"delete-strict");
   assertEquals(2,writes);
   assertTrue(NativeAiProviderAccess.byProvider(catalog,name).isEmpty());
   assertThrows(ApiException.class,()->new ProductResources(catalog).setUpstreamArchive(actor(),upstream,
       ((Number)catalog.upstreamGet(actor(),upstream).get("version")).longValue(),"restore-invalid",false));
  } finally {
   for(String table:List.of("upstream_retirement","gateway_upstream_source"))
    catalog.db.update("DELETE FROM "+table+" WHERE upstream_id=?",upstream);
   catalog.db.update("DELETE FROM upstream WHERE id=?",upstream);
  }
 }
 @Test void nativeProviderListAndMaskedEditShareTheActualSdkConfiguration(){original(provider());var list=resources.list(actor(),"ai-providers","GLOBAL","");assertTrue(CapabilityModels.encode(list).contains("original-provider"));assertFalse(CapabilityModels.encode(list).contains("fixture-private-key"));var view=resources.read(actor(),"ai-providers","GLOBAL","","original-provider");assertFalse(CapabilityModels.encode(view).contains("fixture-private-key"));var result=resources.update(actor(),"ai-providers","GLOBAL","","original-provider",view.get("configurationVersion").toString(),"save",GatewayInventory.map(view.get("editableConfiguration")));assertEquals("SUCCEEDED",result.get("state"));assertEquals(List.of("fixture-private-key"),last.get("tokens"));assertEquals("4",last.get("version"));assertEquals(1,writes);}
 @Test void staleOriginalAndNonAdminAreRejectedBeforeMutation(){original(provider());var view=resources.read(actor(),"ai-providers","GLOBAL","","original-provider");nativeValue.put("version","5");assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->resources.update(actor(),"ai-providers","GLOBAL","","original-provider",view.get("configurationVersion").toString(),"stale",GatewayInventory.map(view.get("editableConfiguration")))).code);fixture.f.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor());assertThrows(ApiException.class,()->resources.list(actor(),"ai-providers","GLOBAL",""));assertEquals(0,writes);}
 @Test void managedAiEditorUsesImmutablePublicationAndCannotEditProjection(){
  String name=fixture.f.name;var view=resources.read(actor(),"ai-routes","GLOBAL","",name);
  assertEquals(false,view.get("editable"));assertNotNull(view.get("platformConfiguration"));
  var edit=GatewayInventory.map(view.get("editableConfiguration"));
  assertEquals("CAPABILITY_FORM_REQUIRED",assertThrows(ApiException.class,()->resources.update(actor(),"ai-routes","GLOBAL","",name,view.get("configurationVersion").toString(),"managed",edit)).code);
  var catalog=fixture.f.f.catalog;String cap=fixture.f.f.cap;
  String active=fixture.f.f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,cap);
  var snapshot=(CapabilityModels.Snapshot)catalog.revision(actor(),cap,active).get("configuration");
  var inputs=new ArrayList<CapabilityModels.InterfaceInput>();
  for(var iface:snapshot.interfaces()){
   var values=new LinkedHashMap<>(GatewayInventory.map(ConsoleRouteOptions.decodeObject(CapabilityModels.encode(iface))));
   values.remove("interfaceId");values.put("localRateLimit",Map.of("requestsPerMinute",73));
   inputs.add(fixture.f.n.json.convertValue(values,CapabilityModels.InterfaceInput.class));
  }
  var draft=catalog.createRevision(actor(),cap,fixture.f.f.version(),"shared-form",inputs);
  var saved=(CapabilityModels.Snapshot)draft.get("configuration");
  assertEquals(73,saved.interfaces().getFirst().localRateLimit().requestsPerMinute());
  assertEquals(fixture.f.iface,saved.interfaces().getFirst().interfaceId());assertEquals(active,draft.get("publicationBase"));
  assertEquals(0,fixture.f.nativeWrites);
 }
 @Test void directRouteWriteGuardLeavesConsumerAndLifecycleActionsAlone(){
  var ops=fixture.f.ops;String name=fixture.f.name;
  for(String path:List.of("/v1/routes/","/v1/ai/routes/","/v1/mcpServer/")){
   assertEquals("CAPABILITY_FORM_REQUIRED",assertThrows(ApiException.class,()->RetiredNativeConsoleEditGuard.check(ops,"PUT",path+name,Map.of())).code);
   assertDoesNotThrow(()->RetiredNativeConsoleEditGuard.check(ops,"DELETE",path+name,Map.of()));
  }
  assertDoesNotThrow(()->RetiredNativeConsoleEditGuard.check(ops,"PUT","/v1/mcpServer/consumers",Map.of("name",name)));
  assertDoesNotThrow(()->RetiredNativeConsoleEditGuard.check(ops,"PUT","/v1/routes/user-owned",Map.of("name","user-owned")));
 }

 @Test void yamlPluginSecretsAreParsedBeforeRedactionAndPreservedOnSave(){original(Map.of("pluginName","fixture-plugin","version","4","scope","GLOBAL","enabled",true,"rawConfigurations","endpoint: http://localhost\npassword: fixture-plugin-secret\nlimit: 2\n"));var view=resources.read(actor(),"plugins","GLOBAL","","fixture-plugin");assertFalse(CapabilityModels.encode(view).contains("fixture-plugin-secret"));var edit=GatewayInventory.map(view.get("editableConfiguration"));GatewayInventory.map(edit.get("settings")).put("limit",3);resources.update(actor(),"plugins","GLOBAL","","fixture-plugin",view.get("configurationVersion").toString(),"plugin",edit);var parsed=ConsoleResourceConfigurations.settings(last.get("rawConfigurations"));assertEquals("fixture-plugin-secret",parsed.get("password"));assertEquals(3,parsed.get("limit"));}
 @Test void readOnlyManagedPluginAndRelocatedSecretsAreRejected(){var raw=new LinkedHashMap<>(provider());raw.put("readOnly",true);original(raw);var view=resources.read(actor(),"ai-providers","GLOBAL","","original-provider");assertThrows(ApiException.class,()->resources.update(actor(),"ai-providers","GLOBAL","","original-provider",view.get("configurationVersion").toString(),"readonly",GatewayInventory.map(view.get("editableConfiguration"))));var edit=new LinkedHashMap<>(GatewayInventory.map(view.get("editableConfiguration")));edit.put("rawConfigs",Map.of("newSecret",GatewaySafeView.HIDDEN));assertThrows(ApiException.class,()->resources.desired("ai-providers",provider(),edit));assertEquals(0,writes);}
 @Test void uncertainSdkWriteIsDurableAndNotReplayed(){original(provider());failure=true;var view=resources.read(actor(),"ai-providers","GLOBAL","","original-provider");var edit=GatewayInventory.map(view.get("editableConfiguration"));assertThrows(ApiException.class,()->resources.update(actor(),"ai-providers","GLOBAL","","original-provider",view.get("configurationVersion").toString(),"uncertain",edit));assertEquals("NATIVE_WRITE_UNCERTAIN",assertThrows(ApiException.class,()->resources.update(actor(),"ai-providers","GLOBAL","","original-provider",view.get("configurationVersion").toString(),"uncertain",edit)).code);assertEquals(1,writes);}
 @Test void publicKindsAndScopesCannotBecomeArbitraryNativePaths(){assertEquals("/v1/domains/*.example.com/plugin-instances",ConsoleResourceConfigurations.path("plugins","DOMAIN","*.example.com"));assertThrows(ApiException.class,()->ConsoleResourceConfigurations.path("../session","GLOBAL",""));assertThrows(ApiException.class,()->ConsoleResourceConfigurations.path("plugins","ROUTE","../secrets"));assertThrows(ApiException.class,()->ConsoleResourceConfigurations.path("plugins","GLOBAL","unexpected"));assertThrows(ApiException.class,()->ConsoleResourceConfigurations.settings("x: &x {a: 1}\ny: *x"));assertThrows(ApiException.class,()->ConsoleResourceConfigurations.settings("password: one\npassword: two"));}
 @Test void pluginCatalogIncludesAvailableButNotYetConfiguredEntries(){var server=fixture.f.server;server.removeContext("/");server.createContext("/",x->{Object data=x.getRequestURI().getPath().equals("/user/info")?Map.of("name","fixture"):x.getRequestURI().getPath().equals("/v1/wasm-plugins")?List.of(Map.of("name","unused-plugin","title","lang=zh-CN".equals(x.getRequestURI().getRawQuery())?"未配置插件":"Unconfigured plugin")):List.of();byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",data)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});var items=(List<?>)resources.list(actor(),"plugins","GLOBAL","").get("items");var row=items.stream().map(GatewayInventory::map).filter(x->"unused-plugin".equals(x.get("name"))).findFirst().orElseThrow();assertEquals(false,row.get("configured"));assertEquals(true,row.get("editable"));assertEquals("未配置插件",row.get("title"));}
 @Test void wildcardDomainConfigurationUsesSameVersionedSdkWrite(){original(Map.of("name","*.example.com","version","4","enableHttps","off","certIdentifier",""));var view=resources.read(actor(),"domains","GLOBAL","","*.example.com");assertEquals("*.example.com",view.get("name"));var op=resources.update(actor(),"domains","GLOBAL","","*.example.com",view.get("configurationVersion").toString(),"domain",GatewayInventory.map(view.get("editableConfiguration")));assertEquals("SUCCEEDED",op.get("state"));assertEquals("*.example.com",last.get("name"));assertEquals("off",last.get("enableHttps"));assertEquals("4",last.get("version"));}
 @Test void sdkCreateDeleteAndTheirReplaysWriteOnlyOnce(){original(null);var created=resources.create(actor(),"ai-providers","create",provider());assertEquals("SUCCEEDED",created.get("state"));assertEquals(created,resources.create(actor(),"ai-providers","create",provider()));var view=resources.read(actor(),"ai-providers","GLOBAL","","original-provider");String version=view.get("configurationVersion").toString();var removed=resources.delete(actor(),"ai-providers","GLOBAL","","original-provider",version,"delete");assertEquals(removed,resources.delete(actor(),"ai-providers","GLOBAL","","original-provider",version,"delete"));assertEquals(2,writes);assertNull(nativeValue);}
 @Test void duplicateReservedAndMaskedCreationsAreRejected(){original(provider());assertEquals("RESOURCE_ALREADY_EXISTS",assertThrows(ApiException.class,()->resources.create(actor(),"ai-providers","duplicate",provider())).code);var copy=new LinkedHashMap<>(provider());copy.put("name","platform-mine");assertThrows(ApiException.class,()->resources.create(actor(),"ai-providers","reserved",copy));copy.put("name","other");copy.put("tokens",List.of(GatewaySafeView.HIDDEN));assertThrows(ApiException.class,()->resources.create(actor(),"ai-providers","hidden",copy));assertThrows(ApiException.class,()->resources.create(actor(),"plugins","plugin",Map.of()));assertEquals(0,writes);}
 @Test void staleDeleteAndGeneratedProviderDeletionAreRejected(){original(provider());var view=resources.read(actor(),"ai-providers","GLOBAL","","original-provider");nativeValue.put("version","changed");assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->resources.delete(actor(),"ai-providers","GLOBAL","","original-provider",view.get("configurationVersion").toString(),"stale")).code);assertThrows(ApiException.class,()->resources.delete(actor(),"domains","GLOBAL","","higress-default-domain","v","default"));assertThrows(ApiException.class,()->resources.delete(actor(),"ai-providers","GLOBAL","","platform-model-managed","v","generated"));assertEquals(0,writes);}
 @Test void deletingManagedAiRouteUsesBusinessLifecycle(){var view=resources.read(actor(),"ai-routes","GLOBAL","",fixture.f.name);var op=resources.delete(actor(),"ai-routes","GLOBAL","",fixture.f.name,view.get("configurationVersion").toString(),"managed-delete");assertEquals("UNPUBLISH",fixture.f.f.db.queryForObject("SELECT kind FROM capability_job WHERE id=?",String.class,op.get("operationId")));assertEquals(0,fixture.f.nativeWrites);}

 @Test void nativeAiCreationRequiresNativePrefixWithoutChangingManagedExactRouteSupport(){original(null);assertEquals("NATIVE_AI_PATH_TYPE",assertThrows(ApiException.class,()->resources.create(actor(),"ai-routes","exact",Map.of("name","new-ai","pathPredicate",Map.of("matchType","EQUAL","matchValue","/test")))).code);assertEquals(0,writes);assertEquals("EQUAL",GatewayInventory.map(fixture.ai.project(actor(),fixture.f.name).get("pathPredicate")).get("matchType"));}

 @Test void nativeMcpCreationUsesOriginalSdkRootPutAfterAbsenceCheck(){original(null);var result=resources.create(actor(),"mcp-servers","new-mcp",Map.of("name","native-mcp","type","DIRECT_ROUTE"));assertEquals("SUCCEEDED",result.get("state"));assertEquals("PUT",lastMethod);assertEquals("/v1/mcpServer",lastPath);assertEquals(1,writes);}

 @Test void backendTemplateAndCredentialFrameDoNotExposeNativeSecretMappingToTheUi(){original(null);var template=resources.template(actor(),"ai-providers");var config=GatewayInventory.map(template.get("configuration"));assertFalse(config.containsKey("tokens"));var result=resources.create(actor(),"ai-providers","framed","new-provider",config,"private-framed-token");assertEquals("SUCCEEDED",result.get("state"));assertEquals(List.of("private-framed-token"),last.get("tokens"));assertEquals("new-provider",GatewayInventory.map(last.get("rawConfigs")).get("id"));assertFalse(CapabilityModels.encode(result).contains("private-framed-token"));assertFalse(CapabilityModels.encode(resources.read(actor(),"ai-providers","GLOBAL","","new-provider")).contains("private-framed-token"));}
 @Test void conflictingNameFrameAndPluginTemplateAreRejected(){original(null);assertThrows(ApiException.class,()->resources.create(actor(),"domains","conflict","one.example",Map.of("name","two.example"),null));assertThrows(ApiException.class,()->resources.template(actor(),"plugins"));assertEquals(0,writes);}

 @Test void discoveredServicesRetainEndpointFactsWithoutCredentials(){var server=fixture.f.server;server.removeContext("/");server.createContext("/",x->{Object data=x.getRequestURI().getPath().equals("/user/info")?Map.of("name","fixture"):List.of(Map.of("name","actual.dns","port",8443,"protocol","https","version","","endpoints",List.of(Map.of("address","127.0.0.1","port",8443,"token","private-endpoint-token"))));byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",data)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});var view=resources.services(actor());String encoded=CapabilityModels.encode(view);assertTrue(encoded.contains("actual.dns"));assertTrue(encoded.contains("127.0.0.1"));assertFalse(encoded.contains("private-endpoint-token"));assertEquals(true,view.get("readOnly"));fixture.f.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor());assertThrows(ApiException.class,()->resources.services(actor()));}

 @Test void certificateMetadataIsReadableButEmptySaveDoesNotTouchStoredKey(){var original=new LinkedHashMap<String,Object>();original.put("name","test-cert");original.put("version","4");original.put("cert",null);original.put("key",null);original.put("domains",List.of("test.invalid"));original(original);var view=resources.read(actor(),"certificates","GLOBAL","","test-cert");assertTrue(CapabilityModels.encode(view).contains("test.invalid"));assertEquals("SUCCEEDED",resources.update(actor(),"certificates","GLOBAL","","test-cert",view.get("configurationVersion").toString(),"empty-save",GatewayInventory.map(view.get("editableConfiguration"))).get("state"));assertEquals(0,writes);}
 @Test void replacingCertificateRequiresBothPemValuesAndPreservesVersion(){original(Map.of("name","test-cert","version","4"));var view=resources.read(actor(),"certificates","GLOBAL","","test-cert");assertThrows(ApiException.class,()->resources.update(actor(),"certificates","GLOBAL","","test-cert",view.get("configurationVersion").toString(),"missing-key",Map.of("cert","PEM certificate")));resources.update(actor(),"certificates","GLOBAL","","test-cert",view.get("configurationVersion").toString(),"replace",Map.of("cert","PEM certificate","key","PEM private key"));assertEquals("/v1/tls-certificates/test-cert",lastPath);assertEquals("4",last.get("version"));assertEquals("PEM private key",last.get("key"));}

 void globalFixture(){nativeValue=new LinkedHashMap<>(Map.of("apiVersion","v1","kind","ConfigMap","metadata",Map.of("name","higress-config","resourceVersion","7"),"data",Map.of("higress","downstream: {connectionBufferLimits: 32768}\nprovider: {apiKey: fixture-global-secret}\n")));var server=fixture.f.server;server.removeContext("/");server.createContext("/",x->{String path=x.getRequestURI().getPath();Object data=Map.of("name","fixture");if(path.equals(ConsoleSystemConfiguration.PATH)){if(x.getRequestMethod().equals("PUT")){writes++;var payload=GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));assertEquals(Set.of("config"),payload.keySet());assertInstanceOf(String.class,payload.get("config"));last=GatewayInventory.map(new org.yaml.snakeyaml.Yaml().load(payload.get("config").toString()));nativeValue=last;if(failure){x.sendResponseHeaders(503,-1);x.close();return;}}data=new org.yaml.snakeyaml.Yaml().dump(nativeValue);}byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",data)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});}
 @Test void globalConfigurationParsesYamlBeforeRedactionAndPreservesMaskedKeys(){globalFixture();var system=new ConsoleSystemConfiguration(fixture.f.ops);var view=system.read(actor());assertFalse(CapabilityModels.encode(view).contains("fixture-global-secret"));var edit=GatewayInventory.map(view.get("editableConfiguration"));GatewayInventory.map(GatewayInventory.map(GatewayInventory.map(edit.get("data")).get("higress")).get("downstream")).put("connectionBufferLimits",65536);var result=system.write(actor(),view.get("configurationVersion").toString(),"global-edit",edit);assertEquals("SUCCEEDED",result.get("state"));assertTrue(CapabilityModels.encode(last).contains("fixture-global-secret"));assertTrue(CapabilityModels.encode(last).contains("65536"));assertEquals("7",GatewayInventory.map(last.get("metadata")).get("resourceVersion"));system.write(actor(),view.get("configurationVersion").toString(),"global-edit",edit);assertEquals(1,writes);}
 @Test void globalConfigurationRejectsStaleIdentityAndUncertainReplay(){globalFixture();var system=new ConsoleSystemConfiguration(fixture.f.ops);var view=system.read(actor());assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->system.write(actor(),"stale","stale",GatewayInventory.map(view.get("editableConfiguration")))).code);assertThrows(ApiException.class,()->system.write(actor(),view.get("configurationVersion").toString(),"identity",Map.of("metadata",Map.of("name","other"))));var edit=GatewayInventory.map(view.get("editableConfiguration"));GatewayInventory.map(edit.get("data")).put("mesh",Map.of("accessLogFile","/dev/stdout"));failure=true;assertThrows(ApiException.class,()->system.write(actor(),view.get("configurationVersion").toString(),"uncertain",edit));assertEquals("NATIVE_WRITE_UNCERTAIN",assertThrows(ApiException.class,()->system.write(actor(),view.get("configurationVersion").toString(),"uncertain",edit)).code);assertEquals(1,writes);fixture.f.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor());assertThrows(ApiException.class,()->system.read(actor()));}

}
