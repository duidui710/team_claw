package com.ciic.platform;

import java.util.*;

/** Read-only transport and public entry verified against the physical native route. */
record NativeMcpConnection(Kind kind, String entry) {
 enum Kind { STREAMABLE, LEGACY_SSE, UNCONFIRMED }
 private static final NativeMcpConnection UNKNOWN=new NativeMcpConnection(Kind.UNCONFIRMED,"");

 /** Console's stock list does not include directRouteConfig. Streamable needs no suffix. */
 static NativeMcpConnection read(Map<String,Object> server,Map<String,Object> ingress,String expectedName){
  String transport=nativeTransport(server,ingress,expectedName);
  if(transport.isEmpty())return UNKNOWN;
  var config=GatewayInventory.map(server.get("directRouteConfig"));
  if(!config.isEmpty()&&!transport.equals(config.get("transportType")))return UNKNOWN;
  String prefix=publicPrefix(ingress);
  if("streamable".equals(transport))return new NativeMcpConnection(Kind.STREAMABLE,prefix);
  var annotations=GatewayInventory.map(GatewayInventory.map(ingress.get("metadata")).get("annotations"));
  if(!"true".equals(annotations.get("higress.io/mcp-server-enable-path-rewrite")))return UNKNOWN;
  return LegacyMcpRoute.read(prefix,annotations.get("higress.io/mcp-server-path-rewrite-prefix"),config.get("path"))
   .map(route->new NativeMcpConnection(Kind.LEGACY_SSE,route.publicSsePath())).orElse(UNKNOWN);
 }

 static boolean needsLegacyDetail(Map<String,Object> server,Map<String,Object> ingress,String physicalName){
  return "sse".equals(nativeTransport(server,ingress,physicalName))
   &&GatewayInventory.map(server.get("directRouteConfig")).isEmpty();
 }

 static boolean streamableIngress(Map<String,Object> ingress,String name,String uid){
  var metadata=GatewayInventory.map(ingress.get("metadata"));
  return !uid.isBlank()&&uid.equals(metadata.get("uid"))
   &&"streamable".equals(nativeTransport(Map.of("type","DIRECT_ROUTE"),ingress,name));
 }

 static ApiException applicationUnsupported(){
  return new ApiException(409,"NATIVE_CAPABILITY_UNSUPPORTED","此 MCP 接口不是已确认支持的 Streamable HTTP 服务，请联系平台管理员处理应用授权");
 }

 static NativeMcpConnection verifiedLegacyDetail(Map<String,Object> detail,Map<String,Object> current,
     String logicalName,String physicalName,String uid,String version){
  if(current==null||uid.isBlank()||version.isBlank()||!logicalName.equals(detail.get("name")))return UNKNOWN;
  var meta=GatewayInventory.map(current.get("metadata"));
  if(!uid.equals(meta.get("uid"))||!version.equals(meta.get("resourceVersion")))return UNKNOWN;
  var connection=read(detail,current,physicalName);
  return connection.kind()==Kind.LEGACY_SSE?connection:UNKNOWN;
 }

 private static String nativeTransport(Map<String,Object> server,Map<String,Object> ingress,String expectedName){
  if(!"DIRECT_ROUTE".equals(server.get("type")))return "";
  var meta=GatewayInventory.map(ingress.get("metadata"));
  if(!expectedName.equals(meta.get("name"))||!(meta.get("uid") instanceof String uid)||uid.isBlank()
    ||meta.get("deletionTimestamp")!=null)return "";
  var annotations=GatewayInventory.map(meta.get("annotations"));
  if(!"true".equals(annotations.get("higress.io/mcp-server"))
    ||!(annotations.get("higress.io/mcp-server-upstream-transport-type") instanceof String transport)
    ||!Set.of("sse","streamable").contains(transport)
    ||!transport.equals(annotations.get("higress.io/mcp-server-upstream-type")))return "";
  String prefix=publicPrefix(ingress);
  // The native MCP matcher is an independent declaration; a well-formed Ingress alone
  // cannot establish that requests use the transport the Console detail describes.
  if(prefix==null||!"prefix".equals(annotations.get("higress.io/mcp-server-match-rule-type"))
    ||!prefix.equals(annotations.get("higress.io/mcp-server-match-rule-value"))
    ||!"false".equals(annotations.getOrDefault("higress.io/use-regex","false"))
    ||server.get("publicPath") instanceof String declared&&!declared.equals(prefix))return "";
  return transport;
 }

 private static String publicPrefix(Map<String,Object> ingress){
  var spec=GatewayInventory.map(ingress.get("spec"));
  if(spec.containsKey("defaultBackend")||!(spec.get("rules") instanceof List<?> rules)||rules.isEmpty())return null;
  String unique=null;
  for(var rule:rules){
   var http=GatewayInventory.map(GatewayInventory.map(rule).get("http"));
   if(!(http.get("paths") instanceof List<?> paths)||paths.size()!=1)return null;
   var p=GatewayInventory.map(paths.getFirst());
   if(!"Prefix".equals(p.get("pathType"))||!LegacyMcpRoute.safePath(p.get("path")))return null;
   String value=(String)p.get("path");
   if(!value.startsWith("/mcp-servers/")||value.endsWith("/")||unique!=null&&!unique.equals(value))return null;
   unique=value;
  }
  return unique;
 }

}
