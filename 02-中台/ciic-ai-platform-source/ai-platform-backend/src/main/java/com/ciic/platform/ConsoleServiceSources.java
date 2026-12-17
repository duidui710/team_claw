package com.ciic.platform;

import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Both main pages edit the same native source; generated settings survive later business publication. */
@Service class ConsoleServiceSources {
 private static final Pattern SOURCE_NAME=Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,62}");
 private static final Pattern NATIVE_SOURCE_NAME=Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");
 final GatewayConsoleOperations ops;
 final NativeServiceSources sources;
 ConsoleServiceSources(GatewayConsoleOperations ops){this.ops=ops;this.sources=new NativeServiceSources(ops.writer);}
 boolean nativeSources(){return ops.writer.connection.mode==NativeGatewayConnection.Mode.KUBERNETES;}
 private boolean nativeOwner(String actor,String name,NativeServiceSources.Snapshot snapshot){
  var row=snapshot.row(name);
  return !row.isEmpty()&&ops.catalog.db.queryForObject("SELECT COUNT(*) FROM gateway_source_owner WHERE source_name=? AND owner_id=? AND native_parent_uid=? AND native_entry_version=?",Integer.class,name,actor,snapshot.uid(),sources.version(snapshot.uid(),row))>0;
 }
 private void authorizeNative(String actor,String name,NativeServiceSources.Snapshot snapshot){
  ops.catalog.active(actor);
  if(!ops.catalog.access.isAdmin(actor)&&!nativeOwner(actor,name,snapshot))throw new ApiException(403,"FORBIDDEN","没有此来源的有效管理关联");
 }
 private Map<String,Object> requireNative(NativeServiceSources.Snapshot snapshot,String name){
  name(name);var row=snapshot.row(name);if(row.isEmpty())throw new ApiException(404,"NOT_FOUND","服务来源不存在");return row;
 }
 private String nativeDisplayName(String name,NativeServiceSources.Snapshot snapshot){
  var rows=ops.catalog.db.queryForList("SELECT display_name FROM gateway_source_owner WHERE source_name=? AND native_parent_uid=? AND native_entry_version=? AND display_name IS NOT NULL",String.class,name,snapshot.uid(),sources.version(snapshot.uid(),snapshot.row(name)));
  return rows.isEmpty()?name:rows.getFirst();
 }
 private Map<String,Object> sourceIdentity(String name,NativeServiceSources.Snapshot snapshot){
  var connection=ops.writer.connection;
  return Map.of("clusterId",connection.clusterId,"namespace",connection.namespace,"kind","McpBridge","name",connection.bridgeName,"uid",snapshot.uid(),"scope","spec.registries", "entry",name);
 }
 record RegistrationSource(Map<String,Object> row,String displayName,NativeRegistryLink identity){}
 RegistrationSource registrationSource(String actor,String name,String expected){
  if(!nativeSources()){authorize(actor,name);return new RegistrationSource(current(name),displayName(name),null);}
  var snapshot=sources.read();authorizeNative(actor,name,snapshot);
  var row=requireNative(snapshot,name);var identity=NativeRegistryLink.observed(sources,snapshot.uid(),row);
  if(!identity.version().equals(expected))throw new ApiException(409,"VERSION_CONFLICT","服务来源已变化，请刷新后重新确认关联");
  return new RegistrationSource(row,nativeDisplayName(name,snapshot),identity);
 }
 void administrator(String actor){ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","服务发现配置需要平台管理员权限");}
 boolean permitted(String actor,String name){if(ops.catalog.access.isAdmin(actor))return true;return ops.catalog.db.queryForObject("SELECT COUNT(*) FROM gateway_source_owner WHERE source_name=? AND owner_id=?",Integer.class,name,actor)>0||ops.catalog.db.queryForObject("SELECT COUNT(*) FROM upstream u LEFT JOIN gateway_upstream_source s ON s.upstream_id=u.id WHERE u.owner_id=? AND (s.source_name=? AND s.native_service_name IS NULL OR CONCAT('platform-upstream-',REPLACE(u.id,'-',''))=?)",Integer.class,actor,name,name)>0;}
 void authorize(String actor,String name){ops.catalog.active(actor);if(nativeSources()){authorizeNative(actor,name,sources.read());return;}if(!permitted(actor,name))throw new ApiException(403,"FORBIDDEN","没有此服务资源的管理权限");}
 static void name(String name){
  if(name==null||!SOURCE_NAME.matcher(name).matches())throw CapabilityModels.invalid("服务标识须以英文字母或数字开头，最多 63 个字符，可用英文、数字、下划线、点和连字符");
 }
 static boolean marketEditable(Map<String,Object> source){
  return Set.of("dns","static").contains(Objects.toString(source.get("type"),"").trim().toLowerCase(Locale.ROOT));
 }
 static void requireMarketEditable(Map<String,Object> source){
  if(!marketEditable(source))throw new ApiException(403,"GATEWAY_ONLY_CONFIGURATION","注册中心请由超级管理员在 Higress 配置");
 }
 static boolean generated(String name){return name.startsWith("platform-")||name.endsWith(".internal");}
 static void validateProxy(Map<String,Object> before,Map<String,Object> desired,String method){
  String proxy=Objects.toString(desired.get("proxyName"),"").trim();if(proxy.isEmpty())return;
  String type=Objects.toString(desired.get("type"),"").trim(),protocol=Objects.toString(desired.get("protocol"),"").trim(),domain=Objects.toString(desired.get("domain"),"").trim();
  long addresses=Arrays.stream(domain.split("[,\\r\\n]",-1)).map(String::trim).filter(x->!x.isEmpty()).count();
  // The pinned Higress 2.2.5 proxy builds CONNECT using SNI:443, regardless of source port.
  if("dns".equalsIgnoreCase(type)&&"https".equalsIgnoreCase(protocol)&&addresses==1&&"443".equals(Objects.toString(desired.get("port"),"")))return;
  // Preserve an already-existing unsupported setting on unrelated edits; users can always clear it.
  boolean unchanged="PUT".equals(method)&&proxy.equals(Objects.toString(before.get("proxyName"),"").trim())&&type.equalsIgnoreCase(Objects.toString(before.get("type"),"").trim())&&protocol.equalsIgnoreCase(Objects.toString(before.get("protocol"),"").trim())&&domain.equals(Objects.toString(before.get("domain"),"").trim())&&Objects.equals(Objects.toString(before.get("port"),""),Objects.toString(desired.get("port"),""));
  if(!unchanged)throw CapabilityModels.invalid("出站代理仅支持单地址 DNS 域名来源的 HTTPS 443 端口，请调整连接配置或清除代理");
 }
 Map<String,Object> current(String name){if(nativeSources()){var snapshot=sources.read();return sources.project(snapshot,requireNative(snapshot,name));}name(name);var reply=ops.nativeApi.call("GET","/v1/service-sources",null).document();if(!(reply.get("data") instanceof List<?> list))throw new ApiException(503,"NATIVE_SOURCE_SHAPE_CHANGED","原生服务来源响应格式发生变化");return list.stream().map(GatewayInventory::map).filter(x->name.equals(x.get("name"))).findFirst().orElseThrow(()->new ApiException(404,"NOT_FOUND","服务来源不存在"));}
 String version(Map<String,Object> source){if(nativeSources())return Objects.toString(source.get("version"),"");var fields=new LinkedHashMap<>(source);fields.remove("version");return ConfigurationVersion.of(ops.catalog.vault,fields);}
 Map<String,Object> project(Map<String,Object> raw){var view=new LinkedHashMap<>(raw);view.put("version",version(raw));return view;}
 Map<String,Object> nativeDocument(String name){return project(current(name));}
 Map<String,Object> nativeList(){if(nativeSources()){var snapshot=sources.read();return Map.of("success",true,"data",snapshot.entries().stream().map(row->sources.project(snapshot,row)).toList());}var result=new LinkedHashMap<>(ops.nativeApi.call("GET","/v1/service-sources",null).document());if(!(result.get("data") instanceof List<?> list))throw new ApiException(503,"NATIVE_SOURCE_SHAPE_CHANGED","原生服务来源响应格式发生变化");result.put("data",list.stream().map(GatewayInventory::map).map(x->{var copy=new LinkedHashMap<>(x);copy.put("version",version(x));return copy;}).toList());return result;}
 String displayName(String name){
  if(nativeSources())return nativeDisplayName(name,sources.read());
  var rows=ops.catalog.db.queryForList("SELECT display_name FROM gateway_source_owner WHERE source_name=? AND display_name IS NOT NULL",String.class,name);
  return rows.isEmpty()?name:rows.getFirst();
 }
 Map<String,Object> read(String actor,String name){
  if(nativeSources()){
   var snapshot=sources.read();authorizeNative(actor,name,snapshot);var row=requireNative(snapshot,name);var view=sources.project(snapshot,row);boolean editable=marketEditable(view)&&!ConsoleSourceProvider.generatedProvider(name);
   return Map.of("sourceName",name,"displayName",nativeDisplayName(name,snapshot),"configurationVersion",version(view),"configuration",GatewaySafeView.value("configuration",view),"nativeIdentity",sourceIdentity(name,snapshot),"editable",editable,"editRestriction",editable?"":marketEditable(view)?"此来源由模型提供者生成，请在提供者中编辑":"注册中心请在 Higress 配置","proxyEditable",editable,"impact",impact(name,view,false));
  }
  authorize(actor,name);var raw=current(name);return Map.of("sourceName",name,"displayName",displayName(name),"configurationVersion",version(raw),"configuration",GatewaySafeView.value("configuration",project(raw)),"editable",marketEditable(raw),"editRestriction",marketEditable(raw)?"":"注册中心请在 Higress 配置","proxyEditable",marketEditable(raw)&&ConsoleSourceProvider.proxyEditable(ops,name),"impact",impact(name,raw,false));}
 List<Map<String,Object>> visible(String actor){
  ops.catalog.active(actor);
  if(nativeSources()){
   var snapshot=sources.read();boolean admin=ops.catalog.access.isAdmin(actor);
   return snapshot.entries().stream().filter(row->admin||nativeOwner(actor,row.get("name").toString(),snapshot)).map(row->{
    var name=row.get("name").toString();var view=sources.project(snapshot,row);view.put("editable",marketEditable(view)&&!ConsoleSourceProvider.generatedProvider(name));view.put("displayName",nativeDisplayName(name,snapshot));view.put("nativeIdentity",sourceIdentity(name,snapshot));
    return GatewayInventory.map(GatewaySafeView.value("source",view));
   }).toList();
  }
  var labels=new HashMap<String,String>();
  for(var row:ops.catalog.db.queryForList("SELECT source_name,display_name FROM gateway_source_owner WHERE display_name IS NOT NULL"))
   labels.put(row.get("source_name").toString(),row.get("display_name").toString());
  return GatewayResourceDirectory.rows(nativeList()).stream().filter(x->permitted(actor,x.get("name").toString())).map(x->{
   var name=x.get("name").toString();
   Map<String,Object> out=new LinkedHashMap<>(x);out.put("editable",marketEditable(out));out.put("displayName",labels.getOrDefault(name,name));return out;
  }).toList();
 }
 List<String> proxyNames(String actor){
  ops.catalog.active(actor);
  return new GatewayBridgeProxies(ops.writer).read().proxies().stream().map(row->(String)row.get("name")).sorted().toList();
 }
 private Map<String,Object> impact(String name,Map<String,Object> source,boolean deleting){
  var connection=ops.writer.connection;
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return Map.of("routeCount",0,"routeNames",List.of());
  var names=FixedPoolSources.forSource(ops.catalog,name);
  names.add(name);
  var discovered=new HashSet<String>();
  if(GatewayDiscoveredServices.external(source)){
   discovered.addAll(ops.catalog.db.queryForList("SELECT native_service_name FROM gateway_upstream_source WHERE source_name=? AND native_service_name IS NOT NULL",String.class,name));
   try{GatewayDiscoveredServices.external(connection,source).forEach(row->discovered.add(row.get("name").toString()));}
   catch(ApiException unavailable){if(deleting)throw unavailable;}
  }
  var routes=references(names,discovered);
  return Map.of("routeCount",routes.size(),"routeNames",routes.stream().map(x->GatewayInventory.map(x.get("metadata")).get("name")).toList());
 }
 List<Map<String,Object>> references(String name){return references(Set.of(name));}
 private List<Map<String,Object>> references(Set<String> names){return references(names,Set.of());}
 private List<Map<String,Object>> references(Set<String> names,Set<String> discovered){
  if(ops.writer.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return List.of();
  var alternatives=String.join("|",names.stream().map(java.util.regex.Pattern::quote).toList());
  String serviceNames=discovered.isEmpty()?"":"|"+String.join("|",discovered.stream().map(java.util.regex.Pattern::quote).toList());
  var destination=java.util.regex.Pattern.compile("(?<![A-Za-z0-9._-])(?:(?:"+alternatives+")\\.[A-Za-z]+"+serviceNames+"):[0-9]+\\b");
  return readRoutes().stream().filter(row->destination.matcher(Objects.toString(GatewayInventory.map(GatewayInventory.map(row.get("metadata")).get("annotations")).get("higress.io/destination"),"")).find()).toList();
 }
 List<Map<String,Object>> readRoutes(){try{return ops.inventory.list(ops.writer.connection.ingress().replaceAll("/$",""));}catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(503,"SOURCE_REFERENCES_UNAVAILABLE","暂时无法核对服务引用");}}

 Map<String,Object> update(String actor,String name,String expected,String idem,Map<String,Object> input){return mutate(actor,name,"PUT",expected,idem,input);}
 Map<String,Object> create(String actor,String idem,Map<String,Object> input){if(input==null)throw CapabilityModels.invalid("缺少服务来源配置");return mutate(actor,Objects.toString(input.get("name"),""),"POST","ABSENT",idem,input);}
 record Access(CapabilityModels.AuthMode authMode,String credential){}
 Map<String,Object> create(String actor,String idem,Map<String,Object> input,String displayName){
  return create(actor,idem,input,displayName,null);
 }
 Map<String,Object> create(String actor,String idem,Map<String,Object> input,String displayName,Access access){
  if(displayName==null&&access==null)return create(actor,idem,input);
  if(input==null)throw CapabilityModels.invalid("缺少服务来源配置");
  String label=Objects.toString(displayName,"").strip();
  if(label.isBlank()||label.length()>100||label.codePoints().anyMatch(Character::isISOControl))throw CapabilityModels.invalid("请填写 1 至 100 个字符的服务名称");
  String nativeName=Objects.toString(input.get("name"),"");
  if(nativeName.isBlank()){
   nativeName=access!=null&&idem!=null
     ?"service-"+ops.catalog.vault.fingerprint(CapabilityModels.encode(List.of("business-source", actor, idem))).substring(0,32)
     :NATIVE_SOURCE_NAME.matcher(label).matches()&&!generated(label) ?label:"service-"+ops.hashing.digest(label).substring(0,32);
  }else if(generated(nativeName))throw CapabilityModels.invalid("此服务标识由平台保留");
  var config=new LinkedHashMap<>(input);config.put("name",nativeName);
  if(access!=null&&GatewayResourceDirectory.internalSource(nativeName))throw CapabilityModels.invalid("平台运行组件不能登记为业务能力上游");
  return mutate(actor,nativeName,"POST","ABSENT",idem,config,label,access);
 }
 Map<String,Object> delete(String actor,String name,String expected,String idem){return mutate(actor,name,"DELETE",expected,idem,null);}
 Map<String,Object> mutate(String actor,String name,String method,String expected,String idem,Map<String,Object> input){
  return mutate(actor,name,method,expected,idem,input,null,null);
 }
 private Map<String,Object> mutate(String actor,String name,String method,String expected,String idem,Map<String,Object> input,String displayName,Access access){
  ops.catalog.active(actor);name(name);
  if("POST".equals(method))requireMarketEditable(input==null?Map.of():input);
  if(nativeSources())return mutateNative(actor,name,method,expected,idem,input,displayName,access);
  if("POST".equals(method)){
   if(!NATIVE_SOURCE_NAME.matcher(name).matches())
    throw CapabilityModels.invalid("服务标识可用英文字母、数字和连字符，须以字母或数字开头和结尾，最多 63 个字符");
   if(generated(name)&&!ops.catalog.access.isAdmin(actor))throw CapabilityModels.invalid("此名称保留给平台生成资源");
  }else authorize(actor,name);
  if("DELETE".equals(method)&&generated(name))throw new ApiException(409,"GENERATED_SOURCE_PROTECTED","此来源由已关联能力或平台运行组件维护，请先下架所属资源");
  if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效幂等标识");
  var c=ops.catalog;
  var request=access!=null?Arrays.asList(method,expected,input,displayName,access):displayName!=null?Arrays.asList(method,expected,input,displayName):Arrays.asList(method,expected,input);
  String digest=c.vault.fingerprint(CapabilityModels.encode(request)),key=c.vault.fingerprint(actor+":source:"+name+":"+idem);
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("console-source-"+c.vault.fingerprint(name).substring(0,40))){
   var previous=c.db.queryForList("SELECT request_digest,state FROM console_native_attempt WHERE id=?",key);
   if(!previous.isEmpty()){if(!digest.equals(previous.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");if("SUCCEEDED".equals(previous.getFirst().get("state")))return result(name,key);if("ROLLED_BACK".equals(previous.getFirst().get("state")))throw new ApiException(409,"SOURCE_UPDATE_ROLLED_BACK","此操作已恢复原配置，请刷新后重新提交");throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果尚未确认，请刷新实际配置核对，不能自动重放");}
   if(c.db.queryForObject("SELECT COUNT(*) FROM capability c JOIN capability_job j ON j.id=c.active_operation_id WHERE j.state IN ('QUEUED','EXECUTING','RETRY_WAIT','ROLLBACK_REQUESTED','ROLLING_BACK')",Integer.class)>0)throw new ApiException(409,"SOURCE_PUBLICATION_IN_PROGRESS","网关正在发布配置，请等待操作完成后再修改服务来源；本次未提交");
   Map<String,Object> raw;try{raw=current(name);}catch(ApiException e){if(!"POST".equals(method)||e.status!=404)throw e;raw=Map.of();}
   if("POST".equals(method)){if(!raw.isEmpty())throw new ApiException(409,"SOURCE_ALREADY_EXISTS","同名服务来源已存在");}else if(!Objects.equals(version(raw),expected))throw new ApiException(409,"VERSION_CONFLICT","另一侧服务来源已变化，请刷新后重新编辑");
   if(!raw.isEmpty())requireMarketEditable(raw);
   if("DELETE".equals(method)&&!impact(name,raw,true).get("routeCount").equals(0))throw new ApiException(409,"SOURCE_IN_USE","服务仍被路由引用，请先调整引用后删除");
   Map<String,Object> desired=new LinkedHashMap<>();if(!"DELETE".equals(method)){desired.putAll(GatewayInventory.map(ConsoleMaskedEdit.merge(raw,input)));desired.remove("domainForEdit");if(!name.equals(desired.get("name")))throw CapabilityModels.invalid("不能在编辑时改变服务来源名称");if("PUT".equals(method))desired.put("version",raw.get("version"));else desired.remove("version");}
   if(!"DELETE".equals(method))requireMarketEditable(desired);
   if(desired.get("port") instanceof String text&&text.matches("[0-9]{1,5}"))desired.put("port",Integer.parseInt(text));
   if(desired.get("port")!=null&&(!(desired.get("port") instanceof Number port)||port.doubleValue()!=port.intValue()||port.intValue()<1||port.intValue()>65535))throw CapabilityModels.invalid("服务端口须为1至65535的整数");
   if("PUT".equals(method)&&!Objects.equals(raw.get("type"),desired.get("type")))throw CapabilityModels.invalid("发现方式是服务资源身份的一部分；请登记新来源后切换引用");
   if("zookeeper".equals(desired.get("type"))){
    var properties=new LinkedHashMap<>(GatewayInventory.map(desired.get("properties")));
    Object paths=properties.get("zkServicesPath");
    if(paths instanceof String text){
     properties.put("zkServicesPath",text.lines().map(String::trim).filter(path->!path.isEmpty()).toList());
     desired.put("properties",properties);
    }else if(paths!=null&&(!(paths instanceof List<?> list)||list.stream().anyMatch(path->!(path instanceof String)))){
     throw CapabilityModels.invalid("ZooKeeper 服务目录需要逐项填写路径");
    }
   }
   if(!"DELETE".equals(method))validateProxy(raw,desired,method);
   if(access!=null){
    CapabilityCatalog.validateUpstream(GatewayResourceDirectory.directRegistration(desired,displayName,access.authMode(),access.credential()));
    return createRegistered(actor,name,key,digest,displayName,desired,access,lease);
   }
   var fixedAliases=Set.<String>of();
   if("PUT".equals(method)&&"static".equals(raw.get("type"))){
    var aliases=FixedPoolSources.activeAliases(c);
    if(aliases.containsKey(name))throw new ApiException(409,"FIXED_POOL_SOURCE_SHARED","此部署复用服务 "+aliases.get(name)+"，请修改共享服务的固定地址");
    fixedAliases=FixedPoolSources.forSource(c,name);
    if(!fixedAliases.isEmpty()){
     var original=new LinkedHashMap<>(raw);original.remove("domain");original.remove("version");
     var edited=new LinkedHashMap<>(desired);edited.remove("domain");edited.remove("version");
     if(!original.equals(edited))throw CapabilityModels.invalid("共享固定地址可直接更新端点；修改协议或其他连接设置请登记新服务后切换");
    }
   }
   if("PUT".equals(method)&&ConsoleSourceProvider.generatedProvider(name)&&!Objects.equals(Objects.toString(raw.get("proxyName"),""),Objects.toString(desired.get("proxyName"),""))&&!ConsoleSourceProvider.proxyEditable(ops,name))throw new ApiException(409,"PROVIDER_PROXY_EDIT_UNAVAILABLE","该模型来源由提供者维护，目前不能安全修改其代理");
   var providerChange="PUT".equals(method)?ConsoleSourceProvider.prepare(ops,raw,desired):null;
   var referenceChanges="PUT".equals(method)?prepareReferences(raw,desired):List.<ConsoleSourceRetarget.Change>of();
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",key,actor,"source:"+name,digest,c.vault.encrypt(CapabilityModels.encode(providerChange==null?raw:Map.of("source",raw,"provider",providerChange.before())),key+":before"),c.vault.encrypt(CapabilityModels.encode(providerChange==null?desired:Map.of("source",desired,"provider",providerChange.desired())),key+":desired"));
   boolean applied=false;try{lease.renew();if(providerChange!=null)ConsoleSourceProvider.apply(ops,providerChange);else if(!fixedAliases.isEmpty())FixedPoolSources.update(ops.writer,name,fixedAliases,desired);else ops.nativeApi.call(method,"/v1/service-sources"+("POST".equals(method)?"":"/"+name),"DELETE".equals(method)?null:desired);applied=true;applyReferences(actor,key,referenceChanges);if(!"DELETE".equals(method)){
    if("POST".equals(method))c.db.update("INSERT IGNORE INTO gateway_source_owner(source_name,owner_id,display_name) VALUES(?,?,?)",name,actor,displayName);
    if(ops.writer.connection.mode==NativeGatewayConnection.Mode.KUBERNETES)GatewaySourceRuntime.save(ops.writer,actor,name,GatewaySourceRuntime.actual(ops.writer,name));
   }else c.db.update("DELETE FROM gateway_source_owner WHERE source_name=?",name);
   c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",key);c.audit(actor,"gateway.service-source."+method.toLowerCase(Locale.ROOT),name);return result(name,key);}catch(RuntimeException e){
    boolean restored=false;if(applied&&"PUT".equals(method))try{var fresh=current(name);var actualFields=new LinkedHashMap<>(fresh);actualFields.remove("version");actualFields.values().removeIf(Objects::isNull);var requestedFields=new LinkedHashMap<>(desired);requestedFields.remove("version");requestedFields.values().removeIf(Objects::isNull);if(ops.hashing.digest(actualFields).equals(ops.hashing.digest(requestedFields))){if(providerChange!=null)ConsoleSourceProvider.rollback(ops,providerChange);else if(!fixedAliases.isEmpty())FixedPoolSources.update(ops.writer,name,fixedAliases,raw);else{var baseline=new LinkedHashMap<>(raw);baseline.put("version",fresh.get("version"));ops.nativeApi.call("PUT","/v1/service-sources/"+name,baseline);}ConsoleSourceRetarget.rollback(ops,referenceChanges);restored=true;}}catch(RuntimeException recovery){e.addSuppressed(recovery);}
    c.db.update("UPDATE console_native_attempt SET state=? WHERE id=?",restored?"ROLLED_BACK":"UNCERTAIN",key);if(restored)throw new ApiException(409,"SOURCE_UPDATE_ROLLED_BACK","未能完成服务引用同步，已恢复原配置；请刷新后重试");throw e;
   }
  }
 }

 private Map<String,Object> mutateNative(String actor,String name,String method,String expected,String idem,Map<String,Object> input,String displayName,Access access){
  boolean create="POST".equals(method),deleting="DELETE".equals(method);var c=ops.catalog;
  if(create&&(!NATIVE_SOURCE_NAME.matcher(name).matches()||generated(name)))throw CapabilityModels.invalid("服务标识无效或由平台保留");
  if(ConsoleSourceProvider.generatedProvider(name))throw new ApiException(409,"PROVIDER_SOURCE_MANAGED","此来源由模型提供者生成，请在提供者中编辑");
  if(deleting&&generated(name))throw new ApiException(409,"GENERATED_SOURCE_PROTECTED","此来源由已关联能力或平台运行组件维护，请先下架所属资源");
  if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效幂等标识");
  String digest=c.vault.fingerprint(CapabilityModels.encode(Arrays.asList(method,expected,input,displayName,access))),key=c.vault.fingerprint(actor+":source:"+name+":"+idem);
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("console-source-"+c.vault.fingerprint(name).substring(0,40))){
   var existing=c.db.queryForList("SELECT request_digest,state FROM console_native_attempt WHERE id=? AND actor_id=?",key,actor);
   if(!existing.isEmpty()){
    var row=existing.getFirst();if(!digest.equals(row.get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");
    if("SUCCEEDED".equals(row.get("state")))return result(name,key);
    if("ROLLED_BACK".equals(row.get("state")))throw new ApiException(409,"SOURCE_UPDATE_ROLLED_BACK","此操作已恢复原配置，请刷新后重新提交");
    if("REJECTED".equals(row.get("state")))throw new ApiException(409,"VERSION_CONFLICT","服务来源已变化，请重新编辑");
    throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次写入结果尚未确认，请刷新实际配置核对，不能自动重放");
   }
   if(c.db.queryForObject("SELECT COUNT(*) FROM capability c JOIN capability_job j ON j.id=c.active_operation_id WHERE j.state IN ('QUEUED','EXECUTING','RETRY_WAIT','ROLLBACK_REQUESTED','ROLLING_BACK')",Integer.class)>0)throw new ApiException(409,"SOURCE_PUBLICATION_IN_PROGRESS","网关正在发布配置，请等待操作完成后再修改服务来源；本次未提交");
   var snapshot=sources.read();
   if(!create)authorizeNative(actor,name,snapshot);
   var before=snapshot.row(name);
   if(create){
    if(!before.isEmpty())throw new ApiException(409,"SOURCE_ALREADY_EXISTS","同名服务来源已存在");
    if(c.db.queryForObject("SELECT COUNT(*) FROM gateway_source_owner WHERE source_name=?",Integer.class,name)>0||linked(name))
     throw new ApiException(409,"SOURCE_IDENTITY_UNRESOLVED","此前的同名市场关联仍存在，不能自动认领，请使用新的服务标识");
   }else{
    requireNative(snapshot,name);requireMarketEditable(before);
    if(!sources.version(snapshot.uid(),before).equals(expected))throw new ApiException(409,"VERSION_CONFLICT","服务来源已变化，请重新编辑");
   }
   var beforeView=create?Map.<String,Object>of():sources.project(snapshot,before);
   if(deleting&&(linked(name)||!impact(name,beforeView,true).get("routeCount").equals(0)))throw new ApiException(409,"SOURCE_IN_USE","服务仍被引用，请先解除引用再删除");
   if(!deleting&&input==null)throw CapabilityModels.invalid("缺少服务来源配置");
   var edits=deleting?new LinkedHashMap<String,Object>():new LinkedHashMap<>(GatewayInventory.map(ConsoleMaskedEdit.merge(beforeView,input)));
   if(!deleting)requireMarketEditable(edits);
   edits.remove("domainForEdit");
   if(edits.get("port") instanceof String text&&text.matches("[0-9]{1,5}"))edits.put("port",Integer.parseInt(text));
   var properties=new LinkedHashMap<>(GatewayInventory.map(edits.get("properties")));
   if("zookeeper".equals(edits.get("type"))&&properties.get("zkServicesPath") instanceof String text){properties.put("zkServicesPath",text.lines().map(String::trim).filter(path->!path.isEmpty()).toList());edits.put("properties",properties);}
   var desired=deleting?Map.<String,Object>of():sources.prepare(snapshot,name,edits);
   if(!create&&!deleting&&!Objects.equals(before.get("type"),desired.get("type")))throw CapabilityModels.invalid("发现方式是服务资源身份的一部分；请登记新来源后切换引用");
   if(!deleting)validateProxy(before,desired,method);
   if(!create&&!deleting&&"static".equals(before.get("type"))){
    var aliases=FixedPoolSources.activeAliases(c);
    if(aliases.containsKey(name)||aliases.containsValue(name))throw new ApiException(409,"FIXED_POOL_SOURCE_SHARED","来源与模型部署共享，需先迁移固定地址的联动更新");
   }
   var registration=access==null?null:GatewayResourceDirectory.directRegistration(desired,displayName,access.authMode(),access.credential());
   if(registration!=null)CapabilityCatalog.validateUpstream(registration);
   var changes=create||deleting?List.<ConsoleSourceRetarget.Change>of():prepareReferences(before,desired);
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",key,actor,"source:"+name,digest,c.vault.encrypt(CapabilityModels.encode(Map.of("identity",sourceIdentity(name,snapshot),"row",before)),key+":before"),c.vault.encrypt(CapabilityModels.encode(desired),key+":desired"));
   NativeServiceSources.Write written=null;
   try{
    lease.renew();written=sources.write(snapshot,name,desired);
    applyReferences(actor,key,changes);
    var actual=written.row();String afterVersion=sources.version(written.parentUid(),actual);
    c.tx.executeWithoutResult(status->{
     if(create)c.db.update("INSERT INTO gateway_source_owner(source_name,owner_id,display_name,native_parent_uid,native_entry_version) VALUES(?,?,?,?,?)",name,actor,displayName,snapshot.uid(),afterVersion);
     else if(deleting)c.db.update("DELETE FROM gateway_source_owner WHERE source_name=? AND native_parent_uid=? AND native_entry_version=?",name,snapshot.uid(),expected);
     else c.db.update("UPDATE gateway_source_owner SET native_entry_version=? WHERE source_name=? AND native_parent_uid=? AND native_entry_version=?",afterVersion,name,snapshot.uid(),expected);
     var link=NativeRegistryLink.observed(sources,snapshot.uid(),actual);
     if(!create&&!deleting)link.advance(c,name,expected);
     if(registration!=null)GatewayResourceDirectory.link(c,actor,name,null,"create:"+key,registration,link);
     if(!deleting)GatewaySourceRuntime.save(ops.writer,actor,name,actual);
     c.audit(actor,"gateway.service-source."+method.toLowerCase(Locale.ROOT),name);
     c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",key);
    });
    return result(name,key);
   }catch(RuntimeException e){
    if(written==null&&e instanceof ApiException nativeError&&"NATIVE_VERSION_CONFLICT".equals(nativeError.code)){
     c.db.update("UPDATE console_native_attempt SET state='REJECTED' WHERE id=?",key);
     throw new ApiException(409,"VERSION_CONFLICT","网关配置在保存期间发生变化，未覆盖管理员的编辑");
    }
    boolean restored=false;
    if(written!=null&&!deleting)try{
     lease.renew();
     if(create&&(linked(name)||!references(name).isEmpty()))throw new ApiException(409,"SOURCE_IN_USE","服务来源已被引用，不能自动撤销");
     sources.restore(name,written,before);ConsoleSourceRetarget.rollback(ops,changes);restored=true;
    }catch(RuntimeException recovery){e.addSuppressed(recovery);}
    c.db.update("UPDATE console_native_attempt SET state=? WHERE id=?",restored?"ROLLED_BACK":"UNCERTAIN",key);
    if(restored)throw new ApiException(409,"SOURCE_UPDATE_ROLLED_BACK","市场保存未完成，已恢复原配置，请刷新后重新提交");
    throw e;
   }
  }
 }
 private boolean linked(String name){return ops.catalog.db.queryForObject("SELECT COUNT(*) FROM gateway_upstream_source WHERE source_name=?",Integer.class,name)>0;}

 private Map<String,Object> createRegistered(String actor,String name,String key,String digest,String displayName,Map<String,Object> desired,Access access,NativeMutationLease.Handle lease){
  var c=ops.catalog;
  c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",
    key,actor,"source:"+name,digest,c.vault.encrypt("{}",key+":before"),c.vault.encrypt(CapabilityModels.encode(desired),key+":desired"));
  Map<String,Object> created=null;
  try{
   lease.renew();
   ops.nativeApi.call("POST","/v1/service-sources",desired);
   created=current(name);
   var input=GatewayResourceDirectory.directRegistration(created,displayName,access.authMode(),access.credential());
   var runtime=ops.writer.connection.mode==NativeGatewayConnection.Mode.KUBERNETES?GatewaySourceRuntime.actual(ops.writer,name):null;
   lease.renew();
   c.tx.executeWithoutResult(status->{
    c.db.update("INSERT INTO gateway_source_owner(source_name,owner_id,display_name) VALUES(?,?,?)",name,actor,displayName);
    GatewayResourceDirectory.link(c,actor,name,null,"create:"+key,input);
    if(runtime!=null)GatewaySourceRuntime.save(ops.writer,actor,name,runtime);
    c.audit(actor,"gateway.service-source.post",name);
    c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",key);
   });
   return result(name,key);
  }catch(RuntimeException e){
   if("SUCCEEDED".equals(c.db.queryForObject("SELECT state FROM console_native_attempt WHERE id=?",String.class,key)))return result(name,key);
   boolean restored=false;
   try{
    lease.renew();
    restored=missing(name);
    if(!restored&&created!=null&&current(name).equals(created)&&references(name).isEmpty()){
     ops.nativeApi.call("DELETE","/v1/service-sources/"+name,null);
     restored=missing(name);
    }
   }catch(RuntimeException recovery){e.addSuppressed(recovery);}
   c.db.update("UPDATE console_native_attempt SET state=? WHERE id=?",restored?"ROLLED_BACK":"UNCERTAIN",key);
   if(restored){
    if(created==null)throw e;
    throw new ApiException(409,"SOURCE_CREATE_ROLLED_BACK","服务和接入保存未完成，已撤销本次登记，请重试。");
   }
   throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","服务登记结果尚未确认，请刷新服务列表核对。");
  }
 }

 private boolean missing(String name){
  try{current(name);return false;}
  catch(ApiException e){if(e.status==404&&"NOT_FOUND".equals(e.code))return true;throw e;}
 }

 List<ConsoleSourceRetarget.Change> prepareReferences(Map<String,Object> before,Map<String,Object> desired){return ConsoleSourceRetarget.prepare(this,before,desired);}
 void applyReferences(String actor,String operation,List<ConsoleSourceRetarget.Change> changes){ConsoleSourceRetarget.apply(ops,actor,operation,changes);}
 Map<String,Object> result(String name,String key){return Map.of("operationId",key,"state","SUCCEEDED","kind","NATIVE_SOURCE_CONFIGURATION","sourceName",name);}
}
