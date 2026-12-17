package com.ciic.platform;
import java.util.*;
/** Original routes remain SDK-owned. The journal stores encrypted attempts, never a second routing authority. */
final class ConsoleExternalRouteWrite {
 final GatewayConsoleOperations ops;
 ConsoleExternalRouteWrite(GatewayConsoleOperations ops){this.ops=ops;}
 Map<String,Object> submit(String actor,String name,String expected,String idem,Map<String,Object> input){
  if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效的幂等标识");
  var c=ops.catalog;String fingerprint=c.vault.fingerprint(CapabilityModels.encode(Arrays.asList(expected,input)));String key=c.vault.fingerprint(actor+":"+name+":"+idem);
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("console-"+key.substring(0,48))){
   var previous=c.db.queryForList("SELECT id,request_digest,state FROM console_native_attempt WHERE id=?",key);
   if(!previous.isEmpty()){var old=previous.getFirst();if(!fingerprint.equals(old.get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");if("SUCCEEDED".equals(old.get("state")))return result(name,key);throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果尚未确认，请刷新实际配置后核对，不能自动重放");}
   ops.guardNativeSdkRouteWrite();
   var view=GatewayInventory.map(ops.readNative("/v1/routes/"+name).get("data"));if(!Objects.equals(expected,view.get("version")))throw new ApiException(409,"VERSION_CONFLICT","另一侧配置已变化，请刷新后重新编辑");
   var before=GatewayInventory.map(ops.nativeApi.call("GET","/v1/routes/"+name,null).document().get("data"));
   // A native actor may have changed the route between reads; compare the same raw DTO again.
   if(!Objects.equals(expected,ops.decorated(before,ops.authPlugins()).get("version")))throw new ApiException(409,"VERSION_CONFLICT","配置已变化，请刷新后重试");
   var desired=new LinkedHashMap<String,Object>(GatewayInventory.map(ConsoleMaskedEdit.merge(view,input)));if(!name.equals(desired.get("name")))throw CapabilityModels.invalid("编辑时不能改变路由名");desired.put("version",before.get("version"));
   ConsoleNativeConsumerGuard.verify(ops,view,desired,"authConfig");
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",key,actor,name,fingerprint,c.vault.encrypt(CapabilityModels.encode(before),key+":before"),c.vault.encrypt(CapabilityModels.encode(desired),key+":desired"));
   try{lease.renew();ops.guardNativeSdkRouteWrite();ops.nativeApi.call("PUT","/v1/routes/"+name,desired);NativeDirectGrantReconciler.reconcile(ops,actor,"routes",name);c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",key);c.audit(actor,"gateway.native.route.configure",name);return result(name,key);}catch(RuntimeException e){c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",key);throw e;}
  }
 }
 Map<String,Object> result(String name,String key){return Map.of("operationId",key,"state","SUCCEEDED","routeName",name,"kind","NATIVE_CONFIGURATION");}
}
