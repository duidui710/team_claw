package com.ciic.platform;

import java.util.*;

/** Edits the built-in, namespace-scoped Key Auth resource without logging into the Console. */
final class NativeConsumerStore {
 static final String PLUGIN = "key-auth.internal";
 private final GatewayConsoleOperations ops;
 NativeConsumerStore(GatewayConsoleOperations ops) { this.ops=ops; }

 Snapshot read() {
  var connection=ops.inventory.connection;
  // A different plugin name may be a platform-only registry, not the Console's native registry.
  if(!PLUGIN.equals(connection.authPlugin))throw shape();
  var resource=ops.writer.request(connection.wasm()+PLUGIN,"GET",null);
  if(resource==null)throw new ApiException(503,"NATIVE_CONSUMER_UNAVAILABLE","网关原生鉴权资源不存在");
  return new Snapshot(connection.namespace,resource);
 }

 void save(Snapshot before,Map<String,Object> desired) {
  if(before.resource.equals(desired))return;
  var saved=ops.writer.request(ops.inventory.connection.wasm()+PLUGIN,"PUT",desired);
  var after=new Snapshot(ops.inventory.connection.namespace,saved);
  if(!before.uid.equals(after.uid)||!object(desired,"spec").equals(after.spec))throw shape();
 }

 static final class Snapshot {
  final Map<String,Object> resource,spec,defaults;
  final String uid,resourceVersion;
  final List<?> rows;
  final Map<String,Map<String,Object>> byName=new LinkedHashMap<>();

