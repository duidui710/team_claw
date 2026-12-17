package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

/** Real SQL fault/recovery evidence for the existing reconciler; no simulated terminal facts. */
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class CallReconciliationDatabaseTest {
 CallUsageDatabaseTest f;
 @BeforeEach void setup(){f=new CallUsageDatabaseTest();f.setup();}
 void stale(){f.db.update("UPDATE call_record SET last_event_at=TIMESTAMPADD(SECOND,-3601,CURRENT_TIMESTAMP(6)) WHERE call_id=?",f.call);}
 void reconcile(){new CallReconciliationWorker(f.db,3600).tick();}
 CallController.Event content(String type,CallContents.Part part,List<CallContents.Manifest> manifests){return new FourViewOriginalDatabaseTest().event(f,type,part,manifests);}
 CallContents.Part part(int sequence,byte[] bytes){return new CallContents.Part("request","BODY","REQUEST_CLIENT","application/json",sequence,Base64.getEncoder().encodeToString(bytes),CallContents.sha(bytes),false);}
 CallContents contents(){return new CallContents(f.db,new SqlCallContentStore(f.db,new KeyVault("a".repeat(64),"b".repeat(64))));}

 @Test void missingTerminalBecomesVisibleWithoutInventingUsageOrDeletingOriginal(){
  byte[] bytes="{\"file\":\"YWJjYWJj\"}".getBytes(StandardCharsets.UTF_8);
  f.ingest(content("BODY_PART",part(0,bytes),null));
  String encrypted=f.db.queryForObject("SELECT encrypted_value FROM call_content_chunk WHERE call_id=? AND content_id='request' AND sequence_no=0",String.class,f.call);
  stale();reconcile();reconcile();
  var call=f.service.detail(f.owner,f.call);
  assertEquals("INCOMPLETE",call.get("status"));assertEquals("PARTIAL",call.get("captureState"));assertNull(call.get("usage"));
  assertFalse(f.db.queryForObject("SELECT final_received FROM call_record WHERE call_id=?",Boolean.class,f.call));
  assertEquals(encrypted,f.db.queryForObject("SELECT encrypted_value FROM call_content_chunk WHERE call_id=? AND content_id='request' AND sequence_no=0",String.class,f.call));
  assertArrayEquals(bytes,Base64.getDecoder().decode(contents().chunk(f.owner,f.call,"request",0).get("dataBase64").toString()));
  assertEquals(404,assertThrows(ApiException.class,()->contents().chunk(f.stranger,f.call,"request",0)).status);
 }

 @Test void realLateFinalAndLastChunkRepairCompletenessAndPreserveActualUsage(){
  byte[] first="{\"file\":\"".getBytes(StandardCharsets.UTF_8),last="YWJj\"}".getBytes(StandardCharsets.UTF_8);
  byte[] all=new byte[first.length+last.length];System.arraycopy(first,0,all,0,first.length);System.arraycopy(last,0,all,first.length,last.length);
  f.ingest(content("BODY_PART",part(0,first),null));stale();reconcile();
  var terminal=content("FINAL",null,List.of(new CallContents.Manifest("request","BODY","REQUEST_CLIENT","application/json",2,(long)all.length,CallContents.sha(all))));
  f.ingest(terminal);assertEquals("SUCCEEDED",f.service.detail(f.owner,f.call).get("status"));assertEquals("PARTIAL",f.service.detail(f.owner,f.call).get("captureState"));
  var late=content("BODY_PART",part(1,last),null);f.ingest(late);assertEquals(true,f.ingest(late).get("duplicate"));
  f.ingest(f.event("USAGE",f.app,5,null,f.measured(7,3,10)));assertEquals(true,f.ingest(terminal).get("duplicate"));
  assertEquals("COMPLETE",f.service.detail(f.owner,f.call).get("captureState"));assertEquals("COMPLETE",contents().describe(f.collab,f.call,"request").get("state"));
  assertEquals(10,f.json.readValue(f.service.detail(f.admin,f.call).get("usage").toString(),Map.class).get("totalTokens"));
  byte[] restored=new byte[all.length];int offset=0;for(int n=0;n<2;n++){byte[] chunk=Base64.getDecoder().decode(contents().chunk(f.owner,f.call,"request",n).get("dataBase64").toString());System.arraycopy(chunk,0,restored,offset,chunk.length);offset+=chunk.length;}assertArrayEquals(all,restored);
 }

 @Test void durablePrefixAndLateTerminalUseRealStatesAndChargeOnce(){
  f.call=KeyVault.id("call");
  f.ingest(new CallController.Event(KeyVault.id("event"),f.call,"START",f.app,null,"model-fixture","FORMAL",null,"session",null,"2026-10-10T00:00:00Z",null,null,null,Map.of("configurationRevisionId","config-v1","revisionId","route-v1","durableCapture",true),null,null,4,null,null,"FULL_ORIGINAL"));
  byte[] bytes="fixture-persisted-bytes".getBytes(StandardCharsets.UTF_8);
  f.ingest(content("BODY_PART",part(0,bytes),null));
  var prefix=content("CAPTURE_PREFIX",null,null);
  f.ingest(prefix);assertEquals(true,f.ingest(prefix).get("duplicate"));
  assertEquals("IN_PROGRESS",f.service.detail(f.owner,f.call).get("status"));
  stale();reconcile();
  var partial=f.service.detail(f.owner,f.call);
  assertEquals("INCOMPLETE",partial.get("status"));assertEquals("PERSISTED_PREFIX",partial.get("captureState"));assertNull(partial.get("usage"));
  assertArrayEquals(bytes,Base64.getDecoder().decode(contents().chunk(f.owner,f.call,"request",0).get("dataBase64").toString()));
  var finalEvent=content("FINAL",null,List.of(new CallContents.Manifest("request","BODY","REQUEST_CLIENT","application/json",1,(long)bytes.length,CallContents.sha(bytes))));
  f.ingest(content("BODY_PART",part(0,bytes),null)); // Same part in complete replay, with a different event id.
  f.ingest(finalEvent);assertEquals(true,f.ingest(finalEvent).get("duplicate"));
  var usage=f.event("USAGE",f.app,5,null,f.measured(7,3,10));
  f.ingest(usage);assertEquals(true,f.ingest(usage).get("duplicate"));
  var complete=f.service.detail(f.owner,f.call);
  assertEquals("SUCCEEDED",complete.get("status"));assertEquals("COMPLETE",complete.get("captureState"));
  assertEquals(10,f.json.readValue(complete.get("usage").toString(),Map.class).get("totalTokens"));
 }

 @Test void recentCallsAndConfirmedTerminalFactsAreNotOverwritten(){
  reconcile();assertEquals("IN_PROGRESS",f.service.detail(f.owner,f.call).get("status"));
  f.finish("UPSTREAM_ERROR");f.ingest(f.event("USAGE",f.app,5,null,f.measured(7,3,10)));stale();reconcile();
  assertEquals("UPSTREAM_ERROR",f.service.detail(f.owner,f.call).get("status"));assertTrue(f.db.queryForObject("SELECT final_received FROM call_record WHERE call_id=?",Boolean.class,f.call));
  assertEquals(10,f.json.readValue(f.service.detail(f.owner,f.call).get("usage").toString(),Map.class).get("totalTokens"));
 }
}
