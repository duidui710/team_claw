package com.ciic.platform;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import static com.ciic.platform.GatewayInventory.map;

/** Reconciles recorder scopes from the live directory without writing routes or credentials. */
@Service
final class NativeRouteCapture {
 private static final String PREFIX="platform-native-record-";
 private static final String SOURCE="platform.ciic.com/native-capture";
 private static final String MANAGED="platform.ciic.com/managed-by";
 private static final String CAPABILITY="platform.ciic.com/capability";
 private static final String WASM_API="extensions.higress.io/v1alpha1";
 private static final String INGRESS_API="networking.k8s.io/v1";
 private static final int MAX_ROUTES=64;
 private static final int REQUEST_RECORDER_PRIORITY=2000;
 // The native model router (900) selects the ingress from the body, and the model mapper (800) rewrites it.
 private static final int MODEL_RECORDER_PRIORITY=850;
 private static final org.slf4j.Logger LOG=LoggerFactory.getLogger(NativeRouteCapture.class);

 private final CapabilityNativeAdapter adapter;
 private final MarketCapabilities market;
 private final GatewayInventory inventory;
 private final CapabilityCatalog catalog;
 private final String artifact;
 private final String artifactVerification;
 private final String sha256;
 private final Set<String> selected;
 private final AtomicBoolean running=new AtomicBoolean();
 private final java.util.concurrent.ExecutorService worker=Executors.newSingleThreadExecutor(Thread.ofVirtual().name("native-recording").factory());
 private boolean artifactVerified;
 private String lastError="";
 private volatile Observation observation;

 private record Observation(Instant readStarted,Set<String> revisions) {}

 NativeRouteCapture(CapabilityNativeAdapter adapter,MarketCapabilities market,GatewayInventory inventory,
   @Value("${PLATFORM_NATIVE_CAPTURE_PLUGIN_URL:}") String artifact,
   @Value("${PLATFORM_NATIVE_CAPTURE_PLUGIN_VERIFICATION_FILE:}") String verificationFile,
   @Value("${PLATFORM_NATIVE_CAPTURE_ROUTES:}") String routes){
  this.adapter=adapter;this.market=market;this.inventory=inventory;this.catalog=adapter.catalog;this.artifact=artifact;
  selected=Set.copyOf(Arrays.stream(routes.split(",")).map(String::trim).filter(s->!s.isEmpty()).toList());
  if(!selected.isEmpty()&&(selected.size()>MAX_ROUTES||selected.stream().anyMatch(name->!name.equals("*")&&!NativeGatewayConnection.dns(name))||selected.size()>1&&selected.contains("*")))throw invalid("NATIVE_CAPTURE_SCOPE_INVALID");
  sha256=artifact.isBlank()?"":artifactDigest(artifact);
  artifactVerification=verificationUrl(artifact,artifact,verificationFile);
 }

 static String verificationUrl(String deployed, String configured, String verificationFile) {
  if(verificationFile.isBlank()||!deployed.equals(configured))return deployed;
  // The distributor can be cluster-only. Validate the same digest, never a different URL or artifact.
  var local=java.nio.file.Path.of(verificationFile);
  if(!local.isAbsolute()||local.getFileName()==null||!local.getFileName().toString().equals(artifactDigest(deployed)+".wasm"))
   throw invalid("NATIVE_CAPTURE_ARTIFACT_INVALID");
  return local.toUri().toString();
 }

 @Scheduled(initialDelay=2000,fixedDelayString="${platform.native-capture.reconcile-interval-ms:10000}")
 void dispatch(){
  if(artifact.isBlank()||adapter.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!running.compareAndSet(false,true))return;
  worker.execute(()->{
   try{
    reconcile();lastError="";
   }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
   catch(Exception failure){
    String code=failure instanceof ApiException known?known.code:failure.getClass().getSimpleName();
    if(!lastError.equals(code))LOG.warn("Native record configuration pending: {}",code);
    lastError=code;
   }finally{running.set(false);}
  });
 }

 @jakarta.annotation.PreDestroy void stop(){worker.shutdownNow();}

