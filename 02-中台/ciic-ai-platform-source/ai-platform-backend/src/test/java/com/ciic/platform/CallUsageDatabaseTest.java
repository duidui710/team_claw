package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class CallUsageDatabaseTest {
 JdbcTemplate db;TransactionTemplate tx;CallRecordService service;
 String app=KeyVault.id("app"),other=KeyVault.id("app"),owner=KeyVault.id("user"),collab=KeyVault.id("user"),stranger=KeyVault.id("user"),admin=KeyVault.id("user"),call=KeyVault.id("call");
 final JsonMapper json=JsonMapper.builder().build();
 @BeforeEach void setup(){
  var ds=CallRecordDatabaseFixture.create();db=new JdbcTemplate(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
  var vault=new KeyVault("a".repeat(64),"b".repeat(64));service=new CallRecordService(db,vault,new CallContents(db,new SqlCallContentStore(db,vault)));
  for(String user:List.of(owner,collab,stranger,admin))db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,?)",user,user,"no-login",user.equals(admin)?"PLATFORM_ADMIN":"USER");
  for(String id:List.of(app,other))db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,?)",id,owner,"usage fixture");db.update("INSERT INTO application_member(app_id,user_id) VALUES(?,?)",app,collab);
  ingest(event("START",app,4,null,null));
 }
 CallController.Event event(String type,String scope,Integer schema,String status,Map<String,Object> usage){return new CallController.Event(KeyVault.id("event"),call,type,scope,null,"model-fixture","FORMAL",null,"session",null,"2026-10-10T00:00:00Z",status,"FINAL".equals(type)?503:null,usage,Map.of("configurationRevisionId","config-v1","revisionId","route-v1"),null,"FINAL".equals(type)?"MISSING":null,schema,null,null,"FULL_ORIGINAL");}
 Map<String,Object> ingest(CallController.Event e){return tx.execute(s->service.ingest(e));}
 Map<String,Object> measured(int input,int output,int total){return new LinkedHashMap<>(Map.of("state","MEASURED","protocol","OPENAI_CHAT_V1","extractorVersion",1,"inputTokens",input,"outputTokens",output,"totalTokens",total));}
 Map<String,Object> pending(){var m=measured(0,0,0);m.put("state","PENDING_USAGE");for(String k:List.of("inputTokens","outputTokens","totalTokens"))m.put(k,null);return m;}
 void finish(String state){ingest(event("FINAL",app,4,state,null));}
 @Test void actualFailedUsagePersistsAndReplaysWithoutChangingFinal(){
  var finalEvent=event("FINAL",app,4,"UPSTREAM_ERROR",null);ingest(finalEvent);String digest=db.queryForObject("SELECT digest FROM call_event WHERE event_id=?",String.class,finalEvent.eventId());
  var usageEvent=event("USAGE",app,5,null,measured(7,3,10));ingest(usageEvent);assertEquals(true,ingest(usageEvent).get("duplicate"));assertEquals(true,ingest(finalEvent).get("duplicate"));
  assertEquals(digest,db.queryForObject("SELECT digest FROM call_event WHERE event_id=?",String.class,finalEvent.eventId()));assertEquals("UPSTREAM_ERROR",service.detail(owner,call).get("status"));assertTrue(service.detail(owner,call).get("usage").toString().contains("MEASURED"));
  assertEquals(10,json.readValue(service.detail(owner,call).get("usage").toString(),Map.class).get("totalTokens"));
 }
 @Test void usageBeforeFinalRollsBackEventAndCanRetry(){var e=event("USAGE",app,5,null,measured(7,3,10));assertEquals("FINAL_REQUIRED",assertThrows(ApiException.class,()->ingest(e)).code);assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM call_event WHERE event_id=?",Integer.class,e.eventId()));finish("SUCCEEDED");assertEquals(true,ingest(e).get("persisted"));}
 @Test void zeroAndPendingRemainDistinctIncludingCancellation(){finish("CANCELLED");ingest(event("USAGE",app,5,null,pending()));assertEquals("PENDING_USAGE",json.readValue(service.detail(owner,call).get("usage").toString(),Map.class).get("state"));assertNull(json.readValue(service.detail(owner,call).get("usage").toString(),Map.class).get("totalTokens"));}
 @Test void explicitZeroIsMeasured(){finish("SUCCEEDED");ingest(event("USAGE",app,5,null,measured(0,0,0)));assertEquals(0,json.readValue(service.detail(owner,call).get("usage").toString(),Map.class).get("totalTokens"));}
 @Test void immutableFactRejectsSecondValueAndInvalidCounts(){finish("SUCCEEDED");for(Map<String,Object> bad:List.of(measured(7,3,11),measured(-1,3,2))){assertEquals(422,assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,bad))).status);}var fraction=measured(7,3,10);fraction.put("inputTokens",7.0);assertEquals(422,assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,fraction))).status);ingest(event("USAGE",app,5,null,measured(7,3,10)));assertEquals("USAGE_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,measured(7,4,11)))).code);}
 @Test void ownershipAndVisibilityUseExistingBoundary(){finish("SUCCEEDED");assertEquals("IDENTITY_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",other,5,null,measured(7,3,10)))).code);ingest(event("USAGE",app,5,null,measured(7,3,10)));for(String user:List.of(owner,collab,admin))assertNotNull(service.detail(user,call).get("usage"));assertEquals(404,assertThrows(ApiException.class,()->service.detail(stranger,call)).status);db.update("DELETE FROM application_member WHERE app_id=? AND user_id=?",app,collab);assertEquals(404,assertThrows(ApiException.class,()->service.detail(collab,call)).status);}
 @Test void schemaCannotChangeOldFinalOrAdmitUsageWithoutVersion(){finish("SUCCEEDED");assertEquals(422,assertThrows(ApiException.class,()->ingest(event("USAGE",app,4,null,measured(7,3,10)))).status);assertEquals(422,assertThrows(ApiException.class,()->ingest(event("FINAL",app,5,"SUCCEEDED",null))).status);}
 @Test void lateFactPreservesPendingEventAndCannotRevertActualUsage(){finish("CANCELLED");var pending=event("USAGE",app,5,null,pending());ingest(pending);var actual=event("USAGE",app,5,null,measured(7,3,10));ingest(actual);assertEquals(true,ingest(pending).get("duplicate"));assertEquals(10,json.readValue(service.detail(owner,call).get("usage").toString(),Map.class).get("totalTokens"));assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM call_usage_fact WHERE call_id=?",Integer.class,call));assertTrue(db.queryForObject("SELECT fact_json FROM call_usage_fact WHERE call_id=? AND event_id=?",String.class,call,pending.eventId()).contains("PENDING_USAGE"));assertEquals("USAGE_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,pending()))).code);}
 Map<String,Object> cached(Integer count){var u=measured(7,3,10);u.put("protocol","OPENAI_CHAT_V2");u.put("extractorVersion",2);u.put("cacheState",count==null?"UNKNOWN":"MEASURED");u.put("cachedInputTokens",count);u.put("uncachedInputTokens",count==null?null:7-count);return u;}
 @Test void cachedFactEnrichesLegacyTotalsWithoutChangingOriginalFacts(){finish("SUCCEEDED");var legacy=event("USAGE",app,5,null,measured(7,3,10));ingest(legacy);var unknown=event("USAGE",app,5,null,cached(null));ingest(unknown);var actual=event("USAGE",app,5,null,cached(4));ingest(actual);assertEquals(true,ingest(legacy).get("duplicate"));assertEquals(true,ingest(unknown).get("duplicate"));var current=json.readValue(service.detail(owner,call).get("usage").toString(),Map.class);assertEquals(4,current.get("cachedInputTokens"));assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM call_usage_fact WHERE call_id=?",Integer.class,call));assertEquals("USAGE_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,cached(5)))).code);assertEquals("USAGE_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,measured(7,3,10)))).code);}
 @Test void cachedFactRejectsInvalidSplitAndStateWithoutLosingMeasuredZero(){finish("SUCCEEDED");for(Map<String,Object> bad:List.of(cached(-1),cached(8))){assertEquals(422,assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,bad))).status);}var bad=cached(4);bad.put("cacheState","UNKNOWN");assertEquals(422,assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,bad))).status);ingest(event("USAGE",app,5,null,cached(0)));assertEquals(0,json.readValue(service.detail(owner,call).get("usage").toString(),Map.class).get("cachedInputTokens"));}
 Map<String,Object> responseHit(){var u=pending();u.put("protocol","GATEWAY_RESPONSE_CACHE_V1");u.put("state","MODEL_NOT_CALLED");u.put("responseCacheStatus","HIT");return u;}
 @Test void responseCacheHitIsImmutableAndSeparateFromUpstreamUsage(){assertEquals("INVALID_CACHE_CONTEXT",assertThrows(ApiException.class,()->ingest(event("FINAL",app,4,"SUCCEEDED",responseHit()))).code);finish("SUCCEEDED");db.update("UPDATE call_record SET http_status=200 WHERE call_id=?",call);var e=event("USAGE",app,5,null,responseHit());ingest(e);assertEquals(true,ingest(e).get("duplicate"));assertEquals("USAGE_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,measured(7,3,10)))).code);var bad=responseHit();bad.put("totalTokens",10);assertEquals(422,assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,bad))).status);}
 @Test void responseCacheCannotOverrideFailedOrMeasuredCall(){finish("UPSTREAM_ERROR");assertEquals("INVALID_CACHE_CONTEXT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,responseHit()))).code);db.update("UPDATE call_record SET http_status=200 WHERE call_id=?",call);ingest(event("USAGE",app,5,null,measured(7,3,10)));assertEquals("USAGE_CONFLICT",assertThrows(ApiException.class,()->ingest(event("USAGE",app,5,null,responseHit()))).code);}
 @Test void finalUpstreamFactsPersistAndCannotBeGuessedAtStart(){
  var meta=Map.<String,Object>of("configurationRevisionId","config-v1","revisionId","route-v1","upstreamCluster","outbound|18883||platform-ai-test.dns","responseCodeDetails","upstream_reset_after_response_started","upstreamAttempts",1);
  var finalEvent=new CallController.Event(KeyVault.id("event"),call,"FINAL",app,null,"model-fixture","FORMAL",null,"session",null,"2026-10-10T00:00:00Z","INCOMPLETE",200,null,meta,null,"MISSING",4,null,null,"FULL_ORIGINAL");
  ingest(finalEvent);var stored=json.readValue(db.queryForObject("SELECT metadata_json FROM call_record WHERE call_id=?",String.class,call),Map.class);
  assertEquals("outbound|18883||platform-ai-test.dns",stored.get("upstreamCluster"));assertEquals(1,((Number)stored.get("upstreamAttempts")).intValue());assertEquals("upstream_reset_after_response_started",stored.get("responseCodeDetails"));assertFalse(stored.containsKey("deploymentId"));
 }

 @Test void completedCallWithoutPlatformAppMustMatchRegisteredNativeIdentity(){
  String cap="nativecap_"+UUID.randomUUID().toString().replace("-","");
  String name="native-model-"+cap.substring("nativecap_".length());
  db.update("INSERT INTO capability(id,owner_id,name,type,visibility,status) VALUES(?,?,?,'MODEL','PLATFORM','PUBLISHED')",cap,admin,name);
  db.update("INSERT INTO native_capability_business_identity(capability_id,route_kind,route_name,route_uid) VALUES(?,'ai-routes',?,'uid-test')",cap,name);
  var profile=NativeCaptureIdentity.forCapability(db,new KeyVault("a".repeat(64),"b".repeat(64)),cap);
  String iface=profile.get("interfaceId").toString();
  String cid=KeyVault.id("call");
  Map<String,Object> meta=Map.of("configurationRevisionId",profile.get("revisionId"));
  var bad=new CallController.Event(KeyVault.id("event"),cid,"START",null,cap,iface,"FORMAL",null,null,null,"2026-10-10T00:00:00Z",null,null,null,Map.of("configurationRevisionId","wrong"),null,null,4,null,null,"FULL_ORIGINAL");
  assertEquals("NATIVE_CAPTURE_IDENTITY_INVALID",assertThrows(ApiException.class,()->ingest(bad)).code);
  ingest(new CallController.Event(KeyVault.id("event"),cid,"START",null,cap,iface,"FORMAL",null,null,null,"2026-10-10T00:00:00Z",null,null,null,meta,null,null,4,null,null,"FULL_ORIGINAL"));
  ingest(new CallController.Event(KeyVault.id("event"),cid,"FINAL",null,cap,iface,"FORMAL",null,null,null,"2026-10-10T00:00:00Z","SUCCEEDED",200,null,meta,null,"MISSING",4,null,null,"FULL_ORIGINAL"));
  ingest(new CallController.Event(KeyVault.id("event"),cid,"USAGE",null,cap,iface,"FORMAL",null,null,null,"2026-10-10T00:00:00Z",null,null,measured(7,3,10),meta,null,null,5,null,null,"FULL_ORIGINAL"));
  var received=service.detail(admin,cid);
  assertNull(received.get("applicationId"));assertEquals("SUCCEEDED",received.get("status"));assertNotNull(received.get("usage"));
  assertEquals(404,assertThrows(ApiException.class,()->service.detail(owner,cid)).status);
 }
}
