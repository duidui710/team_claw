package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import static org.junit.jupiter.api.Assertions.*;import static com.ciic.platform.CapabilityModels.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true") class TrialAiPoolDatabaseTest {
 TrialGatewayPreparationDatabaseTest f;TrialGatewayConfiguration targets;String independent,iface;Interface entry;
 @BeforeEach void setup(){f=new TrialGatewayPreparationDatabaseTest();f.setup();f.db.update("UPDATE capability SET type='MODEL' WHERE id=?",f.cap);var routing=new AiRouting("logical-model",List.of(new AiDeployment("a",f.trial,"/v1/chat/completions","formal-model-a",100)));var r=f.catalog.createRevision(f.owner,f.cap,4,"pool",List.of(new InterfaceInput("entry","/"+f.cap+"/v1/chat/completions",CapturePlans.Protocol.MODEL,null,null,new Probe("POST","{\"model\":\"logical-model\",\"messages\":[]}",200,true),routing)));entry=((Snapshot)r.get("configuration")).interfaces().getFirst();iface=entry.interfaceId();f.catalog.validateRevision(f.owner,f.cap,(String)r.get("revisionId"),1);f.db.update("UPDATE capability SET status='PUBLISHED',active_revision_id=? WHERE id=?",r.get("revisionId"),f.cap);new TrialPermissions(f.catalog,f.db).configure(f.owner,f.cap,iface,5,new TrialPermissions.PolicyInput(true,false,60,1048576));independent=f.up(AuthMode.FIXED_UPSTREAM_CREDENTIAL);targets=new TrialGatewayConfiguration(f.catalog,f.db);}
 long version(){return ((Number)f.catalog.get(f.owner,f.cap).get("version")).longValue();}
 Map<String,Object> save(String model,String key){return targets.configure(f.owner,f.cap,iface,version(),key,new TrialGatewayConfiguration.Input(independent,"/v1/chat/completions",model));}
 @Test void isolatedFixedModelSnapshotAndModelDigestAreImmutable(){assertThrows(ApiException.class,()->save(null,"missing-model"));var r=save("trial-model","first");var cfg=(Map<?,?>)r.get("configuration");assertEquals("logical-model",cfg.get("logicalModel"));assertEquals("trial-model",cfg.get("upstreamModel"));assertFalse(encode(r).contains("private-trial-key"));assertEquals(r,save("trial-model","first"));assertThrows(ApiException.class,()->save("different-model","first"));var invocation=new TrialInvocation(f.catalog,new TrialPermissions(f.catalog,f.db),null);
  var permit=Map.<String,Object>of("trialGatewayRevisionId",r.get("revisionId"));
  invocation.modelBody(f.owner,permit,"{\"model\":\"logical-model\"}".getBytes(),false);
  assertThrows(ApiException.class,()->invocation.modelBody(f.owner,permit,"{\"model\":\"trial-model\"}".getBytes(),false));
  assertThrows(ApiException.class,()->invocation.modelBody(f.owner,permit,"{}".getBytes(),false));
  assertThrows(ApiException.class,()->invocation.modelBody(f.owner,permit,"invalid".getBytes(),false));
 }

 @Test void deployedModelUpstreamCanBeReusedForTrial(){
  var target=targets.configure(f.owner,f.cap,iface,version(),"formal-pool-target",
    new TrialGatewayConfiguration.Input(f.trial,"/v1/chat/completions","formal-model-a"));
  var config=(Map<?,?>)target.get("configuration");
  assertEquals(f.trial,config.get("upstreamId"));
  assertEquals("formal-model-a",config.get("upstreamModel"));
 }
 @Test void mapperOnlyTargetsTrialRouteAndFormalSnapshotStaysUnchanged(){var r=save("trial-model","map");String target=(String)r.get("revisionId");long v=version();var op=targets.prepare(f.owner,f.cap,iface,target,v,"prepare-map");var job=f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",op.get("operationId"));var context=f.catalog.vault.decrypt((String)job.get("encrypted_context"),(String)job.get("id"));assertTrue(context.contains("/v1/chat/completions"));var api=f.new Native();api.aiProxyPluginUrl="http://plugins.internal/plugins/ai-proxy/2.0.3/plugin.wasm";new TrialGatewayNative(api).prepare(job,()->{});String name="platform-ai-proxy-"+api.hashing.digest(List.of("trial-model",iface)).substring(0,32);api.connection.scope(api.wasm+name,"GET");var spec=api.map(api.resources.get(api.wasm+name).get("spec"));assertEquals(true,spec.get("defaultConfigDisable"));var rule=api.map(((List<?>)spec.get("matchRules")).getFirst());assertEquals(List.of(api.name("platform-probe-trial-",iface)),rule.get("ingress"));var provider=api.map(api.map(rule.get("config")).get("provider"));assertEquals(Map.of("logical-model","trial-model"),provider.get("modelMapping"));assertNotEquals(name,new AiPoolNative(api).plugin(job,entry));assertEquals("formal-model-a",entry.aiRouting().deployments().getFirst().upstreamModel());assertFalse(api.resources.containsKey(api.ingress+api.stable(entry)));}
}