 void reconcile() throws Exception {
  var pluginList=inventory.list(collection(adapter.wasm));
  var existing=pluginList.stream().filter(this::owned).toList();
  if(selected.isEmpty()){
   if(!existing.isEmpty())adapter.bindTarget();
   for(var value:existing)delete(value);
   return;
  }
  String admin=NativeCaptureIdentity.administrator(catalog);
  var references=market.captureReferences(admin).stream().filter(ref->selected.contains("*")||selected.contains(ref.name())).toList();
  Instant readStarted=Instant.now();
  var routes=inventory.list(collection(adapter.ingress));
  var byName=new HashMap<String,Map<String,Object>>();
  for(var route:routes)byName.put(metadata(route).get("name").toString(),route);
  var client=sharedPlugin(pluginList,adapter.connection.capturePlugin);
  var clientSpec=map(client.get("spec"));
  var sharedConfig=map(clientSpec.get("defaultConfig"));
  var candidatePaths=map(sharedConfig.get("routes")).keySet();
  var transport=sharedTransport(clientSpec,sharedPlugin(pluginList,adapter.connection.capturePlugin+"-upstream"));
  var applications=catalog.db.queryForList("SELECT a.id FROM application a JOIN credential k ON k.id=a.current_credential_id AND k.app_id=a.id WHERE a.status IN ('ACTIVE','ROTATING_KEY') AND k.state='ACTIVE'");
  // The recorder reads the consumer set by key-auth. Grant updates must not reload its identity map.
  var consumers=new TreeMap<String,String>();
  for(var application:applications){
   String id=application.get("id").toString();
   consumers.put(NativeCredentialGateway.consumer(id),id);
  }
  var desired=new TreeMap<String,Map<String,Object>>();
  var activeRevisions=new HashSet<String>();
  for(var ref:references){
   var primary=byName.get(ref.physicalName());
   if(!eligible(primary)||!ref.uid().equals(metadata(primary).get("uid")))continue;
   // The native route could change transport between the directory and this read.
   if("MCP".equals(ref.type())&&!NativeMcpConnection.streamableIngress(primary,ref.physicalName(),ref.uid()))continue;
   var targets=new ArrayList<Map<String,Object>>(List.of(primary));
   if("MODEL".equals(ref.type())){
    var fallback=byName.get("ai-route-"+ref.name()+".fallback.internal");
    if(eligible(fallback))targets.add(fallback);
   }
   var scope=targets.stream().filter(route->!overlaps(route,candidatePaths)).toList();
   if(scope.isEmpty())continue;
   catalog.tx.executeWithoutResult(tx->NativeCaptureIdentity.register(catalog,ref,admin));
   var profile=NativeCaptureIdentity.forCapability(catalog.db,catalog.vault,ref.id());
   activeRevisions.add(profile.get("revisionId").toString());
   for(var target:scope){
    String route=metadata(target).get("name").toString();
    var resource=resource(ref,target,profile,consumers,transport);
    if(desired.putIfAbsent(name(route),resource)!=null)throw invalid("NATIVE_CAPTURE_SCOPE_CONFLICT");
   }
  }
  if(desired.size()>MAX_ROUTES)throw invalid("NATIVE_CAPTURE_CAPACITY");
  observation=new Observation(readStarted,Set.copyOf(activeRevisions));
  if(!desired.isEmpty()&&!artifactVerified){new TrialPluginArtifact().verify(artifactVerification);artifactVerified=true;}
  var changes=new ArrayList<Runnable>();
  for(var value:existing){
   String name=metadata(value).get("name").toString();
   var target=desired.remove(name);
   if(target==null||!Objects.equals(metadata(target).get("ownerReferences"),metadata(value).get("ownerReferences"))){
    changes.add(()->delete(value));
   }else if(!same(value,target)){
    changes.add(()->replace(value,target));
   }
  }
  for(var target:desired.values())changes.add(()->adapter.request(collection(adapter.wasm),"POST",target));
  if(!changes.isEmpty()){
   adapter.bindTarget();
   for(var change:changes)change.run();
  }
 }

 void checkStart(Object revision,Instant started){
  if(selected.isEmpty()||artifact.isBlank())return;
  // Processing runs in the collector. An observation older than the call cannot
  // distinguish an in-flight deletion and recreation of a same-name route.
  var current=observation;
  if(current==null||current.readStarted().isBefore(started))throw invalid("NATIVE_CAPTURE_AWAITING_ROUTE_CHECK");
  if(!current.revisions().contains(revision))throw new ApiException(410,"NATIVE_CAPTURE_ROUTE_RETIRED","接口身份已变化，无法安全归属该记录");
 }

