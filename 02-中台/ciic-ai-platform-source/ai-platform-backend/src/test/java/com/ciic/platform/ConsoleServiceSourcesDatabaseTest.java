package com.ciic.platform;
import java.util.*;import java.nio.charset.StandardCharsets;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true") class ConsoleServiceSourcesDatabaseTest {
 ConsoleRouteWriteDatabaseTest fixture;ConsoleServiceSources sources;Map<String,Object> source,last;int writes;boolean fail;
 @BeforeEach void setup()throws Exception{fixture=new ConsoleRouteWriteDatabaseTest();fixture.setup();sources=new ConsoleServiceSources(fixture.ops);source=new LinkedHashMap<>(Map.of("name","shared-source","version","4","type","dns","domain","localhost","port",18871,"properties",Map.of("refreshInterval",30),"authN",Map.of("password","source-fixture-secret")));fixture.server.removeContext("/");fixture.server.createContext("/",x->{boolean identity=x.getRequestURI().getPath().equals("/user/info");if(Set.of("PUT","POST").contains(x.getRequestMethod())){writes++;last=GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));if(fail){x.sendResponseHeaders(503,-1);x.close();return;}source=new LinkedHashMap<>(last);source.values().removeIf(Objects::isNull);source.put("version","5");}if(x.getRequestMethod().equals("DELETE")){writes++;source=null;}Object value=identity?Map.of("name","fixture"):x.getRequestURI().getPath().equals("/v1/proxy-servers")?List.of(Map.of("name","proxy-one","serverAddress","internal.invalid"),Map.of("name","proxy-two","serverAddress","private.invalid")):source==null?List.of():List.of(source);byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",value)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});}
 @AfterEach void close(){fixture.close();}
 @Test void completeViewPreservesPropertiesAndMasksCredentials(){var view=sources.read(fixture.f.actor,"shared-source");String safe=CapabilityModels.encode(view);assertTrue(safe.contains("refreshInterval"));assertFalse(safe.contains("source-fixture-secret"));assertEquals(view.get("configurationVersion"),GatewayInventory.map(view.get("configuration")).get("version"));}
 @Test void eitherFrontendEditRetainsHiddenCredentialAndUsesNativeVersion(){var view=sources.read(fixture.f.actor,"shared-source");var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("domain","next.localhost");input.put("domainForEdit","next.localhost");input.put("port","18871");var result=sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"source-edit",input);assertEquals("SUCCEEDED",result.get("state"));assertEquals("4",last.get("version"));assertFalse(last.containsKey("domainForEdit"));assertEquals(18871,last.get("port"));assertEquals("source-fixture-secret",GatewayInventory.map(last.get("authN")).get("password"));assertEquals("next.localhost",source.get("domain"));assertEquals(result,sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"source-edit",input));assertEquals(1,writes);}
 @Test void staleVersionsAndNonAdminsCannotWrite(){var view=sources.read(fixture.f.actor,"shared-source");source.put("domain","changed.localhost");assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"stale",GatewayInventory.map(view.get("configuration")))).code);fixture.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",fixture.f.actor);assertThrows(ApiException.class,()->sources.read(fixture.f.actor,"shared-source"));assertEquals(0,writes);}
 @Test void unrelatedBridgeChangesDoNotInvalidateThisSourceButActualSourceChangesDo(){
  var view=sources.read(fixture.f.actor,"shared-source");String version=view.get("configurationVersion").toString();
  source.put("version","new-bridge-revision");assertEquals(version,sources.read(fixture.f.actor,"shared-source").get("configurationVersion"));
  var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("domain","next.localhost");
  sources.update(fixture.f.actor,"shared-source",version,"after-unrelated-bridge-change",input);assertEquals("new-bridge-revision",last.get("version"));assertEquals("next.localhost",source.get("domain"));
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",version,"stale-after-real-change",input)).code);
 }
 @Test void generatedSourcesAndUncertainMutationsCannotBeOverwritten(){assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"platform-generated","v","generated",Map.of())).code);var view=sources.read(fixture.f.actor,"shared-source");fail=true;assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"uncertain",GatewayInventory.map(view.get("configuration"))));assertEquals("NATIVE_WRITE_UNCERTAIN",assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"uncertain",GatewayInventory.map(view.get("configuration")))).code);assertEquals(1,writes);}
 @Test void createThenDeleteUsesDurableReplayAndPreservesOtherTargets(){var input=Map.<String,Object>of("name","new-shared-source","type","dns","domain","localhost","port",18873);var created=sources.create(fixture.f.actor,"create",input);assertEquals("SUCCEEDED",created.get("state"));assertEquals(1,writes);assertEquals(created,sources.create(fixture.f.actor,"create",input));assertEquals(1,writes);var view=sources.read(fixture.f.actor,"new-shared-source");String version=view.get("configurationVersion").toString();var deleted=sources.delete(fixture.f.actor,"new-shared-source",version,"delete");assertEquals("SUCCEEDED",deleted.get("state"));assertEquals(2,writes);assertEquals(deleted,sources.delete(fixture.f.actor,"new-shared-source",version,"delete"));assertEquals(2,writes);assertEquals("NOT_FOUND",assertThrows(ApiException.class,()->sources.read(fixture.f.actor,"new-shared-source")).code);}
 @Test void duplicateNameAndStaleDeleteNeverReachNativeWriter(){assertEquals("SOURCE_ALREADY_EXISTS",assertThrows(ApiException.class,()->sources.create(fixture.f.actor,"duplicate",Map.of("name","shared-source","type","dns"))).code);assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->sources.delete(fixture.f.actor,"shared-source","stale","delete")).code);assertEquals(0,writes);}
 @Test void businessDisplayNameSurvivesNativeIdentifierAndReplay(){
  source=null;
  String actor=fixture.f.actor,label="集团MaaS服务";
  var input=Map.<String,Object>of("type","dns","domain","example.test","port",443,"protocol","https");
  var result=sources.create(actor,"create-chinese-display",input,label);
  String name=result.get("sourceName").toString();
  assertTrue(name.matches("service-[a-f0-9]{32}"));
  assertEquals(name,source.get("name"));
  assertFalse(source.containsKey("displayName"));
  assertEquals(result,sources.create(actor,"create-chinese-display",input,label));
  assertEquals(1,writes);
  assertEquals("SOURCE_ALREADY_EXISTS",assertThrows(ApiException.class,()->sources.create(actor,"new-request",input,label)).code);
  assertEquals(label,sources.visible(actor).getFirst().get("displayName"));
  var view=sources.read(actor,name);
  assertEquals(label,view.get("displayName"));
  sources.delete(actor,name,view.get("configurationVersion").toString(),"delete-chinese-display");
  assertEquals(name,sources.displayName(name));
 }
 @Test void aSingleCreateSavesOneSelectablePassThroughAccessAndReplaysSafely(){
  source=null;
  var input=Map.<String,Object>of("type","dns","domain","example.test","port",443,"protocol","https");
  var access=new ConsoleServiceSources.Access(CapabilityModels.AuthMode.PASS_THROUGH,"Bearer synthetic-maas-check");
  var actor=fixture.f.actor;
  var receipt=sources.create(actor,"create-with-access",input,"集团MaaS服务",access);
  var name=receipt.get("sourceName").toString();
  assertEquals(1,writes);
  assertFalse(CapabilityModels.encode(last).contains("synthetic-maas-check"));
  assertEquals(receipt,sources.create(actor,"create-with-access",input,"集团MaaS服务",access));
  assertEquals(1,writes);
  assertEquals("IDEMPOTENCY_CONFLICT",assertThrows(ApiException.class,()->sources.create(actor,"create-with-access",input,
    "集团MaaS服务",new ConsoleServiceSources.Access(CapabilityModels.AuthMode.PASS_THROUGH,"Bearer another-key"))).code);
  var ids=fixture.f.db.queryForList("SELECT upstream_id FROM gateway_upstream_source WHERE source_name=?",String.class,name);
  assertEquals(1,ids.size());
  var id=ids.getFirst();
  var saved=fixture.f.catalog.upstreamGet(actor,id);
  assertEquals("集团MaaS服务",saved.get("name"));
  assertEquals("PASS_THROUGH",saved.get("authMode"));
  assertEquals("synthetic-maas-check",NativeServiceCredentials.forUpstream(fixture.f.catalog,id));
  assertFalse(CapabilityModels.encode(saved).contains("synthetic-maas-check"));
 }
 @Test void invalidKeyLeavesTheServiceDirectoryUntouched(){
  source=null;
  var input=Map.<String,Object>of("type","dns","domain","example.test","port",443,"protocol","https");
  var access=new ConsoleServiceSources.Access(CapabilityModels.AuthMode.PASS_THROUGH,"invalid-key");
  assertEquals(422,assertThrows(ApiException.class,()->sources.create(fixture.f.actor,"invalid-key",input,"invalid-service",access)).status);
  assertEquals(0,writes);
  assertNull(source);
 }
 @Test void aFailedAccessSaveRemovesOnlyTheNewNativeSource(){
  source=null;
  var actor=fixture.f.actor;
  String name="registered-source", idem="retry-after-access-failure";
  String commandId=fixture.f.vault.fingerprint(actor+":source:"+name+":"+idem);
  fixture.f.catalog.upstream(actor,new CapabilityModels.UpstreamInput("another service","localhost",443,"HTTPS",
    CapabilityModels.AuthMode.GATEWAY_ONLY,null),"source-registration:create:"+commandId);
  var input=Map.<String,Object>of("name",name,"type","dns","domain","example.test","port",443,"protocol","https");
  var access=new ConsoleServiceSources.Access(CapabilityModels.AuthMode.PASS_THROUGH,"Bearer synthetic-maas-check");
  assertEquals("SOURCE_CREATE_ROLLED_BACK",assertThrows(ApiException.class,()->sources.create(actor,idem,input,name,access)).code);
  assertNull(source);
  assertEquals(2,writes);
  assertEquals(0,fixture.f.db.queryForObject("SELECT COUNT(*) FROM gateway_source_owner WHERE source_name=?",Integer.class,name));
  assertEquals(0,fixture.f.db.queryForObject("SELECT COUNT(*) FROM gateway_upstream_source WHERE source_name=?",Integer.class,name));
  assertEquals("ROLLED_BACK",fixture.f.db.queryForObject("SELECT state FROM console_native_attempt WHERE id=?",String.class,commandId));
  assertEquals("SUCCEEDED",sources.create(actor,"another-attempt",input,name,access).get("state"));
 }
 @Test void nativeFormCanRecreateAndDeleteTheSameSource(){
  source=null;var controller=new NativeConsoleBridgeController(fixture.ops,sources,null,null,null,null,null,null);String actor=fixture.f.actor;
  var input=Map.<String,Object>of("name","new-shared-source","type","dns","domain","localhost","port",18873);
  for(int i=0;i<2;i++){
   assertEquals(200,controller.sourceNative(actor,new NativeConsoleBridgeController.Dispatch("POST","/v1/service-sources",input)).getStatusCode().value());assertEquals("new-shared-source",source.get("name"));
   assertEquals(200,controller.sourceNative(actor,new NativeConsoleBridgeController.Dispatch("DELETE","/v1/service-sources/new-shared-source",null)).getStatusCode().value());assertNull(source);
  }
  assertEquals(4,writes);
 }
 @Test void nativeFormRepeatsAnEditWhenTheSameOriginalStateReturns(){
  var controller=new NativeConsoleBridgeController(fixture.ops,sources,null,null,null,null,null,null);String actor=fixture.f.actor;
  var original=new LinkedHashMap<>(source);var input=new LinkedHashMap<>(GatewayInventory.map(sources.read(actor,"shared-source").get("configuration")));input.put("domain","next.localhost");
  var edit=new NativeConsoleBridgeController.Dispatch("PUT","/v1/service-sources/shared-source",input);
  assertEquals(200,controller.sourceNative(actor,edit).getStatusCode().value());assertEquals("next.localhost",source.get("domain"));
  source=new LinkedHashMap<>(original);
  assertEquals(200,controller.sourceNative(actor,edit).getStatusCode().value());assertEquals("next.localhost",source.get("domain"));assertEquals(2,writes);
 }

 @Test void generatedSourceHasRealEditorAndPreservesItsName(){source.put("name","platform-generated");var view=sources.read(fixture.f.actor,"platform-generated");assertEquals(true,view.get("editable"));var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("domain","127.0.0.1");sources.update(fixture.f.actor,"platform-generated",view.get("configurationVersion").toString(),"generated-edit",input);assertEquals("127.0.0.1",source.get("domain"));assertEquals("platform-generated",source.get("name"));assertEquals("source-fixture-secret",GatewayInventory.map(source.get("authN")).get("password"));}
 @Test void mainDirectoryAndNativeSourceListUseSameActualObjects(){var visible=sources.visible(fixture.f.actor);assertEquals(1,visible.size());assertEquals("shared-source",visible.getFirst().get("name"));fixture.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",fixture.f.actor);assertTrue(sources.visible(fixture.f.actor).isEmpty());fixture.f.db.update("INSERT INTO gateway_source_owner(source_name,owner_id) VALUES(?,?)","shared-source",fixture.f.actor);assertEquals(1,sources.visible(fixture.f.actor).size());assertEquals(true,sources.read(fixture.f.actor,"shared-source").get("editable"));}
 @Test void proxyChoicesContainOnlyNamesAndRequireAnActiveAccount(){var bridge=new ProxyBridgeFixture();bridge.proxies(Map.of("name","proxy-two","serverAddress","private.invalid"),Map.of("name","proxy-one","serverAddress","internal.invalid"));sources=new ConsoleServiceSources(bridge.market(fixture.ops));assertEquals(List.of("proxy-one","proxy-two"),sources.proxyNames(fixture.f.actor));fixture.f.db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",fixture.f.actor);assertThrows(ApiException.class,()->sources.proxyNames(fixture.f.actor));}
 @Test void sourceProxyChangesUseTheSharedNativeConfiguration(){
  source.put("protocol","https");source.put("port",443);source.put("proxyName","proxy-one");assertEquals("proxy-one",sources.visible(fixture.f.actor).getFirst().get("proxyName"));var view=sources.read(fixture.f.actor,"shared-source");assertEquals("proxy-one",GatewayInventory.map(view.get("configuration")).get("proxyName"));
  var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("proxyName","proxy-two");sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"proxy-edit",input);
  assertEquals("proxy-two",source.get("proxyName"));assertEquals("source-fixture-secret",GatewayInventory.map(source.get("authN")).get("password"));
  var latest=sources.read(fixture.f.actor,"shared-source");var cleared=new LinkedHashMap<>(GatewayInventory.map(latest.get("configuration")));cleared.put("proxyName",null);sources.update(fixture.f.actor,"shared-source",latest.get("configurationVersion").toString(),"proxy-clear",cleared);
  assertNull(source.get("proxyName"));assertEquals(2,writes);
 }
 @Test void unsupportedProxySettingsCannotBeIntroducedOrActivated(){
  source.put("protocol","http");var first=sources.read(fixture.f.actor,"shared-source");var input=new LinkedHashMap<>(GatewayInventory.map(first.get("configuration")));input.put("proxyName","proxy-one");
  assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",first.get("configurationVersion").toString(),"unsupported-proxy",input));assertEquals(0,writes);
  assertThrows(ApiException.class,()->sources.create(fixture.f.actor,"unsupported-create",Map.of("name","another-source","type","static","protocol","https","proxyName","proxy-one")));assertEquals(0,writes);
  source.put("protocol","https");source.put("port",443);source.put("proxyName","proxy-one");var current=sources.read(fixture.f.actor,"shared-source");var changed=new LinkedHashMap<>(GatewayInventory.map(current.get("configuration")));changed.put("protocol","http");
  assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",current.get("configurationVersion").toString(),"unsupported-protocol",changed));assertEquals(0,writes);
  var multiple=new LinkedHashMap<>(GatewayInventory.map(current.get("configuration")));multiple.put("domain","one.invalid,two.invalid");assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",current.get("configurationVersion").toString(),"multiple-proxy-targets",multiple));assertEquals(0,writes);
  var wrongPort=new LinkedHashMap<>(GatewayInventory.map(current.get("configuration")));wrongPort.put("port",8443);assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"shared-source",current.get("configurationVersion").toString(),"proxy-wrong-port",wrongPort));assertEquals(0,writes);
 }
 @Test void preexistingUnsupportedProxyIsPreservedOnUnrelatedEditAndCanBeCleared(){
  source.put("protocol","http");source.put("proxyName","proxy-one");var view=sources.read(fixture.f.actor,"shared-source");var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("properties",Map.of("refreshInterval",60));
  sources.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"preserve-old-proxy",input);assertEquals("proxy-one",source.get("proxyName"));
  var latest=sources.read(fixture.f.actor,"shared-source");var cleared=new LinkedHashMap<>(GatewayInventory.map(latest.get("configuration")));cleared.put("proxyName",null);sources.update(fixture.f.actor,"shared-source",latest.get("configurationVersion").toString(),"clear-old-proxy",cleared);assertNull(source.get("proxyName"));assertEquals(2,writes);
 }
 @Test void nativeModelSourceUpdatesItsProviderWithoutRewritingUrlOrCredential(){
  source.put("name","llm-sample.internal");source.put("protocol","https");source.put("port",443);
  var provider=new LinkedHashMap<String,Object>();provider.put("name","sample");provider.put("type","openai");provider.put("protocol","openai/v1");provider.put("tokens",List.of("synthetic-provider-token"));provider.put("rawConfigs",Map.of("openaiCustomUrl","https://localhost/v1/chat/completions","retryOnFailure",false));
  fixture.server.removeContext("/");fixture.server.createContext("/",x->{String path=x.getRequestURI().getPath();boolean isProvider=path.equals("/v1/ai/providers/sample");if(isProvider&&"PUT".equals(x.getRequestMethod())){writes++;provider.clear();provider.putAll(GatewayInventory.map(ConsoleRouteOptions.decodeObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8))));source.put("proxyName",provider.get("proxyName"));source.put("version",Integer.toString(4+writes));}Object value=path.equals("/user/info")?Map.of("name","fixture"):isProvider?provider:List.of(source);byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",value)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});
  var view=sources.read(fixture.f.actor,"llm-sample.internal");assertEquals(true,view.get("proxyEditable"));var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("proxyName","proxy-one");sources.update(fixture.f.actor,"llm-sample.internal",view.get("configurationVersion").toString(),"provider-proxy-add",input);
  assertEquals("proxy-one",source.get("proxyName"));assertEquals(List.of("synthetic-provider-token"),provider.get("tokens"));assertEquals("https://localhost/v1/chat/completions",GatewayInventory.map(provider.get("rawConfigs")).get("openaiCustomUrl"));
  var latest=sources.read(fixture.f.actor,"llm-sample.internal");var cleared=new LinkedHashMap<>(GatewayInventory.map(latest.get("configuration")));cleared.put("proxyName",null);sources.update(fixture.f.actor,"llm-sample.internal",latest.get("configurationVersion").toString(),"provider-proxy-clear",cleared);assertNull(source.get("proxyName"));assertEquals(List.of("synthetic-provider-token"),provider.get("tokens"));assertEquals(2,writes);
 }
 @Test void modelSourceProxyIsProtectedWhenItsProviderCannotBeEdited(){
  source.put("name","llm-missing.internal");source.put("protocol","https");source.put("port",443);fixture.server.removeContext("/");fixture.server.createContext("/",x->{String path=x.getRequestURI().getPath();if(path.equals("/v1/ai/providers/missing")){x.sendResponseHeaders(404,-1);x.close();return;}if("PUT".equals(x.getRequestMethod()))writes++;Object value=path.equals("/user/info")?Map.of("name","fixture"):List.of(source);byte[] bytes=CapabilityModels.encode(Map.of("success",true,"data",value)).getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();});
  var view=sources.read(fixture.f.actor,"llm-missing.internal");assertEquals(false,view.get("proxyEditable"));var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("proxyName","proxy-one");assertEquals("PROVIDER_PROXY_EDIT_UNAVAILABLE",assertThrows(ApiException.class,()->sources.update(fixture.f.actor,"llm-missing.internal",view.get("configurationVersion").toString(),"missing-provider",input)).code);assertEquals(0,writes);
 }
 @Test void runtimeSourceOverrideDoesNotRewriteImmutableRegistration(){String up=fixture.f.up;String host=fixture.f.db.queryForObject("SELECT host FROM upstream WHERE id=?",String.class,up);String name="platform-upstream-"+up.replace("-","");GatewaySourceRuntime.save(fixture.n,fixture.f.actor,name,Map.of("name",name,"type","dns","domain","127.0.0.1","port",18899,"protocol","http"));var effective=GatewaySourceRuntime.upstream(fixture.n,up);assertEquals("127.0.0.1",effective.get("host"));assertEquals(18899,((Number)effective.get("port")).intValue());assertEquals(host,fixture.f.db.queryForObject("SELECT host FROM upstream WHERE id=?",String.class,up));assertEquals("127.0.0.1",fixture.f.catalog.upstreamGet(fixture.f.actor,up).get("host"));}

 @Test void registeringGeneratedSourceCannotChangeItsRuntimePolicyIdentity(){String id=fixture.f.up;String name="platform-upstream-"+id.replace("-","");String other=fixture.f.catalog.upstream(fixture.f.actor,new CapabilityModels.UpstreamInput("registered alias","localhost",18871,"HTTP",CapabilityModels.AuthMode.GATEWAY_ONLY,null),"alias-registration").get("upstreamId").toString();fixture.f.db.update("INSERT INTO gateway_upstream_source(upstream_id,source_name,created_by) VALUES(?,?,?)",other,name,fixture.f.actor);assertEquals(GatewaySourceRuntime.upstreamKey(id),GatewaySourceRuntime.key(fixture.n,name));}

 @Test void aKnownReferenceFailureRestoresTheSourceAndRetainsFailureJournal(){var failing=new ConsoleServiceSources(fixture.ops){@Override void applyReferences(String actor,String operation,List<ConsoleSourceRetarget.Change> changes){throw new ApiException(503,"SYNTHETIC_REFERENCE_FAILURE","local test only");}};var view=failing.read(fixture.f.actor,"shared-source");var input=new LinkedHashMap<>(GatewayInventory.map(view.get("configuration")));input.put("port",18872);input.put("sni",null);assertEquals("SOURCE_UPDATE_ROLLED_BACK",assertThrows(ApiException.class,()->failing.update(fixture.f.actor,"shared-source",view.get("configurationVersion").toString(),"reference-failure",input)).code);assertEquals(18871,((Number)source.get("port")).intValue());assertEquals("source-fixture-secret",GatewayInventory.map(source.get("authN")).get("password"));assertEquals(2,writes);assertEquals("ROLLED_BACK",fixture.f.db.queryForObject("SELECT state FROM console_native_attempt WHERE actor_id=? AND route_name='source:shared-source'",String.class,fixture.f.actor));}

}
