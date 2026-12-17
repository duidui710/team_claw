package com.ciic.platform;

import java.util.*;

/** A native route must not accept a consumer which exists only in the platform credential plugin. */
final class ConsoleNativeConsumerGuard {
 private ConsoleNativeConsumerGuard(){}
 static Set<String> added(Map<String,Object> before,Map<String,Object> desired,String authField){
  var existing=new HashSet<>(GatewayConsoleOperations.strings(GatewayInventory.map(before.get(authField)).get("allowedConsumers")));
  var result=new HashSet<>(GatewayConsoleOperations.strings(GatewayInventory.map(desired.get(authField)).get("allowedConsumers")));result.removeAll(existing);return result;
 }
 static void verify(GatewayConsoleOperations ops,Map<String,Object> before,Map<String,Object> desired,String authField){
  if("consumerAuthInfo".equals(authField)&&"DIRECT_ROUTE".equals(desired.get("type"))){
   var auth=new LinkedHashMap<>(GatewayInventory.map(desired.get(authField)));
   if(Boolean.FALSE.equals(auth.get("enable"))){
    // Higress still reads the Key type and consumer array when auth is explicitly disabled.
    auth.putIfAbsent("type","key-auth");auth.putIfAbsent("allowedConsumers",List.of());desired.put(authField,auth);
   }
  }
  verifyNames(ops,added(before,desired,authField));
 }
 static void verifyNames(GatewayConsoleOperations ops,Collection<String> requested){
  if(requested.isEmpty())return;
  var available=ops.nativeConsumerNames();
  if(!available.containsAll(requested))throw new ApiException(409,"NATIVE_CONSUMER_UNAVAILABLE","所选凭据尚不能用于此接口，请选择已生效的凭据");
 }
 static Map<String,Object> nativeBefore(GatewayConsoleOperations ops,String path){
  try{return GatewayInventory.map(ops.nativeApi.call("GET",path,null).document().get("data"));}
  catch(ApiException e){if(e.status==404)return Map.of();throw e;}
 }
}
