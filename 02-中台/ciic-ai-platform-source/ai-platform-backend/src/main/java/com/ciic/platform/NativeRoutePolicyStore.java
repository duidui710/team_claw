package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.GatewayInventory.map;

/** Market adapter for a built-in Higress WasmPlugin, not the Console HTTP API. */
final class NativeRoutePolicyStore {
 private final GatewayConsoleOperations ops;
 NativeRoutePolicyStore(GatewayConsoleOperations ops){this.ops=ops;}

 Optional<Snapshot> read(String plugin,String route){
  if(ops.writer.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return Optional.empty();
  var plugins=ops.authPlugins();
  boolean absent=NativeRequestBlockScope.checked(plugins,route,plugin).isEmpty();
  var ingress=NativeCorsPolicy.routeContext(ops.ingressResources(),route,plugin.equals("cors"));
  if(absent){
   var definition=NativeRoutePolicyCatalog.definition(plugin,ops.writer.connection.namespace);
   String path=ops.writer.wasm+meta(definition).get("name");
   // An object without the right labels is not an adoptable built-in policy.
   if(ops.writer.request(path,"GET",null)!=null)throw conflict();
   return Optional.of(new Snapshot(path,definition,route,ingress));
  }
  var listed=plugins.stream().filter(row->plugin.equals(labels(row).get("higress.io/wasm-plugin-name"))).findFirst().orElseThrow();
  String name=Objects.toString(meta(listed).get("name"),"");
  if(!NativeGatewayConnection.dns(name))throw conflict();
  String path=ops.writer.wasm+name;
  var current=ConsoleSourceRetarget.read(ops,path);
  if(!Objects.equals(meta(listed).get("uid"),meta(current).get("uid"))||
    !name.equals(meta(current).get("name"))||!ops.writer.connection.namespace.equals(meta(current).get("namespace")))throw conflict();
  requireBuiltIn(current,plugin);
  var scope=NativeRequestBlockScope.checked(List.of(current),route,plugin);
  if(scope.size()!=1)throw conflict();
  return Optional.of(new Snapshot(path,current,route,ingress));
 }

 static Map<String,Object> meta(Map<String,Object> resource){return map(resource.get("metadata"));}
 static Map<String,Object> labels(Map<String,Object> resource){return map(meta(resource).get("labels"));}
 private static Map<String,Object> spec(Map<String,Object> resource){return map(resource.get("spec"));}
 private static ApiException conflict(){return new ApiException(409,"NATIVE_ROUTE_POLICY_CHANGED","原生路由或策略资源已变化，请刷新后核对");}
 static void requireBuiltIn(Map<String,Object> resource,String plugin){
  if(!"extensions.higress.io/v1alpha1".equals(resource.get("apiVersion"))||!"WasmPlugin".equals(resource.get("kind"))||
     !plugin.equals(labels(resource).get("higress.io/wasm-plugin-name"))||
     !"true".equals(labels(resource).get("higress.io/wasm-plugin-built-in"))||
     !"higress".equals(labels(resource).get("higress.io/resource-definer"))||
     !(labels(resource).get("higress.io/wasm-plugin-version") instanceof String version)||version.isBlank()||
     labels(resource).containsKey("platform.ciic.com/managed-by"))throw NativeRequestBlockScope.complex(plugin);
 }
 static List<?> rules(Map<String,Object> resource){
  return spec(resource).get("matchRules") instanceof List<?> values?values:List.of();
 }
 static int find(List<?> rules,String route){
  for(int i=0;i<rules.size();i++)if(List.of(route).equals(map(rules.get(i)).get("ingress")))return i;
  return -1;
 }
 record Snapshot(String path,Map<String,Object> resource,String route,Map<String,Object> ingress){
  Map<String,Object> configuration(){
   int i=find(rules(resource),route);var rule=i<0?Map.<String,Object>of():map(rules(resource).get(i));
   Object config=rule.get("config");
   if(config!=null&&!(config instanceof Map<?,?>))throw conflict();
   Object disable=rule.get("configDisable");
   if(disable!=null&&!(disable instanceof Boolean))throw conflict();
   return Map.of("pluginName",labels(resource).get("higress.io/wasm-plugin-name"),
     "pluginVersion",labels(resource).get("higress.io/wasm-plugin-version"),"scope","ROUTE","target",route,
     "configurationOrigin","ROUTE","enabled",i>=0&&!Boolean.TRUE.equals(disable),"configurations",map(config));
  }
  boolean installed(){return meta(resource).get("uid") instanceof String;}
  String version(KeyVault vault){return ConfigurationVersion.of(vault,installed()
    ?List.of(path,meta(resource).get("uid"),meta(resource).get("resourceVersion"),ingress)
    :List.of(path,"not-installed",resource,ingress));}
  Map<String,Object> location(){
   var location=new LinkedHashMap<String,Object>(Map.of("kind","WasmPlugin","name",meta(resource).get("name"),
      "namespace",meta(resource).get("namespace"),"scope","路由："+route));
   if(!installed())location.put("installed",false);
   return location;
  }
  Map<String,Object> replacement(Map<String,Object> config,boolean enabled){
   var next=new LinkedHashMap<>(resource);var spec=new LinkedHashMap<>(spec(resource));
   var rows=new ArrayList<Object>(rules(resource));int i=find(rows,route);
   if(i<0&&!enabled&&config.isEmpty())return resource;
   var replacement=Map.of("ingress",List.of(route),"configDisable",!enabled,"config",config);
   if(i<0)rows.add(replacement);else rows.set(i,replacement);
   spec.put("matchRules",rows);next.put("spec",spec);return next;
  }
 }

 void save(Snapshot before,Map<String,Object> desired){
  String plugin=Objects.toString(labels(before.resource()).get("higress.io/wasm-plugin-name"));
  var fresh=read(plugin,before.route()).orElseThrow(NativeRoutePolicyStore::conflict);
  if(!before.version(ops.catalog.vault).equals(fresh.version(ops.catalog.vault)))throw conflict();
  if(before.resource().equals(desired))return;
  // POST cannot overwrite a competing creation; PUT uses the observed native resourceVersion.
  // Ingress is a separate object: recheck it after writing and stop on any drift.
  String writtenUid=ops.writer.uid(before.resource());
  if(before.installed())ConsoleSourceRetarget.write(ops,before.path(),before.resource(),ops.writer.copy(desired));
  else {
   var created=ops.writer.request(before.path().substring(0,before.path().lastIndexOf('/')),"POST",desired);
   writtenUid=ops.writer.uid(created);
   if(writtenUid==null)throw conflict();
  }
  var actual=read(plugin,before.route()).orElseThrow(NativeRoutePolicyStore::conflict);
  if(!before.path().equals(actual.path())||!before.ingress().equals(actual.ingress())||
    !Objects.equals(writtenUid,ops.writer.uid(actual.resource()))||
    !ops.writer.digest(desired).equals(ops.writer.digest(actual.resource())))throw conflict();
 }
}
