package com.ciic.platform;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static com.ciic.platform.CapturePlans.Protocol.*;
import static com.ciic.platform.NativeAiProviderAccess.AddressMode.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeAiProviderAccessTest {
 @Test void baseUsesTheProtocolSuffixAndKeepsTheProviderPrefix() {
  var address=NativeAiProviderAccess.parse("https://maas.example.test/api/v2/",BASE_URL);
  assertEquals("https://maas.example.test/api/v2",address.url());
  assertEquals(443,address.port());
  assertEquals("/api/v2/chat/completions",NativeAiProviderAccess.routePath(address.mode(),address.path(),MODEL));
  assertEquals("/api/v2/embeddings",NativeAiProviderAccess.routePath(address.mode(),address.path(),OPENAI_EMBEDDINGS));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.routePath(address.mode(),address.path(),HTTP));
 }

 @Test void fullAddressCanOnlyBeUsedForItsProtocol() {
  var address=NativeAiProviderAccess.parse("http://maas.example.test:8080/api/v1/embeddings",ENDPOINT);
  assertEquals(8080,address.port());
  assertEquals("/api/v1/embeddings",NativeAiProviderAccess.routePath(address.mode(),address.path(),OPENAI_EMBEDDINGS));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.routePath(address.mode(),address.path(),MODEL));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.parse(address.url(),BASE_URL));
 }

 @Test void rerankCanUseAnAiProviderWithoutChangingItsClientProtocol() {
  var base=NativeAiProviderAccess.parse("https://maas.example.test/llm/apis/ais-v2/",BASE_URL);
  var full=NativeAiProviderAccess.parse("https://maas.example.test/rank/v2/rerank",ENDPOINT);
  for(var protocol:java.util.List.of(VLLM_RERANK,COHERE_RERANK)) {
   assertEquals("/llm/apis/ais-v2/rerank",NativeAiProviderAccess.routePath(base.mode(),base.path(),protocol));
   assertEquals("/rank/v2/rerank",NativeAiProviderAccess.routePath(full.mode(),full.path(),protocol));
   var upstream=Map.<String,Object>of("aiProvider","fixture","aiAddressMode","BASE_URL","aiAddressPath",base.path());
   assertDoesNotThrow(()->NativeAiProviderAccess.validateTarget(upstream,protocol,"/rank/custom-v3"));
   for(var bad:java.util.List.of("https://other.test/rerank","//other.test/rerank","/rank/../rerank","/rank?debug=1"))
    assertThrows(ApiException.class,()->NativeAiProviderAccess.validateTarget(upstream,protocol,bad));
   assertThrows(ApiException.class,()->NativeAiProviderAccess.validateTarget(upstream,MODEL,"/rank/custom-v3"));
  }
  assertThrows(ApiException.class,()->NativeAiProviderAccess.routePath(full.mode(),full.path(),HTTP));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.routePath(full.mode(),full.path(),OPENAI_EMBEDDINGS));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.parse(full.url(),BASE_URL));
  assertEquals("/v1/rerank",VLLM_RERANK.path);
  assertEquals("/v2/rerank",COHERE_RERANK.path);
  var options=InterfaceContracts.options(false);
  for(var protocol:java.util.List.of(VLLM_RERANK,COHERE_RERANK,HTTP)) {
   var option=options.stream().filter(o->protocol.name().equals(o.get("code"))).findFirst().orElseThrow();
   assertEquals(protocol!=HTTP,option.get("aiService"));
  }
 }

 @Test void addressKeepsCredentialsAndQueryOutOfTheProviderUrl() {
  assertThrows(ApiException.class,()->NativeAiProviderAccess.parse("https://user@maas.example.test/v1",BASE_URL));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.parse("https://maas.example.test/v1?secret=fixture",BASE_URL));
  assertThrows(ApiException.class,()->NativeAiProviderAccess.parse("https://maas.example.test/api/../v1",BASE_URL));
 }

 @Test void recognizedFormalPathsAndFullAddressesNeedOnlyTheAiProxyRewrite() {
  var base=Map.<String,Object>of("ai_address_mode","BASE_URL");
  var full=Map.<String,Object>of("ai_address_mode","ENDPOINT");
  assertTrue(NativeAiProviderAccess.rewritesInAiProxy(base,MODEL,"/client/v1/chat/completions"));
  assertTrue(NativeAiProviderAccess.rewritesInAiProxy(base,OPENAI_EMBEDDINGS,"/client/v1/embeddings"));
  assertFalse(NativeAiProviderAccess.rewritesInAiProxy(base,MODEL,"/_platform_preflight/operation/chat"));
  assertTrue(NativeAiProviderAccess.rewritesInAiProxy(full,MODEL,"/_platform_trial/chat"));
  assertFalse(NativeAiProviderAccess.rewritesInAiProxy(Map.of(),MODEL,"/v1/chat/completions"));
 }
}