 private boolean eligible(Map<String,Object> route){
  if(route==null)return false;
  var meta=metadata(route);
  return !meta.containsKey("deletionTimestamp")&&meta.get("uid") instanceof String uid&&!uid.isBlank()
      &&adapter.connection.namespace.equals(meta.get("namespace"))&&adapter.connection.ingressClass.equals(map(route.get("spec")).get("ingressClassName"))
      &&!map(meta.get("labels")).containsKey(CAPABILITY);
 }

 static boolean overlaps(Map<String,Object> ingress,Set<String> otherPaths){
  if(otherPaths.isEmpty())return false;
  var spec=map(ingress.get("spec"));
  for(var rawRule:list(spec.get("rules")))for(var rawPath:list(map(map(rawRule).get("http")).get("paths"))){
   var path=map(rawPath);String value=Objects.toString(path.get("path"),""),kind=Objects.toString(path.get("pathType"),"");
   if(!"Exact".equals(kind)&&!"Prefix".equals(kind)||value.isEmpty())return true;
   for(String other:otherPaths)if(value.equalsIgnoreCase(other)||"Prefix".equals(kind)&&GatewayInventory.prefixContains(value.toLowerCase(Locale.ROOT),other.toLowerCase(Locale.ROOT)))return true;
  }
  return false;
 }

 private Map<String,Object> sharedPlugin(List<Map<String,Object>> plugins,String name){
  return plugins.stream().filter(p->name.equals(metadata(p).get("name"))&&adapter.connection.managedBy.equals(map(metadata(p).get("labels")).get(MANAGED))).findFirst().orElseThrow(()->invalid("NATIVE_CAPTURE_TRANSPORT_UNAVAILABLE"));
 }

 static Map<String,Object> sharedTransport(Map<String,Object> client,Map<String,Object> upstream){
  var spec=map(upstream.get("spec"));var config=map(spec.get("defaultConfig"));
  var phase=spec.get("phase");
  // Group bootstrap uses STATS; the existing publication sync writes UNSPECIFIED_PHASE.
  // Read either declaration without rewriting the shared observer.
  if(!"FAIL_OPEN".equals(spec.get("failStrategy"))||!("STATS".equals(phase)||"UNSPECIFIED_PHASE".equals(phase))||Boolean.TRUE.equals(spec.get("defaultConfigDisable"))||Boolean.TRUE.equals(client.get("defaultConfigDisable"))
      ||!"upstream".equals(config.get("capture_role"))||!Boolean.TRUE.equals(config.get("four_views"))||!Boolean.TRUE.equals(config.get("accept_signed_scope"))||!list(spec.get("matchRules")).isEmpty()||!list(client.get("matchRules")).isEmpty())throw invalid("NATIVE_CAPTURE_TRANSPORT_UNAVAILABLE");
  if(!(config.get("collector_cluster") instanceof String cluster)||!(config.get("collector_authority") instanceof String authority))throw invalid("NATIVE_CAPTURE_TRANSPORT_UNAVAILABLE");
  var env=list(map(spec.get("vmConfig")).get("env"));
  var captureKey=env.stream().map(GatewayInventory::map).filter(value->"PLATFORM_CAPTURE_KEY".equals(value.get("name"))).toList();
  if(captureKey.size()!=1||!"HOST".equals(captureKey.getFirst().get("valueFrom"))||captureKey.getFirst().containsKey("value"))throw invalid("NATIVE_CAPTURE_TRANSPORT_UNAVAILABLE");
  // The workload obtains the value from its Secret. Only inherit the named HOST reference.
  var reference=Map.of("name","PLATFORM_CAPTURE_KEY","valueFrom","HOST");
  return Map.of("collector_cluster",cluster,"collector_authority",authority,"vmConfig",Map.of("env",List.of(reference)));
 }

