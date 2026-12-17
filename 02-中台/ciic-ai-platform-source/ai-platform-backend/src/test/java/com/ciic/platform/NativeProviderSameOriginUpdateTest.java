package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.GatewayInventory.map;

class NativeProviderSameOriginUpdateTest {
 private static final String ID="provider-a", URL="https://model.example.invalid/v1/chat/completions";
 private static final Map<String,Object> ENTRY=Map.of("id",ID,"type","openai","protocol","openai",
     "openaiCustomUrl",URL,"apiTokens",List.of("synthetic-fixture"));
 private static final Map<String,Object> SIBLING=Map.of("id","provider-b","unsupportedFutureField",List.of(1,2,3));
 private static final Map<String,Object> SOURCE=Map.of("name","llm-"+ID+".internal","type","dns","protocol","https",
     "domain","model.example.invalid","port",443);

 private static class Gateway extends CapabilityNativeAdapter {
  Map<String,Object> plugin,bridge;
  int writes;
  boolean replaceAfterPut;
  Gateway(){
   super(null,new NativeCaptureConfiguration(false,""),false,"","");
   plugin=copy(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of(
       "name",NativeProviderLocation.NAME,"namespace",connection.namespace,"uid","plugin-uid","resourceVersion","10",
       "labels",Map.of("higress.io/internal","true","higress.io/resource-definer","higress","higress.io/wasm-plugin-built-in","true",
           "higress.io/wasm-plugin-name","ai-proxy","higress.io/wasm-plugin-version","2.0.3")),
       "spec",Map.of("defaultConfig",Map.of("providers",List.of(ENTRY,SIBLING),"unchanged",true),"defaultConfigDisable",false)));
   bridge=copy(Map.of("apiVersion","networking.higress.io/v1","kind","McpBridge","metadata",Map.of(
       "name",connection.bridgeName,"namespace",connection.namespace,"uid","bridge-uid","resourceVersion","20"),
       "spec",Map.of("registries",List.of(SOURCE))));
  }
  @Override Map<String,Object> request(String path,String method,Object body){
   assertEquals("GET",method);
   return copy(path.equals(connection.bridge())?bridge:plugin);
  }
  @Override Map<String,Object> updateProviderEndpoint(NativeProviderSameOriginUpdate.Plan plan){
   var body=plan.replacement();
   assertTrue(NativeOpenAiProviders.sameRevision(plugin,body));
   writes++;
   plugin=copy(map(body));map(plugin.get("metadata")).put("resourceVersion","11");
   var result=copy(plugin);
   if(replaceAfterPut)map(plugin.get("metadata")).put("resourceVersion","12");
   return result;
  }
  NativeOpenAiProviders.Snapshot snapshot(){
   var sources=new NativeServiceSources(this).snapshot(copy(bridge));
   return new NativeOpenAiProviders.Snapshot(copy(plugin),sources,Map.of(ID,NativeOpenAiProviders.project(ENTRY,SOURCE)));
  }
 }
 private static Map<String,Object> form(String address){
  var form=NativeOpenAiProviders.project(ENTRY,SOURCE);var entry=new LinkedHashMap<>(ENTRY);
  entry.put("openaiCustomUrl",address);form.put("rawConfigs",entry);return form;
 }
 @Test void changesOnlySelectedPathAndDoesNotRewriteBridgeOrCredential(){
  var api=new Gateway();var store=new NativeProviderSameOriginUpdate(api);var snapshot=api.snapshot();
  String next=URL+"/next";
  var plan=store.prepare(snapshot,ID,form(next));store.apply(plan);
  assertEquals(1,api.writes);assertEquals(snapshot.sources().document(),api.bridge);
  var entries=NativeOpenAiProviders.entries(api.connection.namespace,api.plugin);
  assertEquals(next,entries.get(ID).get("openaiCustomUrl"));
  assertEquals(ENTRY.get("apiTokens"),entries.get(ID).get("apiTokens"));
  assertEquals(SIBLING,entries.get("provider-b"));
  assertTrue(Boolean.TRUE.equals(map(map(api.plugin.get("spec")).get("defaultConfig")).get("unchanged")));
 }
 @Test void staleBridgeOrRecreatedPluginStopsBeforeAnyWrite(){
  for(var change:List.of("bridge","plugin")){
   var api=new Gateway();var store=new NativeProviderSameOriginUpdate(api);
   var plan=store.prepare(api.snapshot(),ID,form(URL+"/next"));
   if(change.equals("bridge"))map(api.bridge.get("metadata")).put("resourceVersion","21");
   else map(api.plugin.get("metadata")).put("uid","different-plugin");
   assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,()->store.apply(plan)).code);
   assertEquals(0,api.writes);
  }
 }
 @Test void laterNativeChangeNeverLeadsToBlindRestore(){
  var api=new Gateway();var store=new NativeProviderSameOriginUpdate(api);api.replaceAfterPut=true;
  var plan=store.prepare(api.snapshot(),ID,form(URL+"/next"));
  assertEquals("NATIVE_PROVIDER_WRITE_UNCONFIRMED",assertThrows(ApiException.class,()->store.apply(plan)).code);
  assertEquals(1,api.writes);
 }
 @Test void rotatesCredentialsOnlyAtTheSameProviderAndKeepsTheSourceUnchanged(){
  var api=new Gateway();var store=new NativeProviderSameOriginUpdate(api);var snapshot=api.snapshot();
  var desired=form(URL);var replacement=List.of("replacement-fixture-1","replacement-fixture-2");
  desired.put("tokens",replacement);
  store.apply(store.prepare(snapshot,ID,desired));
  var entries=NativeOpenAiProviders.entries(api.connection.namespace,api.plugin);
  assertEquals(1,api.writes);
  assertEquals(replacement,entries.get(ID).get("apiTokens"));
  assertEquals(URL,entries.get(ID).get("openaiCustomUrl"));
  assertEquals(SIBLING,entries.get("provider-b"));
  assertEquals(snapshot.sources().document(),api.bridge);
 }
 @Test void rejectsConflictingRawCredentialOrInvalidReplacementWithoutWriting(){
  var api=new Gateway();var store=new NativeProviderSameOriginUpdate(api);var snapshot=api.snapshot();
  for(Object value:List.of(List.of(),List.of(""),List.of("a b"),List.of(123),List.of(GatewaySafeView.HIDDEN),"not-a-list")){
   var desired=form(URL);desired.put("tokens",value);
   assertThrows(ApiException.class,()->store.prepare(snapshot,ID,desired));
  }
  var conflicting=form(URL);map(conflicting.get("rawConfigs")).put("apiTokens",List.of("substitution"));
  assertThrows(ApiException.class,()->store.prepare(snapshot,ID,conflicting));
  assertEquals(0,api.writes);
 }
 @Test void rejectsOriginAndInvalidUrlChangesButAcceptsNoOp(){
  var api=new Gateway();var store=new NativeProviderSameOriginUpdate(api);var snapshot=api.snapshot();
  assertEquals("NATIVE_PROVIDER_ORIGIN_NOT_MIGRATED",assertThrows(ApiException.class,
      ()->store.prepare(snapshot,ID,form(URL.replace("model.example.invalid","another.example.invalid")))).code);
  assertThrows(ApiException.class,()->store.prepare(snapshot,ID,form(URL+"?secret=synthetic-query")));
  var noop=store.prepare(snapshot,ID,form(URL));assertFalse(noop.changed());store.apply(noop);assertEquals(0,api.writes);
 }
}
