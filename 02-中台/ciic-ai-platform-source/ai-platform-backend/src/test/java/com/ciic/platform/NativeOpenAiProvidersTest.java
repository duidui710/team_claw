package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeOpenAiProvidersTest {
 private static final Map<String,Object> ENTRY=Map.of("id","model-test","type","openai","protocol","openai",
   "openaiCustomUrl","https://model.example.invalid:8443/v1/chat/completions","apiTokens",List.of("synthetic-value"));
 private static final Map<String,Object> SOURCE=Map.of("name","llm-model-test.internal","type","dns","protocol","https",
   "domain","model.example.invalid","port",8443,"proxyName","egress");
 private static Map<String,Object> plugin(String ns,String version,Object entries){
  return Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",
   Map.of("name",NativeProviderLocation.NAME,"namespace",ns,"uid","native-uid","resourceVersion","1","labels",Map.of(
    "higress.io/internal","true","higress.io/resource-definer","higress","higress.io/wasm-plugin-built-in","true",
    "higress.io/wasm-plugin-name","ai-proxy","higress.io/wasm-plugin-version",version)),
   "spec",Map.of("defaultConfig",Map.of("providers",entries)));
 }
 @Test void projectsOnlyValidatedEntryAndMcpBridgeCombination(){
  var entries=NativeOpenAiProviders.entries("ns",plugin("ns","2.0.3",List.of(ENTRY)));
  var form=NativeOpenAiProviders.project(entries.get("model-test"),SOURCE);
  assertEquals("model-test",form.get("name"));
  assertEquals("openai/v1",form.get("protocol"));
  assertEquals("egress",form.get("proxyName"));
  assertEquals(ENTRY,form.get("rawConfigs"));
  assertFalse(GatewaySafeView.value("configuration",form).toString().contains("synthetic-value"));
 }
 @Test void rejectsDifferentIdentityVersionAndDuplicateEntries(){
  assertTrue(NativeOpenAiProviders.entries("ns",null).isEmpty());
  assertTrue(NativeOpenAiProviders.entries("ns",plugin("ns","2.0.3",List.of())).isEmpty());
  for(var resource:List.of(plugin("other","2.0.3",List.of(ENTRY)),plugin("ns","2.0.4",List.of(ENTRY)),
                          plugin("ns","2.0.3",List.of(ENTRY,ENTRY)),plugin("ns","2.0.3",Map.of())))
   assertEquals("NATIVE_PROVIDER_CONTRACT_UNVERIFIED",assertThrows(ApiException.class,
      ()->NativeOpenAiProviders.entries("ns",resource)).code);
 }
 @Test void rejectsReadAcrossRevisionOrIdentityChange(){
  var before=plugin("ns","2.0.3",List.of(ENTRY));
  assertTrue(NativeOpenAiProviders.sameRevision(before,before));
  assertFalse(NativeOpenAiProviders.sameRevision(before,null));
  var after=new LinkedHashMap<>(before);var metadata=new LinkedHashMap<>(GatewayInventory.map(before.get("metadata")));
  after.put("metadata",metadata);metadata.put("resourceVersion","2");
  assertFalse(NativeOpenAiProviders.sameRevision(before,after));
  metadata.put("resourceVersion","1");metadata.put("uid","same-name-new-object");
  assertFalse(NativeOpenAiProviders.sameRevision(before,after));
 }
 @Test void doesNotQuietlyMergeAnUnrelatedOrMissingGeneratedSource(){
  var changed=new LinkedHashMap<>(SOURCE);changed.put("port",443);
  for(Map<String,Object> source:List.of(changed,Map.<String,Object>of()))
   assertEquals("NATIVE_PROVIDER_SOURCE_MISMATCH",assertThrows(ApiException.class,
     ()->NativeOpenAiProviders.project(ENTRY,source)).code);
 }
 @Test void rejectsConfigurationsOutsideVerifiedReadContract(){
  for(var input:Map.of("type","azure", "openaiCustomUrls",List.of("other"),"failover",Map.of(),
                        "openaiCustomUrl","https://model.example.invalid/?token=synthetic-value").entrySet()){
   var changed=new LinkedHashMap<>(ENTRY);changed.put(input.getKey(),input.getValue());
   var error=assertThrows(ApiException.class,()->NativeOpenAiProviders.project(changed,SOURCE));
   assertEquals("NATIVE_PROVIDER_CONTRACT_UNVERIFIED",error.code);
   assertFalse(error.getMessage().contains("synthetic-value"));
  }
 }
}
