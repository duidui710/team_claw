package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class EntryProtectionDatabaseTest {
 TrialGatewayPreparationDatabaseTest f;
 @BeforeEach void setup(){f=new TrialGatewayPreparationDatabaseTest();f.setup();}
 @Test void nativeResourcesKeepSocketIdentityScopeAndExistingJournalRemoval(){
  var input=new InterfaceInput("entry","/"+f.cap,CapturePlans.Protocol.HTTP,f.trial,"/echo",new Probe("POST","{}",200,true),null,null,null,null,null,null,new IpAccess(List.of("0.0.0.0/0"),null),new RequestBlocking(List.of("blocked=1"),null,List.of("synthetic-denied"),null));
  var result=f.catalog.createRevision(f.owner,f.cap,4,"protection",List.of(input));var entry=decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,result.get("revisionId"))).interfaces().getFirst();String operation=(String)f.targets.prepare(f.owner,f.cap,f.iface,f.target,5,"prepare-protection").get("operationId");var job=f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",operation);
  var api=f.new Native();api.ipAccessPluginUrl="http://plugins.internal/plugins/ip-restriction/2.0.3/plugin.wasm";api.requestBlockingPluginUrl="http://plugins.internal/plugins/request-block/2.0.0/plugin.wasm";var adapter=new EntryProtectionNative(api);adapter.apply(job,entry,()->{});
  for(String kind:List.of("ip","block")){var resource=api.resources.get(api.wasm+adapter.name(entry,kind));api.connection.scope(api.wasm+adapter.name(entry,kind),"GET");api.connection.validateWrite(api.wasm+adapter.name(entry,kind),"PUT",encode(resource));var spec=api.map(resource.get("spec"));assertEquals(true,spec.get("defaultConfigDisable"));var rule=api.map(((List<?>)spec.get("matchRules")).getFirst());assertEquals(api.formalNames(entry),rule.get("ingress"));var cfg=api.map(rule.get("config"));if(kind.equals("ip")){assertEquals("origin-source",cfg.get("ip_source_type"));assertFalse(cfg.containsKey("ip_header_name"));}else assertFalse(cfg.containsKey("block_bodies"));}
  adapter.remove(job,entry,()->{});assertFalse(api.resources.containsKey(api.wasm+adapter.name(entry,"ip")));assertFalse(api.resources.containsKey(api.wasm+adapter.name(entry,"block")));
 }
 @Test void disabledAndInvalidArtifactNeverWrite(){var api=f.new Native();var adapter=new EntryProtectionNative(api);var entry=decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,f.revision)).interfaces().getFirst();adapter.apply(Map.of("capability_id",f.cap),entry,()->{});assertEquals(0,api.writes);var enabled=new Interface(entry.interfaceId(),entry.key(),entry.path(),entry.protocol(),entry.upstreamId(),entry.upstreamPath(),entry.probe(),null,null,null,null,null,null,new IpAccess(List.of("0.0.0.0/0"),null),null);assertThrows(ApiException.class,()->adapter.verifyConfiguration(enabled));api.ipAccessPluginUrl="http://plugins.internal/plugins/ip-restriction/latest/plugin.wasm";assertThrows(ApiException.class,()->adapter.verifyConfiguration(enabled));assertEquals(0,api.writes);}
}
