package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.GatewayInventory.map;

class NativeHttpDraftImportTest {
 private static final String CLASS="higress",REWRITE="higress.io/rewrite-path";
 private static Map<String,Object> route(){
  var annotations=new LinkedHashMap<String,Object>(Map.of("higress.io/destination","origin.dns:80","higress.io/enable-rewrite","true",
      REWRITE,"/health","higress.io/ignore-path-case","false","higress.io/proxy-next-upstream","off"));
  var path=new LinkedHashMap<String,Object>(Map.of("path","/orders","pathType","Exact","backend",Map.of()));
  var rule=new LinkedHashMap<String,Object>(Map.of("http",Map.of("paths",List.of(path))));
  return Map.of("metadata",new LinkedHashMap<>(Map.of("annotations",annotations)),"spec",
      new LinkedHashMap<>(Map.of("ingressClassName",CLASS,"rules",List.of(rule))));
 }
 private static Map<String,Object> rule(Map<String,Object> route){return map(((List<?>)map(route.get("spec")).get("rules")).getFirst());}
 private static Map<String,Object> path(Map<String,Object> route){return map(((List<?>)map(rule(route).get("http")).get("paths")).getFirst());}
 private static Map<String,Object> annotations(Map<String,Object> route){return map(map(route.get("metadata")).get("annotations"));}
 @Test void derivesDraftFieldsFromFullIngress(){
  assertEquals(new NativeHttpDraftImport.Shape("/orders","/health"),NativeHttpDraftImport.shape(route(),CLASS));
 }
 @Test void refusesToDiscardHostsTlsPrefixOrMultipleRules(){
  var host=route(); rule(host).put("host","orders.example.invalid");
  var tls=route(); map(tls.get("spec")).put("tls",List.of());
  var prefix=route(); path(prefix).put("pathType","Prefix");
  var multi=route(); map(multi.get("spec")).put("rules",List.of(rule(multi),rule(multi)));
  var managed=route();map(managed.get("metadata")).put("labels",Map.of("platform.ciic.com/capability","former-capability"));
  for(var r:List.of(host,tls,prefix,multi,managed))assertUnsupported(()->NativeHttpDraftImport.shape(r,CLASS));
 }
 @Test void refusesCompilerDefaultsOrLossyRewriteAndDoesNotExposeRawAnnotation(){
  var disabled=route(); annotations(disabled).put("higress.io/enable-rewrite","false");
  var absentRetries=route(); annotations(absentRetries).remove("higress.io/proxy-next-upstream");
  var encoded=route(); annotations(encoded).put(REWRITE,"/health%2Fz");
  var headers=route();annotations(headers).put("higress.io/request-header-control-update","Authorization synthetic-secret");
  for(var r:List.of(disabled,absentRetries,encoded,headers))assertUnsupported(()->NativeHttpDraftImport.shape(r,CLASS));
 }
 @Test void supportsUnambiguouslyDisabledDeclarationsButRejectsUnknownScopesAndActivePolicies(){
  NativeHttpDraftImport.requireNoPolicies(plugin("DISABLED","GLOBAL"));
  assertUnsupported(()->NativeHttpDraftImport.requireNoPolicies(plugin("DISABLED","SERVICE_UNVERIFIED")));
  assertUnsupported(()->NativeHttpDraftImport.requireNoPolicies(plugin("UNDECLARED","ROUTE")));
  assertUnsupported(()->NativeHttpDraftImport.requireNoPolicies(plugin("ENABLED","ROUTE")));
 }
 private static NativeIngressPluginBindings.Catalog plugin(String state,String scope){
  var rule=new NativeIngressPluginBindings.Rule(1,List.of(scope),state,"UNDECLARED","UNDECLARED");
  return new NativeIngressPluginBindings.Catalog("12",Map.of(),List.of(new NativeIngressPluginBindings.Plugin("p","u","11","","","CONSOLE_KEY_AUTH",List.of(rule))));
 }
 private static void assertUnsupported(org.junit.jupiter.api.function.Executable action){
  var error=assertThrows(ApiException.class,action);assertEquals("NATIVE_HTTP_DRAFT_UNSUPPORTED",error.code);
  assertFalse(error.getMessage().contains("synthetic-secret"));
 }
}
