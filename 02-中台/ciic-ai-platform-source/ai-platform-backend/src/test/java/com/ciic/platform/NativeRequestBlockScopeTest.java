package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeRequestBlockScopeTest {
 private Map<String,Object> plugin(Object disabled,Object rules){var spec=new LinkedHashMap<String,Object>();if(disabled!=null)spec.put("defaultConfigDisable",disabled);if(rules!=null)spec.put("matchRules",rules);return Map.of("metadata",Map.of("uid","u","resourceVersion","12","labels",Map.of("higress.io/wasm-plugin-name","request-block")),"spec",spec);}
 private Map<String,Object> rule(String name){return Map.of("ingress",List.of(name),"config",Map.of("block_urls",List.of("/private")),"configDisable",false);}
 @Test void onlyIndependentRouteRulesCanUseTheSimpleEditor(){assertTrue(NativeRequestBlockScope.checked(List.of(),"a").isEmpty());var one=plugin(true,List.of(rule("a"),rule("b")));assertEquals(1,NativeRequestBlockScope.checked(List.of(one),"a").size());assertEquals("REQUEST_BLOCK_SCOPE_COMPLEX",assertThrows(ApiException.class,()->NativeRequestBlockScope.checked(List.of(plugin(false,List.of(rule("a")))),"a")).code);assertThrows(ApiException.class,()->NativeRequestBlockScope.checked(List.of(plugin(null,List.of())),"a"));assertThrows(ApiException.class,()->NativeRequestBlockScope.checked(List.of(one,one),"a"));}
 @Test void combinedSelectorsSharedRoutesAndDuplicateRulesCannotBeOverwritten(){
  for(var bad:List.of(Map.of("domain",List.of("example.test"),"config",Map.of()),Map.of("ingress",List.of("a","b"),"config",Map.of()),Map.of("ingress",List.of("a"),"domain",List.of("example.test"),"config",Map.of()),Map.of("ingress",List.of("a"),"unexpected",true)))assertThrows(ApiException.class,()->NativeRequestBlockScope.checked(List.of(plugin(true,List.of(bad))),"a"));
  assertThrows(ApiException.class,()->NativeRequestBlockScope.checked(List.of(plugin(true,List.of(rule("a"),rule("a")))),"a"));
 }
 @Test void changingOrClearingUrlsPreservesOtherRulesAndDeletesTheRequestedFields(){
  var original=Map.<String,Object>of("block_urls",List.of("old"),"block_headers",List.of("x-secret"),"block_bodies",List.of("old-body"),"blocked_code",451,"case_sensitive",false);
  var changed=NativeRequestBlockScope.settings(original,Map.of("enabled",true,"urls",List.of("/a,b","/next"),"statusCode",429,"caseSensitive",true));assertEquals(List.of("/a,b","/next"),changed.get("block_urls"));assertEquals(original.get("block_headers"),changed.get("block_headers"));assertEquals(original.get("block_bodies"),changed.get("block_bodies"));
  var fields=new LinkedHashMap<String,Object>();fields.put("enabled",false);fields.put("urls",List.of());fields.put("statusCode",null);fields.put("caseSensitive",null);var cleared=NativeRequestBlockScope.settings(original,fields);assertFalse(cleared.containsKey("block_urls"));assertFalse(cleared.containsKey("blocked_code"));assertFalse(cleared.containsKey("case_sensitive"));assertEquals(original.get("block_headers"),cleared.get("block_headers"));assertEquals(List.of("old"),original.get("block_urls"));
 }
 @Test void headerAndBodyListsCanBeChangedAndMaskedValuesRemainInTheSamePosition(){
  var original=Map.<String,Object>of("block_headers",List.of("Authorization: Bearer private-value"),"block_bodies",List.of("old-body"));
  var changed=NativeRequestBlockScope.settings(original,Map.of("enabled",true,"urls",List.of(),"headers",List.of(GatewaySafeView.HIDDEN),"bodies",List.of("new-body")));
  assertEquals(original.get("block_headers"),changed.get("block_headers"));assertEquals(List.of("new-body"),changed.get("block_bodies"));
  assertThrows(ApiException.class,()->NativeRequestBlockScope.settings(Map.of(),Map.of("enabled",true,"urls",List.of(),"headers",List.of(GatewaySafeView.HIDDEN))));
 }
 @Test void unknownOrMultilineNativeFieldsAreNotSilentlyDiscarded(){assertThrows(ApiException.class,()->NativeRequestBlockScope.checkSettings(Map.of("future_option",true)));assertThrows(ApiException.class,()->NativeRequestBlockScope.checkSettings(Map.of("block_bodies",List.of("one\ntwo"))));}
 @Test void exactTargetsAndRejectionTextCanBeChangedWithoutDroppingHiddenFields(){
  var original=Map.<String,Object>of("block_exact_urls",List.of("/old","/path?token=private"),"blocked_message","original");
  var fields=new LinkedHashMap<String,Object>(Map.of("enabled",true,"urls",List.of("/legacy/"),"exactUrls",List.of("/next",GatewaySafeView.HIDDEN)));
  var changed=NativeRequestBlockScope.settings(original,fields);
  assertEquals(List.of("/next","/path?token=private"),changed.get("block_exact_urls"));
  assertEquals("original",changed.get("blocked_message"));
  fields.put("message","new\nmessage");assertEquals("new\nmessage",NativeRequestBlockScope.settings(original,fields).get("blocked_message"));
  fields.put("message",null);assertFalse(NativeRequestBlockScope.settings(original,fields).containsKey("blocked_message"));
  fields.put("exactUrls",List.of("https://example.invalid","/path"));assertThrows(ApiException.class,()->NativeRequestBlockScope.settings(original,fields));
  assertThrows(ApiException.class,()->NativeRequestBlockScope.checkSettings(Map.of("blocked_message",false)));
 }
 @Test void cannotEnableExactUrlWithoutARealSubstringClauseButCanDisableExistingRules(){
  var original=Map.<String,Object>of("block_exact_urls",List.of("/private"),"block_headers",List.of("x-existing"));
  var invalid=Map.<String,Object>of("enabled",true,"urls",List.of(),"headers",List.of("x-existing"),"bodies",List.of("blocked"));
  var error=assertThrows(ApiException.class,()->NativeRequestBlockScope.settings(original,invalid));
  assertEquals("NATIVE_EXACT_BLOCK_UNSUPPORTED",error.code);
  assertEquals(original,NativeRequestBlockScope.settings(original,Map.of("enabled",false,"urls",List.of())));
  assertEquals(List.of("/private"),NativeRequestBlockScope.settings(original,Map.of("enabled",true,"urls",List.of("/legacy/"))).get("block_exact_urls"));
 }
 @Test void invalidOrUnrelatedFieldsAreRejected(){assertThrows(ApiException.class,()->NativeRequestBlockScope.settings(Map.of(),Map.of("enabled",true,"urls",List.of("/x"),"statusCode",999)));assertThrows(ApiException.class,()->NativeRequestBlockScope.settings(Map.of(),Map.of("enabled",true,"urls",List.of(""))));assertThrows(ApiException.class,()->NativeRequestBlockScope.settings(Map.of(),Map.of("enabled",true,"urls",List.of(),"block_headers",List.of("x"))));}
}
