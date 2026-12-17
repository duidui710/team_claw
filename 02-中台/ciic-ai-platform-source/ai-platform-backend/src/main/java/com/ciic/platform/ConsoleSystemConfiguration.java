package com.ciic.platform;

import java.util.*;
import org.yaml.snakeyaml.Yaml;

/** Market editor for the single native global ConfigMap, with no Kubernetes-mode Console credentials. */
final class ConsoleSystemConfiguration {
 static final String PATH="/system/higress-config"; // Legacy non-Kubernetes review transport only.
 final GatewayConsoleOperations ops;
 ConsoleSystemConfiguration(GatewayConsoleOperations ops){this.ops=ops;}
 void admin(String actor){ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","全局配置需要平台管理员权限");}
 boolean machine(){return ops.inventory.connection.mode==NativeGatewayConnection.Mode.KUBERNETES;}
 Map<String,Object> current(){
  Map<String,Object> raw;
  if(machine()){
   raw=ops.writer.request(ops.inventory.connection.systemConfig(),"GET",null);
   if(raw==null)throw new ApiException(404,"NOT_FOUND","原生全局配置不存在");
  }else{
   Object data=ops.nativeApi.call("GET",PATH,null).document().get("data");
   if(!(data instanceof String text))throw unexpected();
   raw=ConsoleResourceConfigurations.settings(text);
  }
  var meta=GatewayInventory.map(raw.get("metadata"));
  if(!"v1".equals(raw.get("apiVersion"))||!"ConfigMap".equals(raw.get("kind"))||!"higress-config".equals(meta.get("name")))throw unexpected();
  if(machine()&&(!ops.inventory.connection.namespace.equals(meta.get("namespace"))||
    !(meta.get("uid") instanceof String uid)||uid.isBlank()||
    !(meta.get("resourceVersion") instanceof String rv)||rv.isBlank()))throw unexpected();
  if(raw.get("data")!=null&&(!(raw.get("data") instanceof Map<?,?> data)||data.values().stream().anyMatch(v->!(v instanceof String))))throw unexpected();
  return raw;
 }
 static ApiException unexpected(){return new ApiException(503,"NATIVE_RESOURCE_SHAPE_CHANGED","原生全局配置格式或身份发生变化");}
 Map<String,Object> parsed(Map<String,Object> raw){var out=new LinkedHashMap<String,Object>();GatewayInventory.map(raw.get("data")).forEach((k,v)->out.put(k,ConsoleResourceConfigurations.settings(v)));return out;}
 String version(Map<String,Object> raw){return ConfigurationVersion.of(ops.catalog.vault,raw);}
 Map<String,Object> read(String actor){
  admin(actor);var raw=current();var sections=parsed(raw);var safe=GatewaySafeView.value("configuration",Map.of("data",sections));
  // Raw annotations and managedFields are not part of the edit contract and may include embedded copies of data.
  var metadata=new LinkedHashMap<String,Object>();var meta=GatewayInventory.map(raw.get("metadata"));
  for(String key:List.of("name","namespace","uid","resourceVersion"))if(meta.get(key)!=null)metadata.put(key,meta.get(key));
  return Map.of("configurationVersion",version(raw),"configuration",Map.of("metadata",metadata,"data",GatewayInventory.map(safe).get("data")),"editableConfiguration",safe,"restartNotice","mesh和meshNetworks修改需要重启网关才会生效；此页面不会自动重启网关。");
 }
 Map<String,Object> write(String actor,String expected,String idem,Map<String,Object> input){
  admin(actor);
  if(expected==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");
  if(idem==null||idem.isBlank()||idem.length()>200||input==null||!input.keySet().equals(Set.of("data"))||!(input.get("data") instanceof Map<?,?>)||CapabilityModels.encode(input).length()>262144)
   throw CapabilityModels.invalid("全局配置须提供data对象与幂等标识，大小小于256KiB");
  var c=ops.catalog;String id=c.vault.fingerprint(actor+":system:"+idem),digest=c.vault.fingerprint(CapabilityModels.encode(Arrays.asList(expected,input)));
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("system-"+id.substring(0,40))){
   var rows=c.db.queryForList("SELECT state,request_digest FROM console_native_attempt WHERE id=?",id);
   if(!rows.isEmpty()){
    var row=rows.getFirst();if(!digest.equals(row.get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");
    if("REJECTED".equals(row.get("state")))throw conflicting();
    if(!"SUCCEEDED".equals(row.get("state")))throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果不确定，请核对实际配置");
    return Map.of("state","SUCCEEDED","operationId",id);
   }
   var raw=current();if(!version(raw).equals(expected))throw conflicting();
   var sections=parsed(raw);var before=Map.of("data",sections);
   var merged=GatewayInventory.map(ConsoleMaskedEdit.merge(before,input));var desired=new LinkedHashMap<>(raw);
   var values=new LinkedHashMap<>(GatewayInventory.map(raw.get("data")));var yaml=new Yaml();
   GatewayInventory.map(merged.get("data")).forEach((k,v)->{
    if(!(v instanceof Map<?,?>))throw CapabilityModels.invalid("全局配置分区须为对象");
    if(!Objects.equals(sections.get(k),v))values.put(k,yaml.dump(v));
   });
   desired.put("data",values);
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",id,actor,"system:higress-config",digest,c.vault.encrypt(CapabilityModels.encode(raw),id+":before"),c.vault.encrypt(CapabilityModels.encode(desired),id+":desired"));
   try{
    lease.renew();if(!before.equals(merged)){
     if(machine())ops.writer.request(ops.inventory.connection.systemConfig(),"PUT",desired);
     else ops.nativeApi.call("PUT",PATH,Map.of("config",yaml.dump(desired)));
    }
    c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);c.audit(actor,"gateway.system.configuration",id);return Map.of("state","SUCCEEDED","operationId",id);
   }catch(ApiException e){
    if(machine()&&"NATIVE_VERSION_CONFLICT".equals(e.code)){
     c.db.update("UPDATE console_native_attempt SET state='REJECTED' WHERE id=?",id);throw conflicting();
    }
    c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);throw e;
   }catch(RuntimeException e){c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);throw e;}
  }
 }
 static ApiException conflicting(){return new ApiException(409,"VERSION_CONFLICT","全局配置已变化，请刷新后编辑");}
}
