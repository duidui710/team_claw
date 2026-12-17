package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.GatewayInventory.map;
import static com.ciic.platform.CapabilityModels.encode;

class ConsoleBusinessViewTest {
 private static final String MANAGED="fixture-platform", ROUTE="platform-route-fixture";
 private static ConsolePublishedRoutes.Published owner(String key,String path,CapturePlans.Protocol protocol,OperationScope scope){
  var iface=new CapabilityModels.Interface("fixture",key,path,protocol,"upstream","/upstream",null).withOperation(scope);
  return new ConsolePublishedRoutes.Published("cap","rev",iface,"市场能力", "uid");
 }
 private static Map<String,Object> ingress(ConsolePublishedRoutes.Published owner,String uid,String manager,String pathType,String hash){
  var scope=owner.iface().operation();var a=new LinkedHashMap<String,Object>();
  a.put("higress.io/ignore-path-case","false");
  if(scope!=null){a.put(OperationScope.ANNOTATION,encode(scope));a.put(OperationScope.MATCH_METHOD,scope.method());if(hash!=null)a.put(OperationScope.MATCH_HEADER,hash);}
  return Map.of("metadata",Map.of("uid",uid,"labels",Map.of("platform.ciic.com/capability",owner.capability(),"platform.ciic.com/managed-by",manager),"annotations",a),
      "spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path",owner.iface().path(),"pathType",pathType)))))));
 }
 private static List<Map<String,Object>> plugins(ConsolePublishedRoutes.Published owner,Object dispatchDefinition,boolean disabled){
  var scope=owner.iface().operation();
  var binding=new LinkedHashMap<String,Object>(Map.of("capability",owner.capability(),"path",owner.iface().path(),"method",scope.method(),"field",scope.jsonField()));
  var guard=new LinkedHashMap<String,Object>(Map.of("field",scope.jsonField(),"value",scope.jsonValue()));
  if(scope.source()!=null){binding.put("source",scope.source());guard.put("source",scope.source());}
  return List.of(plugin("platform-operation-dispatch","operation-selector",Map.of("phase","AUTHN","defaultConfigDisable",false,
       "defaultConfig",Map.of("bindings",Map.of(ROUTE,binding),"dispatch",Map.of(owner.iface().path(),Map.of(scope.method(),dispatchDefinition))))),
      plugin("platform-operation-check-fixture",owner.capability(),Map.of("phase","AUTHN","defaultConfigDisable",true,
       "matchRules",List.of(Map.of("ingress",List.of(ROUTE),"config",guard,"configDisable",disabled)))));
 }
 private static Map<String,Object> plugin(String name,String cap,Map<String,Object> spec){return Map.of("metadata",Map.of("name",name,"labels",Map.of("platform.ciic.com/capability",cap,"platform.ciic.com/managed-by",MANAGED)),"spec",spec);}
 private static Map<String,Object> display(ConsolePublishedRoutes.Published owner,Map<String,Object> ingress,List<Map<String,Object>> plugins){return ConsoleBusinessView.route(ROUTE,owner,ingress,MANAGED,plugins);}

 @Test void samePathAndMethodShowDistinctModelNamesWithoutChangingIdentity(){
  String path="/v1/chat/completions";
  for(String model:List.of("qwen36-27b","qwen38-27b")){
   var scope=new OperationScope("POST","model",model);var owner=owner(model,path,CapturePlans.Protocol.MODEL,scope);
   var row=ConsolePublishedRoutes.identify(Map.of("name",ROUTE,"version","unchanged"),owner,ingress(owner,"uid",MANAGED,"Exact",scope.dispatchValue()),MANAGED,plugins(owner,"model",false));
   var view=map(row.get(ConsoleBusinessView.FIELD));
   assertEquals(ROUTE,row.get("name"));assertEquals("unchanged",row.get("version"));assertEquals("MATCHED",view.get("status"));
   assertEquals("市场能力 / "+model,view.get("label"));assertEquals("POST",view.get("method"));assertEquals(path,view.get("path"));
   assertEquals(Map.of("location","请求体","field","model","value",model,"formLabel","调用模型名"),view.get("selector"));
   assertTrue(ConsoleBusinessView.nameMatches(model.toUpperCase(Locale.ROOT),ROUTE,view));assertFalse(encode(view).contains(scope.dispatchValue()));
  }
 }
 @Test void querySelectorIsNotMistakenForAJsonRequest(){
  var scope=new OperationScope("GET","model","realtime","QUERY");var owner=owner("live","/v1/realtime",CapturePlans.Protocol.OPENAI_REALTIME,scope);
  var view=display(owner,ingress(owner,"uid",MANAGED,"Exact",scope.dispatchValue()),plugins(owner,Map.of("field","model","source","QUERY"),false));
  assertEquals("MATCHED",view.get("status"));assertEquals("查询参数",map(view.get("selector")).get("location"));
 }
 @Test void driftInIngressDispatcherOrGuardIsNotPresentedAsLiveBusinessCondition(){
  var scope=new OperationScope("POST","action","read");var owner=owner("read","/business",CapturePlans.Protocol.HTTP,scope);
  var actual=ingress(owner,"uid",MANAGED,"Exact",scope.dispatchValue());
  var valid=plugins(owner,"action",false);
  for(var view:List.of(display(owner,ingress(owner,"uid",MANAGED,"Exact","wrong"),valid),display(owner,actual,plugins(owner,"other",false)),display(owner,actual,plugins(owner,"action",true)),display(owner,actual,List.of()),display(owner,ingress(owner,"uid",MANAGED,"Prefix",scope.dispatchValue()),valid))){
   assertEquals("MISMATCH",view.get("status"));assertFalse(view.containsKey("selector"));
  }
  for(var unowned:List.of(Map.<String,Object>of(),ingress(owner,"replaced",MANAGED,"Exact",scope.dispatchValue()),ingress(owner,"uid","different", "Exact",scope.dispatchValue()))){
   assertEquals(ConsoleBusinessView.unverified(),display(owner,unowned,valid));
  }
 }
 @Test void noSelectorAndNativeOnlyRoutesKeepTheirOriginalSemantics(){
  var raw=Map.<String,Object>of("name","native-route","version","native-version");
  assertEquals(raw,ConsolePublishedRoutes.identify(raw,null,Map.of(),MANAGED,List.of()));
  var owner=owner("tools","/tools",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,null);
  var view=display(owner,ingress(owner,"uid",MANAGED,"Exact",null),List.of());
  assertEquals("MATCHED",view.get("status"));assertFalse(view.containsKey("selector"));assertFalse(view.containsKey("method"));
  assertTrue(ConsoleBusinessView.nameMatches("市场能力","platform-route-fixture",view));
 }
 @Test void redactsSecretSelectorsInBothReadableAndTechnicalViews(){
  var scope=new OperationScope("POST","api_key","fixture-credential");var owner=owner("scope","/tools",CapturePlans.Protocol.HTTP,scope);
  var actual=ingress(owner,"uid",MANAGED,"Exact",scope.dispatchValue());
  var view=display(owner,actual,plugins(owner,"api_key",false));
  assertEquals(GatewaySafeView.HIDDEN,map(view.get("selector")).get("value"));
  var technical=GatewaySafeView.value("configuration",Map.of("customConfigs",Map.of(OperationScope.ANNOTATION,encode(scope))));
  assertFalse(encode(technical).contains(scope.jsonValue()));assertTrue(encode(technical).contains("api_key"));
  assertFalse(encode(GatewaySafeView.value("pluginConfig",Map.of("field","key","value",scope.jsonValue()))).contains(scope.jsonValue()));
 }
 @Test void generatedPluginNamesExplainPublishStepWithoutInventingBusinessPolicy(){
  assertEquals("按接口匹配请求",ConsolePluginMeaning.generated("platform-operation-dispatch").title());
  assertTrue(ConsolePluginMeaning.generated("platform-operation-dispatch").shared());
  assertEquals("接口匹配校验",ConsolePluginMeaning.generated("platform-operation-check-digest").title());
  assertEquals("市场 · 接口配置 / 上游模型名",ConsolePluginMeaning.generated("platform-upstream-model-digest").source());
  assertEquals("发布来源待核实",ConsolePluginMeaning.generated("platform-other-digest").source());
 }
}
