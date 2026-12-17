package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST", matches="true")
class AiCallDeploymentDatabaseTest {
 JdbcTemplate db;
 final String owner=KeyVault.id("user"), app=KeyVault.id("app"), call=KeyVault.id("call");
 @BeforeEach void setup(){
  db=new JdbcTemplate(CallRecordDatabaseFixture.create());
  db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",owner,owner,"no-login");
 }
 String cap=KeyVault.id("cap"),rev=KeyVault.id("revision");
 Snapshot snapshot(String model){return new Snapshot(List.of(new Interface("interface_history","chat","/history",CapturePlans.Protocol.MODEL,null,null,null,new AiRouting("logical",List.of(new AiDeployment("a","upstream_a","/v1/chat/completions",model,100))))));}
 void seed(){db.update("INSERT INTO capability(id,owner_id,name,type,visibility,status,active_revision_id) VALUES(?,?,?,'MODEL','PLATFORM','PUBLISHED',?)",cap,owner,"history fixture",rev);db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json) VALUES(?,?,1,'RELEASED',?)",rev,cap,encode(snapshot("old-model")));}
 Map<String,Object> facts(String revision){return new LinkedHashMap<>(Map.of("revisionId",revision,"upstreamCluster","outbound|18883||"+AiCallDeployment.service(rev,"interface_history","a")+".dns","upstreamAttempts",1));}
 CallController.Event context(String capability){return new CallController.Event(KeyVault.id("event"),call,"FINAL",app,capability,"interface_history","FORMAL",null,"session",null,"2026-10-10T00:00:00Z","SUCCEEDED",200,null,Map.of(),null,"MISSING",4,null,null,"FULL_ORIGINAL");}
 @Test void historicalFrozenSnapshotSurvivesCurrentRevisionChange(){seed();var newer=KeyVault.id("revision");db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json) VALUES(?,?,2,'RELEASED',?)",newer,cap,encode(snapshot("new-model")));db.update("UPDATE capability SET active_revision_id=? WHERE id=?",newer,cap);var facts=facts(rev);AiCallDeployment.resolve(db,context(cap),facts);assertEquals("MATCHED",facts.get("routingFactState"));assertEquals("old-model",facts.get("upstreamModel"));assertEquals(rev,facts.get("deploymentRevisionId"));assertEquals("a",facts.get("deploymentId"));}
 @Test void wrongCapabilityRevisionAndDraftCannotGuessDeployment(){seed();for(var pair:List.of(List.of("other-cap",rev),List.of(cap,"missing-revision"))){var f=facts(pair.get(1));AiCallDeployment.resolve(db,context(pair.get(0)),f);assertEquals("UNKNOWN",f.get("routingFactState"));assertFalse(f.containsKey("deploymentId"));}db.update("UPDATE capability_revision SET state='DRAFT' WHERE id=?",rev);var f=facts(rev);AiCallDeployment.resolve(db,context(cap),f);assertEquals("UNKNOWN",f.get("routingFactState"));}
 @Test void noUpstreamAttemptAndUnmatchedClusterDoNotClaimExecution(){seed();var f=facts(rev);f.put("upstreamAttempts",0);AiCallDeployment.resolve(db,context(cap),f);assertEquals("NOT_CALLED",f.get("routingFactState"));assertFalse(f.containsKey("deploymentId"));f=facts(rev);f.put("upstreamCluster","outbound|18883||unrelated.dns");AiCallDeployment.resolve(db,context(cap),f);assertEquals("UNKNOWN",f.get("routingFactState"));var absent=new LinkedHashMap<String,Object>();AiCallDeployment.resolve(db,context(cap),absent);assertTrue(absent.isEmpty());}
 @Test void sharedServiceNameMatchesPreviouslyPublishedCanonicalDigest(){var h=new NativeCaptureConfiguration(false,"");assertEquals("platform-ai-"+h.digest(List.of(rev,"interface_history","a")).substring(0,32),AiCallDeployment.service(rev,"interface_history","a"));}
}
