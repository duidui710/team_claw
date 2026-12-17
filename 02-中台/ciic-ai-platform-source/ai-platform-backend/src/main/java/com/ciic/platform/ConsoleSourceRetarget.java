package com.ciic.platform;

import java.util.*;
import java.util.regex.Pattern;

/** A source port/protocol edit updates its existing references, retaining route identity and credentials. */
final class ConsoleSourceRetarget {
 record Change(String path,Map<String,Object> before,Map<String,Object> desired){}
 static List<Change> prepare(ConsoleServiceSources service,Map<String,Object> before,Map<String,Object> desired){
  var n=service.ops.writer;if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return List.of();
  Object oldPort=before.get("port"),newPort=desired.get("port");
  boolean portChanged=!Objects.equals(Objects.toString(oldPort,""),Objects.toString(newPort,""));
  boolean https="https".equalsIgnoreCase(Objects.toString(desired.get("protocol"),""));
  boolean protocolChanged=https!="https".equalsIgnoreCase(Objects.toString(before.get("protocol"),""));
  if(!portChanged&&!protocolChanged)return List.of();

  String name=before.get("name").toString(),type=before.get("type").toString();
  var pattern=Pattern.compile("(?<![A-Za-z0-9._-])("+Pattern.quote(name+"."+type+":")+")"+Pattern.quote(Objects.toString(oldPort,""))+"(?![A-Za-z0-9._-])");
  var result=new ArrayList<Change>();
  for(var route:service.references(name)){
   var copy=n.copy(route);var meta=GatewayInventory.map(copy.get("metadata"));var annotations=GatewayInventory.map(meta.get("annotations"));String destinations=Objects.toString(annotations.get("higress.io/destination"),"");
   if(!pattern.matcher(destinations).find())continue;
   if(portChanged){
    annotations.put("higress.io/destination",pattern.matcher(destinations).replaceAll(m->m.group(1)+newPort));
    for(String key:new ArrayList<>(annotations.keySet()))if(key.startsWith("higress.io/exact-match-header-")&&annotations.get(key) instanceof String value)annotations.put(key,replaceClusters(value,name,type,oldPort,newPort));
   }
   if(protocolChanged){
    String others=pattern.matcher(destinations).replaceAll("").replaceAll("(?m)\\b[0-9]+%\\s*","").strip();
    if(!others.isBlank())throw new ApiException(409,"MIXED_UPSTREAM_PROTOCOL","同一路由的多个来源需要统一后端协议，请先在路由中调整来源");
    if(https)annotations.put("higress.io/backend-protocol","HTTPS");else annotations.remove("higress.io/backend-protocol");
   }
   if(n.digest(copy).equals(n.digest(route)))continue;
   String path=n.ingress+meta.get("name");
   for(var binding:n.catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE resource_path=?",path))if(!Objects.equals(binding.get("resource_uid"),n.uid(route))||!Objects.equals(binding.get("spec_digest"),n.digest(route)))throw new ApiException(409,"NATIVE_DRIFT","引用路由存在尚未处理的外部变更，请先核对路由配置");
   result.add(new Change(path,route,copy));
  }
  if(portChanged){
   for(var plugin:service.ops.authPlugins()){
    var copy=n.copy(plugin);copy.put("spec",replaceClusters(copy.get("spec"),name,type,oldPort,newPort));if(n.digest(copy).equals(n.digest(plugin)))continue;
    String path=n.wasm+GatewayInventory.map(plugin.get("metadata")).get("name");
    for(var binding:n.catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE resource_path=?",path))if(!Objects.equals(binding.get("resource_uid"),n.uid(plugin))||!Objects.equals(binding.get("spec_digest"),n.digest(plugin)))throw new ApiException(409,"NATIVE_DRIFT","引用插件存在尚未处理的外部变更，请先核对插件配置");
    result.add(new Change(path,plugin,copy));
   }
  }
  return result;
 }
 static Object replaceClusters(Object value,String source,String type,Object oldPort,Object newPort){
  if(value instanceof String text)return Pattern.compile(Pattern.quote("outbound|"+oldPort+"||"+source+"."+type)+"(?=$|[^A-Za-z0-9._-])").matcher(text).replaceAll(java.util.regex.Matcher.quoteReplacement("outbound|"+newPort+"||"+source+"."+type));
  if(value instanceof List<?> list)return list.stream().map(x->replaceClusters(x,source,type,oldPort,newPort)).toList();
  if(value instanceof Map<?,?> map){var out=new LinkedHashMap<String,Object>();map.forEach((k,v)->out.put(k.toString(),replaceClusters(v,source,type,oldPort,newPort)));return out;}return value;
 }
 static void apply(GatewayConsoleOperations ops,String actor,String operation,List<Change> changes){
  var n=ops.writer;for(var change:changes){
   String id=ops.catalog.vault.fingerprint(operation+":"+change.path());var current=read(ops,change.path());
   if(!Objects.equals(n.uid(current),n.uid(change.before())))throw new ApiException(409,"NATIVE_DRIFT","引用路由已重建，不能覆盖");
   if(!n.digest(current).equals(n.digest(change.before()))&&!n.digest(current).equals(n.digest(change.desired())))throw new ApiException(409,"NATIVE_DRIFT","引用路由在来源修改期间发生变化");
   ops.catalog.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",id,actor,GatewayInventory.map(current.get("metadata")).get("name"),n.digest(change.desired()),ops.catalog.vault.encrypt(CapabilityModels.encode(change.before()),id+":before"),ops.catalog.vault.encrypt(CapabilityModels.encode(change.desired()),id+":desired"));
   var next=n.copy(change.desired());
   if(!n.digest(current).equals(n.digest(next)))write(ops,change.path(),current,next);
   var actual=read(ops,change.path());if(!n.digest(actual).equals(n.digest(next)))throw new ApiException(503,"SOURCE_REFERENCE_NOT_APPLIED","来源引用尚未生效");
   ops.catalog.db.update("UPDATE capability_native_binding SET spec_digest=? WHERE resource_path=? AND resource_uid=? AND spec_digest=?",n.digest(actual),change.path(),n.uid(actual),n.digest(change.before()));
   if("WasmPlugin".equals(actual.get("kind"))&&ConsolePluginRuntime.supports(actual))ops.catalog.db.update("INSERT INTO plugin_runtime_configuration(plugin_name,configuration_json,updated_by) VALUES(?,?,?) ON DUPLICATE KEY UPDATE configuration_json=VALUES(configuration_json),updated_by=VALUES(updated_by)",ConsoleManagedPlugins.name(actual),CapabilityModels.encode(ConsolePluginRuntime.parameters(actual)),actor);
   ops.catalog.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);
  }
 }
 static Map<String,Object> read(GatewayConsoleOperations ops,String path){
  try{return ops.inventory.get(path);}catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(503,"SOURCE_REFERENCE_UNAVAILABLE","暂时无法读取服务引用");}
 }
 static void write(GatewayConsoleOperations ops,String path,Map<String,Object> current,Map<String,Object> next){
  var connection=ops.writer.connection;String prefix=path.startsWith(connection.ingress())?connection.ingress():connection.wasm();String name=path.substring(prefix.length());
  if(!(path.startsWith(connection.ingress())||path.startsWith(connection.wasm()))||!name.matches("[a-z0-9][a-z0-9.-]{0,252}")||!name.equals(GatewayInventory.map(current.get("metadata")).get("name"))||!connection.namespace.equals(GatewayInventory.map(current.get("metadata")).get("namespace")))throw new ApiException(409,"SOURCE_REFERENCE_SCOPE","服务引用不在当前网关范围内");
  // List items may omit TypeMeta. Use the complete current object for a valid CAS write.
  next.put("apiVersion",current.get("apiVersion"));next.put("kind",current.get("kind"));GatewayInventory.map(next.get("metadata")).put("resourceVersion",GatewayInventory.map(current.get("metadata")).get("resourceVersion"));
  try{
   var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(connection.base+path)).timeout(java.time.Duration.ofSeconds(5)).header("Authorization","Bearer "+connection.token()).header("Content-Type","application/json").PUT(java.net.http.HttpRequest.BodyPublishers.ofString(CapabilityModels.encode(next))).build();
   var response=connection.control.send(request,java.net.http.HttpResponse.BodyHandlers.discarding());if(response.statusCode()==409||response.statusCode()==422)throw new ApiException(409,"NATIVE_VERSION_CONFLICT","服务引用已变化，请刷新后核对");if(response.statusCode()<200||response.statusCode()>=300)throw new ApiException(503,"SOURCE_REFERENCE_WRITE_FAILED","服务引用更新失败");
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"SOURCE_REFERENCE_INTERRUPTED","服务引用更新中断");}catch(Exception e){throw new ApiException(503,"SOURCE_REFERENCE_WRITE_FAILED","服务引用更新结果未确认");}
 }
 static void rollback(GatewayConsoleOperations ops,List<Change> changes){
  var n=ops.writer;var reverse=new ArrayList<>(changes);Collections.reverse(reverse);
  for(var change:reverse){
   var actual=read(ops,change.path());
   if(!Objects.equals(n.uid(actual),n.uid(change.before())))throw new ApiException(409,"NATIVE_DRIFT","服务引用已重建，不能恢复旧对象");
   if(!n.digest(actual).equals(n.digest(change.before()))){
    if(!n.digest(actual).equals(n.digest(change.desired())))throw new ApiException(409,"NATIVE_DRIFT","服务引用已由另一操作修改，不能覆盖");
    write(ops,change.path(),actual,n.copy(change.before()));actual=read(ops,change.path());
    if(!Objects.equals(n.uid(actual),n.uid(change.before()))||!n.digest(actual).equals(n.digest(change.before())))throw new ApiException(503,"SOURCE_REFERENCE_NOT_RESTORED","服务引用恢复尚未确认");
   }
   // Only verified native state may repair publication hints, including an already-restored object.
   if("WasmPlugin".equals(actual.get("kind"))&&ConsolePluginRuntime.supports(actual)){
    String name=ConsoleManagedPlugins.name(actual);var restored=ConsolePluginRuntime.parameters(actual);var attempted=ConsolePluginRuntime.parameters(change.desired());
    for(var row:ops.catalog.db.queryForList("SELECT configuration_json FROM plugin_runtime_configuration WHERE plugin_name=?",name)){
     String previous=row.get("configuration_json").toString();var values=ConsoleRouteOptions.decodeObject(previous);
     if(!ops.hashing.digest(values).equals(ops.hashing.digest(restored))&&!ops.hashing.digest(values).equals(ops.hashing.digest(attempted)))throw new ApiException(409,"NATIVE_DRIFT","运行参数已由另一操作修改，不能覆盖");
     if(ops.catalog.db.update("UPDATE plugin_runtime_configuration SET configuration_json=? WHERE plugin_name=? AND configuration_json=?",CapabilityModels.encode(restored),name,previous)!=1)throw new ApiException(409,"NATIVE_DRIFT","运行参数在恢复期间发生变化");
    }
   }
   ops.catalog.db.update("UPDATE capability_native_binding SET spec_digest=? WHERE resource_path=? AND resource_uid=? AND spec_digest=?",n.digest(actual),change.path(),n.uid(actual),n.digest(change.desired()));
  }
 }
}