  Snapshot(String namespace,Map<String,Object> resource) {
   this.resource=resource;
   var meta=GatewayInventory.map(resource.get("metadata"));
   if(!"extensions.higress.io/v1alpha1".equals(resource.get("apiVersion"))||!"WasmPlugin".equals(resource.get("kind"))||
      !PLUGIN.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))||
      !(meta.get("uid") instanceof String u)||u.isBlank()||!(meta.get("resourceVersion") instanceof String v)||v.isBlank())throw shape();
   uid=u;resourceVersion=v;
   if(!(resource.get("spec") instanceof Map<?,?>))throw shape();
   spec=GatewayInventory.map(resource.get("spec"));
   var labels=GatewayInventory.map(meta.get("labels"));
   if(!"key-auth".equals(labels.get("higress.io/wasm-plugin-name"))||!"true".equals(labels.get("higress.io/internal"))||
      !(spec.get("url") instanceof String url)||!nativePluginSource(url,namespace))throw shape();
   defaults=object(spec,"defaultConfig");
   rows=list(defaults,"consumers");
   for(Object row:rows) {
    var entry=GatewayInventory.map(row);
    if(!(entry.get("name") instanceof String name)||name.isBlank()||byName.putIfAbsent(name,entry)!=null)throw shape();
   }
  }

  private static boolean nativePluginSource(String url,String namespace){
   if(url.matches("oci://[^\\s]+/key-auth:[a-zA-Z0-9_.-]+"))return true;
   // Stock Higress can serve the built-in plugin from its in-cluster plugin server.
   String prefix="http://higress-plugin-server."+namespace+".svc/plugins/key-auth/";
   return url.startsWith(prefix)&&url.substring(prefix.length()).matches("[A-Za-z0-9][A-Za-z0-9_.-]*/plugin\\.wasm");
  }

  Map<String,Object> entry(String name) { return byName.getOrDefault(name,Map.of()); }

  Map<String,Object> project(Map<String,Object> row) {
   var out=new LinkedHashMap<>(projection(row));
   // An entry has no native UID. Version the whole parent so delete/recreate and intervening edits
   // cannot reuse an earlier market editor token even if the credential text is identical.
   out.put("version",resourceVersion);out.put("nativeParentUid",uid);out.put("nativeCredentialEditable",editable(row));
   return out;
  }

  private Map<String,Object> projection(Map<String,Object> row) {
   try{return GatewayNativeProjection.consumer(row);}
   catch(ApiException e){
    if(!"UNSUPPORTED_CONSUMER_FORMAT".equals(e.code))throw e;
    return Map.of("name",row.get("name"),"credentials",List.of());
   }
  }

  boolean editable(Map<String,Object> row) {
   var sources=list(row,"keys");
   return !Boolean.TRUE.equals(spec.get("defaultConfigDisable"))&&sources.size()==1&&sources.getFirst() instanceof String key&&!key.isBlank()&&
       (!row.containsKey("in_query")||row.get("in_query") instanceof Boolean)&&
       (!row.containsKey("in_header")||row.get("in_header") instanceof Boolean)&&
       Boolean.TRUE.equals(row.get("in_header"))!=Boolean.TRUE.equals(row.get("in_query"))&&
       !((List<?>)projection(row).get("credentials")).isEmpty();
  }

  List<Map<String,Object>> consumers() { return byName.values().stream().map(this::project).toList(); }

  Map<String,Object> change(String name,String method,Map<String,Object> desired) {
   if(Boolean.TRUE.equals(spec.get("defaultConfigDisable")))
    throw new ApiException(409,"NATIVE_AUTH_DISABLED","原生全局鉴权配置已关闭，请先确认网关设置");
   var current=entry(name);
   if("POST".equals(method)?!current.isEmpty():current.isEmpty())throw new ApiException(409,"VERSION_CONFLICT","原生消费者已变化，请刷新后编辑");
   var replacement=new LinkedHashMap<>(current);
   // Inspect global and every scoped configuration. Even inactive rules retain references.
   var scopes=new ArrayList<Map<String,Object>>();scopes.add(defaults);
   for(Object rule:list(spec,"matchRules")) {
    if(!(rule instanceof Map<?,?>))throw shape();
    scopes.add(object(GatewayInventory.map(rule),"config"));
   }
   if("DELETE".equals(method)) {
    for(var scope:scopes)if(list(scope,"allow").contains(name))throw new ApiException(409,"NATIVE_CONSUMER_IN_USE","原生鉴权仍有规则引用该消费者，请先撤销授权");
   }else{
    if(!current.isEmpty()&&!editable(current))
     throw new ApiException(409,"NATIVE_CONSUMER_FORMAT_READ_ONLY","该原生配置不是单一凭据来源，不能用普通表单覆盖");
    var credential=GatewayInventory.map(((List<?>)desired.get("credentials")).getFirst());
    if(!current.isEmpty()&&Objects.equals(projection(current).get("credentials"),desired.get("credentials")))return resource;
    String source=credential.get("source").toString();
    boolean bearer="BEARER".equals(source),query="QUERY".equals(source);
    String key=bearer?"Authorization":credential.get("key").toString();
    var values=((List<?>)credential.get("values")).stream().map(value->bearer?"Bearer "+value:value.toString()).toList();
    if(new HashSet<>(values).size()!=values.size())throw CapabilityModels.invalid("凭据不能重复");
    for(var scope:scopes)for(var raw:list(scope,"consumers")) {
     var other=GatewayInventory.map(raw);
     if(scope==defaults&&name.equals(other.get("name")))continue;
     if(!(other.get("name") instanceof String))throw shape();
     if(!Collections.disjoint(values,list(other,"credentials"))||values.contains(Objects.toString(other.get("credential"),"")))
      throw new ApiException(409,"NATIVE_CONSUMER_CREDENTIAL_CONFLICT","凭据与实际网关中的其他定义重复");
    }
    replacement.put("name",name);replacement.put("keys",List.of(key));
    replacement.put("in_header",!query);replacement.put("in_query",query);
    replacement.put("credentials",values);replacement.remove("credential");
   }
   var updated=new ArrayList<Object>(rows);
   if("POST".equals(method))updated.add(replacement);
   else if("DELETE".equals(method))updated.remove(current);
   else updated.set(updated.indexOf(current),replacement);
   var config=new LinkedHashMap<>(defaults);config.put("consumers",updated);
   var change=new LinkedHashMap<>(spec);change.put("defaultConfig",config);
   var result=new LinkedHashMap<>(resource);result.put("spec",change);
   return result;
  }
 }

 static Map<String,Object> object(Map<String,Object> parent,String field) {
  if(parent.containsKey(field)&&!(parent.get(field) instanceof Map<?,?>))throw shape();
  return GatewayInventory.map(parent.get(field));
 }
 static List<?> list(Map<String,Object> parent,String field) {
  if(!parent.containsKey(field))return List.of();
  if(parent.get(field) instanceof List<?> values)return values;
  throw shape();
 }
 static ApiException shape() { return new ApiException(503,"NATIVE_CONSUMER_SHAPE_CHANGED","网关原生消费者格式或身份发生变化"); }
}
