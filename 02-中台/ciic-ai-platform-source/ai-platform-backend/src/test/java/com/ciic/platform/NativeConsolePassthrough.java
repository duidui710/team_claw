package com.ciic.platform;
import java.util.*;import org.springframework.stereotype.Service;
/** Keep native operations usable while semantic adapters are introduced; never replays a native mutation. */
final class NativeConsolePassthrough {
 final GatewayConsoleOperations ops;
 NativeConsolePassthrough(GatewayConsoleOperations ops){this.ops=ops;}
 void verifyConsumerAvailability(String method,String clean,Object document){
  if(!Set.of("POST","PUT").contains(method))return;
  var desired=GatewayInventory.map(document);
  if(clean.equals("/v1/mcpServer/consumers")){if(method.equals("PUT"))ConsoleNativeConsumerGuard.verifyNames(ops,GatewayConsoleOperations.strings(desired.get("consumers")));return;}
  String authField,detail;
  if(clean.equals("/v1/mcpServer")){authField="consumerAuthInfo";detail="/v1/mcpServer/";}
  else if(clean.matches("/v1/ai/routes(?:/[^/]+)?")){authField="authConfig";detail="/v1/ai/routes/";}
  else if(clean.equals("/v1/routes")){authField="authConfig";detail="/v1/routes/";}
  else return;
  String name=Objects.toString(desired.get("name"),clean.startsWith(detail)?clean.substring(detail.length()):"");if(name.isBlank())return;
  ConsoleResourceConfigurations.name(name);
  var before=method.equals("POST")?Map.<String,Object>of():ConsoleNativeConsumerGuard.nativeBefore(ops,detail+name);
  ConsoleNativeConsumerGuard.verify(ops,before,desired,authField);
 }
 NativeConsoleClient.Reply execute(String actor,String nativeCookie,String method,String path,Object document){
  ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","原生控制操作需要平台管理员");NativeConsoleClient.safePath(path);if(!Set.of("POST","PUT","DELETE").contains(method))throw new ApiException(405,"METHOD_NOT_ALLOWED","不支持该原生管理操作");
  String clean=java.net.URLDecoder.decode(path.split("\\?",2)[0],java.nio.charset.StandardCharsets.UTF_8);if(clean.matches("/v1/consumers/platform-[^/]+")||(clean.equals("/v1/consumers")&&Objects.toString(GatewayInventory.map(document).get("name"),"").startsWith("platform-")))throw new ApiException(409,"MANAGED_CONSUMER_PROTECTED","该凭据由中台维护，请通过应用 Key 管理进行轮换或撤销");
  if(clean.matches("/v1/(?:routes|ai/routes|mcpServer)/platform-[^/]+")||(clean.matches("/v1/(?:routes|ai/routes|mcpServer)")&&Objects.toString(GatewayInventory.map(document).get("name"),"").startsWith("platform-")))throw new ApiException(409,"MANAGED_ROUTE_PROTECTED","该接口由中台发布，请通过能力版本及下架流程修改");
  if(clean.matches("/v1/ai/providers/platform-model-[^/]+")||(clean.equals("/v1/ai/providers")&&Objects.toString(GatewayInventory.map(document).get("name"),"").startsWith("platform-model-")))throw new ApiException(409,"MANAGED_PROVIDER_PROTECTED","该提供者关联中台模型部署，修改必须同步发布部署版本");
  if(clean.matches("/v1/ai/providers(?:/[^/]+)?")){
   var desired=GatewayInventory.map(document);
   String name=clean.equals("/v1/ai/providers")?Objects.toString(desired.get("name"),""):clean.substring("/v1/ai/providers/".length());
   var before=method.equals("POST")?Map.<String,Object>of():ConsoleNativeConsumerGuard.nativeBefore(ops,"/v1/ai/providers/"+name);
   NativeAiProviderAccess.protectNativeProvider(ops.catalog,name,before,desired);
  }
  if(!method.equals("DELETE")&&clean.matches("/v1/ai/routes(?:/[^/]+)?"))
   NativeAiProviderAccess.protectNativeRoute(ops.catalog,GatewayInventory.map(document));
  String id=KeyVault.id("native"),fingerprint=ops.catalog.vault.fingerprint(CapabilityModels.encode(Arrays.asList(method,path,document)));var c=ops.catalog;
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire(id)){
   if("PUT".equals(method)&&clean.matches("/v1/(?:global|routes/[^/]+|domains/[^/]+)/plugin-instances/ip-restriction"))NativeIpRestriction.validateNative(GatewayInventory.map(document));
   if(clean.matches("/v1/routes(?:/[^/]+)?")||clean.matches("/v1/ai/routes(?:/[^/]+)?")||clean.matches("/v1/mcpServer(?:/[^/]+)?"))ops.guardNativeSdkRouteWrite();
   Object outgoing=document;String outgoingMethod=method,outgoingPath=path;
   if(clean.equals("/v1/mcpServer/consumers")&&Set.of("PUT","DELETE").contains(method)){
    var delta=GatewayInventory.map(document);String name=Objects.toString(delta.get("mcpServerName"),"");ConsoleResourceConfigurations.name(name);
    var before=ConsoleNativeConsumerGuard.nativeBefore(ops,"/v1/mcpServer/"+name);
    if("DIRECT_ROUTE".equals(before.get("type"))){
     var requested=GatewayConsoleOperations.strings(delta.get("consumers"));if(requested.isEmpty())throw CapabilityModels.invalid("必须选择应用消费者");if(method.equals("PUT"))ConsoleNativeConsumerGuard.verifyNames(ops,requested);
     var current=ops.externalBusiness("mcp-servers",before);var auth=new LinkedHashMap<String,Object>(GatewayInventory.map(current.get("consumerAuthInfo")));var allowed=new TreeSet<>(GatewayConsoleOperations.strings(auth.get("allowedConsumers")));
     if(method.equals("PUT"))allowed.addAll(requested);else allowed.removeAll(requested);auth.put("allowedConsumers",List.copyOf(allowed));
     var replacement=new LinkedHashMap<String,Object>(before);replacement.put("consumerAuthInfo",auth);outgoing=replacement;outgoingMethod="PUT";outgoingPath="/v1/mcpServer";
    }
   }
   if(method.equals("PUT")&&(clean.matches("/v1/ai/routes/[^/]+")||clean.equals("/v1/mcpServer"))){
    var desired=GatewayInventory.map(document);String kind=clean.startsWith("/v1/ai/routes/")?"ai-routes":"mcp-servers";
    String name=Objects.toString(desired.get("name"),"");ConsoleResourceConfigurations.name(name);if(kind.equals("ai-routes")&&!clean.equals("/v1/ai/routes/"+name))throw CapabilityModels.invalid("模型接口名称不能改变");
    String detail=kind.equals("ai-routes")?"/v1/ai/routes/"+name:"/v1/mcpServer/"+name;
    var before=ConsoleNativeConsumerGuard.nativeBefore(ops,detail);
    if(before.isEmpty()){if(!kind.equals("mcp-servers"))throw new ApiException(404,"NOT_FOUND","模型接口不存在");}
    else{var current=ops.externalBusiness(kind,before);outgoing=ConsoleExternalBusinessAuth.nativeWrite(desired,before,current);}
   }
   if(Set.of("POST","PUT").contains(method)&&clean.matches("/v1/ai/providers(?:/[^/]+)?")){
    var proposed=GatewayInventory.map(outgoing);String provider=Objects.toString(proposed.get("name"),"");ConsoleResourceConfigurations.name(provider);
    var before=method.equals("POST")?Map.<String,Object>of():ConsoleNativeConsumerGuard.nativeBefore(ops,"/v1/ai/providers/"+provider);
    var merged=new LinkedHashMap<>(before);merged.putAll(proposed);NativeProviderProxyGuard.verify(before,merged,method);
   }
   verifyConsumerAvailability(method,clean,outgoing);
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",id,actor,"native:"+ops.hashing.digest(path),fingerprint,c.vault.encrypt(CapabilityModels.encode(Map.of("method",method,"path",path)),id+":before"),c.vault.encrypt(CapabilityModels.encode(outgoing),id+":desired"));
   try{lease.renew();var result=ops.nativeApi.exchange(outgoingMethod,outgoingPath,outgoing,nativeCookie);boolean passed=result.status()<300&&!Boolean.FALSE.equals(result.document().get("success"));if(passed&&clean.matches("/v1/ai/routes/[^/]+")&&method.equals("PUT"))NativeDirectGrantReconciler.reconcile(ops,actor,"ai-routes",clean.substring("/v1/ai/routes/".length()));if(passed&&(clean.equals("/v1/mcpServer")&&method.equals("PUT")||clean.equals("/v1/mcpServer/consumers")&&Set.of("PUT","DELETE").contains(method))){var input=GatewayInventory.map(document);String name=Objects.toString(input.get(clean.endsWith("/consumers")?"mcpServerName":"name"),"");if(!name.isBlank())NativeDirectGrantReconciler.reconcile(ops,actor,"mcp-servers",name);}c.db.update("UPDATE console_native_attempt SET state=? WHERE id=?",passed?"SUCCEEDED":"UNCERTAIN",id);c.audit(actor,"gateway.native."+method.toLowerCase(Locale.ROOT),id);return result;}catch(RuntimeException e){c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);throw e;}
  }
 }
}
