package com.ciic.platform;

import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ciic.platform.CapabilityModels.encode;

/** Optional control-plane consumer adapter; key lifecycle remains in the existing SQL worker. */
@Component
public class KubernetesCredentialGateway {
 final boolean enabled,automatic;final String probeHost,probePath;final int probePort;static final String PROBE_PATH="/_platform/credential-probe";final Set<String> applications;final List<String> targets;final String route;
 final NativeGatewayConnection connection;final CapabilityNativeAdapter nativeApi;
 @org.springframework.beans.factory.annotation.Autowired
 KubernetesCredentialGateway(NativeGatewayConnection connection,CapabilityNativeAdapter nativeApi,
  @Value("${platform.credential-gateway.kubernetes-enabled:false}")boolean enabled,
  @Value("${platform.credential-gateway.applications:}")String applications,
  @Value("${platform.credential-gateway.verification-urls:}")String urls,
  @Value("${platform.credential-gateway.probe-route:}")String route,
  @Value("${platform.credential-gateway.auto-enroll:false}")boolean automatic,
  @Value("${platform.credential-gateway.probe-service-host:}")String probeHost,
  @Value("${platform.credential-gateway.probe-service-port:8080}")int probePort,
  @Value("${platform.credential-gateway.probe-path:/_platform/credential-probe}")String probePath){
  this.connection=connection;this.nativeApi=nativeApi;this.enabled=enabled;this.automatic=automatic;this.probeHost=probeHost;this.probePort=probePort;this.probePath=probePath;this.route=automatic&&route.isBlank()?"platform-probe-credentials":route;
  if(probePath==null||!probePath.matches("/_platform/credential-probe(?:-[a-z0-9-]{1,48})?"))throw NativeGatewayConnection.invalid();
  this.applications=new HashSet<>(Arrays.stream(applications.split(",")).filter(v->!v.isBlank()).toList());targets=automatic?List.of(connection.gateway+probePath):Arrays.stream(urls.split(",")).filter(v->!v.isBlank()).toList();
  if(enabled&&automatic&&(nativeApi.catalog==null||!urls.isBlank()||probeHost==null||probeHost.length()>253||!probeHost.matches("[A-Za-z0-9][A-Za-z0-9.-]*")||probePort<1||probePort>65535))throw NativeGatewayConnection.invalid();
  if(enabled){if(connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||(!automatic&&this.applications.isEmpty())||targets.isEmpty()||targets.size()>16||!NativeGatewayConnection.dns(this.route)||!this.route.startsWith("platform-probe-"))throw NativeGatewayConnection.invalid();
   for(String url:targets){var uri=URI.create(url);NativeGatewayConnection.origin(uri.getScheme()+"://"+uri.getRawAuthority());new CapturePlans().preview(List.of(new CapturePlans.Binding("credential-probe",uri.getPath(),CapturePlans.Protocol.HTTP)));if(uri.getUserInfo()!=null||uri.getRawQuery()!=null||uri.getFragment()!=null)throw NativeGatewayConnection.invalid();}
  }
 }
 KubernetesCredentialGateway(NativeGatewayConnection connection,CapabilityNativeAdapter nativeApi,boolean enabled,String applications,String urls,String route,boolean automatic,String probeHost,int probePort){this(connection,nativeApi,enabled,applications,urls,route,automatic,probeHost,probePort,PROBE_PATH);}
 KubernetesCredentialGateway(NativeGatewayConnection connection,CapabilityNativeAdapter nativeApi,boolean enabled,String applications,String urls,String route){this(connection,nativeApi,enabled,applications,urls,route,false,"",8080,PROBE_PATH);}
 boolean registered(String app){return automatic?nativeApi.catalog.db.queryForObject("SELECT COUNT(*) FROM application WHERE id=? AND status IN ('ACTIVE','ROTATING_KEY')",Integer.class,app)>0:applications.contains(app);}
 void bootstrap(long deadline){
  var bridge=api(connection.bridge(),"GET",null,deadline);owned(bridge);var bridgeTarget=nativeApi.copy(bridge);var registries=new ArrayList<Map<String,Object>>();for(var entry:(List<?>)map(bridge.get("spec")).getOrDefault("registries",List.of()))registries.add(map(entry));
  var wanted=Map.<String,Object>of("name","platform-credential-probe","type","dns","domain",probeHost,"port",probePort);var existing=registries.stream().filter(v->"platform-credential-probe".equals(v.get("name"))).toList();
  if(existing.size()>1||!existing.isEmpty()&&!nativeApi.hashing.digest(wanted).equals(nativeApi.hashing.digest(existing.getFirst())))throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","探测服务来源配置冲突");
  if(existing.isEmpty()){registries.add(wanted);map(bridgeTarget.get("spec")).put("registries",registries);api(connection.bridge(),"PUT",bridgeTarget,deadline);var actual=api(connection.bridge(),"GET",null,deadline);owned(actual);if(((List<?>)map(actual.get("spec")).get("registries")).stream().map(this::map).noneMatch(wanted::equals))throw unavailable();}
  new NativeAuthBoundary(nativeApi).probe(route,true);
  var path=Map.of("path",probePath,"pathType","Exact","backend",Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",connection.bridgeName)));
  var desired=nativeApi.resource("networking.k8s.io/v1","Ingress",route,"credential-probe",Map.of("ingressClassName",connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(path))))),Map.of("higress.io/destination","platform-credential-probe.dns","nginx.ingress.kubernetes.io/rewrite-target","/internal/v1/credential-probe"));
  var current=api(connection.ingress()+route,"GET",null,deadline);if(current==null){api(connection.ingress().substring(0,connection.ingress().length()-1),"POST",desired,deadline);current=api(connection.ingress()+route,"GET",null,deadline);}owned(current);
  if(!nativeApi.digest(desired).equals(nativeApi.digest(current)))throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","专用探测路由配置冲突");
 }
 void enrollRule(Map<String,Object> plugin,String name){var spec=map(plugin.get("spec"));if(nativeApi.sharedNativeAuth)nativeApi.requireSafeAuthSpec(spec);else if(!"FAIL_CLOSE".equals(spec.get("failStrategy")))throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","原生鉴权需拒绝未认证请求");var rules=new ArrayList<Map<String,Object>>();for(var item:(List<?>)spec.getOrDefault("matchRules",List.of()))rules.add(map(item));var own=rules.stream().filter(v->((List<?>)v.getOrDefault("ingress",List.of())).contains(route)).toList();
  if(own.size()>1)throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","探测鉴权规则重复");
  if(own.isEmpty())rules.add(new LinkedHashMap<>(Map.of("ingress",List.of(route),"config",Map.of("allow",List.of(name)))));
  else{var rule=own.getFirst();if(!List.of(route).equals(rule.get("ingress"))||Boolean.TRUE.equals(rule.get("configDisable")))throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","探测规则混合其他路由或被禁用");var config=new LinkedHashMap<>(map(rule.getOrDefault("config",Map.of())));var allow=new TreeSet<String>();for(var item:(List<?>)config.getOrDefault("allow",List.of()))allow.add((String)item);allow.add(name);config.put("allow",List.copyOf(allow));rule.put("config",config);}
  spec.put("matchRules",rules);
 }
 @SuppressWarnings("unchecked") Map<String,Object> map(Object value){return (Map<String,Object>)value;}
 ApiException unavailable(){return new ApiException(503,"GATEWAY_VERIFICATION_UNAVAILABLE","原生凭据写入或确认尚未完成");}
 void owned(Map<String,Object> resource){if(resource==null||!connection.managedBy.equals(map(map(resource.get("metadata")).getOrDefault("labels",Map.of())).get("platform.ciic.com/managed-by")))throw new ApiException(409,"NATIVE_OWNERSHIP_CONFLICT","凭据配置或探测路由未明确托管");}
 void ownedAuth(String path,Map<String,Object> resource){if(!nativeApi.sharedAuthResource(path,resource))owned(resource);}
 List<Map<String,Object>> consumers(Map<String,Object> resource){return ((List<?>)map(map(resource.get("spec")).get("defaultConfig")).getOrDefault("consumers",List.of())).stream().map(this::map).toList();}
 boolean matches(Map<String,Object> c,List<String> expected){return c!=null&&expected.equals(c.get("credentials"))&&Boolean.TRUE.equals(c.get("in_header"))&&Boolean.FALSE.equals(c.get("in_query"))&&List.of("Authorization").equals(c.get("keys"));}
 Map<String,Object> find(Map<String,Object> resource,String name){var entries=consumers(resource).stream().filter(c->name.equals(c.get("name"))).toList();if(entries.size()>1)throw new ApiException(409,"APPLICATION_KEY_NATIVE_CONFLICT","原生消费者重复");return entries.isEmpty()?null:entries.getFirst();}
 @SuppressWarnings("unchecked") boolean routeAllows(Map<String,Object> plugin,String name){var spec=map(plugin.get("spec"));if(nativeApi.sharedNativeAuth){try{nativeApi.requireSafeAuthSpec(spec);}catch(ApiException e){return false;}}else if(!"FAIL_CLOSE".equals(spec.get("failStrategy")))return false;
  var relevant=((List<?>)spec.getOrDefault("matchRules",List.of())).stream().map(this::map).filter(r->((List<?>)r.getOrDefault("ingress",List.of())).contains(route)).toList();
  return relevant.size()==1&&!Boolean.TRUE.equals(relevant.getFirst().get("configDisable"))&&((List<?>)map(relevant.getFirst().getOrDefault("config",Map.of())).getOrDefault("allow",List.of())).contains(name);
 }
 boolean reconcileAndVerify(String app,String current,String previous,boolean overlap){
  if(!enabled||!registered(app))throw unavailable();
  long deadline=System.nanoTime()+java.time.Duration.ofSeconds(40).toNanos();nativeApi.bindTarget();if(automatic)bootstrap(deadline);String name=NativeCredentialGateway.consumer(app),path=connection.wasm()+connection.authPlugin;
  var probe=api(connection.ingress()+route,"GET",null,deadline);owned(probe);
  if(!connection.ingressClass.equals(map(probe.get("spec")).get("ingressClassName")))throw new ApiException(409,"NATIVE_TARGET_CONFLICT","探测路由不属于目标网关");
  var declared=new HashSet<String>();for(var rule:(List<?>)map(probe.get("spec")).getOrDefault("rules",List.of()))for(var p:(List<?>)map(map(rule).getOrDefault("http",Map.of())).getOrDefault("paths",List.of()))if("Exact".equals(map(p).get("pathType")))declared.add((String)map(p).get("path"));
  if(targets.stream().anyMatch(u->!declared.contains(URI.create(u).getPath())))throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","探测地址与受管路由不一致");
  if(nativeApi.sharedNativeAuth)new NativeAuthBoundary(nativeApi).probe(route,false);
  var plugin=api(path,"GET",null,deadline);ownedAuth(path,plugin);
  if(!automatic&&!routeAllows(plugin,name))throw new ApiException(409,"NATIVE_PROBE_SCOPE_CONFLICT","探测路由未明确授权该应用");
  List<String> values=new ArrayList<>();values.add("Bearer "+current);if(overlap&&previous!=null)values.add("Bearer "+previous);
  if(consumers(plugin).stream().filter(c->!name.equals(c.get("name"))).anyMatch(c->((List<?>)c.getOrDefault("credentials",List.of())).stream().anyMatch(values::contains)))throw new ApiException(409,"APPLICATION_KEY_NATIVE_CONFLICT","Key已属于其他消费者");
  if(!matches(find(plugin,name),values)||!routeAllows(plugin,name)){
   var target=nativeApi.copy(plugin);if(automatic)enrollRule(target,name);var config=map(map(target.get("spec")).get("defaultConfig"));var entries=new ArrayList<>(consumers(target));entries.removeIf(c->name.equals(c.get("name")));entries.add(Map.of("name",name,"credentials",values,"in_header",true,"in_query",false,"keys",List.of("Authorization")));config.put("consumers",entries);
   api(path,"PUT",target,deadline);
  }
  var readback=api(path,"GET",null,deadline);ownedAuth(path,readback);
  if(!matches(find(readback,name),values)||!routeAllows(readback,name))return false;
  try{for(String url:targets){if(!denied(probe(url,null,deadline))||!denied(probe(url,"invalid-"+UUID.randomUUID(),deadline))||probe(url,current,deadline)!=200)return false;if(previous!=null){int old=probe(url,previous,deadline);if(overlap?old!=200:!denied(old))return false;}}return true;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}catch(Exception e){throw unavailable();}
 }
 void remaining(long deadline,int seconds){if(deadline-System.nanoTime()<java.time.Duration.ofSeconds(seconds).toNanos())throw unavailable();}
 Map<String,Object> api(String path,String method,Object body,long deadline){remaining(deadline,6);return nativeApi.request(path,method,body);}
 int probe(String url,String key,long deadline)throws Exception{remaining(deadline,9);return connection.probeUrl(url,"POST","{\"input\":\"credential-verification\"}",key,false).statusCode();}
 boolean denied(int code){return code==401||code==403;}
}
