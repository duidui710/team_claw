package com.ciic.platform;
import java.net.URI;import java.net.http.*;import java.time.Duration;import java.util.*;
import org.springframework.beans.factory.annotation.Value;import org.springframework.stereotype.Service;import tools.jackson.databind.json.JsonMapper;
/** Read existing gateway facts without importing secrets or claiming ownership of existing routes. */
@Service public class GatewayInventory {
 final NativeGatewayConnection connection;final ResourceAccess access;final JsonMapper json=JsonMapper.builder().build();
 @Value("${platform.public-gateway-url:}") String publicUrl="";
 @Value("${platform.native-console.origin:}") String consoleOrigin="";
 GatewayInventory(NativeGatewayConnection connection,ResourceAccess access){this.connection=connection;this.access=access;}
 Map<String,Object> connection(){return Map.of("configured",connection.enabled(),"publicGatewayUrl",publicUrl,"configurationEditingAvailable",!consoleOrigin.isBlank(),"serviceSourceEditingAvailable",connection.mode==NativeGatewayConnection.Mode.KUBERNETES||!consoleOrigin.isBlank());}
 Map<String,Object> snapshot(String actor){if(!access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","需要管理员权限");if(!connection.enabled())throw new ApiException(503,"NATIVE_ADAPTER_DISABLED","网关连接尚未配置");try{
  var routes=list(connection.ingress().replaceAll("/$",""));var plugins=list(connection.wasm().replaceAll("/$",""));var bridge=get(connection.bridge());
  var sources=new ArrayList<Map<String,Object>>();var spec=map(bridge.get("spec"));for(var x:(List<?>)spec.getOrDefault("registries",List.of()))sources.add(source(map(x)));
  return Map.of("namespace",connection.namespace,"publicGatewayUrl",publicUrl,"routes",routes.stream().map(GatewayInventory::route).toList(),"sources",sources,"plugins",plugins.stream().map(GatewayInventory::plugin).toList(),"readOnly",true);
 }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","网关配置读取中断");}catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","暂时无法读取网关配置");}}
 void authorizeIngressRead(String actor){
  if(!access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","需要管理员权限");
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)throw new ApiException(503,"NATIVE_INGRESS_PREVIEW_UNAVAILABLE","尚未配置市场的网关机器读取身份");
 }
 Map<String,Object> previewIngress(String actor,String name,String uid,String resourceVersion){
  authorizeIngressRead(actor);
  NativeIngressPreview.requireName(name);
  return readIngress(()->NativeIngressPreview.requireSelection(NativeIngressPreview.view(get(connection.ingress()+name,true),connection.clusterId,connection.namespace,connection.ingressClass,name),uid,resourceVersion));
 }
 Map<String,Object> ingressDomainBindings(String actor,String name,String uid,String resourceVersion){
  authorizeIngressRead(actor);
  return readIngress(()->NativeIngressDomainBindings.read(name,uid,resourceVersion,connection.clusterId,connection.namespace,connection.ingressClass,
      route->get(connection.ingress()+route,true),config->get("/api/v1/namespaces/"+connection.namespace+"/configmaps/"+config,true)));
 }
 Map<String,Object> previewAiRoute(String actor,String name){
  authorizeIngressRead(actor);
  // The cluster role must grant each ConfigMap by name; no list, unrelated ConfigMap,
  // Console authentication or credential fallback is used here.
  return readIngress(()->NativeAiRoutePreview.read(name,connection.clusterId,connection.namespace,connection.ingressClass,
      config->get("/api/v1/namespaces/"+connection.namespace+"/configmaps/"+config,true),
      ingress->get(connection.ingress()+ingress,true),json));
 }
 Map<String,Object> searchIngress(String actor,String query){
  authorizeIngressRead(actor);
  String term=NativeIngressPreview.searchTerm(query);
  return readIngress(()->NativeIngressPreview.search(readIngressList(),connection.clusterId,connection.namespace,connection.ingressClass,term));
 }
 List<NativeIngressPreview.Ordinary> ordinaryIngresses(String actor){
  authorizeIngressRead(actor);
  return readIngress(()->NativeIngressPreview.ordinary(readIngressList(),connection.clusterId,connection.namespace,connection.ingressClass));
 }
 private List<Map<String,Object>> readIngressList()throws Exception{
  var collection=get(connection.ingress().replaceAll("/$",""));
  if(!"networking.k8s.io/v1".equals(collection.get("apiVersion"))||!"IngressList".equals(collection.get("kind"))||
      !(collection.get("metadata") instanceof Map<?,?> page)||(page.containsKey("continue")&&!"".equals(page.get("continue")))||
      !(collection.get("items") instanceof List<?> items)||
      items.stream().anyMatch(item->!(item instanceof Map<?,?>)))
   throw new ApiException(503,"NATIVE_ROUTE_LIST_INCOMPLETE","暂时无法读取完整的原生路由，请重试");
  if(items.size()>2000)throw new ApiException(503,"GATEWAY_INVENTORY_TOO_LARGE","配置数量超过本期读取上限，请按原生名称核对");
  return items.stream().map(GatewayInventory::map).toList();
 }
 <T> T readIngress(java.util.concurrent.Callable<T> read){
  try{return read.call();}
  catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","网关路由读取中断");}
  catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","暂时无法读取网关路由，不显示旧快照");}
 }
 /** Read-only preflight for shared gateway publication. Existing routes are never silently shadowed. */
 void ensurePathsAvailable(String capability,CapabilityModels.Snapshot snapshot){
  ensurePathsAvailable(capability,snapshot,List.of(),Set.of());
 }
 /** Callers pass only confirmed mount projections and identity-checked replacement routes. */
 void ensurePathsAvailable(String capability,CapabilityModels.Snapshot exact,List<LegacyMcpRoute> mounts,
                           Set<VerifiedIngress> replaceable){
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES){
   if(!mounts.isEmpty())throw new ApiException(503,"LEGACY_MCP_SSE_SETTING_UNAVAILABLE","暂时无法校验旧版 MCP 的原生路由范围");
   return;
  }
  try{
   var checks=new ArrayList<RouteCheck>();
   exact.interfaces().forEach(i->checks.add(new RouteCheck(i.path(),i.operation())));
   mounts.forEach(route->checks.add(RouteCheck.legacyMcp(route)));
   checkOperations(readIngressList(),capability,connection.managedBy,connection.ingressClass,checks,replaceable);
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","路由冲突检查中断");}catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","暂时无法核对已有网关路由");}
 }
 /** For prefix publishing, verify the named objects and path overlaps in the same complete list. */
 Set<VerifiedIngress> ensureLegacyPathsAvailable(String capability,CapabilityModels.Snapshot exact,
         Collection<LegacyMcpIngress.Route> routes,Map<String,LegacyMcpIngress.Binding> bindings,
         java.util.function.Function<Map<String,Object>,String> digest){
  if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||routes.isEmpty())
   throw new ApiException(503,"LEGACY_MCP_SSE_SETTING_UNAVAILABLE","暂时无法校验旧版 MCP 的原生路由范围");
  return readIngress(()->{
   var nameToRoute=new LinkedHashMap<String,LegacyMcpIngress.Route>();
   var checks=new ArrayList<RouteCheck>();
   exact.interfaces().forEach(i->checks.add(new RouteCheck(i.path(),i.operation())));
   for(var route:routes){
    if(nameToRoute.put(route.name(),route)!=null||checks.stream().anyMatch(c->
       prefixContains(route.mount().publicPrefix(),c.path())||(c.prefix()&&prefixContains(c.path(),route.mount().publicPrefix()))))throw routeConflict();
    checks.add(RouteCheck.legacyMcp(route.mount()));
   }
   var items=readIngressList();
   var occupants=new HashMap<String,Map<String,Object>>();
   for(var item:items){
    Object name=map(item.get("metadata")).get("name");
    if(nameToRoute.containsKey(name)&&occupants.put((String)name,item)!=null)throw routeConflict();
   }
   var replacements=new LinkedHashSet<VerifiedIngress>();
   for(String name:nameToRoute.keySet()){
    var verified=LegacyMcpIngress.verifyOccupant(connection,capability,name,occupants.get(name),bindings.get(name),digest);
    if(verified!=null)replacements.add(verified);
   }
   checkOperations(items,capability,connection.managedBy,connection.ingressClass,checks,replacements);
   return Set.copyOf(replacements);
  });
 }
 /** Prefix protection uses its own exact projection, never an unprotected legacy route. */
 Map<LegacyMcpProtectedNativeObjects.Resource,LegacyMcpProtectedNativeObjects.Identity> protectedLegacyMounts(
      String capability,LegacyMcpProtectedNativeObjects objects,Map<LegacyMcpProtectedNativeObjects.Resource,String> confirmed){
  objects.requireConnection(connection);
  return readIngress(()->{
   var items=readIngressList();
   var observed=new EnumMap<LegacyMcpProtectedNativeObjects.Resource,LegacyMcpProtectedNativeObjects.Identity>(LegacyMcpProtectedNativeObjects.Resource.class);
   var replaceable=new HashSet<VerifiedIngress>();
   var checks=new ArrayList<RouteCheck>();
   for(var resource:List.of(LegacyMcpProtectedNativeObjects.Resource.FORMAL,LegacyMcpProtectedNativeObjects.Resource.INTERNAL)){
    var mount=objects.mount(resource);
    var matches=items.stream().filter(item->mount.name().equals(map(item.get("metadata")).get("name"))).toList();
    var uid=confirmed.get(resource);
    if(uid==null){if(!matches.isEmpty())throw routeConflict();}
    else{
     if(matches.size()!=1)throw routeConflict();
     // Typed IngressList items can omit TypeMeta. The list envelope is checked above;
     // keep any explicit item value so a wrong version or kind still fails exact comparison.
     var typed=new HashMap<>(matches.getFirst());
     if (!typed.containsKey("apiVersion")) typed.put("apiVersion","networking.k8s.io/v1");
     if (!typed.containsKey("kind")) typed.put("kind","Ingress");
     var identity=objects.require(resource,LegacyMcpProtectedNativeObjects.Form.MOUNTED,typed,uid);
     observed.put(resource,identity);
     replaceable.add(new VerifiedIngress(mount.name(),identity.uid(),identity.version()));
    }
    checks.add(RouteCheck.legacyMcp(mount.publicRoute()));
   }
   if(prefixContains(checks.getFirst().path(),checks.getLast().path())||prefixContains(checks.getLast().path(),checks.getFirst().path()))throw routeConflict();
   checkOperations(items,capability,connection.managedBy,connection.ingressClass,checks,replaceable);
   return Map.copyOf(observed);
  });
 }
 record RouteCheck(String path,OperationScope scope,boolean prefix){
  RouteCheck(String path,OperationScope scope){this(path,scope,false);}
  static RouteCheck legacyMcp(LegacyMcpRoute route){return new RouteCheck(route.publicPrefix(),null,true);}
 }
 static void checkPaths(List<Map<String,Object>> routes,String capability,String owner,String ingressClass,List<String> paths){
  checkOperations(routes,capability,owner,ingressClass,paths.stream().map(path->new RouteCheck(path,null)).toList());
 }
 /** Only a route with a verified current identity may be updated by the prefix publisher. */
 record VerifiedIngress(String name,String uid,String resourceVersion){
  static VerifiedIngress read(Map<String,Object> metadata){
   if(!(metadata.get("name") instanceof String name)||name.isBlank()
       ||!(metadata.get("uid") instanceof String uid)||uid.isBlank()
       ||!(metadata.get("resourceVersion") instanceof String version)||version.isBlank()
       ||metadata.get("deletionTimestamp")!=null)return null;
   return new VerifiedIngress(name,uid,version);
  }
 }
 static void checkOperations(List<Map<String,Object>> routes,String capability,String owner,String ingressClass,List<RouteCheck> checks){
  checkOperations(routes,capability,owner,ingressClass,checks,Set.of());
 }
 static void checkOperations(List<Map<String,Object>> routes,String capability,String owner,String ingressClass,
                             List<RouteCheck> checks,Set<VerifiedIngress> replaceable){
  for(var route:routes){
   var metadata=map(route.get("metadata"));var labels=map(metadata.get("labels"));var annotations=map(metadata.get("annotations"));var spec=map(route.get("spec"));
   String selected=Objects.toString(spec.getOrDefault("ingressClassName",annotations.get("kubernetes.io/ingress.class")),"");
   if(!selected.isBlank()&&!selected.equals(ingressClass))continue;
   boolean managed=owner.equals(labels.get("platform.ciic.com/managed-by"));
   boolean own=managed&&capability.equals(labels.get("platform.ciic.com/capability"));
   var identity=own?VerifiedIngress.read(metadata):null;
   boolean verifiedReplacement=identity!=null&&replaceable.contains(identity);
   boolean nativeExact=managed && "true".equals(labels.get("higress.io/internal"))
     && metadata.get("name") instanceof String name && (MarketNativeAiRoute.runtimeName(name)
         || NativeModelFailoverPlan.branchName(name) && "true".equals(labels.get(NativeModelFailoverPlan.BRANCH_LABEL)))
     && "true".equals(annotations.get("higress.io/full-path-regex"));
   var scope=managed?existingOperation(annotations,nativeExact):null;
   boolean legacySse="true".equals(annotations.get("higress.io/mcp-server"))
    &&("sse".equals(annotations.get("higress.io/mcp-server-upstream-transport-type"))
        ||"sse".equals(annotations.get("higress.io/mcp-server-upstream-type")));
   for(var check:checks){
    if(verifiedReplacement||(own&&!check.prefix()&&!legacySse))continue;
    if(check.prefix()||legacySse)checkNativeMcpMount(spec,annotations,check);
    for(var rule:(List<?>)spec.getOrDefault("rules",List.of())){
     for(var value:(List<?>)map(map(rule).get("http")).getOrDefault("paths",List.of())){
      var entry=map(value);
      String existing=Objects.toString(entry.get("path"),"");
      boolean exact="Exact".equals(entry.get("pathType"))
        || nativeExact && existing.matches("/[A-Za-z0-9/_~-]+");
      if(check.prefix()||legacySse){
       if(!exact&&!"Prefix".equals(entry.get("pathType")))throw routeConflict();
       String useRegex=Objects.toString(annotations.get("higress.io/use-regex"),"false");
       if(!"false".equals(useRegex))throw routeConflict();
       checkMountOverlap(check,existing,exact,annotations);
      }else{
       if(!existing.equals(check.path())&&(exact||!prefixContains(existing,check.path())))continue;
       if(exact&&!OperationScope.overlaps(check.scope(),scope))continue;
       throw routeConflict();
      }
     }
    }
   }
  }
 }
 private static void checkNativeMcpMount(Map<String,Object> spec,Map<String,Object> annotations,RouteCheck check){
  if(spec.containsKey("defaultBackend"))throw routeConflict();
  var marker=annotations.get("higress.io/mcp-server");
  if(marker==null||"false".equals(marker))return;
  if(!"true".equals(marker))throw routeConflict();
  var kind=annotations.get("higress.io/mcp-server-match-rule-type");
  if(!"false".equals(Objects.toString(annotations.get("higress.io/use-regex"),"false"))
    ||!"exact".equals(kind)&&!"prefix".equals(kind))throw routeConflict();
  checkMountOverlap(check,Objects.toString(annotations.get("higress.io/mcp-server-match-rule-value"),""),
    "exact".equals(kind),annotations);
 }
 private static void checkMountOverlap(RouteCheck check,String existing,boolean exact,Map<String,Object> annotations){
  // Only use known, canonical paths to prove separation. If the original case option is
  // absent, also check a case-insensitive match rather than assuming a controller default.
  if(!LegacyMcpRoute.safePath(existing))throw routeConflict();
  String path=check.path();
  if(!"false".equals(annotations.get("higress.io/ignore-path-case"))){
   path=path.toLowerCase(Locale.ROOT);existing=existing.toLowerCase(Locale.ROOT);
  }
  if(path.equals(existing)||(check.prefix()&&prefixContains(path,existing))
    ||(!exact&&prefixContains(existing,path)))throw routeConflict();
 }
 private static ApiException routeConflict(){
  return new ApiException(409,"EXISTING_GATEWAY_ROUTE_CONFLICT","公开路径与网关已有接口的授权范围重叠，或无法确认两者互不影响");
 }
 static OperationScope existingOperation(Map<String,Object> annotations,boolean nativeExact){
  if(!"false".equals(annotations.get("higress.io/ignore-path-case"))||annotations.containsKey("higress.io/use-regex"))return null;
  try{
   if(nativeExact && annotations.get(MarketNativeAiRoute.NATIVE_MODEL_MATCH) instanceof String model){
    if(!"POST".equals(annotations.get(MarketNativeAiRoute.NATIVE_METHOD_MATCH))
        ||!model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")
        ||annotations.containsKey(OperationScope.MATCH_HEADER)||annotations.containsKey(OperationScope.ANNOTATION))return null;
    return new OperationScope("POST","model",model);
   }
   var scope=OperationScope.decode(Objects.toString(annotations.get(OperationScope.ANNOTATION),""));
   if(scope==null||!scope.method().equals(annotations.get(nativeExact?MarketNativeAiRoute.NATIVE_METHOD_MATCH:OperationScope.MATCH_METHOD)))return null;
   if(scope.hasSelector()&&!scope.dispatchValue().equals(annotations.get(OperationScope.MATCH_HEADER)))return null;
   return scope;
  }catch(RuntimeException invalid){return null;}
 }
 static boolean prefixContains(String prefix,String path){if(prefix.isBlank())return false;String normalized=prefix.equals("/")?"/":prefix.replaceAll("/+$","");return normalized.equals("/")||path.equals(normalized)||path.startsWith(normalized+"/");}
 @SuppressWarnings("unchecked") static Map<String,Object> map(Object v){return v instanceof Map?(Map<String,Object>)v:Map.of();}
 List<Map<String,Object>> list(String path)throws Exception{var doc=get(path);var items=(List<?>)doc.getOrDefault("items",List.of());if(items.size()>2000)throw new ApiException(503,"GATEWAY_INVENTORY_TOO_LARGE","配置数量超过本期读取上限");return items.stream().map(GatewayInventory::map).toList();}
 Map<String,Object> get(String path)throws Exception{return get(path,false);}
 Map<String,Object> get(String path,boolean allowMissing)throws Exception{var q=HttpRequest.newBuilder(URI.create(connection.base+path)).timeout(Duration.ofSeconds(5)).header("Authorization","Bearer "+connection.token()).GET().build();var response=connection.control.send(q,HttpResponse.BodyHandlers.ofInputStream());try(var in=response.body()){if(response.statusCode()==404&&allowMissing)return null;if(response.statusCode()!=200)throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","网关读取权限或连接不可用");byte[] bytes=in.readNBytes(2097153);if(bytes.length>2097152)throw new ApiException(503,"GATEWAY_INVENTORY_TOO_LARGE","配置响应超过读取上限");return json.readValue(bytes,Map.class);}}
 static Map<String,Object> source(Map<String,Object> v){var out=new LinkedHashMap<String,Object>();for(String k:List.of("name","type","domain","port","protocol"))if(v.get(k)!=null)out.put(k,v.get(k));out.put("configuration",GatewaySafeView.value("configuration",v));return out;}
 static Map<String,Object> route(Map<String,Object> v){var m=map(v.get("metadata"));var s=map(v.get("spec"));var a=map(m.get("annotations"));var paths=new ArrayList<Map<String,Object>>();for(var r:(List<?>)s.getOrDefault("rules",List.of())){var rule=map(r);for(var x:(List<?>)map(rule.get("http")).getOrDefault("paths",List.of())){var p=map(x);paths.add(Map.of("host",Objects.toString(rule.get("host"),""),"path",Objects.toString(p.get("path"),""),"pathType",Objects.toString(p.get("pathType"),"")));}}
  var out=new LinkedHashMap<String,Object>();out.put("name",m.get("name"));out.put("managed",map(m.get("labels")).containsKey("platform.ciic.com/capability"));out.put("paths",paths);out.put("destination",Objects.toString(a.get("higress.io/destination"),""));out.put("rewrite",Objects.toString(a.getOrDefault("higress.io/rewrite-path",a.get("nginx.ingress.kubernetes.io/rewrite-target")),""));
  out.put("annotations",GatewaySafeView.annotations(a));out.put("ingressClass",s.getOrDefault("ingressClassName",""));out.put("capabilityId",map(m.get("labels")).getOrDefault("platform.ciic.com/capability",""));out.put("internal",Objects.toString(m.get("name"),"").startsWith("platform-probe-"));out.put("uid",m.getOrDefault("uid",""));out.put("resourceVersion",m.getOrDefault("resourceVersion",""));return out;
 }
 static Map<String,Object> plugin(Map<String,Object> v){var m=map(v.get("metadata"));var s=map(v.get("spec"));var rules=new ArrayList<Map<String,Object>>();for(var x:(List<?>)s.getOrDefault("matchRules",List.of())){var r=map(x);var out=new LinkedHashMap<String,Object>();for(String k:List.of("ingress","service","domain","configDisable"))if(r.get(k)!=null)out.put(k,r.get(k));out.put("configuration",GatewaySafeView.value("configuration",r.getOrDefault("config",Map.of())));rules.add(out);}
  var out=new LinkedHashMap<String,Object>();out.put("name",m.get("name"));out.put("phase",Objects.toString(s.get("phase"),"DEFAULT"));out.put("priority",s.getOrDefault("priority",0));out.put("defaultDisabled",s.getOrDefault("defaultConfigDisable",false));out.put("scopes",rules);out.put("configurationKeys",new TreeSet<>(map(s.get("defaultConfig")).keySet()));out.put("configuration",GatewaySafeView.value("configuration",s.getOrDefault("defaultConfig",Map.of())));out.put("failStrategy",s.getOrDefault("failStrategy","FAIL_CLOSE"));out.put("capabilityId",map(m.get("labels")).getOrDefault("platform.ciic.com/capability",""));out.put("definition",GatewaySafeView.value("definition",s));out.put("resourceVersion",m.getOrDefault("resourceVersion",""));return out;
 }
}
