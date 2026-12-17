package com.ciic.platform;
import java.util.*;import org.springframework.http.ResponseEntity;
// Test-only representation of the retired browser bridge.
final class NativeConsoleBridgeController {
 final GatewayConsoleOperations operations;final ConsoleServiceSources sources;final ConsoleProxyServers proxies;final NativeConsolePassthrough passthrough;final ConsoleManagedPlugins managedPlugins;final NativeConsolePrincipal principal;final ConsoleMcpRoutes mcp;final ConsoleAiRoutes ai;
 NativeConsoleBridgeController(GatewayConsoleOperations operations,ConsoleServiceSources sources,ConsoleProxyServers proxies,NativeConsolePassthrough passthrough,ConsoleManagedPlugins managedPlugins,NativeConsolePrincipal principal,ConsoleMcpRoutes mcp,ConsoleAiRoutes ai){this.operations=operations;this.sources=sources;this.proxies=proxies;this.passthrough=passthrough;this.managedPlugins=managedPlugins;this.principal=principal;this.mcp=mcp;this.ai=ai;}
 record Dispatch(String method,String path,Object document){}
 // Retained for historical compatibility tests only. No HTTP mapping.
 ResponseEntity<?> dispatch(String token,String cookie,Dispatch input){String actor=principal.verify(token,cookie);try(var audit=ConsoleAuditOrigin.nativeConsole(principal.client.username)){return dispatchVerified(actor,cookie,new Dispatch(input.method(),ai.nativePath(input.path()),input.document()));}}
 ResponseEntity<?> dispatchVerified(String actor,String cookie,Dispatch input){NativeConsoleClient.safePath(input.path());var proxyResponse=proxyNative(actor,input);if(proxyResponse!=null)return proxyResponse;if("GET".equals(input.method())){var aiValue=ai.read(actor,input.path());if(aiValue.isPresent())return ResponseEntity.ok().header("Cache-Control","no-store").body(aiValue.get());var value=mcp.read(actor,input.path());if(value.isPresent())return ResponseEntity.ok().header("Cache-Control","no-store").body(value.get());}else{RetiredNativeConsoleEditGuard.check(operations,input.method(),input.path(),input.document());var removal=new ConsoleRouteLifecycle(operations).remove(actor,input.method(),input.path());if(removal.isPresent())return completion(actor,"",removal.get(),()->Map.of("success",true,"data",Map.of("state",operations.catalog.get(actor,removal.get().get("capabilityId").toString()).get("status"),"historyPreserved",true)));var pluginOperation=managedPlugins.write(actor,input.method(),input.path(),input.document());if(pluginOperation.isPresent()){String route=input.path().split("/")[3];return completion(actor,route,pluginOperation.get(),()->Map.of("success",true,"data",Map.of("published",true)));}var aiOperation=ai.write(actor,input.method(),input.path(),input.document());if(aiOperation.isPresent()){String clean=input.path().split("\\?",2)[0];if(clean.startsWith("/v1/ai/providers/")){String provider=clean.substring("/v1/ai/providers/".length());return completion(actor,provider,aiOperation.get(),()->Map.of("success",true,"data",ai.provider(actor,ai.providers().get(provider))));}String name=clean.substring("/v1/ai/routes/".length());return completion(actor,name,aiOperation.get(),()->Map.of("success",true,"data",ai.project(actor,name)));}var operation=mcp.write(actor,input.method(),input.path(),input.document());if(operation.isPresent()){String name=Objects.toString(GatewayInventory.map(input.document()).getOrDefault("name",GatewayInventory.map(input.document()).get("mcpServerName")),"");return completion(actor,name,operation.get(),()->Map.of("success",true,"data",mcp.projected(mcp.configuration(actor,name))));}}if(!"GET".equals(input.method()))managedPlugins.protectMutation(input.path(),input.document() instanceof Map<?,?>?GatewayInventory.map(input.document()):null);var sourceResponse=sourceNative(actor,input);if(sourceResponse!=null)return sourceResponse;var routeResponse=routeNative(actor,input);if(routeResponse!=null)return routeResponse;if(!"GET".equals(input.method())){var result=passthrough.execute(actor,cookie,input.method(),input.path(),input.document());return ResponseEntity.status(result.status()).header("Cache-Control","no-store").body(result.document());}NativeConsoleClient.safePath(input.path());return ResponseEntity.ok().header("Cache-Control","no-store").body(input.path().split("\\?",2)[0].equals("/v1/service-sources")?sources.nativeList():managedPlugins.read(input.path()).orElseGet(()->operations.readNative(input.path())));}
 ResponseEntity<?> routeNative(String actor,Dispatch input){
  if(!"PUT".equals(input.method())||!input.path().matches("/v1/routes/[^/?]+"))return null;
  String name=input.path().substring("/v1/routes/".length());var doc=GatewayNativeProjection.editableDocument(requireDocument(input.document()));
  var operation=operations.configure(actor,name,Objects.toString(doc.get("version"),""),KeyVault.id("nativeroute"),doc);
  return completion(actor,name,operation);
 }
 ResponseEntity<?> sourceNative(String actor,Dispatch input){
  String path=input.path(),method=input.method();
  if("POST".equals(method)&&path.equals("/v1/service-sources")){
   var doc=GatewayNativeProjection.editableDocument(requireDocument(input.document()));
   sources.create(actor,KeyVault.id("nativesource"),doc);
   return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("success",true,"data",sources.nativeDocument(doc.get("name").toString())));
  }
  if("DELETE".equals(method)&&path.matches("/v1/service-sources/[^/?]+")){
   String name=path.substring("/v1/service-sources/".length());String version=sources.version(sources.current(name));
   sources.delete(actor,name,version,KeyVault.id("nativesource"));
   return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("success",true));
  }
  if("PUT".equals(method)&&path.matches("/v1/service-sources/[^/?]+")){
   String name=path.substring("/v1/service-sources/".length());var doc=GatewayNativeProjection.editableDocument(requireDocument(input.document()));
   sources.update(actor,name,Objects.toString(doc.get("version"),""),KeyVault.id("nativesource"),doc);
   return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("success",true,"data",sources.nativeDocument(name)));
  }
  return null;
 }
 ResponseEntity<?> proxyNative(String actor,Dispatch input){
  String path=java.net.URLDecoder.decode(input.path().split("\\?",2)[0],java.nio.charset.StandardCharsets.UTF_8),method=input.method();
  if(!path.equals("/v1/proxy-servers")&&!path.matches("/v1/proxy-servers/[^/]+"))return null;
  sources.administrator(actor);
  if("GET".equals(method)&&path.equals("/v1/proxy-servers"))return ResponseEntity.ok().header("Cache-Control","no-store").body(proxies.nativeList());
  if("GET".equals(method))return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("success",true,"data",proxies.read(path.substring("/v1/proxy-servers/".length()))));
  if(!Set.of("POST","PUT","DELETE").contains(method))throw new ApiException(405,"METHOD_NOT_ALLOWED","不支持该代理操作");
  if("POST".equals(method)!=path.equals("/v1/proxy-servers"))throw new ApiException(405,"METHOD_NOT_ALLOWED","不支持该代理操作");
  Map<String,Object> doc="DELETE".equals(method)?null:requireDocument(input.document());String name="POST".equals(method)?Objects.toString(doc.get("name"),""):path.substring("/v1/proxy-servers/".length());
  String expected="POST".equals(method)?"ABSENT":"DELETE".equals(method)?proxies.read(name).get("version").toString():Objects.toString(doc.get("version"),"");
  // The native form sends no idempotency key; separate user submissions must not be
  // confused with an earlier create/delete of an identical proxy configuration.
  String idem=KeyVault.id("nativeproxy");proxies.mutate(actor,name,method,expected,idem,doc);
  return ResponseEntity.ok().header("Cache-Control","no-store").body("DELETE".equals(method)?Map.of("success",true):Map.of("success",true,"data",proxies.read(name)));
 }
 static Map<String,Object> requireDocument(Object value){if(!(value instanceof Map<?,?>))throw new ApiException(400,"INVALID_DOCUMENT","配置必须为对象");return GatewayInventory.map(value);}
 ResponseEntity<?> completion(String actor,String name,Map<String,Object> operation){return completion(actor,name,operation,()->operations.readNative("/v1/routes/"+name));}
 ResponseEntity<?> completion(String actor,String name,Map<String,Object> operation,java.util.function.Supplier<Map<String,Object>> result){long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(20);while(!"SUCCEEDED".equals(operation.get("state"))){if(Set.of("CANCELLED","BLOCKED","FAILED","ROLLBACK_REQUESTED","ROLLING_BACK").contains(Objects.toString(operation.get("state"),"")))return ResponseEntity.status(409).header("Cache-Control","no-store").body(Map.of("success",false,"message","配置未生效，请查看操作结果或恢复原版本","data",operation));if(System.nanoTime()>deadline)return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("success",false,"message","配置仍在发布，请刷新查看操作结果；请勿重复提交新修改","data",operation));try{Thread.sleep(200);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_CONSOLE_INTERRUPTED","等待已中断，后台操作继续执行");}operation=operations.catalog.operation(actor,operation.get("operationId").toString());}return ResponseEntity.ok().header("Cache-Control","no-store").body(result.get());}

}
