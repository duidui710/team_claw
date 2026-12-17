package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class NativeConsumerStoreTest {
 private static final String NS="isolated";
 private Map<String,Object> resource(List<?> rows,List<?> rules) {
  return resource(rows,rules,"oci://official.example/plugins/key-auth:2.0.0");
 }
 private Map<String,Object> resource(List<?> rows,List<?> rules,String url) {
  return Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin",
      "metadata",Map.of("name","key-auth.internal","namespace",NS,"uid","uid-1","resourceVersion","rv-1",
          "labels",Map.of("higress.io/wasm-plugin-name","key-auth","higress.io/internal","true")),
      "spec",Map.of("url",url,"defaultConfigDisable",false,
          "defaultConfig",Map.of("consumers",rows,"global_auth",true,"unknown-global",Map.of("setting",3)),
          "matchRules",rules));
 }

 @Test void acceptsTheStockInClusterPluginSourceButNotExternalOrOtherNamespaceHttpSources() {
  String path="/plugins/key-auth/2.0.0/plugin.wasm";
  assertDoesNotThrow(()->new NativeConsumerStore.Snapshot(NS,resource(List.of(),List.of(),"http://higress-plugin-server."+NS+".svc"+path)));
  for(String host:List.of("higress-plugin-server.other.svc","higress-plugin-server."+NS+".svc.example","example.test"))
   assertThrows(ApiException.class,()->new NativeConsumerStore.Snapshot(NS,resource(List.of(),List.of(),"http://"+host+path)));
 }
 private static Map<String,Object> bearer(String name,String token) {
  return Map.of("name",name,"in_header",true,"in_query",false,"keys",List.of("Authorization"),"credentials",List.of("Bearer "+token),"description","keep");
 }
 private static Map<String,Object> desired(String name,String... values) {
  return Map.of("name",name,"credentials",List.of(Map.of("source","BEARER","type","key-auth","values",List.of(values))));
 }

 @Test void createsRotatesAndRemovesOnlyTheSelectedEntryWithoutChangingRulesOrConditionalIdentity() {
  var existing=bearer("shared","fixture-a");
  var rules=List.of(Map.of("ingress",List.of("unrelated"),"config",Map.of("allow",List.of("shared"))));
  var before=resource(List.of(existing),rules);
  var snapshot=new NativeConsumerStore.Snapshot(NS,before);
  var created=new NativeConsumerStore.Snapshot(NS,snapshot.change("new","POST",desired("new","fixture-b")));
  assertEquals(before.get("metadata"),created.resource.get("metadata"));
  assertEquals(rules,created.spec.get("matchRules"));
  assertEquals(true,created.defaults.get("global_auth"));
  assertEquals(snapshot.defaults.get("unknown-global"),created.defaults.get("unknown-global"));
  assertEquals(existing,created.entry("shared"));
  assertEquals(List.of("Bearer fixture-b"),created.entry("new").get("credentials"));
  var rotated=new NativeConsumerStore.Snapshot(NS,created.change("shared","PUT",desired("shared","fixture-c")));
  assertEquals("keep",rotated.entry("shared").get("description"));
  assertEquals(List.of("Bearer fixture-c"),rotated.entry("shared").get("credentials"));
  assertEquals(List.of(rotated.entry("shared")),new NativeConsumerStore.Snapshot(NS,
      rotated.change("new","DELETE",Map.of())).rows);
 }

 @Test void preventsDeletionWhenAnyScopeKeepsAnAllowReferenceAndRejectsCredentialCollisions() {
  var shared=bearer("shared","fixture-a");
  var other=bearer("other","fixture-b");
  for(String scope:List.of("ingress","domain","service")) {
   var rule=Map.of(scope,List.of("selected"),"configDisable",true,"config",Map.of("allow",List.of("shared")));
   var snapshot=new NativeConsumerStore.Snapshot(NS,resource(List.of(shared,other),List.of(rule)));
   assertEquals("NATIVE_CONSUMER_IN_USE",assertThrows(ApiException.class,()->snapshot.change("shared","DELETE",Map.of())).code);
   assertEquals("NATIVE_CONSUMER_CREDENTIAL_CONFLICT",assertThrows(ApiException.class,
       ()->snapshot.change("shared","PUT",desired("shared","fixture-b"))).code);
  }
 }

 @Test void preservesUnrelatedFieldsWhenSwitchingBetweenNativeCredentialSources() {
  var original=new NativeConsumerStore.Snapshot(NS,resource(List.of(bearer("shared","old")),List.of()));
  var credentials=Map.of("name","shared","credentials",List.of(Map.of("type","key-auth","source","HEADER",
      "key","x-client-key","values",List.of("new-header"))));
  var header=new NativeConsumerStore.Snapshot(NS,original.change("shared","PUT",credentials));
  assertTrue(header.editable(header.entry("shared")));
  assertEquals(credentials.get("credentials"),header.project(header.entry("shared")).get("credentials"));
  assertSame(header.resource,header.change("shared","PUT",credentials));
  var query=Map.of("name","shared","credentials",List.of(Map.of("type","key-auth","source","QUERY",
      "key","client-key","values",List.of("new-query"))));
  var changed=new NativeConsumerStore.Snapshot(NS,header.change("shared","PUT",query));
  assertTrue(changed.editable(changed.entry("shared")));
  assertEquals(query.get("credentials"),changed.project(changed.entry("shared")).get("credentials"));
  assertEquals("keep",changed.entry("shared").get("description"));
  assertEquals(original.resource.get("metadata"),changed.resource.get("metadata"));
 }

 @Test void failsClosedOnDuplicateIdentitiesAndDoesNotConvertExistingKeyModes() {
  var same=bearer("shared","fixture-a");
  assertThrows(ApiException.class,()->new NativeConsumerStore.Snapshot(NS,resource(List.of(same,same),List.of())));
  assertThrows(ApiException.class,()->new NativeConsumerStore.Snapshot("other-ns",resource(List.of(same),List.of())));
  var dual=new LinkedHashMap<>(same);dual.put("in_query",true);
  var snapshot=new NativeConsumerStore.Snapshot(NS,resource(List.of(dual),List.of()));
  assertFalse(snapshot.editable(dual));
  assertEquals("NATIVE_CONSUMER_FORMAT_READ_ONLY",assertThrows(ApiException.class,
      ()->snapshot.change("shared","PUT",desired("shared","fixture-b"))).code);
 }
}
