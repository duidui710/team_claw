package com.ciic.platform;

import java.net.URI;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Two shared, route-scoped filters protect platform-owned routes around native key-auth.
 * Consumer credentials and route allow lists exist only in native key-auth. */
final class NativeAuthBoundary {
 final CapabilityNativeAdapter n;
 private final String prefix;
 NativeAuthBoundary(CapabilityNativeAdapter n){this(n,false);}
 NativeAuthBoundary(CapabilityNativeAdapter n,boolean legacy){this.n=n;prefix=legacy?"platform-boundary-legacy-":"platform-boundary-";}
 String artifactDigest(){
  try{
   var u=URI.create(n.authBoundaryPluginUrl);String path=u.getPath();
   if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||path==null||!path.matches(".*/[a-f0-9]{64}\\.wasm"))throw new IllegalArgumentException();
   return path.substring(path.length()-69,path.length()-5);
  }catch(Exception e){throw new ApiException(503,"AUTH_BOUNDARY_UNCONFIGURED","共享鉴权需要已固定摘要的身份保护插件");}
 }
 String name(String stage){if(!Set.of("clean","check").contains(stage))throw conflict();return prefix+stage;}
 ApiException conflict(){return new ApiException(409,"AUTH_BOUNDARY_SCOPE_CONFLICT","身份保护配置与受管路由不一致");}
 Map<String,Object> resource(String stage){
  var spec=Map.<String,Object>of("url",n.authBoundaryPluginUrl,"sha256",artifactDigest(),"phase","AUTHN","priority",stage.equals("clean")?311:309,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of());
  return n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(stage),"auth-boundary",spec,Map.of());
 }
 /** Native direct MCP mounts use the stock dotted Ingress name; do not open arbitrary selectors. */
 static boolean scopedRouteName(String value){
  return NativeGatewayConnection.dns(value)||MarketNativeAiRoute.runtimeName(value)||value!=null&&value.endsWith(".internal")
   &&LegacyMcpIngress.mountForNativeName(value)!=null;
 }

 /** Validates both selectors without modifying either plugin. Identity for a write still needs a durable receipt. */
 record BoundaryPluginObservation(String name,String uid,String resourceVersion){}
 List<BoundaryPluginObservation> legacyMountProtection(String route,Runnable lease){
  if(!n.sharedNativeAuth||LegacyMcpIngress.mountForNativeName(route)==null)throw conflict();
  var result=new ArrayList<BoundaryPluginObservation>();
  for(String stage:List.of("clean","check")){
   lease.run();String expectedName=name(stage);
   var live=n.request(n.wasm+expectedName,"GET",null);
   if(live==null||!"WasmPlugin".equals(live.get("kind"))||!"extensions.higress.io/v1alpha1".equals(live.get("apiVersion")))throw conflict();
   var metadata=GatewayInventory.map(live.get("metadata"));var identity=GatewayInventory.VerifiedIngress.read(metadata);
   if(identity==null||!expectedName.equals(identity.name())||!n.connection.namespace.equals(metadata.get("namespace"))
      ||!n.map(resource(stage).get("spec")).keySet().equals(GatewayInventory.map(live.get("spec")).keySet())
      ||!probePresent(live,stage,route))throw conflict();
   result.add(new BoundaryPluginObservation(identity.name(),identity.uid(),identity.resourceVersion()));
  }
  lease.run();return List.copyOf(result);
 }
 Map<String,Object> merge(Map<String,Object> current,String stage,Collection<String> scope,Collection<String> wanted){
  var known=new TreeSet<>(scope);var selected=new TreeSet<>(wanted);
  if(known.isEmpty()||known.size()!=scope.size()||selected.size()!=wanted.size()||!known.containsAll(selected)||known.stream().anyMatch(x->!scopedRouteName(x)))throw conflict();
  if(current!=null){var labels=GatewayInventory.map(GatewayInventory.map(current.get("metadata")).get("labels"));if(!n.connection.managedBy.equals(labels.get("platform.ciic.com/managed-by"))||!"auth-boundary".equals(labels.get("platform.ciic.com/capability")))throw conflict();}
  var target=n.copy(current==null?resource(stage):current);var spec=n.map(target.get("spec"));var expected=n.map(resource(stage).get("spec"));
  for(String key:List.of("url","sha256","phase","priority","failStrategy","defaultConfigDisable"))if(!Objects.equals(expected.get(key),spec.get(key)))throw conflict();
  var rules=new ArrayList<Object>();var seen=new HashSet<String>();
  if(!(spec.getOrDefault("matchRules",List.of()) instanceof List<?> existing))throw conflict();
  for(var raw:existing){
   if(!(raw instanceof Map<?,?> rule)||!(rule.get("ingress") instanceof List<?> selectors)
      ||selectors.stream().anyMatch(x->!(x instanceof String)))throw conflict();
   var ingress=GatewayConsoleOperations.strings(selectors);
   if(rule.size()!=3||ingress.isEmpty()||!Boolean.FALSE.equals(rule.get("configDisable"))||!Map.of("stage",stage).equals(rule.get("config"))||ingress.stream().anyMatch(x->!scopedRouteName(x)||!seen.add(x)))throw conflict();
   if(ingress.stream().anyMatch(known::contains)){if(!known.containsAll(ingress))throw conflict();}else rules.add(raw);
  }
  if(!selected.isEmpty())rules.add(Map.of("ingress",List.copyOf(selected),"configDisable",false,"config",Map.of("stage",stage)));
  spec.put("matchRules",rules);return target;
 }
 void update(Map<String,Object> job,Collection<String> scope,Collection<String> wanted,Runnable lease,String key){
  for(String stage:List.of("clean","check"))n.step(job,key+":"+stage,n.wasm+name(stage),current->merge(current,stage,scope,wanted),true,lease);
 }
 void capability(Map<String,Object> job,Snapshot snapshot,boolean preparing,boolean remove,Runnable lease,String key){
  if(!n.sharedNativeAuth)return;
  var scope=new TreeSet<String>();var wanted=new TreeSet<String>();
  for(var i:snapshot.interfaces())wanted.addAll(n.formalNames(i));
  scope.addAll(wanted);
  for(var row:n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")))for(var i:decode(row.get("snapshot_json").toString()).interfaces())scope.addAll(n.formalNames(i));
  if(!preparing)for(var i:n.preflightInterfaces(snapshot))scope.add(n.hidden(job,i));
  if(preparing&&job.get("previous_revision_id")!=null){var old=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,job.get("previous_revision_id")));for(var i:old.interfaces())wanted.addAll(n.formalNames(i));}
  if(remove)wanted.clear();update(job,scope,wanted,lease,key);
 }
 void trial(Map<String,Object> job,String route,String hidden,boolean preparing,Runnable lease){
  if(!n.sharedNativeAuth)return;
  var scope=List.of(route,hidden);update(job,scope,preparing?scope:List.of(route),lease,preparing?"trial-boundary":"trial-boundary-final");
 }
 void probe(String route,boolean create){
  if(!n.sharedNativeAuth)return;
  for(String stage:List.of("clean","check")){
   String path=n.wasm+name(stage);var current=n.request(path,"GET",null);
   boolean present=probePresent(current,stage,route);
   if(create&&!present){
    var target=merge(current,stage,List.of(route),List.of(route));
    if(current==null)n.request(n.wasm.substring(0,n.wasm.length()-1),"POST",target);
    else n.request(path,"PUT",target);
    current=n.request(path,"GET",null);
   }
   if(!probePresent(current,stage,route))throw conflict();
  }
 }
 boolean probePresent(Map<String,Object> current,String stage,String route){
  if(current==null)return false;
  merge(current,stage,List.of(route),List.of(route)); // Also validates all other rule shapes.
  return ((List<?>)n.map(current.get("spec")).getOrDefault("matchRules",List.of())).stream().map(n::map).anyMatch(rule->List.of(route).equals(rule.get("ingress")));
 }
}
