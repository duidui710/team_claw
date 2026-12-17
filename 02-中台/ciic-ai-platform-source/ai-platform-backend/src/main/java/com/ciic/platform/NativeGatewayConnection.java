package com.ciic.platform;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.*;
import javax.net.ssl.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.stereotype.Component;

/** Credential-bearing control requests and credential-free business probes use separate clients. */
@Component
@EnableConfigurationProperties(NativeGatewayConnection.Settings.class)
public class NativeGatewayConnection {
 public enum Mode { DISABLED, REVIEW, KUBERNETES }
 @ConfigurationProperties("platform.capability-native")
 public record Settings(@DefaultValue("DISABLED") Mode mode,
   @DefaultValue("") String clusterId, @DefaultValue("") String apiUrl,
   @DefaultValue("") String gatewayUrl, @DefaultValue("") String namespace,
   @DefaultValue("") String ingressClass, @DefaultValue("") String managedBy,
   @DefaultValue("key-auth.internal") String authPlugin,
   @DefaultValue("platform-call-recorder") String capturePlugin,
   @DefaultValue("default") String bridgeName,
   @DefaultValue("") String tokenFile, @DefaultValue("") String caFile,
   @DefaultValue("") String gatewayCaFile) {}
 final Mode mode; final String clusterId,base,gateway,namespace,ingressClass,managedBy,authPlugin,capturePlugin,bridgeName,registryOrigin;
 final NativePublicationReplicaGate publicationReplicas;
 final LegacyMcpReplicaGate legacyMcpReplicas;
 final RestMcpRouteWitness restMcpRoutes;
 final RestMcpAggregateProjection.ReceiverEndpoint restMcpReceiver;
 private final boolean explicitGatewayTrust;
 final Path tokenFile; final HttpClient control, business;
 @Autowired
 public NativeGatewayConnection(Settings settings,
   @Value("${platform.capability-review.enabled:false}") boolean review,
   @Value("${platform.capability-review.api-url:}") String reviewApi,
   @Value("${platform.capability-review.gateway-url:}") String reviewGateway,
   @Value("${platform.capability-native.registry-origin:}") String registryOrigin,
   @Value("${platform.capability-native.replica-origins:}") String replicaOrigins,
   @Value("${platform.capability-native.replica-safe-checks:}") String safeChecks,
   @Value("${platform.capability-native.legacy-mcp-replica-origins:}") String legacyOrigins,
   @Value("${platform.capability-native.legacy-mcp-read-only-targets:}") String legacyTargets,
   @Value("${platform.capability-native.rest-mcp-replica-origins:}") String restMcpOrigins,
   @Value("${platform.capability-native.rest-mcp-stage-receiver:}") String restMcpReceiver) {
  this(resolve(settings,review,reviewApi,reviewGateway),registryOrigin,replicaOrigins,safeChecks,legacyOrigins,legacyTargets,restMcpOrigins,restMcpReceiver);
 }
 static Settings resolve(Settings settings,boolean review,String api,String gateway) {
  if(!review)return settings;
  if(settings.mode()!=Mode.DISABLED)throw invalid();
  return review(api,gateway);
 }
 static Settings review(String api,String gateway) {
  return new Settings(Mode.REVIEW,"local-review",api,gateway,"himarket-review","himarket-review","ai-platform-review","key-auth.internal","platform-call-recorder-review","default","","","");
 }
 NativeGatewayConnection(Settings s) {this(s,"");}
 NativeGatewayConnection(Settings s,String registryOrigin){this(s,registryOrigin,"","");}
 NativeGatewayConnection(Settings s,String registryOrigin,String replicaOrigins,String safeChecks) {
  this(s,registryOrigin,replicaOrigins,safeChecks,"","");
 }
 NativeGatewayConnection(Settings s,String registryOrigin,String replicaOrigins,String safeChecks,String legacyOrigins,String legacyTargets) {
  this(s,registryOrigin,replicaOrigins,safeChecks,legacyOrigins,legacyTargets,"");
 }
 NativeGatewayConnection(Settings s,String registryOrigin,String replicaOrigins,String safeChecks,String legacyOrigins,String legacyTargets,String restMcpOrigins) {
  this(s,registryOrigin,replicaOrigins,safeChecks,legacyOrigins,legacyTargets,restMcpOrigins,"");
 }
 NativeGatewayConnection(Settings s,String registryOrigin,String replicaOrigins,String safeChecks,String legacyOrigins,String legacyTargets,String restMcpOrigins,String receiver) {
  mode=Objects.requireNonNull(s.mode());
  if(mode==Mode.REVIEW) {
   if(!s.equals(review("http://127.0.0.1:18874","http://127.0.0.1:18322")))throw invalid();
  } else if(mode==Mode.KUBERNETES) {
   origin(s.apiUrl());origin(s.gatewayUrl());
   if(s.namespace()==null||!s.namespace().matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?")||s.namespace().length()>63)throw invalid();
   if(s.clusterId()==null||!s.clusterId().matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))throw invalid();
   for(String name:List.of(s.namespace(),s.ingressClass(),s.managedBy(),s.authPlugin(),s.capturePlugin(),s.bridgeName()))
    if(!dns(name))throw invalid();
   if(s.tokenFile().isBlank()||s.caFile().isBlank()||!Path.of(s.tokenFile()).isAbsolute()||!Path.of(s.caFile()).isAbsolute())throw invalid();
  }
  if(!registryOrigin.isBlank()){
   var endpoint=URI.create(registryOrigin);
   if(mode!=Mode.KUBERNETES||!Set.of("http","https").contains(endpoint.getScheme())||endpoint.getHost()==null||
      endpoint.getRawUserInfo()!=null||endpoint.getRawQuery()!=null||endpoint.getRawFragment()!=null||
      !endpoint.getRawPath().isEmpty()||endpoint.getPort()==0||endpoint.getPort()>65535)throw invalid();
  }
  this.registryOrigin=registryOrigin;
  publicationReplicas=new NativePublicationReplicaGate(mode==Mode.KUBERNETES,s.gatewayUrl(),s.apiUrl(),replicaOrigins,safeChecks);
  restMcpRoutes=new RestMcpRouteWitness(mode==Mode.KUBERNETES,s.gatewayUrl(),s.apiUrl(),restMcpOrigins);
  legacyMcpReplicas=new LegacyMcpReplicaGate(mode==Mode.KUBERNETES,s.gatewayUrl(),s.apiUrl(),legacyOrigins,legacyTargets);
  if((publicationReplicas.enabled()||legacyMcpReplicas.enabled())&&s.gatewayCaFile().isBlank())throw invalid();
  clusterId=s.clusterId();base=s.apiUrl();gateway=s.gatewayUrl();
  namespace=mode==Mode.DISABLED?"himarket-review":s.namespace();
  restMcpReceiver=RestMcpAggregateProjection.ReceiverEndpoint.configured(receiver, namespace);
  if(restMcpReceiver!=null&&mode!=Mode.KUBERNETES)throw invalid();
  ingressClass=mode==Mode.DISABLED?"himarket-review":s.ingressClass();managedBy=mode==Mode.DISABLED?"ai-platform-review":s.managedBy();
  authPlugin=mode==Mode.DISABLED?"key-auth.internal":s.authPlugin();capturePlugin=mode==Mode.DISABLED?"platform-call-recorder-review":s.capturePlugin();bridgeName=mode==Mode.DISABLED?"default":s.bridgeName();
  tokenFile=mode==Mode.KUBERNETES?Path.of(s.tokenFile()):null;
  control=client(mode==Mode.KUBERNETES?trust(s.caFile()):null);
  explicitGatewayTrust=mode==Mode.KUBERNETES&&!s.gatewayCaFile().isBlank();
  business=client(explicitGatewayTrust?trust(s.gatewayCaFile()):null);
  if(mode==Mode.KUBERNETES)token(); // Fail startup on unusable mounted identity; never include file contents in errors.
 }
 public boolean enabled(){return mode!=Mode.DISABLED;}
 static boolean dns(String value){return value!=null&&value.length()<=63&&value.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?")&&!value.contains("..");}
 static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid native gateway connection configuration");}
 static void origin(String value){try{var u=URI.create(value);if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getRawQuery()!=null||u.getFragment()!=null||!u.getRawPath().isEmpty())throw invalid();}catch(RuntimeException e){throw invalid();}}
 /** Validates addresses, not pod identity. Deployment must pin each address to a different replica. */
 static List<String> replicaOrigins(String serviceOrigin,String apiOrigin,String replicas){
  String service=normalizedReplicaOrigin(serviceOrigin),api=normalizedReplicaOrigin(apiOrigin);
  var unique=new LinkedHashSet<String>();
  for(String value:replicas.split(",",-1)){
   String endpoint=normalizedReplicaOrigin(value.strip());
   if(endpoint.equals(service)||endpoint.equals(api)||!unique.add(endpoint))throw invalid();
  }
  if(unique.size()<2||unique.size()>16)throw invalid();
  return List.copyOf(unique);
 }
 private static String normalizedReplicaOrigin(String value){
  origin(value);
  var uri=URI.create(value);
  if(uri.getPort()==0||uri.getPort()>65535||uri.getRawAuthority().endsWith(":"))throw invalid();
  int port=uri.getPort()==-1?443:uri.getPort();
  String host=uri.getHost().toLowerCase(Locale.ROOT);
  if(host.endsWith("."))throw invalid();
  return "https://"+host+":"+port;
 }
 static HttpClient client(SSLContext tls){var b=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).proxy(new ProxySelector(){public List<Proxy> select(URI uri){return List.of(Proxy.NO_PROXY);}public void connectFailed(URI u,SocketAddress a,IOException e){}});if(tls!=null)b.sslContext(tls);return b.build();}
 static SSLContext trust(String file){try{
  Path path=Path.of(file);if(!path.isAbsolute()||Files.size(path)>1048576)throw invalid();
  var ks=KeyStore.getInstance(KeyStore.getDefaultType());ks.load(null,null);
  try(var in=Files.newInputStream(path)){var certificates=CertificateFactory.getInstance("X.509").generateCertificates(in);if(certificates.isEmpty())throw invalid();int i=0;for(var c:certificates)ks.setCertificateEntry("ca-"+i++,c);}
  var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(ks);
  var ssl=SSLContext.getInstance("TLS");ssl.init(null,factory.getTrustManagers(),null);return ssl;
 }catch(Exception e){throw invalid();}}
 String token(){try(var in=Files.newInputStream(tokenFile)){
  byte[] bytes=in.readNBytes(16385);String token=new String(bytes,StandardCharsets.US_ASCII).strip();
  if(bytes.length>16384||!token.matches("[A-Za-z0-9._~+/=-]{1,16384}"))throw new IOException();return token;
 }catch(Exception e){throw new ApiException(503,"NATIVE_IDENTITY_UNAVAILABLE","集群访问身份不可用");}}
 String ingress(){return "/apis/networking.k8s.io/v1/namespaces/"+namespace+"/ingresses/";}
 String wasm(){return "/apis/extensions.higress.io/v1alpha1/namespaces/"+namespace+"/wasmplugins/";}
 String systemConfig(){return "/api/v1/namespaces/"+namespace+"/configmaps/higress-config";}
 String bridge(){return "/apis/networking.higress.io/v1/namespaces/"+namespace+"/mcpbridges/"+bridgeName;}
 String envoyFilters(){return "/apis/networking.istio.io/v1alpha3/namespaces/"+namespace+"/envoyfilters/";}
 void scope(String path,String method){
  if(!enabled())throw new ApiException(503,"NATIVE_ADAPTER_DISABLED","集群适配未启用");
  boolean allowed=false;
  if(path.equals(systemConfig()))allowed=mode==Mode.KUBERNETES&&Set.of("GET","PUT").contains(method);
  else if(path.equals(envoyFilters().substring(0,envoyFilters().length()-1)))allowed=mode==Mode.KUBERNETES&&method.equals("POST");
  else if(path.startsWith(envoyFilters()))allowed=mode==Mode.KUBERNETES&&NativeModelFailoverPublication.resourceName(path.substring(envoyFilters().length()))&&Set.of("GET","PUT","DELETE").contains(method);
  else if(mode==Mode.KUBERNETES&&path.startsWith(wasm())&&NativeModelFailoverPublication.stockName(path.substring(wasm().length())))allowed=Set.of("GET","PUT").contains(method);
  else if(path.equals(ingress().substring(0,ingress().length()-1)))allowed=method.equals("POST");
  else if(path.startsWith(ingress())){String name=path.substring(ingress().length());allowed=dns(name)&&(name.startsWith("platform-route-")||name.startsWith("platform-probe-"))&&Set.of("GET","PUT","DELETE").contains(method);}
  else if(path.equals(wasm()+authPlugin)||path.equals(wasm()+capturePlugin)||path.equals(wasm()+capturePlugin+"-upstream")||path.equals(bridge()))allowed=Set.of("GET","PUT").contains(method);
  else if(path.equals(wasm()+NativeProviderLocation.NAME))allowed=mode==Mode.KUBERNETES&&method.equals("GET");
  else if(path.equals(wasm().substring(0,wasm().length()-1)))allowed=method.equals("POST");
  else if(path.startsWith(wasm())){
   String name=path.substring(wasm().length());
   allowed=ownedPlugin(name)&&Set.of("GET","PUT","DELETE").contains(method)||
     mode==Mode.KUBERNETES&&method.equals("GET")&&NativeRoutePolicyCatalog.pluginForFirstInstallName(name).isPresent();
  }
  if(!allowed)throw new ApiException(409,"NATIVE_TARGET_CONFLICT","原生操作超出已配置托管范围");
 }
 static boolean ownedPlugin(String name){return NativeModelFailoverPublication.resourceName(name)||RequestTargetBlockNative.ownedName(name)||!ScopedGovernance.pluginKind(name).isEmpty()||OperationSelectorNative.DISPATCH.equals(name)||(name!=null&&name.matches("platform-(?:cache|quota|validation|ip|block|cors|transform|tag|error|static|mcpmeta|mcpclean|mcprest|localrate|masking|pathrewrite|gwerror|native-record|operation-check|operation-record|upstream-model|model-dispatch)-[a-f0-9]{32}"))||aiPlugin(name)||(name!=null&&name.matches("platform-(?:grants|trial)-[a-f0-9]{32}"))||(name!=null&&name.matches("platform-boundary-(?:legacy-)?(?:clean|check)"))||(name!=null&&name.matches("platform-limit-(?:requests|tokens|statistics)-[a-f0-9]{32}"));}
 static boolean aiPlugin(String name){return name!=null&&name.matches("platform-ai-(?:proxy|session|load|loadclean)-[a-f0-9]{32}");}
 void validateWrite(String path,String method,String body){
  if(!Set.of("POST","PUT").contains(method))return;
  try{
   var document=tools.jackson.databind.json.JsonMapper.builder().build().readValue(body,Map.class);
   var metadata=(Map<?,?>)document.get("metadata");String name=(String)metadata.get("name");
   if(!namespace.equals(metadata.get("namespace"))||!dns(name))throw new IllegalArgumentException();
   if(path.equals(ingress().substring(0,ingress().length()-1))){if(!name.startsWith("platform-route-")&&!name.startsWith("platform-probe-"))throw new IllegalArgumentException();}
   else if(path.equals(wasm().substring(0,wasm().length()-1))){
    if(!ownedPlugin(name)){
     var builtin=NativeRoutePolicyCatalog.pluginForFirstInstallName(name);
     if(mode!=Mode.KUBERNETES||!method.equals("POST")||builtin.isEmpty()||
        !NativeRoutePolicyCatalog.permitsFirstInstall(builtin.get(),namespace,document))throw new IllegalArgumentException();
    }
   }
   else if(path.equals(envoyFilters().substring(0,envoyFilters().length()-1))){
    if(!NativeModelFailoverPublication.resourceName(name))throw new IllegalArgumentException();
   }
   else if(!path.endsWith("/"+name))throw new IllegalArgumentException();
   if(path.startsWith(envoyFilters().substring(0,envoyFilters().length()-1))&&
       (!NativeModelFailoverPublication.resourceName(name)||!NativeModelFailoverPlan.permitsFallbackSpec(name,GatewayInventory.map(document.get("spec")))))
    throw new IllegalArgumentException();
   if(ownedPlugin(name)){
    var labels=(Map<?,?>)metadata.get("labels");
    if(labels==null||!managedBy.equals(labels.get("platform.ciic.com/managed-by"))||!(labels.get("platform.ciic.com/capability") instanceof String cap)||cap.isBlank())throw new IllegalArgumentException();
   }
   if(path.equals(systemConfig())&&(!"v1".equals(document.get("apiVersion"))||
     !(metadata.get("uid") instanceof String uid)||uid.isBlank()||
     !(metadata.get("resourceVersion") instanceof String version)||version.isBlank()))throw new IllegalArgumentException();
   String kind=path.equals(systemConfig())?"ConfigMap":path.startsWith(ingress().substring(0,ingress().length()-1))?"Ingress":path.startsWith(wasm().substring(0,wasm().length()-1))?"WasmPlugin":path.startsWith(envoyFilters().substring(0,envoyFilters().length()-1))?"EnvoyFilter":"McpBridge";
   if(!kind.equals(document.get("kind")))throw new IllegalArgumentException();
  }catch(Exception e){throw new ApiException(409,"NATIVE_TARGET_CONFLICT","原生写入对象超出托管范围");}
 }
 HttpResponse<String> request(String path,String method,String body)throws IOException,InterruptedException{
  scope(path,method);validateWrite(path,method,body);
  return sendControl(path,method,body);
 }
 /** Staging does not widen the generic writer or allow activation. The journal owns the UID/RV receipt. */
 HttpResponse<String> requestRestMcpStage(String key,String path,String method,String body,String capability)throws IOException,InterruptedException{
  return sendControl(restMcpStagePath(key,path,method,body,capability),method,body);
 }
 String restMcpStagePath(String key,String path,String method,String body,String capability){
  try{
   if(!RestMcpAggregateStage.stagePath(this,key,path)||capability==null||capability.isBlank())throw new IllegalArgumentException();
   if("GET".equals(method)&&body==null)return path;
   if(!Set.of("POST","DELETE").contains(method))throw new IllegalArgumentException();
   var doc=tools.jackson.databind.json.JsonMapper.builder().build().readValue(body,Map.class);
   if("DELETE".equals(method)){
    var match=GatewayInventory.map(doc.get("preconditions"));
    if(!doc.keySet().equals(Set.of("apiVersion","kind","preconditions"))||!"v1".equals(doc.get("apiVersion"))
       ||!"DeleteOptions".equals(doc.get("kind"))||!conditional(match)||!match.keySet().equals(Set.of("uid","resourceVersion")))throw new IllegalArgumentException();
    return path;
   }
   String name=path.substring(path.lastIndexOf('/')+1);
   var meta=GatewayInventory.map(doc.get("metadata"));
   var labels=GatewayInventory.map(meta.get("labels"));
   var spec=GatewayInventory.map(doc.get("spec"));
   if(!doc.keySet().equals(Set.of("apiVersion","kind","metadata","spec"))||!name.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))
      ||!Set.of("name","namespace","labels","annotations").containsAll(meta.keySet())
      ||!managedBy.equals(labels.get("platform.ciic.com/managed-by"))||!capability.equals(labels.get("platform.ciic.com/capability")))throw new IllegalArgumentException();
   boolean protectedStage=RestMcpAggregateStage.protectedKey(key);
   if(path.startsWith(ingress())){
    var a=GatewayInventory.map(meta.get("annotations"));
    if(!"networking.k8s.io/v1".equals(doc.get("apiVersion"))||!"Ingress".equals(doc.get("kind")))throw new IllegalArgumentException();
    if(protectedStage){
     if(restMcpReceiver==null)throw new IllegalArgumentException();
     var expected=restMcpReceiver.memberRoute(name,ingressClass);
     if(!expected.spec().equals(spec)||!expected.annotations().equals(a))throw new IllegalArgumentException();
    }else{
     var backend=Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",bridgeName));
     var route=Map.of("path","/"+name,"pathType","Exact","backend",backend);
     var expectedSpec=Map.of("ingressClassName",ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(route)))));
     if(!expectedSpec.equals(spec)||!"true".equals(a.get("higress.io/exact-match-header-x-envoy-internal-route"))
        ||!"off".equals(a.get("higress.io/proxy-next-upstream")))throw new IllegalArgumentException();
    }
   }else{
    boolean router=RestMcpAggregateStage.routerName(name);
    if(!"extensions.higress.io/v1alpha1".equals(doc.get("apiVersion"))||!"WasmPlugin".equals(doc.get("kind"))
        ||!"FAIL_CLOSE".equals(spec.get("failStrategy"))||!Objects.equals(!router,spec.get("defaultConfigDisable"))
        ||!(router?RestMcpAggregateProjection.ROUTER_SHA:McpRestNative.SHA).equals(spec.get("sha256")))throw new IllegalArgumentException();
    if(router&&(!(spec.get("matchRules") instanceof List<?> rules)||rules.size()!=1
      ||!Map.of("enable",false).equals(GatewayInventory.map(rules.getFirst()).get("config"))))throw new IllegalArgumentException();
    if(protectedStage&&(restMcpReceiver==null||!RestMcpAggregateProjection.protectedExtension(spec,router,restMcpReceiver)))
     throw new IllegalArgumentException();
   }
   return path.substring(0,path.lastIndexOf('/'));
  }catch(Exception bad){throw new ApiException(409,"NATIVE_TARGET_CONFLICT","MCP 准备操作超出已配置托管范围");}
 }
 /** Conditional update only for the stable projection of a private REST MCP plugin. */
 HttpResponse<String> requestRestMcpStablePlugin(String path,String body,String capability)throws IOException,InterruptedException{
  return sendControl(restMcpStablePluginPath(path,body,capability),"PUT",body);
 }
 String restMcpStablePluginPath(String path,String body,String capability){
  return restMcpStablePluginPath(path,body,capability,false);
 }
 /** Separate write scope: only the stable router can be enabled, never a formatter or a generic plugin. */
 HttpResponse<String> requestRestMcpStableRouterEnable(String path,String body,String capability)throws IOException,InterruptedException{
  return sendControl(restMcpStableRouterEnablePath(path,body,capability),"PUT",body);
 }
 String restMcpStableRouterEnablePath(String path,String body,String capability){
  return restMcpStablePluginPath(path,body,capability,true);
 }
 private String restMcpStablePluginPath(String path,String body,String capability,boolean activate){
  try{
   if(mode!=Mode.KUBERNETES||restMcpReceiver==null||!path.startsWith(wasm())||capability==null||capability.isBlank())throw new IllegalArgumentException();
   var name=path.substring(wasm().length());
   boolean router=RestMcpAggregateStage.routerName(name);
   if(!router&&(activate||!RestMcpAggregateStage.formatterName(name)))throw new IllegalArgumentException();
   var doc=tools.jackson.databind.json.JsonMapper.builder().build().readValue(body,Map.class);
   var meta=GatewayInventory.map(doc.get("metadata"));
   var labels=GatewayInventory.map(meta.get("labels"));
   var spec=GatewayInventory.map(doc.get("spec"));
   if(!doc.keySet().equals(Set.of("apiVersion","kind","metadata","spec"))||!"extensions.higress.io/v1alpha1".equals(doc.get("apiVersion"))
      ||!"WasmPlugin".equals(doc.get("kind"))||!name.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))
      ||!Set.of("uid","resourceVersion","name","namespace","labels","annotations").containsAll(meta.keySet())||!conditional(meta)
      ||!managedBy.equals(labels.get("platform.ciic.com/managed-by"))||!capability.equals(labels.get("platform.ciic.com/capability"))
      ||!(spec.get("matchRules") instanceof List<?> rules)||rules.isEmpty())throw new IllegalArgumentException();
   var mount=GatewayInventory.map(rules.getLast());
   if(!(mount.get("ingress") instanceof List<?> entries)||entries.size()!=1
      ||!(entries.getFirst() instanceof String entry)||!entry.matches("platform-route-[a-z0-9]{1,48}"))throw new IllegalArgumentException();
   if(router&&(rules.size()!=1||!Map.of("enable",activate).equals(mount.get("config"))))throw new IllegalArgumentException();
   if(activate&&(!RestMcpAggregateProjection.ROUTER_SHA.equals(spec.get("sha256"))
      ||!"FAIL_CLOSE".equals(spec.get("failStrategy"))||!Boolean.FALSE.equals(spec.get("defaultConfigDisable"))))
     throw new IllegalArgumentException();
   // Validate the complete protected configuration using the same shape as preparation;
   // the only difference at this boundary is the selector, never the tool mappings.
   var hidden=new java.util.LinkedHashMap<>(mount);
   hidden.put("ingress",List.of("platform-probe-transport-check"));
   if(activate)hidden.put("config",Map.of("enable",false));
   var copy=new java.util.ArrayList<Object>(rules);
   copy.set(copy.size()-1,Map.copyOf(hidden));
   var privateSpec=new java.util.LinkedHashMap<>(spec);
   privateSpec.put("matchRules",List.copyOf(copy));
   if(!RestMcpAggregateProjection.protectedExtension(privateSpec,router,restMcpReceiver))throw new IllegalArgumentException();
   return path;
  }catch(Exception bad){throw new ApiException(409,"NATIVE_TARGET_CONFLICT","MCP 正式插件更新超出已配置托管范围");}
 }
 HttpResponse<String> readRestMcpStableFilter(RestMcpStableFilter filter)throws IOException,InterruptedException {
  if(!filter.uses(this))throw RestMcpStablePluginJournal.conflict();
  return sendControl(filter.path,"GET",null);
 }
 HttpResponse<String> deleteRestMcpStableFilter(RestMcpStableFilter filter,RestMcpStableNativeObjects.Identity current)
     throws IOException,InterruptedException {
  if(!filter.uses(this))throw RestMcpStablePluginJournal.conflict();
  return sendControl(filter.path,"DELETE",CapabilityModels.encode(RestMcpPrivateCleanup.deleteOptions(current)));
 }
 HttpResponse<String> writeRestMcpStableFilter(RestMcpStableFilter filter,boolean retiring,RestMcpStableNativeObjects.Identity current)
     throws IOException,InterruptedException {
  if(!filter.uses(this))throw RestMcpStablePluginJournal.conflict();
  return sendControl(filter.path,"PUT",CapabilityModels.encode(filter.write(retiring,current)));
 }
 HttpResponse<String> readRestMcpStable(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource resource)
     throws IOException,InterruptedException {
  if(!objects.uses(this))throw RestMcpStableEntry.invalid();
  return sendControl(objects.path(resource),"GET",null);
 }
 HttpResponse<String> writeRestMcpStable(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Resource resource,
     RestMcpStableNativeObjects.Identity existing)throws IOException,InterruptedException {
  if(!objects.uses(this))throw RestMcpStableEntry.invalid();
  var write=objects.write(resource,existing);
  return sendControl(write.path(),write.method(),objects.body(write));
 }
 HttpResponse<String> restoreRestMcpStableEntry(RestMcpStableNativeObjects objects,String previousJob,Map<String,Object> saved,
     RestMcpStableNativeObjects.Identity existing)throws IOException,InterruptedException {
  if(!objects.uses(this))throw RestMcpStableEntry.invalid();
  var write=objects.restoreEntry(previousJob,saved,existing);
  return sendControl(write.path(),write.method(),objects.body(write));
 }
 HttpResponse<String> withdrawRestMcpStableEntry(RestMcpStableNativeObjects objects,RestMcpStableNativeObjects.Identity existing)
     throws IOException,InterruptedException {
  if(!objects.uses(this))throw RestMcpStableEntry.invalid();
  var delete=objects.withdrawEntry(existing);
  return sendControl(delete.path(),delete.method(),objects.body(delete));
 }
 /** Purpose-built transport for a journaled prefix, not a permission widening of the generic route writer. */
 HttpResponse<String> requestLegacyIngress(String path,String method,String body,String capability)throws IOException,InterruptedException{
  return sendControl(legacyIngressPath(path,method,body,capability),method,body);
 }
 String legacyIngressPath(String path,String method,String body,String capability){
  try{
   if(mode!=Mode.KUBERNETES||!path.startsWith(ingress())||capability==null||capability.isBlank())throw new IllegalArgumentException();
   String name=path.substring(ingress().length()),mount=LegacyMcpIngress.mountForNativeName(name);
   if(mount==null||!Set.of("GET","POST","PUT","DELETE").contains(method))throw new IllegalArgumentException();
   if(method.equals("GET")){
    if(body!=null)throw new IllegalArgumentException();
    return path;
   }
   var doc=tools.jackson.databind.json.JsonMapper.builder().build().readValue(body,Map.class);
   if(method.equals("DELETE")){
    var match=GatewayInventory.map(doc.get("preconditions"));
    if(!"v1".equals(doc.get("apiVersion"))||!"DeleteOptions".equals(doc.get("kind"))||!conditional(match))throw new IllegalArgumentException();
    return path;
   }
   var meta=GatewayInventory.map(doc.get("metadata"));
   var labels=GatewayInventory.map(meta.get("labels"));
   var annotations=GatewayInventory.map(meta.get("annotations"));
   var spec=GatewayInventory.map(doc.get("spec"));
   var backend=Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name",bridgeName));
   var route=Map.of("path",mount,"pathType","Prefix","backend",backend);
   var requiredSpec=Map.of("ingressClassName",ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(route)))));
   boolean preview=name.startsWith(LegacyMcpIngress.PREVIEW_NAME_PREFIX);
   if(!"networking.k8s.io/v1".equals(doc.get("apiVersion"))||!"Ingress".equals(doc.get("kind"))
     ||!LegacyMcpIngress.safeMetadata(meta)||!name.equals(meta.get("name"))||!namespace.equals(meta.get("namespace"))||!managedBy.equals(labels.get("platform.ciic.com/managed-by"))
     ||!capability.equals(labels.get("platform.ciic.com/capability"))
     ||(preview?labels.containsKey("higress.io/biz-type")||labels.containsKey("higress.io/mcp-server-type")
               :!"mcp-server".equals(labels.get("higress.io/biz-type"))||!"DIRECT_ROUTE".equals(labels.get("higress.io/mcp-server-type")))
     ||!"true".equals(annotations.get("higress.io/mcp-server"))
     ||!"prefix".equals(annotations.get("higress.io/mcp-server-match-rule-type"))
     ||!mount.equals(annotations.get("higress.io/mcp-server-match-rule-value"))
     ||!"sse".equals(annotations.get("higress.io/mcp-server-upstream-type"))
     ||!"sse".equals(annotations.get("higress.io/mcp-server-upstream-transport-type"))
     ||!"false".equals(annotations.get("higress.io/ignore-path-case"))
     ||!spec.equals(requiredSpec)
     ||(method.equals("PUT")?!conditional(meta):meta.containsKey("uid")||meta.containsKey("resourceVersion")))throw new IllegalArgumentException();
   return method.equals("POST")?ingress().substring(0,ingress().length()-1):path;
  }catch(Exception bad){throw new ApiException(409,"NATIVE_TARGET_CONFLICT","旧版 MCP 原生路由超出已确认的写入范围");}
 }
 /** Only exercise an operation derived from the sealed protected projection. No generic path/body override. */
 HttpResponse<String> protectedLegacyRead(LegacyMcpProtectedNativeObjects objects,
      LegacyMcpProtectedNativeObjects.Resource resource)throws IOException,InterruptedException{
  objects.requireConnection(this);
  return sendControl(objects.path(resource),"GET",null);
 }
 HttpResponse<String> protectedLegacyCreate(LegacyMcpProtectedNativeObjects objects,
      LegacyMcpProtectedNativeObjects.Resource resource)throws IOException,InterruptedException{
  objects.requireConnection(this);
  return protectedLegacyWrite(objects.create(resource));
 }
 HttpResponse<String> protectedLegacyRetireExtension(LegacyMcpProtectedNativeObjects objects,
      Map<String,Object> observed,String confirmedUid)throws IOException,InterruptedException{
  objects.requireConnection(this);
  return protectedLegacyWrite(objects.retireExtension(observed,confirmedUid));
 }
 HttpResponse<String> protectedLegacyDeleteInternal(LegacyMcpProtectedNativeObjects objects,
      Map<String,Object> observed,String confirmedUid)throws IOException,InterruptedException{
  objects.requireConnection(this);
  return protectedLegacyWrite(objects.deleteInternal(observed,confirmedUid));
 }
 HttpResponse<String> protectedLegacyDeleteConfirmed(LegacyMcpProtectedNativeObjects objects,
      LegacyMcpProtectedNativeObjects.Resource resource,LegacyMcpProtectedNativeObjects.Identity identity)throws IOException,InterruptedException{
  objects.requireConnection(this);
  return protectedLegacyWrite(objects.deleteConfirmed(resource,identity));
 }
 private HttpResponse<String> protectedLegacyWrite(LegacyMcpProtectedNativeObjects.Write write)throws IOException,InterruptedException{
  return sendControl(write.path(),write.method(),write.body());
 }
 private static boolean conditional(Map<String,Object> values){
  return values.get("uid") instanceof String uid&&!uid.isBlank()
   &&values.get("resourceVersion") instanceof String version&&!version.isBlank();
 }
 HttpResponse<String> updateProviderEndpoint(NativeProviderSameOriginUpdate.Plan plan)throws IOException,InterruptedException{
  // Only the adapter's validated single-provider edit plan can enter this path. Generic PUT remains denied.
  if(mode!=Mode.KUBERNETES||!plan.changed())
   throw new ApiException(409,"NATIVE_TARGET_CONFLICT","原生操作超出已配置托管范围");
  String path=wasm()+NativeProviderLocation.NAME,body=plan.replacementBody();
  validateWrite(path,"PUT",body);
  return sendControl(path,"PUT",body);
 }
 private HttpResponse<String> sendControl(String path,String method,String body)throws IOException,InterruptedException{
  var b=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(5)).header("Content-Type","application/json");
  if(mode==Mode.KUBERNETES)b.header("Authorization","Bearer "+token());
  b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));return control.send(b.build(),HttpResponse.BodyHandlers.ofString());
 }
 HttpResponse<Void> probe(String path,String method,String body,String appKey,boolean mcp)throws IOException,InterruptedException{
  return probe(path,method,new InterfaceContracts.Wire("application/json",body.getBytes(StandardCharsets.UTF_8)),appKey,mcp);
 }
 HttpResponse<Void> probe(String path,String method,InterfaceContracts.Wire wire,String appKey,boolean mcp)throws IOException,InterruptedException{
  if(!enabled())throw new ApiException(503,"NATIVE_ADAPTER_DISABLED","集群适配未启用");
  if(path==null||!path.matches("/[A-Za-z0-9._~/-]*")||path.contains("//")||Arrays.stream(path.split("/",-1)).anyMatch(v->v.equals(".")||v.equals("..")))throw new ApiException(409,"NATIVE_TARGET_CONFLICT","调用确认路径无效");
  return probeUrl(gateway+path,method,wire,appKey,mcp);
 }
 HttpResponse<Void> publicationGet(String origin,String path,String key)throws IOException,InterruptedException{
  if(!publicationReplicas.hasEndpoint(origin)||!NativePublicationReplicaGate.safePath(path))throw NativePublicationReplicaGate.unsupported();
  return probeUrl(origin+path,"GET",new InterfaceContracts.Wire("application/json",new byte[0]),key,false);
 }
 void witnessRestMcpRoute(String path,String marker,Runnable lease){
  restMcpRoutes.verify(path,marker,lease,this::anonymousRestMcpInitialize);
 }
 /** Caller must prove the private probe is active and goes to a non-business fallback on each replica.
  * A missing formatter can pass an authorized initialization request to the Ingress backend.
  */
 void witnessRestMcpPreflightFormatter(String path,String serverName,String probeKey,Runnable lease){
  if(path==null||!path.startsWith("/_platform_preflight/"))
   throw new ApiException(409,"REST_MCP_ROUTE_WITNESS_INVALID","不能在正式业务入口使用 MCP 发布预检凭据");
  restMcpRoutes.requirePublicationWitness();
  if(!explicitGatewayTrust)throw new ApiException(409,"REST_MCP_REPLICA_TRUST_UNCONFIGURED","未配置检查 MCP 网关副本所需的证书，未使用临时凭据");
  if(probeKey==null||probeKey.isBlank())throw new ApiException(503,"PROBE_UNAVAILABLE","MCP 发布检查所需的临时凭据不可用");
  restMcpRoutes.verifyFormatter(path,serverName,lease,(origin,route,body)->probeContentAt(origin+route,"POST",body,probeKey));
 }
 void witnessRestMcpRetired(String path,Runnable lease){
  restMcpRoutes.verifyRetired(path,lease,this::anonymousRestMcpInitialize);
 }
 private HttpResponse<Void> anonymousRestMcpInitialize(String origin,String path)throws IOException,InterruptedException{
  var initialize=McpRestNative.probeDefinition();
  return probeUrl(origin+path,initialize.method(),initialize.body(),null,true);
 }
 record ProbeContent(int status,String body) {}
 ProbeContent probeContent(String path,String method,String body,String appKey)throws IOException,InterruptedException{
  if(!enabled())throw new ApiException(503,"NATIVE_ADAPTER_DISABLED","集群适配未启用");
  if(path==null||!path.matches("/[A-Za-z0-9._~/-]*")||path.contains("//")||Arrays.stream(path.split("/",-1)).anyMatch(v->v.equals(".")||v.equals("..")))throw new ApiException(409,"NATIVE_TARGET_CONFLICT","调用确认路径无效");
  return probeContentAt(gateway+path,method,body,appKey);
 }
 private ProbeContent probeContentAt(String url,String method,String body,String appKey)throws IOException,InterruptedException{
  var b=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).header("Content-Type","application/json").header("Accept","application/json, text/event-stream");if(appKey!=null)b.header("Authorization","Bearer "+appKey);b.method(method,HttpRequest.BodyPublishers.ofString(body));
  var bytes=new ByteArrayOutputStream();var response=business.send(b.build(),HttpResponse.BodyHandlers.ofByteArrayConsumer(chunk->chunk.ifPresent(data->{if(bytes.size()+data.length>16384)throw new UncheckedIOException(new IOException("Readiness response exceeds bound"));bytes.writeBytes(data);})));return new ProbeContent(response.statusCode(),bytes.toString(StandardCharsets.UTF_8));
 }
 HttpResponse<Void> probeUrl(String url,String method,String body,String appKey,boolean mcp)throws IOException,InterruptedException{
  return probeUrl(url,method,new InterfaceContracts.Wire("application/json",body.getBytes(StandardCharsets.UTF_8)),appKey,mcp);
 }
 HttpResponse<Void> probeUrl(String url,String method,InterfaceContracts.Wire wire,String appKey,boolean mcp)throws IOException,InterruptedException{
  return probeUrl(url,method,wire,appKey,mcp,Map.of());
 }
 HttpResponse<Void> probeUrl(String url,String method,InterfaceContracts.Wire wire,String appKey,boolean mcp,
     Map<String,String> signedContext)throws IOException,InterruptedException{
  var uri=URI.create(url);
  if(mode==Mode.KUBERNETES){origin(uri.getScheme()+"://"+uri.getRawAuthority());if(uri.getUserInfo()!=null||uri.getRawQuery()!=null||uri.getFragment()!=null)throw invalid();}
  var b=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8)).header("Content-Type",wire.contentType());
  if(mcp)b.header("Accept","application/json, text/event-stream");if(appKey!=null)b.header("Authorization","Bearer "+appKey);
  signedContext.forEach(b::header);
  b.method(method,HttpRequest.BodyPublishers.ofByteArray(wire.body()));return business.send(b.build(),HttpResponse.BodyHandlers.discarding());
 }

 URI socketOrigin(String loopback){
  if(!loopback.isBlank()){
   if(!loopback.matches("ws://127\\.0\\.0\\.1:[1-9][0-9]{0,4}")||URI.create(loopback).getPort()>65535)throw invalid();
   return URI.create(loopback);
  }
  URI origin=URI.create(gateway);
  return URI.create(("https".equals(origin.getScheme())?"wss://":"ws://")+origin.getRawAuthority());
 }
 record SocketProbe(int status,HttpHeaders headers) {}
 SocketProbe probeSocket(String socketOrigin,String path,String model,String appKey)throws IOException{
  if(!path.matches("/[A-Za-z0-9._~/-]+")||model==null||!model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}")
     ||appKey!=null&&(appKey.indexOf('\r')>=0||appKey.indexOf('\n')>=0))throw invalid();
  var uri=socketOrigin(socketOrigin);
  boolean secure="wss".equals(uri.getScheme());
  try(Socket socket=secure?business.sslContext().getSocketFactory().createSocket():new Socket()){
   if(socket instanceof SSLSocket tls){
    var parameters=tls.getSSLParameters();
    parameters.setEndpointIdentificationAlgorithm("HTTPS");
    tls.setSSLParameters(parameters);
   }
   socket.connect(new InetSocketAddress(uri.getHost(),uri.getPort()<0?(secure?443:80):uri.getPort()),8000);
   socket.setSoTimeout(8000);
   byte[] random=new byte[16];
   new SecureRandom().nextBytes(random);
   String key=Base64.getEncoder().encodeToString(random);
   var output=socket.getOutputStream();
   String headers="GET "+path+"?model="+URLEncoder.encode(model,StandardCharsets.UTF_8)+" HTTP/1.1\r\nHost: "+uri.getRawAuthority()
       +"\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "+key+"\r\n"
       +(appKey==null?"":"Authorization: Bearer "+appKey+"\r\n")+"\r\n";
   output.write(headers.getBytes(StandardCharsets.US_ASCII));
   output.flush();
   var reader=new BufferedInputStream(socket.getInputStream());
   var all=new ByteArrayOutputStream();
   int ending=0;
   while(ending!=0x0d0a0d0a&&all.size()<16384){
    int next=reader.read();
    if(next<0)throw new EOFException("Incomplete gateway handshake");
    ending=(ending<<8)|next;
    all.write(next);
   }
   if(ending!=0x0d0a0d0a)throw new IOException("Gateway handshake headers too large");
   String[] lines=all.toString(StandardCharsets.ISO_8859_1).split("\r\n");
   if(!lines[0].matches("HTTP/1\\.[01] [1-5][0-9]{2}(?: .*)?"))throw new IOException("Invalid gateway handshake");
   int status=Integer.parseInt(lines[0].substring(9,12));
   var received=new TreeMap<String,List<String>>(String.CASE_INSENSITIVE_ORDER);
   for(int i=1;i<lines.length;i++){
    int split=lines[i].indexOf(':');
    if(split<1)throw new IOException("Invalid gateway response header");
    received.computeIfAbsent(lines[i].substring(0,split),ignored->new ArrayList<>()).add(lines[i].substring(split+1).strip());
   }
   var response=HttpHeaders.of(received,(name,value)->true);
   if(status==101){
    String accepted;
    try{accepted=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
        .digest((key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));}
    catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    if(!accepted.equals(response.firstValue("Sec-WebSocket-Accept").orElse(null)))throw new IOException("Invalid gateway WebSocket acceptance");
    byte[] close=new byte[]{(byte)0x88,(byte)0x82,random[0],random[1],random[2],random[3],(byte)(random[0]^3),(byte)(random[1]^232)};
    output.write(close);
    output.flush();
   }
   return new SocketProbe(status,response);
  }
 }
 String targetDigest(){try{
  String target=String.join("\n",mode.name(),clusterId,base,gateway,namespace,ingressClass,managedBy,authPlugin,capturePlugin,bridgeName);
  return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(target.getBytes(StandardCharsets.UTF_8)));
 }catch(Exception e){throw invalid();}}
}
