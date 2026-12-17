package com.ciic.platform;

import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpPublicationTest {
 private static final String NS="higress-fixture";
 private static final String YAML="mcpServer:\n  enable: true\n  sse_path_suffix: /events/mcp\n";
 @TempDir Path files;
 private static final KeyVault VAULT=new KeyVault("11".repeat(32),"22".repeat(32));
 private static final Map<String,Object> MCP_SERVICE=Map.of("name","fixture-source","type","dns", "domain","fixture.invalid","port",8080);
 Map<String,Object> current,bridge,routeListOverride;
 List<String> reads=new ArrayList<>();
 List<Map<String,Object>> routes=List.of();
 GatewayInventory inventory;
 LegacyMcpPublication publication;

 @BeforeEach void setUp() throws Exception {
  var store=KeyStore.getInstance(KeyStore.getDefaultType());
  try(var in=Files.newInputStream(Path.of(System.getProperty("java.home"),"lib","security","cacerts"))){store.load(in,null);}
  var ca=Files.write(files.resolve("ca.der"),store.getCertificate(store.aliases().nextElement()).getEncoded());
  var token=Files.writeString(files.resolve("identity"),"unit-test-no-network");
  var connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.KUBERNETES,
   "fixture","https://127.0.0.1:1","https://127.0.0.1:1",NS,NS,"market-fixture","key-auth.internal","capture","default",
   token.toString(),ca.toString(),""));
  inventory=new GatewayInventory(connection,null){
   @Override Map<String,Object> get(String path,boolean allowMissing){
    reads.add(path);
    if(connection.ingress().replaceFirst("/$","").equals(path)){
     assertFalse(allowMissing);
     return routeListOverride==null?ingressList(Map.of(),routes):routeListOverride;
    }
    assertTrue(allowMissing);
    if(connection.bridge().equals(path))return bridge;
    assertEquals(connection.systemConfig(),path);return current;
   }
  };
  publication=new LegacyMcpPublication(inventory);
  current=raw(NS,"config-one","14",YAML);
  bridge=bridge("parent-orig","2",List.of(MCP_SERVICE));
 }

 private static Map<String,Object> ingressList(Map<String,Object> page,List<?> entries){
  return Map.of("apiVersion","networking.k8s.io/v1","kind","IngressList","metadata",page,"items",entries);
 }
 private static Map<String,Object> raw(String namespace,String identity,String revision,String yaml){
  return Map.of("apiVersion","v1","kind","ConfigMap","metadata",Map.of("name","higress-config","namespace",namespace,
   "uid",identity,"resourceVersion",revision),"data",Map.of("higress",yaml));
 }
 private static Map<String,Object> bridge(String uid,String resourceVersion,List<Map<String,Object>> rows){
  return Map.of("apiVersion","networking.higress.io/v1","kind","McpBridge","metadata",Map.of("name","default",
   "namespace",NS,"uid",uid,"resourceVersion",resourceVersion),"spec",Map.of("registries",rows));
 }
 private Map<String,Object> binding(String uid,Map<String,Object> targetRow){
  String target=inventory.connection.targetDigest();
  return Map.of("source_name",MCP_SERVICE.get("name"),"native_service_name","fixture-source.dns",
    "native_target_digest",target,"native_parent_uid",uid,"native_entry_scope",NativeRegistryLink.SCOPE,
    "native_entry_version",NativeServiceSources.version(VAULT,target,uid,targetRow));
 }
 private LegacyMcpPublication.BoundPlan freezeBound(Map<String,Object> binding){
  return publication.freezeBound("service-one","/upstream/events/mcp","market-upstream",binding,VAULT);
 }
 private void verify(LegacyMcpPublication.BoundPlan plan,Map<String,Object> binding){
  publication.verifyBound(plan,"market-upstream",binding,VAULT);
 }
 private static void code(String code,org.junit.jupiter.api.function.Executable check){
  assertEquals(code,assertThrows(ApiException.class,check).code);
 }

 private Map<String,Object> upstream(String scheme,int port){
  return Map.of("id","market-upstream","scheme",scheme,"port",port,"auth_mode","GATEWAY_ONLY","host","market-display.invalid");
 }
 private LegacyMcpIngress.Routes render(LegacyMcpPublication.BoundPlan plan,Map<String,Object> binding,Map<String,Object> upstream){
  return publication.render(plan,"market-upstream",binding,VAULT,upstream,"market-cap","revision-one","platform-probe-test");
 }
 private static Map<String,Object> annotations(LegacyMcpIngress.Route route){
  return GatewayInventory.map(GatewayInventory.map(route.resource().get("metadata")).get("annotations"));
 }

 @Test void rendersTwoConsoleCompatibleFullMountsWithPlainHttpDnsHost(){
  var link=binding("parent-orig",MCP_SERVICE);
  var plan=freezeBound(link);
  reads.clear();
  var routes=render(plan,link,upstream("HTTP",8080));
  assertEquals(List.of(inventory.connection.bridge(),inventory.connection.systemConfig()),reads);
  assertEquals("mcp-server-service-one.internal",routes.formal().name());
  assertEquals("platform-probe-test",routes.preview().name());
  assertEquals("/mcp-servers/service-one/events/mcp",routes.formal().mount().publicSsePath());
  assertEquals("/mcp-servers/platform-probe-test/events/mcp",routes.preview().mount().publicSsePath());
  for(var route:List.of(routes.formal(),routes.preview())){
   var meta=GatewayInventory.map(route.resource().get("metadata"));
   var labels=GatewayInventory.map(meta.get("labels"));
   assertEquals(route.name(),meta.get("name"));
   assertEquals(NS,meta.get("namespace"));
   if(route==routes.formal()){
    assertEquals("mcp-server",labels.get("higress.io/biz-type"));
    assertEquals("DIRECT_ROUTE",labels.get("higress.io/mcp-server-type"));
   }else{
    assertFalse(labels.containsKey("higress.io/biz-type"));
    assertTrue(GatewayResourceDirectory.internal(route.name()));
   }
   assertEquals("market-cap",labels.get("platform.ciic.com/capability"));
   var annotations=annotations(route);
   assertEquals(route.mount().publicPrefix(),annotations.get("higress.io/mcp-server-match-rule-value"));
   assertEquals("prefix",annotations.get("higress.io/mcp-server-match-rule-type"));
   assertEquals("*",annotations.get("higress.io/mcp-server-match-rule-domains"));
   assertEquals("sse",annotations.get("higress.io/mcp-server-upstream-transport-type"));
   assertEquals("/upstream",annotations.get("higress.io/mcp-server-path-rewrite-prefix"));
   assertEquals("/upstream",annotations.get("higress.io/rewrite-path"));
   assertEquals("false",annotations.get("higress.io/ignore-path-case"));
   assertEquals("fixture-source.dns:8080",annotations.get("higress.io/destination"));
   assertEquals("fixture.invalid",annotations.get("higress.io/upstream-vhost"));
   assertFalse(annotations.containsKey("higress.io/backend-protocol"));
   assertEquals("Authorization",annotations.get("higress.io/request-header-control-remove"));
   var spec=GatewayInventory.map(route.resource().get("spec"));
   var path=Map.of("path",route.mount().publicPrefix(),"pathType","Prefix","backend",Map.of("resource",Map.of(
     "apiGroup","networking.higress.io","kind","McpBridge","name",inventory.connection.bridgeName)));
   assertEquals(List.of(Map.of("http",Map.of("paths",List.of(path)))),spec.get("rules"));
  }
  code("INVALID_LEGACY_MCP_ROUTE",()->publication.render(plan,"market-upstream",link,VAULT,
    upstream("HTTP",8080),"market-cap","revision-one","service-one"));
  var reserved=publication.freezeBound("platform-probe-public","/upstream/events/mcp","market-upstream",link,VAULT);
  code("INVALID_LEGACY_MCP_ROUTE",()->render(reserved,link,upstream("HTTP",8080)));
 }

 @Test void keepsDnsHttpHostAndNativeTlsSniSeparate(){
  var secured=new LinkedHashMap<>(MCP_SERVICE);
  secured.put("protocol","https");secured.put("sni","tls-identity.invalid");secured.put("port",443);
  bridge=bridge("parent-orig","3",List.of(secured));
  var link=binding("parent-orig",secured);
  var plan=publication.freezeBound("service-one","/events/mcp","market-upstream",link,VAULT);
  var routes=render(plan,link,upstream("HTTPS",443));
  for(var route:List.of(routes.formal(),routes.preview())){
   var fields=annotations(route);
   assertEquals("/",fields.get("higress.io/rewrite-path"));
   assertEquals("/",fields.get("higress.io/mcp-server-path-rewrite-prefix"));
   assertEquals("HTTPS",fields.get("higress.io/backend-protocol"));
   assertEquals("fixture.invalid",fields.get("higress.io/upstream-vhost"));
   assertFalse(fields.containsValue("tls-identity.invalid"));
  }
  assertEquals("tls-identity.invalid",secured.get("sni"));
  code("LEGACY_MCP_TARGET_UNVERIFIED",()->render(plan,link,upstream("HTTP",443)));
  code("LEGACY_MCP_TARGET_UNVERIFIED",()->render(plan,link,upstream("HTTPS",8443)));
 }

 @Test void rejectsReconfirmationInPlaceAndDoesNotUseAnUnverifiedHostOrCredentialBoundary(){
  var link=binding("parent-orig",MCP_SERVICE);
  var plan=freezeBound(link);
  var forwarded=new HashMap<>(upstream("HTTP",8080));forwarded.put("auth_mode","PASSTHROUGH");
  code("LEGACY_MCP_TARGET_UNVERIFIED",()->render(plan,link,forwarded));
  var otherService=new HashMap<>(link);otherService.put("native_service_name","same-name-other.dns");
  code("LEGACY_MCP_TARGET_UNVERIFIED",()->render(freezeBound(otherService),otherService,upstream("HTTP",8080)));
  var changed=new HashMap<>(MCP_SERVICE);changed.put("domain","new-fixture.invalid");
  bridge=bridge("parent-orig","3",List.of(changed));
  var reconfirmed=binding("parent-orig",changed);
  code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->render(plan,reconfirmed,upstream("HTTP",8080)));
  changed.put("domain","redirect.invalid:443/extra");
  var invalidHostLink=binding("parent-orig",changed);
  code("LEGACY_MCP_TARGET_UNVERIFIED",()->render(freezeBound(invalidHostLink),invalidHostLink,upstream("HTTP",8080)));
 }

 @Test void completeListPreflightRejectsForgedOwnershipAndNeverIgnoresANativeEdit(){
  var link=binding("parent-orig",MCP_SERVICE);
  var plan=freezeBound(link);
  var projections=render(plan,link,upstream("HTTP",8080));
  var formal=projections.formal();
  var candidate=List.of(formal,projections.preview());
  var exact=new CapabilityModels.Snapshot(List.of());
  java.util.function.Function<Map<String,Object>,String> digest=doc->doc==null?"absent":CapabilityModels.encode(List.of(
    GatewayInventory.map(doc.get("metadata")).get("annotations"),doc.get("spec")));
  var resource=new LinkedHashMap<>(formal.resource());
  var metadata=new LinkedHashMap<>(GatewayInventory.map(resource.get("metadata")));
  metadata.put("uid","first-uid");metadata.put("resourceVersion","5");
  resource.put("metadata",metadata);
  var registered=Map.of(formal.name(),new LegacyMcpIngress.Binding("first-uid",digest.apply(resource)));
  routes=List.of(resource);
  code("NATIVE_OWNERSHIP_CONFLICT",()->inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,Map.of(),digest));
  assertEquals(Set.of(new GatewayInventory.VerifiedIngress(formal.name(),"first-uid","5")),
   inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,registered,digest));
  metadata.put("resourceVersion","6");
  assertEquals(Set.of(new GatewayInventory.VerifiedIngress(formal.name(),"first-uid","6")),
   inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,registered,digest));
  var original=metadata.get("annotations");
  metadata.put("annotations",Map.of("higress.io/upstream-vhost","administrator-changed.invalid"));
  code("NATIVE_OWNERSHIP_CONFLICT",()->inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,registered,digest));
  metadata.put("annotations",original);metadata.put("uid","new-uid");
  code("NATIVE_OWNERSHIP_CONFLICT",()->inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,registered,digest));
  routes=List.of();
  code("NATIVE_OWNERSHIP_CONFLICT",()->inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,registered,digest));
  assertEquals(Set.of(),inventory.ensureLegacyPathsAvailable("market-cap",exact,candidate,
   Map.of(formal.name(),new LegacyMcpIngress.Binding(null,"absent")),digest));
  var post=new CapabilityModels.Interface("other","post",projections.preview().mount().publicPrefix()+"/messages",
    CapturePlans.Protocol.HTTP,"unused-upstream","/unused",null);
  code("EXISTING_GATEWAY_ROUTE_CONFLICT",()->inventory.ensureLegacyPathsAvailable("market-cap",
    new CapabilityModels.Snapshot(List.of(post)),candidate,Map.of(),digest));
 }

 @Test void freezesOnlyTheExplicitNativeSuffixAndBuildsBothMounts(){
  var frozen=publication.freeze("service-one","/upstream/events/mcp");
  assertEquals("/mcp-servers/service-one",frozen.publicRoute().publicPrefix());
  assertEquals("/mcp-servers/service-one/events/mcp",frozen.publicRoute().publicSsePath());
  assertEquals("/upstream",frozen.preview("preview-one").upstreamPrefix());
  assertEquals("/mcp-servers/preview-one/events/mcp",frozen.preview("preview-one").publicSsePath());
  assertEquals("/",publication.freeze("service-one","/events/mcp").preview("preview-root").upstreamPrefix());
  assertEquals(List.of(inventory.connection.systemConfig(),inventory.connection.systemConfig()),reads);
  code("INVALID_LEGACY_MCP_ROUTE",()->publication.freeze("service-one","/upstream/sse"));
 }

 @Test void sameConfigWithUnrelatedEditsStaysValidButSuffixChangeOrRecreationDoesNot(){
  var frozen=publication.freeze("service-one","/upstream/events/mcp");
  current=raw(NS,"config-one","15",YAML+"  servers: []\n");
  assertDoesNotThrow(()->publication.verify(frozen));
  current=raw(NS,"config-one","16",YAML.replace("/events/mcp","/sse"));
  code("LEGACY_MCP_SSE_SETTING_CHANGED",()->publication.verify(frozen));
  current=raw(NS,"config-two","17",YAML);
  code("LEGACY_MCP_SSE_SETTING_CHANGED",()->publication.verify(frozen));
 }

 @Test void missingWrongIdentityAmbiguousOrUnsafeSuffixFailsClosed(){
  for(var input:List.of(Map.<String,Object>of(),raw("elsewhere","config-one","14",YAML),raw(NS,"","14",YAML),
       raw(NS,"config-one","",YAML),raw(NS,"config-one","14","mcpServer: {}"),
       raw(NS,"config-one","14",YAML+"  sse_path_suffix: /other\n"),
       raw(NS,"config-one","14",YAML.replace("enable: true","enable: false")),
       raw(NS,"config-one","14",YAML.replace("enable: true","enable: 'true'")),
       raw(NS,"config-one","14",YAML.replace("  enable: true\n","")),
       raw(NS,"config-one","14",YAML+"---\nmcpServer: {}\n"),
       raw(NS,"config-one","14",YAML.replace("/events/mcp","/")),
       raw(NS,"config-one","14",YAML.replace("/events/mcp","/events/")),
       raw(NS,"config-one","14",YAML.replace("/events/mcp","/events/%2fprivate")))){
   current=input;
   code("LEGACY_MCP_SSE_SETTING_UNAVAILABLE",()->publication.freeze("service-one","/upstream/events/mcp"));
  }
  current=null;
  code("LEGACY_MCP_SSE_SETTING_UNAVAILABLE",()->publication.freeze("service-one","/upstream/events/mcp"));
 }

 @Test void unrelatedRegistryAndConfigEditsDoNotInvalidateWhileOnlySelectedIdentityIsFrozen(){
  var binding=binding("parent-orig",MCP_SERVICE);
  var frozen=freezeBound(binding);
  assertEquals("fixture-source.dns",frozen.source().serviceName());
  assertEquals(List.of(inventory.connection.bridge(),inventory.connection.systemConfig()),reads);
  assertFalse(CapabilityModels.encode(frozen).contains("fixture.invalid"));
  bridge=bridge("parent-orig","3",List.of(Map.of("name","unrelated"),MCP_SERVICE));
  current=raw(NS,"config-one","15",YAML+"  servers: []\n");
  assertDoesNotThrow(()->verify(frozen,binding));
  current=raw(NS,"config-one","16",YAML.replace("enable: true","enable: false"));
  code("LEGACY_MCP_SSE_SETTING_UNAVAILABLE",()->verify(frozen,binding));
 }

 @Test void replacingOrEditingNativeSourceRefusesOldApprovalEvenAfterReassociation(){
  var original=binding("parent-orig",MCP_SERVICE);
  var frozen=freezeBound(original);
  var edited=new HashMap<>(MCP_SERVICE);
  edited.put("port",9090);
  bridge=bridge("parent-orig","3",List.of(edited));
  code("UPSTREAM_SOURCE_CHANGED",()->verify(frozen,original));
  var confirmedEdit=binding("parent-orig",edited);
  code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->verify(frozen,confirmedEdit));
  assertDoesNotThrow(()->freezeBound(confirmedEdit));
  bridge=bridge("parent-new","4",List.of(MCP_SERVICE));
  code("UPSTREAM_SOURCE_RECREATED",()->verify(frozen,original));
  code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->verify(frozen,binding("parent-new",MCP_SERVICE)));
 }

 @Test void wrongSelectionMissingOrAmbiguousRegistryAndUnconfirmedBindingFailClosed(){
  var association=binding("parent-orig",MCP_SERVICE);
  var frozen=freezeBound(association);
  reads.clear();
  code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->publication.verifyBound(frozen,"other-upstream",association,VAULT));
  var changed=new HashMap<>(association);
  changed.put("native_service_name","different-service.dns");
  code("LEGACY_MCP_SOURCE_CONFIRMATION_CHANGED",()->verify(frozen,changed));
  changed.put("native_target_digest","other-target");
  code("UPSTREAM_SOURCE_TARGET_CHANGED",()->freezeBound(changed));
  code("UPSTREAM_SOURCE_UNVERIFIED",()->freezeBound(Map.of("source_name","fixture-source")));
  assertTrue(reads.isEmpty());
  bridge=bridge("parent-orig","3",List.of());
  code("UPSTREAM_SOURCE_MISSING",()->verify(frozen,association));
  bridge=bridge("parent-orig","3",List.of(MCP_SERVICE,MCP_SERVICE));
  code("NATIVE_SOURCE_SHAPE_CHANGED",()->verify(frozen,association));
  bridge=null;
  code("NATIVE_REGISTRY_UNAVAILABLE",()->verify(frozen,association));
 }

 @Test void noPublicationTreatsPartialOrWrongInventoryAsAnEmptyGateway(){
  var frozen=publication.freeze("service-one","/upstream/events/mcp");
  var exact=new CapabilityModels.Snapshot(List.of());
  var exactCandidate=new CapabilityModels.Snapshot(List.of(new CapabilityModels.Interface("id","entry","/test",
   CapturePlans.Protocol.HTTP,"upstream","/test",null)));
  for(var doc:List.of(ingressList(Map.of("continue","remaining"),List.of()),
    ingressList(Map.of("continue",1),List.of()),ingressList(Map.of(),List.of("wrong-item")),
    Map.<String,Object>of("apiVersion","networking.k8s.io/v1","kind","IngressList","items",List.of()),
    Map.<String,Object>of("apiVersion","networking.k8s.io/v1","kind","IngressList","metadata",Map.of()),
    Map.<String,Object>of("apiVersion","v1","kind","Status","items",List.of()))){
   routeListOverride=doc;
   code("NATIVE_ROUTE_LIST_INCOMPLETE",()->inventory.ensurePathsAvailable("market-cap",exact,List.of(frozen.publicRoute()),Set.of()));
   code("NATIVE_ROUTE_LIST_INCOMPLETE",()->inventory.ensurePathsAvailable("market-cap",exactCandidate));
  }
  routeListOverride=ingressList(Map.of("continue",""),List.of());
  assertDoesNotThrow(()->inventory.ensurePathsAvailable("market-cap",exact,List.of(frozen.publicRoute()),Set.of()));
 }

 @Test void readOnlyPreflightChecksMessageDescendantsAndRequiresExactReplacementVersion(){
  var frozen=publication.freeze("service-one","/upstream/events/mcp");
  var preview=frozen.preview("preview-one");
  var collection=List.of(frozen.publicRoute(),preview);
  var exact=new CapabilityModels.Snapshot(List.of());
  var metadata=Map.of("name","fixture-route","uid","uid-one","resourceVersion","2","labels",Map.of(
   "platform.ciic.com/managed-by",inventory.connection.managedBy,"platform.ciic.com/capability","market-cap"));
  routes=List.of(Map.of("metadata",metadata,"spec",Map.of("rules",List.of(Map.of("http",Map.of("paths",List.of(
   Map.of("path",preview.publicPrefix()+"/messages","pathType","Exact"))))))));
  code("EXISTING_GATEWAY_ROUTE_CONFLICT",()->inventory.ensurePathsAvailable("market-cap",exact,collection,Set.of()));
  code("EXISTING_GATEWAY_ROUTE_CONFLICT",()->inventory.ensurePathsAvailable("market-cap",exact,collection,
    Set.of(new GatewayInventory.VerifiedIngress("fixture-route","uid-one","1"))));
  var verified=Set.of(new GatewayInventory.VerifiedIngress("fixture-route","uid-one","2"));
  assertDoesNotThrow(()->inventory.ensurePathsAvailable("market-cap",exact,collection,verified));
  for(var change:List.of(Map.of("resourceVersion",2),Map.of("deletionTimestamp","2026-12-11T00:00:00Z"))){
   var changed=new HashMap<>(metadata);changed.putAll(change);
   routes=List.of(Map.of("metadata",changed,"spec",routes.getFirst().get("spec")));
   code("EXISTING_GATEWAY_ROUTE_CONFLICT",()->inventory.ensurePathsAvailable("market-cap",exact,collection,verified));
  }
 }
}
