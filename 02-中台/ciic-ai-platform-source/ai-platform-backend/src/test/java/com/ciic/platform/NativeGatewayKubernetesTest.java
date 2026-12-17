package com.ciic.platform;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.encode;

/** Real Kubernetes API, ephemeral restricted service account; no gateway workloads. */
@EnabledIfEnvironmentVariable(named="RUN_NATIVE_KUBERNETES_TEST",matches="true")
class NativeGatewayKubernetesTest {
 @Test void actualTlsTokenRotationNativeCasAndRolePermissions()throws Exception {
  String namespace=System.getenv("NATIVE_TEST_NAMESPACE");assertTrue(namespace.matches("ai-platform-native-review-[a-f0-9]+"));
  String token=System.getenv("NATIVE_TEST_TOKEN_FILE");var settings=new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,"docker-desktop-review",System.getenv("NATIVE_TEST_API_URL"),"https://localhost:18899",namespace,"native-review","ai-platform","key-auth.internal","platform-call-recorder","default",token,System.getenv("NATIVE_TEST_CA_FILE"),"");
  var connection=new NativeGatewayConnection(settings);var adapter=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),connection);
  String name="platform-route-rbac",path=connection.ingress()+name;
  var resource=adapter.resource("networking.k8s.io/v1","Ingress",name,"fixture",Map.of("ingressClassName",connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path","/fixture","pathType","Exact","backend",Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name","default")))))))),Map.of());
  assertEquals(201,connection.request(connection.ingress().substring(0,connection.ingress().length()-1),"POST",encode(resource)).statusCode());
  var current=adapter.request(path,"GET",null);assertNotNull(current);var original=adapter.copy(current);var meta=adapter.map(current.get("metadata"));meta.put("annotations",Map.of("platform.ciic.com/fixture","updated"));assertEquals(200,connection.request(path,"PUT",encode(current)).statusCode());assertEquals(409,connection.request(path,"PUT",encode(original)).statusCode());
  Files.copy(Path.of(System.getenv("NATIVE_TEST_NEXT_TOKEN_FILE")),Path.of(token),StandardCopyOption.REPLACE_EXISTING);assertNotNull(adapter.request(path,"GET",null));
  for(String shared:List.of(connection.wasm()+connection.capturePlugin,connection.wasm()+connection.authPlugin,connection.bridge())){var value=adapter.request(shared,"GET",null);assertNotNull(value);adapter.map(value.get("metadata")).put("annotations",Map.of("platform.ciic.com/fixture","permission-tested"));assertEquals(200,connection.request(shared,"PUT",encode(value)).statusCode());}
  for (String directory : List.of(connection.ingress().substring(0, connection.ingress().length()-1),
          connection.wasm().substring(0, connection.wasm().length()-1),
          "/api/v1/namespaces/"+namespace+"/services")) {
   assertEquals(200, directoryStatus(connection, token, directory), directory);
  }
  for (String forbidden : List.of("/api/v1/namespaces/"+namespace+"/secrets/fixture",
          "/api/v1/namespaces/"+namespace+"/pods/fixture",
          "/apis/networking.k8s.io/v1/namespaces/default/ingresses/fixture")) {
   assertEquals(403, directoryStatus(connection, token, forbidden), forbidden);
  }
  // Revision-scoped plugins require namespace-wide CRD verbs. The connection
  // additionally rejects names outside its owned/shared resource boundary.
  assertEquals(409,assertThrows(ApiException.class,()->connection.request(connection.wasm()+"unrelated","GET",null)).status);
  assertEquals(409,assertThrows(ApiException.class,()->connection.request("/api/v1/namespaces/"+namespace+"/secrets/fixture","GET",null)).status);
  current=adapter.request(path,"GET",null);assertEquals(200,connection.request(path,"DELETE",encode(Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid",adapter.uid(current),"resourceVersion",adapter.map(current.get("metadata")).get("resourceVersion"))))).statusCode());assertNull(adapter.request(path,"GET",null));
 }
 @Test void actualConsumerUpdatesRetainForeignConfigurationAndHandoverKeysUsingHttpsProbeFixture()throws Exception {
  String namespace=System.getenv("NATIVE_TEST_NAMESPACE");assertTrue(namespace.matches("ai-platform-native-review-[a-f0-9]+"));
  var store=java.security.KeyStore.getInstance("PKCS12");try(var in=Files.newInputStream(Path.of(System.getenv("NATIVE_TEST_GATEWAY_STORE")))){store.load(in,"fixture-password".toCharArray());}
  var km=javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());km.init(store,"fixture-password".toCharArray());var tls=javax.net.ssl.SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(),null,null);
  var server=com.sun.net.httpserver.HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);server.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(tls));
  String origin="https://localhost:"+server.getAddress().getPort();var settings=new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,"docker-desktop-review",System.getenv("NATIVE_TEST_API_URL"),origin,namespace,"native-review","ai-platform","key-auth.internal","platform-call-recorder","default",System.getenv("NATIVE_TEST_TOKEN_FILE"),System.getenv("NATIVE_TEST_CA_FILE"),System.getenv("NATIVE_TEST_GATEWAY_CA_FILE"));var connection=new NativeGatewayConnection(settings);
  class Adapter extends CapabilityNativeAdapter{Adapter(NativeGatewayConnection c){super(null,new NativeCaptureConfiguration(false,""),c);}@Override void bindTarget(){} }
  var adapter=new Adapter(connection);String pluginPath=connection.wasm()+connection.authPlugin;String route="platform-probe-credential";String ingressPath=connection.ingress()+route;
  var gate=new KubernetesCredentialGateway(connection,adapter,true,"app-fixture",origin+"/entry",route);
  var plugin=adapter.request(pluginPath,"GET",null);var spec=adapter.map(plugin.get("spec"));spec.put("failStrategy","FAIL_CLOSE");spec.put("defaultConfig",Map.of("consumers",List.of(Map.of("name","foreign","credentials",List.of("Bearer untouched")))));spec.put("matchRules",List.of(Map.of("ingress",List.of(route),"config",Map.of("allow",List.of("platform-fixture")))));adapter.request(pluginPath,"PUT",plugin);
  var ingress=adapter.resource("networking.k8s.io/v1","Ingress",route,"fixture",Map.of("ingressClassName",connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(Map.of("path","/entry","pathType","Exact","backend",Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name","default")))))))),Map.of());
  adapter.request(connection.ingress().substring(0,connection.ingress().length()-1),"POST",ingress);
  server.createContext("/entry",e->{e.getRequestBody().readAllBytes();try{var actual=adapter.request(pluginPath,"GET",null);var consumer=gate.find(actual,"platform-fixture");String key=e.getRequestHeaders().getFirst("Authorization");int status=consumer!=null&&((List<?>)consumer.get("credentials")).contains(key)&&gate.routeAllows(actual,"platform-fixture")?200:401;assertFalse(Objects.equals("Bearer "+Files.readString(Path.of(System.getenv("NATIVE_TEST_TOKEN_FILE"))).strip(),key));byte[] body="{}".getBytes();e.sendResponseHeaders(status,body.length);e.getResponseBody().write(body);}finally{e.close();}});server.start();
  try{assertTrue(gate.reconcileAndVerify("app-fixture","new","old",true));var active=adapter.request(pluginPath,"GET",null);Object version=adapter.map(active.get("metadata")).get("resourceVersion");assertTrue(gate.reconcileAndVerify("app-fixture","new","old",true));assertEquals(version,adapter.map(adapter.request(pluginPath,"GET",null).get("metadata")).get("resourceVersion"));assertTrue(gate.reconcileAndVerify("app-fixture","new","old",false));var retired=adapter.request(pluginPath,"GET",null);assertEquals(List.of("Bearer new"),gate.find(retired,"platform-fixture").get("credentials"));assertEquals(gate.find(plugin,"foreign"),gate.find(retired,"foreign"));assertEquals(spec.get("matchRules"),adapter.map(retired.get("spec")).get("matchRules"));}
  finally{server.stop(0);var actual=adapter.request(ingressPath,"GET",null);adapter.request(ingressPath,"DELETE",Map.of("apiVersion","v1","kind","DeleteOptions","preconditions",Map.of("uid",adapter.uid(actual),"resourceVersion",adapter.map(actual.get("metadata")).get("resourceVersion"))));}
 }

 private int directoryStatus(NativeGatewayConnection connection, String tokenFile, String path) throws Exception {
  var request = HttpRequest.newBuilder(URI.create(connection.base+path)).timeout(Duration.ofSeconds(5))
          .header("Authorization", "Bearer "+Files.readString(Path.of(tokenFile)).strip()).GET().build();
  return connection.control.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
 }
}
