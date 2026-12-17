package com.ciic.platform;

import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RestMcpTransitionRouteTest {
 private static final String RESPONSE=CallGuidePublication.RESPONSE_HEADER;
 private static final String ENABLE=RestMcpTransitionRoute.ENABLE;
 private static final String PATH=RestMcpTransitionRoute.PATH;
 private static final String FIRST="a".repeat(32),SECOND="b".repeat(32);
 private static final String BASE="X-Platform-Revision current\nX-Custom-Header preserved\n";

 private static Map<String,Object> ingress(String rewrite,String header){
  var annotations=new LinkedHashMap<String,Object>();
  annotations.put(ENABLE,rewrite==null?"false":"true");
  if(rewrite!=null)annotations.put(PATH,rewrite);
  if(header!=null)annotations.put(RESPONSE,header);
  annotations.put("higress.io/destination","service.dns:80");
  annotations.put("higress.io/response-header-control-add","X-Title Super Admin");
  annotations.put("other.example.com/admin-setting","must remain");
  return Map.of("kind","Ingress","metadata",Map.of("uid","sealed","resourceVersion","123",
    "labels",Map.of("admin","keep"),"annotations",annotations),"spec",Map.of("ingressClassName","higress"));
 }
 private static Map<String,Object> metadata(Map<String,Object> route){return GatewayInventory.map(route.get("metadata"));}
 private static Map<String,Object> annotations(Map<String,Object> route){return GatewayInventory.map(metadata(route).get("annotations"));}

 @Test void forwardAndRestorationReplaceOnlyScopedFieldsAndCleanExactly() {
  var original=ingress("/lookup",BASE);
  var normalized=RestMcpTransitionRoute.change(original,"/lookup",null,BASE,null,FIRST);
  assertEquals("true",annotations(original).get(ENABLE));
  assertEquals("false",annotations(normalized).get(ENABLE));
  assertFalse(annotations(normalized).containsKey(PATH));
  assertEquals(BASE+"\nX-Platform-Route-Stage "+FIRST,annotations(normalized).get(RESPONSE));
  var restored=RestMcpTransitionRoute.change(normalized,null,"/lookup",BASE,FIRST,SECOND);
  assertEquals("/lookup",annotations(restored).get(PATH));
  assertEquals(BASE+"\nX-Platform-Route-Stage "+SECOND,annotations(restored).get(RESPONSE));
  assertEquals(original,RestMcpTransitionRoute.change(restored,"/lookup","/lookup",BASE,SECOND,null));
  assertSame(original.get("spec"),restored.get("spec"));
  for(var name:new String[]{"uid","resourceVersion","labels"})assertEquals(metadata(original).get(name),metadata(restored).get(name));
 }

 @Test void markerDoesNotLeaveAnAnnotationWhereNoneExisted(){
  for(String baseline:new String[]{null,""}){
   var original=ingress(null,baseline);
   var restored=RestMcpTransitionRoute.change(original,null,"/lookup",baseline,null,FIRST);
   var clean=RestMcpTransitionRoute.change(restored,"/lookup","/lookup",baseline,FIRST,null);
   assertEquals(ingress("/lookup",baseline),clean);
  }
 }

 @Test void conflictingAdminEditsCannotBeOverwrittenEvenWhenLiveLooksLikeTheNextStage(){
  for(var route:java.util.List.of(ingress(null,BASE),ingress("/not-the-original",BASE),ingress("/lookup",BASE+"\nX-Foreign keep")))
   assertConflict(()->RestMcpTransitionRoute.change(route,"/lookup",null,BASE,null,FIRST));
  var normalized=RestMcpTransitionRoute.change(ingress("/lookup",BASE),"/lookup",null,BASE,null,FIRST);
  assertConflict(()->RestMcpTransitionRoute.change(normalized,null,"/lookup",BASE,SECOND,FIRST));
 }

 @Test void alternateRewriteAndReservedHeaderDirectivesFailBeforeWriting(){
  for(var entry:Map.of("higress.io/rewrite-path-regex",".*", "higress.io/response-header-control-remove",
      "Other,x-platform-route-stage").entrySet()){
   var route=ingress("/lookup",BASE);
   annotations(route).put(entry.getKey(),entry.getValue());
   assertConflict(()->RestMcpTransitionRoute.change(route,"/lookup",null,BASE,null,FIRST));
  }
  var collision=BASE+"\nx-platform-route-stage foreign";
  assertConflict(()->RestMcpTransitionRoute.change(ingress("/lookup",collision),"/lookup",null,collision,null,FIRST));
  assertConflict(()->RestMcpTransitionRoute.change(ingress("/lookup",BASE),"/lookup",null,BASE,null,"another line\n"));
 }
 private static void assertConflict(org.junit.jupiter.api.function.Executable f){
  assertEquals("REST_MCP_ROUTE_TRANSITION_CONFLICT",assertThrows(ApiException.class,f).code);
 }
}
