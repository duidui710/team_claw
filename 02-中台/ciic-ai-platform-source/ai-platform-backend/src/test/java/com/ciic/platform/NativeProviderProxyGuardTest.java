package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.Test;import static org.junit.jupiter.api.Assertions.*;

class NativeProviderProxyGuardTest {
 Map<String,Object> provider(String url,String proxy){var p=new LinkedHashMap<String,Object>();p.put("type","openai");p.put("proxyName",proxy);p.put("rawConfigs",Map.of("openaiCustomUrl",url));return p;}
 @Test void nativeProviderProxyOnlyAcceptsSingleHttps443(){
  var ok=provider("https://sample.invalid/v1/chat/completions","proxy-one");assertDoesNotThrow(()->NativeProviderProxyGuard.verify(Map.of(),ok,"POST"));
  for(String url:List.of("http://sample.invalid/path","https://sample.invalid:8443/path")){var bad=provider(url,"proxy-one");assertThrows(ApiException.class,()->NativeProviderProxyGuard.verify(Map.of(),bad,"POST"));}
  var multiple=new LinkedHashMap<>(ok);multiple.put("rawConfigs",Map.of("openaiCustomUrl","https://sample.invalid/v1/chat/completions","openaiExtraCustomUrls",List.of("https://other.invalid/")));assertThrows(ApiException.class,()->NativeProviderProxyGuard.verify(Map.of(),multiple,"POST"));
  assertDoesNotThrow(()->NativeProviderProxyGuard.verify(Map.of(),provider("http://sample.invalid:8080/path",""),"POST"));
  assertDoesNotThrow(()->NativeProviderProxyGuard.verify(Map.of(),Map.of("type","openai","proxyName","proxy-one","rawConfigs",Map.of()),"POST"));
  var k8s=new LinkedHashMap<>(ok);k8s.put("rawConfigs",Map.of("openaiCustomUrl","https://sample.invalid/path","openaiCustomServiceName","example.svc"));assertThrows(ApiException.class,()->NativeProviderProxyGuard.verify(Map.of(),k8s,"POST"));
 }
 @Test void preservesUnchangedLegacySettingButRejectsNewUnsupportedAddress(){
  var old=provider("https://sample.invalid:8443/path","proxy-one");assertDoesNotThrow(()->NativeProviderProxyGuard.verify(old,old,"PUT"));var changed=provider("https://other.invalid:8443/path","proxy-one");assertThrows(ApiException.class,()->NativeProviderProxyGuard.verify(old,changed,"PUT"));
 }
}
