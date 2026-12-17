package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Build one scoped change of a formal Ingress. Identity and PUT receipts are the caller's responsibility. */
final class RestMcpTransitionRoute {
 static final String ENABLE="higress.io/enable-rewrite";
 static final String PATH="higress.io/rewrite-path";
 private static final String RESPONSE=CallGuidePublication.RESPONSE_HEADER;

 private RestMcpTransitionRoute() {}

 /** A null path means no fixed rewrite, not an empty or unspecified rewrite path.
  * The header baseline comes from the sealed live Ingress, not from a fresh Market projection.
  * The next stage marker is written in the same conditional operation as the rewrite change.
  */
 static Map<String,Object> change(Map<String,Object> ingress,String beforePath,String afterPath,
                                  String headerBaseline,String beforeMarker,String afterMarker) {
  if(ingress==null||!"Ingress".equals(ingress.get("kind"))||!validPath(beforePath)||!validPath(afterPath)
     ||!validMarker(beforeMarker)||!validMarker(afterMarker)||
     (beforeMarker!=null&&Objects.equals(beforeMarker,afterMarker))||hasMarkerDirective(headerBaseline))throw conflict();
  var metadata=GatewayInventory.map(ingress.get("metadata"));
  var annotations=GatewayInventory.map(metadata.get("annotations"));
  if(!Objects.equals(annotations.get(ENABLE),beforePath==null?"false":"true")
    ||!Objects.equals(annotations.get(PATH),beforePath)||annotations.containsKey(PATH)!=(beforePath!=null))throw conflict();
  var expectedHeader=withMarker(headerBaseline,beforeMarker);
  if(!Objects.equals(annotations.get(RESPONSE),expectedHeader)||annotations.containsKey(RESPONSE)!=(expectedHeader!=null))throw conflict();
  for(var entry:annotations.entrySet()) {
   String key=entry.getKey();
   if((key.startsWith("higress.io/")||key.startsWith("nginx.ingress.kubernetes.io/"))&&key.contains("rewrite")
      &&!ENABLE.equals(key)&&!PATH.equals(key))throw conflict();
   if(key.startsWith("higress.io/response-header-control-")&&!RESPONSE.equals(key)
      &&entry.getValue() instanceof String directive&&hasMarkerDirective(directive))throw conflict();
  }
  var next=new LinkedHashMap<>(annotations);
  next.put(ENABLE,afterPath==null?"false":"true");
  if(afterPath==null)next.remove(PATH);else next.put(PATH,afterPath);
  var nextHeader=withMarker(headerBaseline,afterMarker);
  if(nextHeader==null)next.remove(RESPONSE);else next.put(RESPONSE,nextHeader);
  var nextMetadata=new LinkedHashMap<>(metadata);nextMetadata.put("annotations",next);
  var result=new LinkedHashMap<>(ingress);result.put("metadata",nextMetadata);result.remove("status");
  return result;
 }

 private static String withMarker(String baseline,String marker){
  if(marker==null)return baseline;
  var line=RestMcpRouteWitness.HEADER+" "+marker;
  return baseline==null?line:baseline+"\n"+line;
 }
 private static boolean hasMarkerDirective(String value){
  return value!=null&&value.toLowerCase(Locale.ROOT).contains(RestMcpRouteWitness.HEADER.toLowerCase(Locale.ROOT));
 }
 private static boolean validPath(String path){return path==null||NativePublicationReplicaGate.safePath(path);}
 private static boolean validMarker(String marker){return marker==null||marker.matches("[0-9a-f]{32,64}");}
 private static ApiException conflict(){
  return new ApiException(409,"REST_MCP_ROUTE_TRANSITION_CONFLICT",
   "网关上的路径改写或响应头和本次发布记录不一致，未自动覆盖。请管理员核对网关中的路由设置。");
 }
}
