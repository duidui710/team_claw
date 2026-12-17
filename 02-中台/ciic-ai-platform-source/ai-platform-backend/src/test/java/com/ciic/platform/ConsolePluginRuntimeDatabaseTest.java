package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class ConsolePluginRuntimeDatabaseTest {
 CapabilityDatabaseTest f;GatewayConsoleOperations ops;CapabilityNativeAdapter n;Map<String,Object> live;boolean fail;int writes;
 @BeforeEach void setup(){f=new CapabilityDatabaseTest();f.setup();f.db.update("UPDATE platform_user SET role='PLATFORM_ADMIN' WHERE id=?",f.actor);
  live=new LinkedHashMap<>(Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of("name","platform-fixture-"+f.actor,"uid","recorder","resourceVersion","1","labels",Map.of("platform.ciic.com/managed-by","ai-platform-review")),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("collector_cluster","outbound|18872||collector.dns","collector_authority","collector.test","routes",Map.of("/echo","fixture"),"trial_context_keys",Map.of("/echo","private-signature")),"matchRules",List.of(Map.of("ingress",List.of("r"),"config",Map.of("collector_cluster","outbound|18872||collector.dns","collector_authority","collector.test","trial_context_keys",Map.of("/echo","private-signature")))))));
  n=new CapabilityNativeAdapter(f.catalog,new NativeCaptureConfiguration(false,""),false,"",""){@Override Map<String,Object> request(String p,String m,Object body){if(m.equals("PUT")){writes++;if(fail)throw new ApiException(503,"FIXTURE_FAILURE","fixture");live=copy(map(body));GatewayInventory.map(live.get("metadata")).put("resourceVersion","2");}return copy(live);}};
  ops=new GatewayConsoleOperations(null,null,f.catalog,new NativeCaptureConfiguration(false,""),n);
 }

 Map<String,Object> input(){var managed=new ConsoleManagedPlugins(ops);return new ConsolePluginRuntime(ops).decorate(live,"GLOBAL",ConsoleManagedPlugins.instance(live,"GLOBAL",null,managed.version(live)));}
 Map<String,Object> changed(){var input=input();var doc=GatewayInventory.map(ConsoleRouteOptions.decodeObject(input.get("rawConfigurations").toString()));GatewayInventory.map(doc.get("runtime")).put("collector_authority","updated.test");input.put("rawConfigurations",encode(doc));return input;}
 @Test void runtimeUpdatePreservesSecretsAndScopesAndPersistsAcrossRepublication(){var before=changed();String version=new ConsoleManagedPlugins(ops).version(live);var result=new ConsolePluginRuntime(ops).write(f.actor,live,before,version);assertEquals("SUCCEEDED",result.get("state"));assertEquals(1,writes);var cfg=GatewayInventory.map(GatewayInventory.map(live.get("spec")).get("defaultConfig"));assertEquals("updated.test",cfg.get("collector_authority"));assertEquals(Map.of("/echo","private-signature"),cfg.get("trial_context_keys"));assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM plugin_runtime_configuration WHERE updated_by=?",Integer.class,f.actor));var generated=n.copy(live);GatewayInventory.map(GatewayInventory.map(generated.get("spec")).get("defaultConfig")).put("collector_authority","deployment-default.test");var reapplied=ConsolePluginRuntime.preserve(n,generated);assertEquals("updated.test",ConsolePluginRuntime.parameters(reapplied).get("collector_authority"));assertFalse(encode(input()).contains("private-signature"));assertEquals("updated.test",GatewayInventory.map(GatewayInventory.map(((List<?>)GatewayInventory.map(reapplied.get("spec")).get("matchRules")).getFirst()).get("config")).get("collector_authority"));}
 @Test void staleMutationAndNonAdminHaveNoSideEffects(){var input=changed();assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->new ConsolePluginRuntime(ops).write(f.actor,live,input,"stale")).code);f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",f.actor);assertEquals(403,assertThrows(ApiException.class,()->new ConsolePluginRuntime(ops).write(f.actor,live,input,new ConsoleManagedPlugins(ops).version(live))).status);assertEquals(0,writes);}
 @Test void failedWriteDoesNotPersistNewPublicationOverride(){var input=changed();fail=true;assertThrows(ApiException.class,()->new ConsolePluginRuntime(ops).write(f.actor,live,input,new ConsoleManagedPlugins(ops).version(live)));assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM plugin_runtime_configuration WHERE updated_by=?",Integer.class,f.actor));assertEquals("UNCERTAIN",f.db.queryForObject("SELECT state FROM console_native_attempt WHERE actor_id=?",String.class,f.actor));assertEquals("NATIVE_WRITE_UNCERTAIN",assertThrows(ApiException.class,()->new ConsolePluginRuntime(ops).write(f.actor,live,input,new ConsoleManagedPlugins(ops).version(live))).code);assertEquals(1,writes);}
 @Test void derivedIdentityAndInvalidClusterCannotBeOverwritten(){var input=changed();var doc=GatewayInventory.map(ConsoleRouteOptions.decodeObject(input.get("rawConfigurations").toString()));GatewayInventory.map(doc.get("liveConfiguration")).put("routes",Map.of("/echo","forged-interface"));input.put("rawConfigurations",encode(doc));assertThrows(ApiException.class,()->new ConsolePluginRuntime(ops).write(f.actor,live,input,new ConsoleManagedPlugins(ops).version(live)));for(String value:List.of("outbound|99999||collector.dns","http://collector","outbound|0||collector.dns"))assertThrows(ApiException.class,()->ConsolePluginRuntime.validate(Map.of("collector_cluster",value,"collector_authority","test")));assertEquals(0,writes);}
 @Test void originalNativeFormMayOmitReadOnlySnapshot(){var input=changed();var doc=GatewayInventory.map(ConsoleRouteOptions.decodeObject(input.get("rawConfigurations").toString()));doc.remove("liveConfiguration");input.put("rawConfigurations",encode(doc));assertEquals("SUCCEEDED",new ConsolePluginRuntime(ops).write(f.actor,live,input,new ConsoleManagedPlugins(ops).version(live)).get("state"));assertEquals("updated.test",ConsolePluginRuntime.parameters(live).get("collector_authority"));}

 @Test void sameRuntimeChangeAfterRestoringPriorConfigurationIsAppliedAgain(){
  var runtime=new ConsolePluginRuntime(ops);
  for(String authority:List.of("updated.test","collector.test","updated.test")){
   var submission=input();var document=GatewayInventory.map(ConsoleRouteOptions.decodeObject(submission.get("rawConfigurations").toString()));
   GatewayInventory.map(document.get("runtime")).put("collector_authority",authority);submission.put("rawConfigurations",encode(document));
   assertEquals("SUCCEEDED",runtime.write(f.actor,live,submission,new ConsoleManagedPlugins(ops).version(live)).get("state"));
   assertEquals(authority,ConsolePluginRuntime.parameters(live).get("collector_authority"));
  }
  assertEquals(3,writes);
 }

 @Test void actualNativeFormPartialSnapshotCannotEraseGeneratedIdentity(){var input=changed();var doc=GatewayInventory.map(ConsoleRouteOptions.decodeObject(input.get("rawConfigurations").toString()));doc.put("liveConfiguration",Map.of("routes",Map.of("/echo","fixture")));input.put("rawConfigurations",encode(doc));assertEquals("SUCCEEDED",new ConsolePluginRuntime(ops).write(f.actor,live,input,new ConsoleManagedPlugins(ops).version(live)).get("state"));assertEquals(Map.of("/echo","private-signature"),GatewayInventory.map(GatewayInventory.map(live.get("spec")).get("defaultConfig")).get("trial_context_keys"));}


 @Test void sourceRollbackRepairsPublicationHintWhenNativeWasAlreadyRestored(){
  var before=n.copy(live);var desired=n.copy(live);ConsolePluginRuntime.apply(desired,Map.of("collector_cluster","outbound|18899||collector.dns"));
  String name=ConsoleManagedPlugins.name(live);f.db.update("INSERT INTO plugin_runtime_configuration(plugin_name,configuration_json,updated_by) VALUES(?,?,?)",name,encode(ConsolePluginRuntime.parameters(desired)),f.actor);
  var inventory=new GatewayInventory(n.connection,f.catalog.access){@Override Map<String,Object> get(String path){return n.copy(live);}};
  var shared=new GatewayConsoleOperations(null,inventory,f.catalog,n.hashing,n);
  ConsoleSourceRetarget.rollback(shared,List.of(new ConsoleSourceRetarget.Change(n.wasm+name,before,desired)));
  assertEquals("outbound|18872||collector.dns",ConsolePluginRuntime.parameters(ConsolePluginRuntime.preserve(n,desired)).get("collector_cluster"));
 }
 @Test void sourceRollbackDoesNotOverwriteAnotherRuntimeEdit(){
  var before=n.copy(live);var desired=n.copy(live);ConsolePluginRuntime.apply(desired,Map.of("collector_cluster","outbound|18899||collector.dns"));
  var third=n.copy(live);ConsolePluginRuntime.apply(third,Map.of("collector_cluster","outbound|19999||collector.dns"));String name=ConsoleManagedPlugins.name(live);String saved=encode(ConsolePluginRuntime.parameters(third));
  f.db.update("INSERT INTO plugin_runtime_configuration(plugin_name,configuration_json,updated_by) VALUES(?,?,?)",name,saved,f.actor);
  var inventory=new GatewayInventory(n.connection,f.catalog.access){@Override Map<String,Object> get(String path){return n.copy(live);}};
  var shared=new GatewayConsoleOperations(null,inventory,f.catalog,n.hashing,n);
  assertEquals("NATIVE_DRIFT",assertThrows(ApiException.class,()->ConsoleSourceRetarget.rollback(shared,List.of(new ConsoleSourceRetarget.Change(n.wasm+name,before,desired)))).code);
  assertEquals(saved,f.db.queryForObject("SELECT configuration_json FROM plugin_runtime_configuration WHERE plugin_name=?",String.class,name));
 }
}
