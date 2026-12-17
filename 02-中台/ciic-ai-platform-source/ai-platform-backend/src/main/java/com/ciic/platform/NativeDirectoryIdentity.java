package com.ciic.platform;

import java.util.Map;
import java.util.Objects;

/** The legacy directory stores an Ingress name and UID, not a logical Console name. */
final class NativeDirectoryIdentity {
 private NativeDirectoryIdentity(){}

 static String ingressName(String type,String logicalName){
  return switch(type){
   case "MODEL" -> "ai-route-"+logicalName+".internal";
   case "MCP" -> typedIngress(logicalName,"mcp-server-")?logicalName:"mcp-server-"+logicalName+".internal";
   default -> logicalName;
  };
 }

 static String ingressType(String physicalName){
  if(typedIngress(physicalName,"ai-route-"))return "MODEL";
  if(typedIngress(physicalName,"mcp-server-"))return "MCP";
  return "HTTP";
 }

 private static boolean typedIngress(String name,String prefix){return name.startsWith(prefix)&&name.endsWith(".internal");}

 static String state(String physicalName,String type,String uid,boolean missing,Map<String,Object> link){
  if(missing)return "MISSING";
  if(uid.isBlank())return "IDENTITY_UNAVAILABLE";
  if(link.isEmpty())return "CONNECTED";
  if(!Objects.equals(link.get("route_name"),physicalName)||!Objects.equals(link.get("route_uid"),uid))return "REPLACED";
  if(!Objects.equals(link.get("capability_type"),type))return "TYPE_MISMATCH";
  return "CONNECTED";
 }

 static boolean mayInspectLink(String actor,boolean admin,Map<String,Object> link,String state){
  return admin||actor.equals(link.get("owner_id"))||"CONNECTED".equals(state)&&(link.isEmpty()||"PLATFORM".equals(link.get("visibility")));
 }

 static ApiException unavailable(String state){
  return "IDENTITY_UNAVAILABLE".equals(state)?new ApiException(409,"NATIVE_IDENTITY_UNAVAILABLE","无法确认当前接口身份，请重试")
      :new ApiException(409,"NATIVE_IDENTITY_CHANGED","能力对应的网关资源已删除、替换或类型不符，请重新核对");
 }
}