 private Map<String,Object> resource(MarketCapabilities.NativeReference ref,Map<String,Object> target,Map<String,Object> profile,Map<String,String> consumers,Map<String,Object> transport){
  var meta=metadata(target);String route=meta.get("name").toString();
  var binding=Map.of("interface_id",profile.get("interfaceId"),"capability_id",ref.id(),"revision_id",profile.get("revisionId"),"protocol",profile.get("protocol"));
  var config=Map.of("native_routes",Map.of(route,binding),"consumers",consumers,"four_views",true,"request_context",true,"mcp_session_link","MCP".equals(ref.type()),
    "collector_cluster",transport.get("collector_cluster"),"collector_authority",transport.get("collector_authority"));
  var scope=Map.of("ingress",List.of(route),"configDisable",false,"config",config);
  int priority="MODEL".equals(ref.type())?MODEL_RECORDER_PRIORITY:REQUEST_RECORDER_PRIORITY;
  var spec=Map.of("url",artifact,"sha256",sha256,"failStrategy","FAIL_OPEN","phase","AUTHN","priority",priority,"defaultConfigDisable",true,"matchRules",List.of(scope),"vmConfig",transport.get("vmConfig"));
  var labels=Map.of(MANAGED,adapter.connection.managedBy,SOURCE,"true",CAPABILITY,ref.id());
  var owner=Map.of("apiVersion",INGRESS_API,"kind","Ingress","name",route,"uid",meta.get("uid"));
  return Map.of("apiVersion",WASM_API,"kind","WasmPlugin","metadata",Map.of("name",name(route),"namespace",adapter.connection.namespace,"labels",labels,"ownerReferences",List.of(owner)),"spec",spec);
 }

 private String name(String route){return PREFIX+catalog.vault.fingerprint(route).substring(0,32);}
 private boolean owned(Map<String,Object> resource){
  var meta=metadata(resource);var labels=map(meta.get("labels"));
  if(!"true".equals(labels.get(SOURCE))||!adapter.connection.managedBy.equals(labels.get(MANAGED))||!adapter.connection.namespace.equals(meta.get("namespace")))return false;
  var owners=list(meta.get("ownerReferences"));if(owners.size()!=1)return false;
  var owner=map(owners.getFirst());
  return INGRESS_API.equals(owner.get("apiVersion"))&&"Ingress".equals(owner.get("kind"))&&owner.get("name") instanceof String route&&name(route).equals(meta.get("name"));
 }

 private boolean same(Map<String,Object> current,Map<String,Object> target){
  // The API can omit default empty fields. Compare only fields written by this reconciler.
  var old=map(current.get("spec"));var wanted=map(target.get("spec"));
  return wanted.entrySet().stream().allMatch(e->Objects.equals(e.getValue(),old.get(e.getKey())))&&Objects.equals(metadata(current).get("labels"),metadata(target).get("labels"));
 }
 private void replace(Map<String,Object> current,Map<String,Object> target){
  var body=adapter.copy(target);var meta=metadata(body);meta.put("resourceVersion",metadata(current).get("resourceVersion"));meta.put("uid",metadata(current).get("uid"));
  adapter.request(adapter.wasm+meta.get("name"),"PUT",body);
 }
 private void delete(Map<String,Object> resource){
  var meta=metadata(resource);
  adapter.request(adapter.wasm+meta.get("name"),"DELETE",Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid",meta.get("uid"),"resourceVersion",meta.get("resourceVersion"))));
 }

 private static String artifactDigest(String url){
  try{
   var uri=URI.create(url);String path=uri.getPath();
   if(Set.of("https","http").contains(uri.getScheme())&&uri.getHost()!=null&&uri.getUserInfo()==null&&uri.getQuery()==null&&uri.getFragment()==null&&path!=null&&path.matches(".*/[a-f0-9]{64}\\.wasm"))return path.substring(path.length()-69,path.length()-5);
  }catch(IllegalArgumentException ignored){}
  throw invalid("NATIVE_CAPTURE_ARTIFACT_INVALID");
 }
 private static String collection(String path){return path.substring(0,path.length()-1);}
 private static Map<String,Object> metadata(Map<String,Object> resource){return map(resource.get("metadata"));}
 private static List<?> list(Object value){return value instanceof List<?> items?items:List.of();}
 private static ApiException invalid(String code){return new ApiException(503,code,"原生接口记录配置待核对");}
}
