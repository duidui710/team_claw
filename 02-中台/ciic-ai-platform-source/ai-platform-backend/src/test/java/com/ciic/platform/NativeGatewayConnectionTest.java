package com.ciic.platform;

import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.net.ssl.*;
import java.io.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;

class NativeGatewayConnectionTest {
 @Test void allowsOnlyOwnedOperationPlugins() {
  var c=connect();String digest="a".repeat(32),collection=c.wasm().substring(0,c.wasm().length()-1);
  for(String name:List.of(OperationSelectorNative.DISPATCH,"platform-operation-check-"+digest,"platform-operation-record-"+digest,"platform-model-dispatch-"+digest)) {
   for(String method:List.of("GET","PUT","DELETE"))c.scope(c.wasm()+name,method);
   var labels=Map.of("platform.ciic.com/managed-by","ai-platform","platform.ciic.com/capability","cap-fixture");
   String body=CapabilityModels.encode(Map.of("kind","WasmPlugin","metadata",Map.of("name",name,"namespace","platform-fixture","labels",labels)));
   c.validateWrite(collection,"POST",body);
   assertThrows(ApiException.class,()->c.validateWrite(collection,"POST",body.replace("ai-platform","foreign")));
  }
  for(String name:List.of("platform-operation-dispatch-other","platform-operation-check-x","platform-operation-unknown-"+digest,"platform-model-dispatch-"+digest+"a","platform-model-dispatch.internal"))
   assertThrows(ApiException.class,()->c.scope(c.wasm()+name,"GET"));
 }
 @Test void revisionAiPluginsAllowOnlyGeneratedNamesAndOwnedCollectionCreates() throws Exception {
  var c=connect();String name="platform-ai-proxy-"+"a".repeat(32),collection=c.wasm().substring(0,c.wasm().length()-1);
  for(String method:List.of("GET","PUT","DELETE"))c.scope(c.wasm()+name,method);
  c.scope(collection,"POST");
  String body=CapabilityModels.encode(Map.of("kind","WasmPlugin","metadata",Map.of("name",name,"namespace","platform-fixture","labels",Map.of("platform.ciic.com/managed-by","ai-platform","platform.ciic.com/capability","cap-fixture"))));
  c.validateWrite(collection,"POST",body);c.validateWrite(c.wasm()+name,"PUT",body);
  for(String bad:List.of("other","platform-ai-proxy-x","platform-ai-proxy-"+"a".repeat(33),name+"/status",name+"?x=1"))assertThrows(ApiException.class,()->c.scope(c.wasm()+bad,"GET"));
  for(String bad:List.of(body.replace(name,"foreign"),body.replace("ai-platform","foreign"),body.replace("cap-fixture",""),body.replace("platform-fixture","other")))assertThrows(ApiException.class,()->c.validateWrite(collection,"POST",bad));
  assertThrows(ApiException.class,()->c.scope(collection,"GET"));assertTrue(auth.isEmpty());
 }
 @Test void exactTargetExtensionUsesOnlyOwnedNamesInTheNativeTransport(){
  var c=connect();
  String name="platform-request-target-block-"+"a".repeat(32),path=c.wasm()+name;
  String collection=c.wasm().substring(0,c.wasm().length()-1);
  for(String method:List.of("GET","PUT","DELETE"))c.scope(path,method);
  var labels=Map.of("platform.ciic.com/managed-by",c.managedBy,"platform.ciic.com/capability","cap-fixture");
  String body=CapabilityModels.encode(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin",
      "metadata",Map.of("namespace",c.namespace,"name",name,"labels",labels)));
  c.scope(collection,"POST");
  c.validateWrite(collection,"POST",body);
  c.validateWrite(path,"PUT",body);
  for(String invalid:List.of(name+"a",name+"/status",name+"?watch=true","platform-request-target-block-user-chosen")){
   assertThrows(ApiException.class,()->c.scope(c.wasm()+invalid,"GET"));
   assertThrows(ApiException.class,()->c.validateWrite(collection,"POST",body.replace(name,invalid)));
  }
  for(String invalid:List.of(body.replace("cap-fixture",""),body.replace(c.managedBy,"unmanaged"),body.replace(c.namespace,"default")))
   assertThrows(ApiException.class,()->c.validateWrite(collection,"POST",invalid));
  assertThrows(ApiException.class,()->c.scope(path,"PATCH"));
  assertTrue(auth.isEmpty());
 }
 @Test void legacyMcpTransportOnlyPermitsThePinnedIngressShapeAndConditionalWrites(){
  var c=connect();String cap="cap-fixture",collection=c.ingress().substring(0,c.ingress().length()-1);
  var mount=LegacyMcpRoute.forPublication("legacy-fixture","/legacy/sse","/sse");
  var projected=new LegacyMcpIngress(c).routes(new LegacyMcpPublication.Plan(mount,new LegacyMcpPublication.NativeSuffix("cfg-uid","/sse")),
      new LegacyMcpIngress.Target("fixture.dns:8080","fixture.invalid",false),cap,"rev-one","platform-probe-legacy");
  for(var route:List.of(projected.formal(),projected.preview())){
   String path=c.ingress()+route.name();String body=CapabilityModels.encode(route.resource());
   assertEquals(path,c.legacyIngressPath(path,"GET",null,cap));
   assertEquals(collection,c.legacyIngressPath(path,"POST",body,cap));
   assertThrows(ApiException.class,()->c.legacyIngressPath(path,"PUT",body,cap));
   var replacement=new LinkedHashMap<>(route.resource());
   var metadata=new LinkedHashMap<>(GatewayInventory.map(replacement.get("metadata")));
   metadata.put("uid","known-uid");metadata.put("resourceVersion","123");replacement.put("metadata",metadata);
   assertEquals(path,c.legacyIngressPath(path,"PUT",CapabilityModels.encode(replacement),cap));
   metadata.put("finalizers",List.of("fixture.example/keep"));
   assertThrows(ApiException.class,()->c.legacyIngressPath(path,"PUT",CapabilityModels.encode(replacement),cap));
   var deletion=Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid","known-uid","resourceVersion","123"));
   assertEquals(path,c.legacyIngressPath(path,"DELETE",CapabilityModels.encode(deletion),cap));
   assertThrows(ApiException.class,()->c.legacyIngressPath(path,"DELETE",CapabilityModels.encode(Map.of()),cap));
   assertThrows(ApiException.class,()->c.legacyIngressPath(path,"POST",body.replace(route.mount().publicPrefix(),"/mcp-servers/neighbor"),cap));
   assertThrows(ApiException.class,()->c.legacyIngressPath(path+"/status","GET",null,cap));
   assertThrows(ApiException.class,()->c.legacyIngressPath(path,"POST",body,"other-capability"));
  }
  var formal=projected.formal();
  assertThrows(ApiException.class,()->c.scope(c.ingress()+formal.name(),"GET"));
  assertThrows(ApiException.class,()->c.validateWrite(collection,"POST",CapabilityModels.encode(formal.resource())));
  assertTrue(auth.isEmpty());
 }
 @Test void locationReadDoesNotEnableProviderOrRegistryWrites(){
  var c=connect();String path=c.wasm()+NativeProviderLocation.NAME;
  c.scope(path,"GET");
  for(String method:List.of("POST","PUT","PATCH","DELETE"))assertThrows(ApiException.class,()->c.scope(path,method));
  assertThrows(ApiException.class,()->c.scope(path+"/status","GET"));
  assertThrows(ApiException.class,()->c.scope(path.replace(c.namespace,"other-namespace"),"GET"));
  assertTrue(auth.isEmpty());
 }
 @Test void builtInPolicyFirstInstallHasAClosedNativeTransportContract(){
  var c=connect();String collection=c.wasm().substring(0,c.wasm().length()-1);
  for(String plugin:List.of("cors","ip-restriction","request-block")){
   var template=NativeRoutePolicyCatalog.definition(plugin,c.namespace);
   String name=(String)NativeRoutePolicyStore.meta(template).get("name"),path=c.wasm()+name;
   c.scope(path,"GET");c.scope(collection,"POST");
   for(String method:List.of("PUT","DELETE"))assertThrows(ApiException.class,()->c.scope(path,method));
   var snap=new NativeRoutePolicyStore.Snapshot(path,template,"fixture-route",Map.of());
   var valid=CapabilityModels.encode(snap.replacement(Map.of("test",true),true));
   c.validateWrite(collection,"POST",valid);
   for(String bad:List.of(CapabilityModels.encode(template),valid.replace("oci://higress-registry","oci://foreign"),
       valid.replace("fixture-route\"","fixture-route\",\"other-route\""),valid.replace("\"ingress\"","\"domain\""),
       valid.replace("\"defaultConfigDisable\":true","\"defaultConfigDisable\":false"),valid.replace(c.namespace,"foreign"))) {
    assertEquals("NATIVE_TARGET_CONFLICT",assertThrows(ApiException.class,()->c.validateWrite(collection,"POST",bad)).code);
   }
   assertThrows(ApiException.class,()->c.scope(path+"/status","GET"));
   assertThrows(ApiException.class,()->c.scope(path+"-other","GET"));
  }
  assertTrue(auth.isEmpty());
 }
 @Test void sharedNativeAuthRetainsOriginalFailurePolicyWithoutClaimingOtherResources(){
  var c=connect();var n=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),c);n.sharedNativeAuth=true;
  var original=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal","namespace","platform-fixture"));
  assertTrue(n.sharedAuthResource(c.wasm()+"key-auth.internal",original));
  assertFalse(n.sharedAuthResource(c.wasm()+"other",original));
  assertFalse(n.sharedAuthResource(c.wasm()+"key-auth.internal",Map.of("metadata",Map.of("name","other","namespace","platform-fixture"))));
  n.requireSafeAuthSpec(Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_OPEN","defaultConfigDisable",false));
  n.requireSafeAuthSpec(Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_CLOSE","defaultConfigDisable",false));
  assertThrows(ApiException.class,()->n.requireSafeAuthSpec(Map.of("phase","AUTHN","priority",310,"failStrategy","FAIL_OPEN","defaultConfigDisable",true)));
  assertThrows(ApiException.class,()->n.requireSafeAuthSpec(Map.of("phase","AUTHN","priority",200,"failStrategy","FAIL_OPEN")));
  assertThrows(ApiException.class,()->n.requireSafeAuthSpec(Map.of()));
  n.sharedNativeAuth=false;
  assertThrows(ApiException.class,()->n.requireSafeAuthSpec(Map.of("failStrategy","FAIL_OPEN")));
 }
 @TempDir static Path dir;
 static SSLContext serverTls;static Path ca;
 HttpsServer server;String origin;Path token;List<String> auth=new ArrayList<>();int status=200;boolean credentialProbe=false;Set<String> allowedKeys=new HashSet<>();
 static void keytool(String...args)throws Exception {var command=new ArrayList<String>();command.add(System.getProperty("java.home")+"/bin/keytool");command.addAll(List.of(args));var p=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(dir.resolve("keytool.log").toFile()).start();assertTrue(p.waitFor(15,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,p.exitValue());}
 @BeforeAll static void certificate()throws Exception {
  Path store=dir.resolve("server.p12");ca=dir.resolve("ca.pem");
  keytool("-genkeypair","-alias","server","-keyalg","RSA","-keysize","2048","-validity","2","-dname","CN=localhost","-ext","SAN=dns:localhost","-storetype","PKCS12","-keystore",store.toString(),"-storepass","fixture-pass","-noprompt");
  keytool("-exportcert","-rfc","-alias","server","-keystore",store.toString(),"-storepass","fixture-pass","-file",ca.toString());
  var ks=KeyStore.getInstance("PKCS12");try(var in=Files.newInputStream(store)){ks.load(in,"fixture-pass".toCharArray());}var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(ks,"fixture-pass".toCharArray());serverTls=SSLContext.getInstance("TLS");serverTls.init(km.getKeyManagers(),null,null);
 }
 @BeforeEach void start()throws Exception {token=dir.resolve(UUID.randomUUID()+".token");Files.writeString(token,"fixture-token-one\n");server=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setHttpsConfigurator(new HttpsConfigurator(serverTls));server.createContext("/",e->{auth.add(e.getRequestHeaders().getFirst("Authorization"));e.getRequestBody().readAllBytes();if(status==302)e.getResponseHeaders().add("Location",origin+"/redirect-target");byte[] bytes="{\"metadata\":{\"uid\":\"sample\"},\"spec\":{}}".getBytes();int code=credentialProbe?(allowedKeys.contains(e.getRequestHeaders().getFirst("Authorization"))?200:401):status;e.sendResponseHeaders(code,bytes.length);e.getResponseBody().write(bytes);e.close();});server.start();origin="https://localhost:"+server.getAddress().getPort();}
 @AfterEach void stop(){server.stop(0);}
 @Test void replicaCheckUsesPinnedGatewayTrustAndDoesNotSendMachineIdentityOrFollowRedirects()throws Exception{
  var base=settings();
  var config=new NativeGatewayConnection.Settings(base.mode(),base.clusterId(),"https://cluster.invalid","https://gateway.invalid",
      base.namespace(),base.ingressClass(),base.managedBy(),base.authPlugin(),base.capturePlugin(),base.bridgeName(),base.tokenFile(),base.caFile(),base.gatewayCaFile());
  String alias=origin.replace("localhost","127.0.0.1"), allow="/entry|fixture.svc|80|/health";
  var c=new NativeGatewayConnection(config,"",origin+","+alias,allow);
  status=302;
  assertEquals(302,c.publicationGet(origin,"/entry","fixture-temporary").statusCode());
  assertEquals(List.of("Bearer fixture-temporary"),auth);
  assertThrows(IOException.class,()->c.publicationGet(alias,"/entry","fixture-temporary"));
  assertThrows(ApiException.class,()->c.publicationGet("https://arbitrary.invalid:443","/entry","fixture-temporary"));
  assertThrows(ApiException.class,()->c.publicationGet(origin,"/../escape","fixture-temporary"));
  assertEquals(1,auth.size());
 }

 @Test void restFormatterReadinessUsesTemporaryIdentityAndCorrelatesAcrossTwoTlsEndpoints()throws Exception{
  String formatter="platform-rest-"+"1".repeat(24),path="/_platform_preflight/job-fixture/entry";
  var observations=new java.util.concurrent.ConcurrentLinkedQueue<List<String>>();
  var redirect=new java.util.concurrent.atomic.AtomicBoolean();
  HttpHandler check=e->{
   try(e){
    String requestId=tools.jackson.databind.json.JsonMapper.shared().readTree(e.getRequestBody().readAllBytes()).path("id").asText();
    observations.add(List.of(Integer.toString(e.getLocalAddress().getPort()),e.getRequestMethod(),
      Objects.toString(e.getRequestHeaders().getFirst("Authorization"),""),requestId));
    if(redirect.get()){
     e.getResponseHeaders().add("Location",origin+"/mcp/redirected");e.sendResponseHeaders(302,-1);return;
    }
    byte[] bytes=CapabilityModels.encode(Map.of("jsonrpc","2.0","id",requestId,
      "result",Map.of("serverInfo",Map.of("name",formatter)))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);
   }
  };
  var second=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
  try{
   server.createContext(path,check);
   second.setHttpsConfigurator(new HttpsConfigurator(serverTls));second.createContext(path,check);second.start();
   var base=settings();String endpoints=origin+",https://localhost:"+second.getAddress().getPort();
   for(String trust:List.of("",base.gatewayCaFile())){
    var config=new NativeGatewayConnection.Settings(base.mode(),base.clusterId(),"https://cluster.invalid","https://gateway.invalid",
      base.namespace(),base.ingressClass(),base.managedBy(),base.authPlugin(),base.capturePlugin(),base.bridgeName(),base.tokenFile(),base.caFile(),trust);
    var c=new NativeGatewayConnection(config,"","","","","",endpoints);
    if(trust.isEmpty()){
     assertEquals("REST_MCP_REPLICA_TRUST_UNCONFIGURED",assertThrows(ApiException.class,
       ()->c.witnessRestMcpPreflightFormatter(path,formatter,"fixture-temporary",()->{})).code);
     assertTrue(observations.isEmpty());continue;
    }
    assertEquals("REST_MCP_ROUTE_WITNESS_INVALID",assertThrows(ApiException.class,
      ()->c.witnessRestMcpPreflightFormatter("/mcp/entry",formatter,"fixture-temporary",()->{})).code);
    assertTrue(observations.isEmpty());assertTrue(auth.isEmpty());
    c.witnessRestMcpPreflightFormatter(path,formatter,"fixture-temporary",()->{});
    var requests=List.copyOf(observations);
    assertEquals(List.of(server.getAddress().getPort(),second.getAddress().getPort()),requests.stream().map(r->Integer.parseInt(r.getFirst())).toList());
    assertTrue(requests.stream().allMatch(r->r.get(1).equals("POST")&&r.get(2).equals("Bearer fixture-temporary")));
    assertNotEquals(requests.get(0).get(3),requests.get(1).get(3));
    redirect.set(true);observations.clear();
    assertEquals("REST_MCP_FORMATTER_STAGE_PENDING",assertThrows(ApiException.class,
      ()->c.witnessRestMcpPreflightFormatter(path,formatter,"fixture-temporary",()->{})).code);
    assertEquals(1,observations.size());assertTrue(auth.isEmpty());
   }
  }finally{second.stop(0);}
 }

 NativeGatewayConnection.Settings settings(){return new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,"fixture",origin,origin,"platform-fixture","platform","ai-platform","key-auth.internal","platform-call-recorder","default",token.toString(),ca.toString(),ca.toString());}
 NativeGatewayConnection connect(){return new NativeGatewayConnection(settings());}
 String path(NativeGatewayConnection c){return c.ingress()+"platform-route-test";}
 @Test void validatesTrustAndRereadsAtomicallyReplacedToken()throws Exception{var c=connect();assertEquals(200,c.request(path(c),"GET",null).statusCode());Path next=dir.resolve("rotated");Files.writeString(next,"fixture-token-two");Files.move(next,token,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);assertEquals(200,c.request(path(c),"GET",null).statusCode());assertEquals(List.of("Bearer fixture-token-one","Bearer fixture-token-two"),auth);}
 @Test void businessProbeNeverUsesClusterIdentity()throws Exception{var c=connect();assertEquals(200,c.probe("/entry","POST","{}","application-key",false).statusCode());assertEquals(200,c.probe("/entry","POST","{}",null,false).statusCode());assertEquals("Bearer application-key",auth.get(0));assertNull(auth.get(1));}
 @Test void rejectsWrongHostnameBeforeHttp()throws Exception{var s=settings();var c=new NativeGatewayConnection(new NativeGatewayConnection.Settings(s.mode(),s.clusterId(),origin.replace("localhost","127.0.0.1"),s.gatewayUrl(),s.namespace(),s.ingressClass(),s.managedBy(),s.authPlugin(),s.capturePlugin(),s.bridgeName(),s.tokenFile(),s.caFile(),s.gatewayCaFile()));assertThrows(IOException.class,()->c.request(path(c),"GET",null));assertTrue(auth.isEmpty());}
 @Test void gatewayDoesNotImplicitlyTrustClusterCa()throws Exception{var s=settings();var c=new NativeGatewayConnection(new NativeGatewayConnection.Settings(s.mode(),s.clusterId(),s.apiUrl(),s.gatewayUrl(),s.namespace(),s.ingressClass(),s.managedBy(),s.authPlugin(),s.capturePlugin(),s.bridgeName(),s.tokenFile(),s.caFile(),""));assertThrows(IOException.class,()->c.probe("/entry","POST","{}",null,false));assertTrue(auth.isEmpty());}
 @Test void followsNoRedirectAndDoesNotReplayIdentity()throws Exception{status=302;var c=connect();assertEquals(302,c.request(path(c),"GET",null).statusCode());assertEquals(1,auth.size());assertEquals(302,c.probe("/entry","POST","{}",null,false).statusCode());assertEquals(2,auth.size());assertNull(auth.get(1));}
 @Test void missingEmptyMalformedAndOversizedTokenFailClosed()throws Exception{var c=connect();for(String raw:List.of("","x\ny","x".repeat(16385))){Files.writeString(token,raw);assertEquals("NATIVE_IDENTITY_UNAVAILABLE",assertThrows(ApiException.class,()->c.request(path(c),"GET",null)).code);}Files.delete(token);assertEquals("NATIVE_IDENTITY_UNAVAILABLE",assertThrows(ApiException.class,()->c.request(path(c),"GET",null)).code);assertTrue(auth.isEmpty());}
 @Test void rejectsOtherNamespacesSecretsAndUnmanagedPathsWithoutIo(){var c=connect();for(String p:List.of("/api/v1/namespaces/platform-fixture/secrets",c.ingress().replace("platform-fixture","other")+"platform-route-test",c.ingress()+"foreign",c.ingress()+"platform-route-test?x=1",c.wasm()+"other",c.bridge()+"/status")){assertEquals("NATIVE_TARGET_CONFLICT",assertThrows(ApiException.class,()->c.request(p,"GET",null)).code);}assertTrue(auth.isEmpty());}
 @Test void separatesIdentityPermissionAndOtherFailures(){var c=connect();var adapter=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),c);for(int code:List.of(401,403,409,302,500)){status=code;String expected=code==401?"NATIVE_IDENTITY_REJECTED":code==403?"NATIVE_PERMISSION_DENIED":code==409?"NATIVE_VERSION_CONFLICT":"NATIVE_UNAVAILABLE";var error=assertThrows(ApiException.class,()->adapter.request(path(c),"GET",null));assertEquals(expected,error.code);assertFalse(error.getMessage().contains("fixture-token"));}}
 @Test void rejectsInsecureOriginsAndAmbiguousScope(){var s=settings();for(String api:List.of("http://localhost","https://user:secret@localhost","https://localhost/","https://localhost?x=1","https://localhost/#fragment")){assertThrows(IllegalArgumentException.class,()->new NativeGatewayConnection(new NativeGatewayConnection.Settings(s.mode(),s.clusterId(),api,s.gatewayUrl(),s.namespace(),s.ingressClass(),s.managedBy(),s.authPlugin(),s.capturePlugin(),s.bridgeName(),s.tokenFile(),s.caFile(),s.gatewayCaFile())));}assertThrows(IllegalArgumentException.class,()->new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18875","http://127.0.0.1:18322")));}
 @Test void targetIdentityExcludesRotatingCredentialsButIncludesCluster()throws Exception{var s=settings();var first=connect().targetDigest();Files.writeString(token,"new-token");assertEquals(first,connect().targetDigest());var c=new NativeGatewayConnection(new NativeGatewayConnection.Settings(s.mode(),"different-cluster",s.apiUrl(),s.gatewayUrl(),s.namespace(),s.ingressClass(),s.managedBy(),s.authPlugin(),s.capturePlugin(),s.bridgeName(),s.tokenFile(),s.caFile(),s.gatewayCaFile()));assertNotEquals(first,c.targetDigest());}
 @Test void springBindsDefaultDisabledAndProductionConfiguration(){new ApplicationContextRunner().withUserConfiguration(NativeGatewayConnection.class).run(c->{assertNull(c.getStartupFailure());assertFalse(c.getBean(NativeGatewayConnection.class).enabled());});new ApplicationContextRunner().withUserConfiguration(NativeGatewayConnection.class).withPropertyValues("platform.capability-native.mode=KUBERNETES","platform.capability-native.cluster-id=fixture","platform.capability-native.api-url="+origin,"platform.capability-native.gateway-url="+origin,"platform.capability-native.namespace=platform-fixture","platform.capability-native.ingress-class=platform","platform.capability-native.managed-by=ai-platform","platform.capability-native.token-file="+token,"platform.capability-native.ca-file="+ca).run(c->{assertNull(c.getStartupFailure());assertTrue(c.getBean(NativeGatewayConnection.class).enabled());});}
 @Test void writeBodyCannotEscapeNamespaceOrCreateUnmanagedName(){var c=connect();for(String body:List.of("{}","{\"kind\":\"Ingress\",\"metadata\":{\"namespace\":\"other\",\"name\":\"platform-route-test\"}}","{\"kind\":\"Ingress\",\"metadata\":{\"namespace\":\"platform-fixture\",\"name\":\"foreign\"}}")){assertEquals("NATIVE_TARGET_CONFLICT",assertThrows(ApiException.class,()->c.request(c.ingress().substring(0,c.ingress().length()-1),"POST",body)).code);}assertTrue(auth.isEmpty());}

 class Credentials {
  final NativeGatewayConnection connection=connect();final CapabilityNativeAdapter api=org.mockito.Mockito.mock(CapabilityNativeAdapter.class);
  Map<String,Object> plugin;Map<String,Object> routeResource;int writes;boolean conflict=false,lose=false;
  @SuppressWarnings("unchecked") Map<String,Object> deep(Object value){return tools.jackson.databind.json.JsonMapper.builder().build().readValue(CapabilityModels.encode(value),Map.class);}
  Credentials(){
   credentialProbe=true;
   plugin=deep(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of("name","key-auth.internal","namespace","platform-fixture","resourceVersion","1","labels",Map.of("platform.ciic.com/managed-by","ai-platform")),"spec",Map.of("failStrategy","FAIL_CLOSE","defaultConfig",Map.of("consumers",List.of(Map.of("name","other","credentials",List.of("Bearer untouched")))),"matchRules",List.of(Map.of("ingress",List.of("platform-probe-credential"),"config",Map.of("allow",List.of("platform-fixture")))))));
   routeResource=deep(Map.of("metadata",Map.of("labels",Map.of("platform.ciic.com/managed-by","ai-platform")),"spec",Map.of("ingressClassName","platform","rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path","/entry","pathType","Exact"))))))));
   org.mockito.Mockito.when(api.copy(org.mockito.ArgumentMatchers.any())).thenAnswer(i->deep(i.getArgument(0)));
   org.mockito.Mockito.when(api.request(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any())).thenAnswer(i->{String path=i.getArgument(0),method=i.getArgument(1);if(path.startsWith(connection.ingress()))return deep(routeResource);if(method.equals("GET"))return deep(plugin);if(conflict)throw new ApiException(409,"NATIVE_VERSION_CONFLICT","fixture conflict");plugin=deep(i.getArgument(2));writes++;allowedKeys.clear();for(var c:gateway().consumers(plugin))if("platform-fixture".equals(c.get("name")))for(var k:(List<?>)c.get("credentials"))allowedKeys.add(k.toString());if(lose){lose=false;throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture lost acknowledgement");}return deep(plugin);});
  }
  KubernetesCredentialGateway gateway(){return new KubernetesCredentialGateway(connection,api,true,"app-fixture",origin+"/entry","platform-probe-credential");}
 }
 @Test void kubernetesKeyOverlapRetirementAndIdempotentReadbackUseOnlyApplicationIdentity(){var f=new Credentials();var g=f.gateway();var other=f.deep(f.plugin);assertTrue(g.reconcileAndVerify("app-fixture","new","old",true));assertTrue(g.reconcileAndVerify("app-fixture","new","old",true));assertEquals(1,f.writes);assertTrue(g.reconcileAndVerify("app-fixture","new","old",false));assertEquals(2,f.writes);assertEquals(List.of("Bearer new"),g.find(f.plugin,"platform-fixture").get("credentials"));assertEquals(g.find(other,"other"),g.find(f.plugin,"other"));assertEquals(g.map(other.get("spec")).get("matchRules"),g.map(f.plugin.get("spec")).get("matchRules"));assertTrue(auth.stream().noneMatch("Bearer fixture-token-one"::equals));}
 @Test void keyConsumerLostWriteAcknowledgementRecoversWithoutSecondMutation(){var f=new Credentials();f.lose=true;assertEquals("NATIVE_UNAVAILABLE",assertThrows(ApiException.class,()->f.gateway().reconcileAndVerify("app-fixture","new","old",true)).code);assertEquals(1,f.writes);assertTrue(f.gateway().reconcileAndVerify("app-fixture","new","old",true));assertEquals(1,f.writes);}
 @Test void duplicateForeignKeyPreventsMutation(){var f=new Credentials();f.gateway().find(f.plugin,"other").put("credentials",List.of("Bearer new"));assertEquals("APPLICATION_KEY_NATIVE_CONFLICT",assertThrows(ApiException.class,()->f.gateway().reconcileAndVerify("app-fixture","new",null,false)).code);assertEquals(0,f.writes);assertTrue(auth.isEmpty());}
 @Test void keyCasConflictDoesNotOverwriteForeignChanges(){var f=new Credentials();f.conflict=true;assertEquals("NATIVE_VERSION_CONFLICT",assertThrows(ApiException.class,()->f.gateway().reconcileAndVerify("app-fixture","new",null,false)).code);assertEquals(0,f.writes);assertTrue(auth.isEmpty());}
 @Test void keyWhitelistProbeAuthorizationAndOwnershipFailClosed(){var f=new Credentials();var g=f.gateway();assertEquals("GATEWAY_VERIFICATION_UNAVAILABLE",assertThrows(ApiException.class,()->g.reconcileAndVerify("other","new",null,false)).code);g.map(f.routeResource.get("metadata")).put("labels",Map.of());assertEquals("NATIVE_OWNERSHIP_CONFLICT",assertThrows(ApiException.class,()->g.reconcileAndVerify("app-fixture","new",null,false)).code);assertEquals(0,f.writes);}
 @Test void keyProbeRuleCannotExpandAuthorization(){var f=new Credentials();f.gateway().map(f.plugin.get("spec")).put("matchRules",List.of());assertEquals("NATIVE_PROBE_SCOPE_CONFLICT",assertThrows(ApiException.class,()->f.gateway().reconcileAndVerify("app-fixture","new",null,false)).code);assertEquals(0,f.writes);assertTrue(auth.isEmpty());}

 @Test void keyVerificationBudgetEndsBeforeExistingWorkerLeaseExpires(){var f=new Credentials();assertEquals("GATEWAY_VERIFICATION_UNAVAILABLE",assertThrows(ApiException.class,()->f.gateway().probe(origin+"/entry","new",0)).code);assertTrue(auth.isEmpty());assertEquals(0,f.writes);}

}
