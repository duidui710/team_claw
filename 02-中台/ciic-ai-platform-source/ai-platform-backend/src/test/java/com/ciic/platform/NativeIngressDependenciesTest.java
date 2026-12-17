package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NativeIngressDependenciesTest {
 private static final String NS="himarket-review", NAME="native-orders", HOST="api.example.test", SOURCE="business-orders", DEST=SOURCE+".dns:8080";
 private static final String API="extensions.higress.io/v1alpha1";
 private static final Map<String,Object> BACKEND=Map.of("resource",Map.of("apiGroup","networking.higress.io","kind","McpBridge","name","default"));
 private static Map<String,Object> ingress(String uid,String version,String dest,Map<String,Object> backend){
  return Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",Map.of("namespace",NS,"name",NAME,"uid",uid,"resourceVersion",version,
    "annotations",Map.of("higress.io/destination",dest)),"spec",Map.of("ingressClassName",NS,"rules",List.of(
    Map.of("host",HOST,"http",Map.of("paths",List.of(Map.of("path","/orders","pathType","Exact","backend",backend)))))));
 }
 private static Map<String,Object> plugin(String name,String uid,String rv,Map<String,Object> spec){
  return Map.of("metadata",Map.of("name",name,"uid",uid,"namespace",NS,"resourceVersion",rv,"labels",Map.of("higress.io/wasm-plugin-name","key-auth","higress.io/wasm-plugin-version","2.0.0")),"spec",spec);
 }
 private static Map<String,Object> list(String revision,Map<String,Object> meta,List<?> items){
  var metadata=new LinkedHashMap<String,Object>(meta);metadata.put("resourceVersion",revision);
  return Map.of("apiVersion",API,"kind","WasmPluginList","metadata",metadata,"items",items);
 }
 private static NativeIngressPluginBindings.Catalog inspect(Map<String,Object> doc){return NativeIngressPluginBindings.inspect(doc,NS,NAME,Set.of(HOST),false,DEST,"key-auth.internal");}
 private static Map<String,Object> source(){return Map.of("name",SOURCE,"type","dns","domain","orders.internal.test","port",8080,"protocol","http");}
 private static Map<String,Object> bridge(String uid,String rv){
  return Map.of("apiVersion","networking.higress.io/v1","kind","McpBridge","metadata",Map.of("name","default","namespace",NS,"uid",uid,"resourceVersion",rv),"spec",Map.of("registries",List.of(source())));
 }
 private static Map<String,Object> row(NativeRegistryLink link,String id,String host,boolean busy){
  return Map.ofEntries(Map.entry("id",id),Map.entry("name","订单 API"),Map.entry("version",3),Map.entry("port",8080),Map.entry("host",host),
    Map.entry("scheme","HTTP"),Map.entry("auth_mode","GATEWAY_ONLY"),Map.entry("key_busy",busy),Map.entry("native_target_digest",link.target()),
    Map.entry("native_parent_uid",link.parentUid()),Map.entry("native_entry_scope",link.scope()),Map.entry("native_entry_version",link.version()),
    Map.entry("encrypted_credential","never-show-credential"));
 }
 private static class Harness {
  final NativeGatewayConnection connection=new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322"));
  final ResourceAccess access=mock(ResourceAccess.class);
  final GatewayInventory inventory=spy(new GatewayInventory(connection,access));
  final JdbcTemplate db=mock(JdbcTemplate.class);
  final KeyVault vault=new KeyVault("12".repeat(32),"23".repeat(32));
  final NativeIngressDependencies subject=new NativeIngressDependencies(inventory,new CapabilityCatalog(db,vault,access,mock(PlatformTransactionManager.class)));
  Harness()throws Exception{doNothing().when(inventory).authorizeIngressRead("admin");doReturn(ingress("route-uid","15",DEST,BACKEND)).when(inventory).get(connection.ingress()+NAME,true);}
  NativeRegistryLink link(){return new NativeRegistryLink(connection.targetDigest(),"bridge-uid",NativeRegistryLink.SCOPE,NativeServiceSources.version(vault,connection.targetDigest(),"bridge-uid",source()));}
 }
 @Test void showsGlobalExactScopeAndUncertainRulesWithoutExposingRawConfigs(){
  var spec=Map.<String,Object>of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false,"consumers",List.of(Map.of("credential","private-token"))),"matchRules",List.of(
    Map.of("ingress",List.of(NAME),"configDisable",false,"config",Map.of("allow",List.of("private-consumer"))),
    Map.of("ingress",List.of("other"),"configDisable",false),
    Map.of("domain",List.of(HOST),"configDisable",true),
    Map.of("service",List.of(DEST)),
    Map.of("service",List.of("could-be-resolved-service")),
    Map.of("domain",List.of("*.example.test")),
    Map.of("ingress",List.of("other"),"domain",List.of("other.example.test"),"customMatch",true)));
  var plugins=inspect(list("64",Map.of(),List.of(plugin("key-auth.internal","auth-uid","12",spec)))).plugins();
  var auth=plugins.getFirst();assertEquals("CONSOLE_KEY_AUTH",auth.authentication());
  var rules=auth.rules();assertEquals(List.of(0,1,3,4,5,6,7),rules.stream().map(NativeIngressPluginBindings.Rule::index).toList());
  assertEquals(List.of(List.of("GLOBAL"),List.of("ROUTE"),List.of("DOMAIN"),List.of("SERVICE"),List.of("SERVICE_UNVERIFIED"),List.of("DOMAIN_UNVERIFIED"),List.of("MATCH_UNVERIFIED")),rules.stream().map(NativeIngressPluginBindings.Rule::scopes).toList());
  assertEquals("DISABLED",rules.getFirst().globalAuthentication());assertEquals("PRESENT",rules.get(1).consumerList());assertEquals("DISABLED",rules.get(2).declaredState());
  var encoded=CapabilityModels.encode(plugins);for(String secret:List.of("private-token","private-consumer","could-be-resolved-service"))assertFalse(encoded.contains(secret));
 }
 @Test void missingPagedMalformedAndDuplicateListsNeverLookEmpty(){
  var usable=plugin("key-auth.internal","pid","12",Map.of());
  var malformed=plugin("key-auth.internal","pid","12",Map.of("matchRules",List.of(Map.of("ingress",NAME))));
  for(var doc:List.of(Map.<String,Object>of(),list("64",Map.of("continue","next"),List.of()),list("64",Map.of(),List.of(malformed)),list("64",Map.of(),List.of(usable,usable))))
    assertEquals("NATIVE_HTTP_PLUGIN_LIST_INCOMPLETE",assertThrows(ApiException.class,()->inspect(doc)).code);
 }
 @Test void nonAdminCannotTriggerAnyGatewayOrSqlRead()throws Exception{
  var h=new Harness();
  assertEquals(403,assertThrows(ApiException.class,()->h.subject.plugins("ordinary",NAME,"route-uid","15")).status);
  assertEquals(403,assertThrows(ApiException.class,()->h.subject.upstream("ordinary",NAME,"route-uid","15")).status);
  verify(h.inventory,never()).get(anyString());verify(h.inventory,never()).get(anyString(),anyBoolean());verifyNoInteractions(h.db);
 }
 @Test void rereadRejectsAddedPluginsAndRouteReplacementButNotUnrelatedCollectionRevision()throws Exception{
  var h=new Harness();String path=h.connection.wasm().replaceFirst("/$","");
  doReturn(list("20",Map.of(),List.of()),list("21",Map.of(),List.of())).when(h.inventory).get(path);
  var ok=h.subject.plugins("admin",NAME,"route-uid","15");assertEquals(List.of(),ok.get("plugins"));assertEquals("21",ok.get("catalogResourceVersion"));
  var irrelevant=plugin("elsewhere","pid","18",Map.of("defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.of("elsewhere")))));
  doReturn(list("21",Map.of(),List.of()),list("22",Map.of(),List.of(irrelevant))).when(h.inventory).get(path);
  assertEquals("NATIVE_HTTP_DEPENDENCIES_CHANGED",assertThrows(ApiException.class,()->h.subject.plugins("admin",NAME,"route-uid","15")).code);
  doReturn(ingress("route-uid","15",DEST,BACKEND),ingress("replacement","15",DEST,BACKEND)).when(h.inventory).get(h.connection.ingress()+NAME,true);
  assertEquals("NATIVE_ROUTE_SELECTION_CHANGED",assertThrows(ApiException.class,()->h.subject.plugins("admin",NAME,"route-uid","15")).code);
 }
 @Test void upstreamRequiresTheTypedNativeBackendAndSingleExplicitDestination(){
  assertEquals(new NativeIngressDependencies.Target(SOURCE,"dns",8080),NativeIngressDependencies.directTarget(ingress("u","1",DEST,BACKEND),"default"));
  for(String destination:List.of(SOURCE+".dns",DEST+"\nother.dns:80","80% "+DEST,SOURCE+".dns:65536",SOURCE+".nacos2:8080","platform-governance-redis.dns:80"))
    assertEquals("NATIVE_HTTP_TARGET_UNSUPPORTED",assertThrows(ApiException.class,()->NativeIngressDependencies.directTarget(ingress("u","1",destination,BACKEND),"default")).code);
  assertThrows(ApiException.class,()->NativeIngressDependencies.directTarget(ingress("u","1",DEST,Map.of("service",Map.of("name","orders"))),"default"));
 }
 @Test void sameNameCannotSubstituteForNativeSourceIdentityOrEndpointVersion()throws Exception{
  var h=new Harness();var good=h.link();
  var rows=List.of(row(good,"ok","orders.internal.test",false),row(good,"bad-endpoint","old.internal.test",false),row(good,"busy","orders.internal.test",true),
      row(new NativeRegistryLink(good.target(),"old-bridge",good.scope(),good.version()),"recreated","orders.internal.test",false),
      row(new NativeRegistryLink(good.target(),good.parentUid(),good.scope(),"old-entry-version"),"modified","orders.internal.test",false));
  doReturn(bridge("bridge-uid","26")).when(h.inventory).get(h.connection.bridge(),true);
  when(h.db.queryForList(anyString(),eq(SOURCE))).thenReturn(rows);
  var report=h.subject.upstream("admin",NAME,"route-uid","15");
  assertEquals(List.of("MATCHED","ENDPOINT_MISMATCH","KEY_CHANGE_IN_PROGRESS","RECREATED","CHANGED"),((List<?>)report.get("registrations")).stream().map(GatewayInventory::map).map(r->r.get("state")).toList());
  assertFalse(CapabilityModels.encode(report).contains("never-show-credential"));assertFalse(report.containsKey("canImport"));
  doReturn(bridge("bridge-uid","26"),bridge("bridge-uid","27")).when(h.inventory).get(h.connection.bridge(),true);
  assertEquals("NATIVE_HTTP_DEPENDENCIES_CHANGED",assertThrows(ApiException.class,()->h.subject.upstream("admin",NAME,"route-uid","15")).code);
  doReturn(bridge("bridge-uid","26")).when(h.inventory).get(h.connection.bridge(),true);
  when(h.db.queryForList(anyString(),eq(SOURCE))).thenReturn(rows,List.of());
  assertEquals("NATIVE_HTTP_DEPENDENCIES_CHANGED",assertThrows(ApiException.class,()->h.subject.upstream("admin",NAME,"route-uid","15")).code);
 }
}
