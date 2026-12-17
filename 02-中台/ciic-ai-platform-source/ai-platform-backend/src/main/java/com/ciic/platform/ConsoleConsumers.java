package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** Native Key Auth consumers shared with the formal administrator UI; platform application keys stay lifecycle-managed. */
@Service final class ConsoleConsumers {
 final GatewayConsoleOperations ops;
 ConsoleConsumers(GatewayConsoleOperations ops){this.ops=ops;}
 void administrator(String actor){ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","消费者配置需要平台管理员权限");}
 static void name(String name){if(name==null||!name.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,62}"))throw CapabilityModels.invalid("消费者名称无效");}
 static boolean generated(String name){return name.startsWith("platform-");}
 Map<String,Object> current(String name){name(name);var reply=ops.readNative("/v1/consumers");if(!(reply.get("data") instanceof List<?> list))throw new ApiException(503,"NATIVE_CONSUMER_SHAPE_CHANGED","原生消费者响应格式发生变化");return list.stream().map(GatewayInventory::map).filter(x->name.equals(x.get("name"))).findFirst().orElseThrow(()->new ApiException(404,"NOT_FOUND","消费者不存在"));}
 String version(Map<String,Object> consumer){return ConfigurationVersion.of(ops.catalog.vault,consumer);}
 Map<String,Object> project(Map<String,Object> raw){var view=new LinkedHashMap<>(raw);view.put("version",version(raw));return view;}
 Map<String,Object> nativeDocument(String name){return project(current(name));}
 Map<String,Object> nativeList(){var result=new LinkedHashMap<>(ops.readNative("/v1/consumers"));if(!(result.get("data") instanceof List<?> list))throw new ApiException(503,"NATIVE_CONSUMER_SHAPE_CHANGED","原生消费者响应格式发生变化");result.put("data",list.stream().map(GatewayInventory::map).map(x->{var copy=new LinkedHashMap<>(x);copy.put("version",version(x));return copy;}).toList());return result;}
 static boolean bearer(Map<String,Object> raw){return raw.get("credentials") instanceof List<?> values&&values.size()==1&&"key-auth".equals(GatewayInventory.map(values.getFirst()).get("type"))&&"BEARER".equals(GatewayInventory.map(values.getFirst()).get("source"));}
 Map<String,Object> summary(Map<String,Object> raw){String name=raw.get("name").toString();var values=raw.get("credentials") instanceof List<?> list?list:List.of();boolean supported=raw.get("nativeCredentialEditable") instanceof Boolean flag?flag:bearer(raw);var out=new LinkedHashMap<String,Object>();out.put("consumerName",name);out.put("configurationVersion",version(raw));out.put("configuration",GatewaySafeView.value("configuration",project(raw)));out.put("managed",generated(name));out.put("editable",!generated(name)&&supported);out.put("credentialTypes",values.stream().map(GatewayInventory::map).map(x->Objects.toString(x.get("type"),"UNKNOWN")).toList());out.put("sources",values.stream().map(GatewayInventory::map).map(x->Objects.toString(x.get("source"),"UNKNOWN")).toList());out.put("keyCount",values.stream().map(GatewayInventory::map).mapToInt(x->x.get("values") instanceof List<?> keys?keys.size():0).sum());out.put("editRestriction",generated(name)?"由中台应用或能力管理维护":supported?"":"该凭据不符合此表单支持的原生配置，或原生全局鉴权已关闭；不会自动转换。");
  if(values.size()==1&&supported){var credential=GatewayInventory.map(values.getFirst());
   out.put("credentialInput",Map.of("source",credential.get("source"),"fieldName",Objects.toString(credential.get("key"),"")));
  }
  out.put("supportedCredentialSources",supportedSources());
  if(raw.get("nativeParentUid") instanceof String uid)out.put("nativeResource",Map.of("kind","WasmPlugin","name",NativeConsumerStore.PLUGIN,
      "namespace",ops.inventory.connection.namespace,"uid",uid,"resourceVersion",raw.get("version"),"scope","defaultConfig.consumers"));
  return out;}
 Map<String,Object> read(String actor,String name){administrator(actor);return summary(current(name));}
 static Set<String> nativeNames(Map<String,Object> document){if(!(document.get("data") instanceof List<?> rows))throw new ApiException(503,"NATIVE_CONSUMER_SHAPE_CHANGED","原生消费者列表格式发生变化");var names=new HashSet<String>();for(var row:rows){String name=Objects.toString(GatewayInventory.map(row).get("name"),"");if(!name.isBlank())names.add(name);}return names;}
 Map<String,Object> list(String actor){
  administrator(actor);
  var document=ops.readNative("/v1/consumers");
  if(!(document.get("data") instanceof List<?> rows))throw new ApiException(503,"NATIVE_CONSUMER_SHAPE_CHANGED","原生消费者列表格式发生变化");
  var nativeNames=ops.nativeConsumerMachine()?nativeNames(document):ops.nativeConsumerNames();
  var items=rows.stream().map(GatewayInventory::map).map(this::summary).toList();
  var appIds=items.stream().map(x->applicationId(Objects.toString(x.get("consumerName"),""))).filter(Objects::nonNull).distinct().toList();
  var appNames=new HashMap<String,String>();
  // Keep database reads bounded even for a large native directory.
  for(int start=0;start<appIds.size();start+=100){
   var batch=appIds.subList(start,Math.min(start+100,appIds.size()));
   String parameters=String.join(",",Collections.nCopies(batch.size(),"?"));
   for(var app:ops.catalog.db.queryForList("SELECT id,name FROM application WHERE id IN ("+parameters+")",batch.toArray()))appNames.put(app.get("id").toString(),app.get("name").toString());
  }
  return Map.of("supportedCredentialSources",supportedSources(),"items",items.stream().map(x->{
   var result=new LinkedHashMap<>(x);String name=x.get("consumerName").toString();
   result.put("nativeAvailable",nativeNames.contains(name));
   String appId=applicationId(name);if(appId!=null&&appNames.containsKey(appId))result.put("applicationName",appNames.get(appId));
   return result;
  }).toList());
 }
 static String applicationId(String consumer){return consumer.matches("platform-[a-f0-9]{32}")?"app-"+consumer.substring("platform-".length()):null;}
 List<String> supportedSources(){return ops.nativeConsumerMachine()?List.of("BEARER","HEADER","QUERY"):List.of("BEARER");}

 void validate(Map<String,Object> desired){
  if(!(desired.get("credentials") instanceof List<?> list)||list.size()!=1)throw CapabilityModels.invalid("须声明一种访问凭据来源");
  var credential=GatewayInventory.map(list.getFirst());
  if(!"key-auth".equals(credential.get("type"))||!(credential.get("source") instanceof String source)||!supportedSources().contains(source)||
     !(credential.get("values") instanceof List<?> keys)||keys.isEmpty()||keys.size()>8)throw CapabilityModels.invalid("须为支持的来源填写 1 至 8 个凭据");
  Object field=credential.get("key");
  if("BEARER".equals(source)){
   if(field!=null)throw CapabilityModels.invalid("Bearer 固定使用 Authorization 请求头");
  }else if(!(field instanceof String name)||name.length()>256||
    !("HEADER".equals(source)?name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"):
        name.codePoints().noneMatch(c->Character.isISOControl(c)||Character.isWhitespace(c)||"&=#?%+".indexOf(c)>=0)&&!name.isBlank())){
   throw CapabilityModels.invalid("请求头或查询参数名称无效");
  }
  for(var key:keys)if(!(key instanceof String token)||token.isBlank()||token.length()>4096||token.contains(GatewaySafeView.HIDDEN)||
      ("HEADER".equals(source)&&!token.equals(token.strip()))||
      token.codePoints().anyMatch(c->Character.isISOControl(c)||("BEARER".equals(source)&&Character.isWhitespace(c))))
   throw CapabilityModels.invalid("凭据包含空白、控制字符或隐藏占位符");
  if("HEADER".equals(source)&&"Authorization".equalsIgnoreCase(field.toString())&&keys.stream().allMatch(v->v.toString().startsWith("Bearer ")))
   throw CapabilityModels.invalid("Authorization 的 Bearer 凭据请使用 Bearer 来源，不填写 Bearer 前缀");
 }

 void requireReplacementWhenChangingSource(Map<String,Object> before,Map<String,Object> desired,Map<String,Object> submitted){
  if(!(before.get("credentials") instanceof List<?> old)||old.size()!=1)return;
  var prior=GatewayInventory.map(old.getFirst());
  var next=GatewayInventory.map(((List<?>)desired.get("credentials")).getFirst());
  if(Objects.equals(prior.get("source"),next.get("source"))&&Objects.equals(prior.get("key"),next.get("key")))return;
  if(submitted==null||!(submitted.get("credentials") instanceof List<?> input)||input.size()!=1||
      !(GatewayInventory.map(input.getFirst()).get("values") instanceof List<?> values)||values.isEmpty()||
      values.stream().anyMatch(v->!(v instanceof String text)||text.contains(GatewaySafeView.HIDDEN)))
   throw CapabilityModels.invalid("更改来源或字段名时必须明确填写替换凭据");
 }

 Map<String,Object> update(String actor,String name,String expected,String idem,Map<String,Object> input){return mutate(actor,name,"PUT",expected,idem,input);}
 Map<String,Object> create(String actor,String idem,Map<String,Object> input){if(input==null)throw CapabilityModels.invalid("缺少消费者配置");return mutate(actor,Objects.toString(input.get("name"),""),"POST","ABSENT",idem,input);}
 Map<String,Object> delete(String actor,String name,String expected,String idem){return mutate(actor,name,"DELETE",expected,idem,null);}
 Map<String,Object> mutate(String actor,String name,String method,String expected,String idem,Map<String,Object> input){
  administrator(actor);name(name);if(generated(name))throw new ApiException(409,"GENERATED_CONSUMER_PROTECTED","该来源由中台应用、试用或发布流程维护，请通过对应业务管理");
  if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效幂等标识");
  var c=ops.catalog;String digest=c.vault.fingerprint(CapabilityModels.encode(Arrays.asList(method,expected,input))),key=c.vault.fingerprint(actor+":consumer:"+name+":"+idem);
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("console-consumer-"+key.substring(0,40))){
   var previous=c.db.queryForList("SELECT request_digest,state FROM console_native_attempt WHERE id=?",key);
   if(!previous.isEmpty()){if(!digest.equals(previous.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");if("SUCCEEDED".equals(previous.getFirst().get("state")))return result(name,key);if("REJECTED".equals(previous.getFirst().get("state")))throw stale();throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果尚未确认，请刷新实际配置核对，不能自动重放");}
   var store=ops.nativeConsumerMachine()?new NativeConsumerStore(ops):null;
   var nativeBefore=store==null?null:store.read();
   Map<String,Object> raw;
   if(nativeBefore!=null){var entry=nativeBefore.entry(name);raw=entry.isEmpty()?Map.of():nativeBefore.project(entry);}
   else try{raw=current(name);}catch(ApiException e){if(!"POST".equals(method)||e.status!=404)throw e;raw=Map.of();}
   if("POST".equals(method)){if(!raw.isEmpty())throw new ApiException(409,"CONSUMER_ALREADY_EXISTS","同名消费者已存在");}else if(raw.isEmpty()||!Objects.equals(version(raw),expected))throw stale();
   Map<String,Object> desired=new LinkedHashMap<>();if(!"DELETE".equals(method)){desired.putAll(GatewayInventory.map(ConsoleMaskedEdit.merge(raw,input)));if(!name.equals(desired.get("name")))throw CapabilityModels.invalid("不能在编辑时改变消费者名称");if("PUT".equals(method))desired.put("version",raw.get("version"));else desired.remove("version");if(desired.get("version")==null)desired.remove("version");validate(desired);requireReplacementWhenChangingSource(raw,desired,input);}
   var nativeDesired=nativeBefore==null?null:nativeBefore.change(name,method,desired);
   Object journalBefore=raw,journalDesired=desired;
   if(nativeBefore!=null){
    journalBefore=Map.of("uid",nativeBefore.uid,"resourceVersion",nativeBefore.resourceVersion,"consumer",nativeBefore.entry(name));
    var after=new NativeConsumerStore.Snapshot(ops.inventory.connection.namespace,nativeDesired);
    journalDesired=Map.of("uid",after.uid,"resourceVersion",after.resourceVersion,"consumer",after.entry(name));
   }
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",key,actor,"consumer:"+name,digest,c.vault.encrypt(CapabilityModels.encode(journalBefore),key+":before"),c.vault.encrypt(CapabilityModels.encode(journalDesired),key+":desired"));
   try{lease.renew();if(store!=null)store.save(nativeBefore,nativeDesired);else ops.nativeApi.call(method,"/v1/consumers"+("POST".equals(method)?"":"/"+name),"DELETE".equals(method)?null:desired);c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",key);c.audit(actor,"gateway.service-consumer."+method.toLowerCase(Locale.ROOT),name);return result(name,key);}catch(RuntimeException e){
    if(store!=null&&e instanceof ApiException failure&&"NATIVE_VERSION_CONFLICT".equals(failure.code)){
     c.db.update("UPDATE console_native_attempt SET state='REJECTED' WHERE id=?",key);throw stale();
    }
    c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",key);throw e;
   }
  }
 }

 static ApiException stale(){return new ApiException(409,"VERSION_CONFLICT","另一侧消费者已变化，请刷新后重新编辑");}
 Map<String,Object> result(String name,String key){return Map.of("operationId",key,"state","SUCCEEDED","kind","NATIVE_CONSUMER_CONFIGURATION","consumerName",name);}
}
