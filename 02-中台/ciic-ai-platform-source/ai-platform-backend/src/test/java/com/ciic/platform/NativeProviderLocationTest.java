package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeProviderLocationTest {
 private static final String URL="https://model.example.invalid/v1/chat/completions";
 private static final Map<String,Object> ENTRY=Map.of("id","llm-example","type","openai","openaiCustomUrl",URL,"apiTokens",List.of("fixture-secret"));
 private static final Map<String,Object> FORM=Map.of("name","llm-example","type","openai","rawConfigs",Map.of("openaiCustomUrl",URL));
 private static Map<String,Object> object(String namespace,List<?> entries){
  return Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",
   Map.of("name",NativeProviderLocation.NAME,"namespace",namespace,"uid","plugin-uid","labels",Map.of(
    "higress.io/internal","true","higress.io/resource-definer","higress","higress.io/wasm-plugin-built-in","true","higress.io/wasm-plugin-name","ai-proxy")),
   "spec",Map.of("defaultConfig",Map.of("providers",entries)));
 }
 @Test void reportsOnlyConfirmedNativeLocationWithoutUrlOrCredentials(){
  assertEquals(Map.of("kind","WasmPlugin","namespace","gateway","name","ai-proxy.internal","scope","模型提供者","entry","llm-example"),
   NativeProviderLocation.from("gateway",object("gateway",List.of(ENTRY))).locate(FORM).orElseThrow());
 }
 @Test void cannotInferLocationFromAmbiguousOrWrongNamespacePlugin(){
  assertTrue(NativeProviderLocation.from("gateway",object("other",List.of(ENTRY))).locate(FORM).isEmpty());
  assertTrue(NativeProviderLocation.from("gateway",object("gateway",List.of(ENTRY,ENTRY))).locate(FORM).isEmpty());
  assertTrue(NativeProviderLocation.from("gateway",null).locate(FORM).isEmpty());
 }
 @Test void doesNotReportLocationForPublishedProjectionOrMismatchedEndpoint(){
  var lookup=NativeProviderLocation.from("gateway",object("gateway",List.of(ENTRY)));
  var provider=new LinkedHashMap<>(FORM);
  provider.put("platformManaged",true);
  assertTrue(lookup.locate(provider).isEmpty());
  provider.remove("platformManaged");
  provider.put("rawConfigs",Map.of("openaiCustomUrl",URL+"-edited"));
  assertTrue(lookup.locate(provider).isEmpty());
 }
}
