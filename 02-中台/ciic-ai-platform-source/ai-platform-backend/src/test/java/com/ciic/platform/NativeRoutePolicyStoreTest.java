package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeRoutePolicyStoreTest {
 static Map<String,Object> resource(String uid,String version,List<Map<String,Object>> rules){
  var labels=Map.of("higress.io/wasm-plugin-name","cors","higress.io/wasm-plugin-version","2.0.4",
      "higress.io/wasm-plugin-built-in","true","higress.io/resource-definer","higress");
  return Map.of("kind","WasmPlugin","apiVersion","extensions.higress.io/v1alpha1","metadata",Map.of(
      "namespace","higress-test","name","cors-2.0.4","labels",labels,"uid",uid,"resourceVersion",version),
      "spec",Map.of("defaultConfigDisable",true,"matchRules",rules,"phase","AUTHN","priority",1000,"url","oci://official"));
 }
 static NativeRoutePolicyStore.Snapshot snapshot(Map<String,Object> object,String route){
  return new NativeRoutePolicyStore.Snapshot("/wasmplugins/cors-2.0.4",object,route,Map.of("uid","ingress-uid","version","3"));
 }
 @Test void nativeSettingsAndLocationMatchTheBuiltInRuleOnly(){
  Map<String,Object> other=Map.of("ingress",List.of("other"),"config",Map.of("allow_origins",List.of("https://other.test")));
  Map<String,Object> selected=Map.of("ingress",List.of("sample"),"config",Map.of("allow_methods",List.of("GET")));
  var object=resource("uid","7",List.of(other,selected));
  var snap=snapshot(object,"sample");NativeRoutePolicyStore.requireBuiltIn(object,"cors");
  assertEquals(Map.of("allow_methods",List.of("GET")),snap.configuration().get("configurations"));
  assertEquals(true,snap.configuration().get("enabled"));
  assertEquals(Map.of("kind","WasmPlugin","namespace","higress-test","name","cors-2.0.4","scope","路由：sample"),snap.location());
  var next=snap.replacement(Map.of("allow_methods",List.of("POST")),false);
  assertEquals(NativeRoutePolicyStore.meta(object),NativeRoutePolicyStore.meta(next));
  assertEquals(other,NativeRoutePolicyStore.rules(next).getFirst());
  assertEquals(Map.of("ingress",List.of("sample"),"configDisable",true,"config",Map.of("allow_methods",List.of("POST"))),NativeRoutePolicyStore.rules(next).get(1));
  var expectedSpec=new LinkedHashMap<>(GatewayInventory.map(object.get("spec")));expectedSpec.put("matchRules",NativeRoutePolicyStore.rules(next));
  assertEquals(expectedSpec,next.get("spec"));
  assertEquals(selected,NativeRoutePolicyStore.rules(object).get(1));
 }
 @Test void appendDoesNotModifyOtherScopesOrWriteANewPlugin(){
  Map<String,Object> other=Map.of("ingress",List.of("other"));var original=resource("uid","7",List.of(other));
  var snap=snapshot(original,"sample");assertEquals(false,snap.configuration().get("enabled"));
  assertSame(original,snap.replacement(Map.of(),false));
  var next=snap.replacement(Map.of("max_age",5),true);
  assertEquals(List.of(other,Map.of("ingress",List.of("sample"),"config",Map.of("max_age",5),"configDisable",false)),NativeRoutePolicyStore.rules(next));
 }
 @Test void firstInstallationUsesTheOfficialIdentityAndOnlyAnExplicitIngressRule(){
  var expected=Map.of("cors","2.0.4","ip-restriction","2.0.3","request-block","2.0.0");
  for(var policy:expected.entrySet()){
   var object=NativeRoutePolicyCatalog.definition(policy.getKey(),"higress-test");
   var meta=NativeRoutePolicyStore.meta(object);var spec=GatewayInventory.map(object.get("spec"));
   NativeRoutePolicyStore.requireBuiltIn(object,policy.getKey());
   assertEquals(policy.getKey()+"-"+policy.getValue(),meta.get("name"));
   assertFalse(meta.containsKey("uid"));assertFalse(meta.containsKey("resourceVersion"));
   assertEquals(true,spec.get("defaultConfigDisable"));
   assertEquals("oci://higress-registry.cn-hangzhou.cr.aliyuncs.com/plugins/"+policy.getKey()+":"+policy.getValue(),spec.get("url"));
   var snap=snapshot(object,"sample");
   assertFalse(snap.installed());assertEquals(false,snap.location().get("installed"));
   assertEquals(false,snap.configuration().get("enabled"));
   assertSame(object,snap.replacement(Map.of(),false));
   assertEquals(List.of(Map.of("ingress",List.of("sample"),"configDisable",false,"config",Map.of())),
     NativeRoutePolicyStore.rules(snap.replacement(Map.of(),true)));
  }
 }
 @Test void rejectsUnknownNativeShapeAndUntrustedPluginIdentity(){
  var wrong=new LinkedHashMap<>(resource("uid","7",List.of()));wrong.put("apiVersion","v1");
  assertThrows(ApiException.class,()->NativeRoutePolicyStore.requireBuiltIn(wrong,"cors"));
  var object=resource("uid","7",List.of(Map.of("ingress",List.of("sample"),"config","invalid")));
  assertThrows(ApiException.class,()->snapshot(object,"sample").configuration());
  assertThrows(ApiException.class,()->NativeRoutePolicyStore.requireBuiltIn(object,"request-block"));
 }
}
