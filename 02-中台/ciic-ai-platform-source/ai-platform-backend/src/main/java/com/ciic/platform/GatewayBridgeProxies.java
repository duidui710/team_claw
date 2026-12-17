package com.ciic.platform;

import java.util.*;

/** Market adapter for the proxy list in the existing, shared Higress McpBridge. */
final class GatewayBridgeProxies {
 private static final List<String> EDITABLE = List.of("name", "type", "serverAddress", "serverPort", "connectTimeout");
 private final CapabilityNativeAdapter api;
 private final NativeGatewayConnection connection;

 GatewayBridgeProxies(CapabilityNativeAdapter api) {
  this.api = api;
  this.connection = api.connection;
 }

 Snapshot read() {
  if (connection.mode == NativeGatewayConnection.Mode.DISABLED) {
   throw new ApiException(503, "NATIVE_ADAPTER_DISABLED", "尚未配置集群访问身份");
  }
  var doc = api.request(connection.bridge(), "GET", null);
  if (doc == null) throw new ApiException(404, "NATIVE_BRIDGE_MISSING", "网关原生服务发现配置不存在，请检查网关部署");
  var meta = GatewayInventory.map(doc.get("metadata"));
  if (!"networking.higress.io/v1".equals(doc.get("apiVersion")) || !"McpBridge".equals(doc.get("kind")) ||
      !connection.bridgeName.equals(meta.get("name")) || !connection.namespace.equals(meta.get("namespace")) ||
      !(meta.get("uid") instanceof String uid) || uid.isBlank() ||
      !(meta.get("resourceVersion") instanceof String version) || version.isBlank() ||
      !(doc.get("spec") instanceof Map<?,?>)) throw malformed();
  var spec = GatewayInventory.map(doc.get("spec"));
  var proxies = entries(spec, "proxies");
  var names = new HashSet<String>();
  for (var entry : proxies) {
   if (!(entry.get("name") instanceof String name) || name.isBlank() || !names.add(name)) throw malformed();
  }
  return new Snapshot(doc, uid, proxies);
 }

 static Map<String,Object> editable(Map<String,Object> proxy) {
  var fields = new LinkedHashMap<String,Object>();
  for (String key : EDITABLE) if (proxy.containsKey(key)) fields.put(key, proxy.get(key));
  return fields;
 }

 String version(KeyVault vault, Snapshot snapshot, Map<String,Object> row) {
  return ConfigurationVersion.of(vault, List.of(connection.targetDigest(), snapshot.uid(), row));
 }

 record Snapshot(Map<String,Object> document, String uid, List<Map<String,Object>> proxies) {
  Map<String,Object> find(String name) {
   return proxies.stream().filter(row -> name.equals(row.get("name"))).findFirst().orElse(Map.of());
  }
 }

 Map<String,Object> change(Snapshot snapshot, String name, Map<String,Object> fields) {
  var doc = new LinkedHashMap<>(snapshot.document());
  var spec = new LinkedHashMap<>(GatewayInventory.map(doc.get("spec")));
  var proxies = new ArrayList<>(snapshot.proxies());
  var before = snapshot.find(name);
  int index = proxies.indexOf(before);
  if (fields == null) {
   if (entries(spec, "registries").stream().anyMatch(row -> name.equals(row.get("proxyName")))) {
    throw new ApiException(409, "PROXY_IN_USE", "代理仍被服务使用，请先调整服务的代理配置");
   }
   proxies.remove(index);
  } else {
   var merged = new LinkedHashMap<>(before);
   merged.putAll(editable(fields));
   if (index >= 0) proxies.set(index, merged); else proxies.add(merged);
  }
  spec.put("proxies", proxies);
  doc.put("spec", spec);
  return doc;
 }

 void write(Map<String,Object> document) {
  // The untouched resourceVersion makes the write atomic against Console edits,
  // including a registry starting to use the proxy after the delete check.
  api.request(connection.bridge(), "PUT", document);
 }

 private static List<Map<String,Object>> entries(Map<String,Object> spec, String key) {
  Object value = spec.get(key);
  if (value == null) return List.of();
  if (!(value instanceof List<?> list) || list.stream().anyMatch(row -> !(row instanceof Map<?,?>))) throw malformed();
  return list.stream().map(GatewayInventory::map).toList();
 }

 private static ApiException malformed() {
  return new ApiException(503, "NATIVE_PROXY_SHAPE_CHANGED", "原生服务发现配置格式或身份发生变化");
 }
}
