package com.ciic.platform;
import java.util.*;
import java.time.*;
import java.sql.Timestamp;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class ProviderObservationDatabaseTest {
 CallUsageDatabaseTest f;String cap;CallTrends trends;PagedQueries pages;KeyVault vault=new KeyVault("a".repeat(64),"b".repeat(64));
 @BeforeEach void setup(){f=new CallUsageDatabaseTest();f.setup();cap=KeyVault.id("cap");f.db.update("INSERT INTO capability(id,owner_id,name,type,visibility) VALUES(?,?,?,'MODEL','PLATFORM')",cap,f.stranger,"provider model");f.db.update("UPDATE call_record SET capability_id=? WHERE call_id=?",cap,f.call);trends=new CallTrends(f.db,new ResourceAccess(f.db));pages=new PagedQueries(f.db,vault,new ResourceAccess(f.db));}
 Map<String,String> query(String view){return new HashMap<>(Map.of("view",view,"startedFrom","2026-10-09T16:00:00Z","startedBefore","2026-10-10T16:00:00Z","granularity","day"));}
 long count(Map<String,Object> m,String key){return ((Number)m.get(key)).longValue();}
 @SuppressWarnings("unchecked") Map<String,Object> summary(String user,String view){return (Map<String,Object>)trends.query(user,query(view)).get("summary");}
 @Test void providerCanReadOtherAppBodyAndChunksButNeverAppKey(){
  f.db.update("UPDATE call_record SET encrypted_body=?,body_expires_at=TIMESTAMPADD(DAY,1,CURRENT_TIMESTAMP(6)) WHERE call_id=?",vault.encrypt("{\"file\":\"synthetic-base64\"}",f.call),f.call);
  assertNotNull(f.service.detail(f.stranger,f.call));assertTrue(f.service.body(f.stranger,f.call).toString().contains("synthetic-base64"));
  var content=new CallContents(f.db,new SqlCallContentStore(f.db,vault));byte[] bytes="client-original".getBytes(java.nio.charset.StandardCharsets.UTF_8);String hash=CallContents.sha(bytes);content.part(f.call,new CallContents.Part("req","BODY","REQUEST_CLIENT","text/plain",0,Base64.getEncoder().encodeToString(bytes),hash,false),Timestamp.from(Instant.now().plusSeconds(3600)),false,true);
  assertEquals(Base64.getEncoder().encodeToString(bytes),content.chunk(f.stranger,f.call,"req",0).get("dataBase64"));assertTrue(f.db.queryForObject("SELECT COUNT(*) FROM audit_event WHERE actor_id=? AND resource_id=?",Integer.class,f.stranger,f.call)>=2);
  assertEquals(404,assertThrows(ApiException.class,()->new ResourceAccess(f.db).requireView(f.stranger,f.app)).status);
 }
 @Test void transferAndDisableRevokeEveryReadImmediately(){assertEquals(1,pages.calls(f.stranger,Map.of("view","provided","capabilityId",cap)).items().size());f.db.update("UPDATE capability SET owner_id=? WHERE id=?",f.collab,cap);assertEquals(404,assertThrows(ApiException.class,()->f.service.detail(f.stranger,f.call)).status);assertEquals(0,count(summary(f.stranger,"provided"),"calls"));f.db.update("UPDATE platform_user SET status='DISABLED' WHERE id=?",f.collab);assertEquals(404,assertThrows(ApiException.class,()->f.service.detail(f.collab,f.call)).status);assertEquals(403,assertThrows(ApiException.class,()->trends.query(f.collab,query("provided"))).status);}
 @Test void explicitUsingAndProvidingAreDifferentAndAllRequiresAdmin(){assertEquals(0,count(summary(f.stranger,"used"),"calls"));assertEquals(1,count(summary(f.stranger,"provided"),"calls"));assertEquals(1,count(summary(f.owner,"used"),"calls"));assertEquals(0,count(summary(f.owner,"provided"),"calls"));assertEquals(403,assertThrows(ApiException.class,()->trends.query(f.stranger,query("all"))).status);assertEquals(403,assertThrows(ApiException.class,()->pages.calls(f.stranger,Map.of("view","all"))).status);}
 @Test void timezoneBucketsAreHalfOpenAndUnknownIsNotZero(){f.db.update("UPDATE call_record SET started_at='2026-10-09 16:00:00',status='CANCELLED' WHERE call_id=?",f.call);var result=trends.query(f.stranger,query("provided"));var m=(Map<?,?>)result.get("summary");assertEquals(1L,m.get("calls"));assertNull(m.get("totalTokens"));assertEquals(1L,m.get("unknownUsageCalls"));assertEquals(1L,m.get("pendingCostCalls"));assertEquals("2026-10-10",((Map<?,?>)((List<?>)result.get("buckets")).getFirst()).get("bucket"));f.db.update("UPDATE call_record SET started_at='2026-10-10 16:00:00' WHERE call_id=?",f.call);assertEquals(0,count(summary(f.stranger,"provided"),"calls"));assertNull(summary(f.stranger,"provided").get("successRate"));}
 @Test void latestCalculationOnlyAndFailedActualUsageStillCount(){f.db.update("UPDATE call_record SET status='UPSTREAM_ERROR',usage_json=? WHERE call_id=?",f.json.writeValueAsString(f.measured(7,3,10)),f.call);for(int v=1;v<=2;v++)f.db.update("INSERT INTO usage_cost(call_id,calculation_version,currency,amount,state,fact_digest,reason) VALUES(?,?,'CNY',?,'CALCULATED',?,'INITIAL')",f.call,v,new BigDecimal(v),"d".repeat(64));var m=summary(f.stranger,"provided");assertEquals(1,count(m,"calls"));assertEquals(10,count(m,"totalTokens"));assertEquals(0,new BigDecimal(m.get("confirmedCost").toString()).compareTo(new BigDecimal("2")));assertEquals(0,count(m,"pendingCostCalls"));assertEquals(1,count(m,"failed"));}
 @Test void currencyAndTrialsNeverBecomeFormalCharges(){f.db.update("INSERT INTO usage_cost(call_id,calculation_version,currency,amount,state,fact_digest,reason) VALUES(?,1,'USD',5,'CALCULATED',?,'INITIAL')",f.call,"d".repeat(64));var m=summary(f.stranger,"provided");assertEquals(1,count(m,"otherCurrencyCalls"));assertEquals(0,new BigDecimal(m.get("confirmedCost").toString()).signum());f.db.update("UPDATE call_record SET source='TRIAL',user_id=? WHERE call_id=?",f.owner,f.call);f.db.update("UPDATE usage_cost SET amount=NULL,state='EXCLUDED_TRIAL',currency='CNY',estimate_state='CALCULATED',estimate_amount=3 WHERE call_id=?",f.call);m=summary(f.stranger,"provided");assertEquals(0,new BigDecimal(m.get("confirmedCost").toString()).signum());assertEquals(0,count(m,"pendingCostCalls"));assertEquals(0,new BigDecimal(m.get("trialEstimate").toString()).compareTo(new BigDecimal("3")));}
 @Test void suppliedFiltersCannotBroadenProviderScopeAndBoundsAreValidated(){var q=query("provided");q.put("capabilityId",KeyVault.id("cap"));assertEquals(0,count((Map<String,Object>)trends.query(f.stranger,q).get("summary"),"calls"));q=query("provided");q.put("timezone","UTC");var invalid=q;assertEquals(422,assertThrows(ApiException.class,()->trends.query(f.stranger,invalid)).status);assertEquals(422,assertThrows(ApiException.class,()->trends.query(f.stranger,Map.of("view","provided"))).status);}
 @Test void performanceUsesMeasuredGatewayDurationAndKeepsHttpAndModelSeparate(){
  var timing=Map.of("durationMs",600,"firstBodyMs",40,"firstOutputMs",120,"outputSpanMs",350,"responseBytes",123);
  f.db.update("UPDATE call_record SET status='SUCCEEDED',metadata_json=?,usage_json=? WHERE call_id=?",
      f.json.writeValueAsString(timing),f.json.writeValueAsString(f.measured(12,8,20)),f.call);
  var model=summary(f.stranger,"provided");
  assertEquals(120,((Number)model.get("modelAverageFirstOutputMs")).intValue());
  assertEquals(1,count(model,"modelFirstOutputSamples"));
  assertEquals(20,((Number)model.get("modelPostFirstTokenRate")).intValue());
  assertEquals(1,count(model,"modelRateSamples"));
  assertNull(model.get("httpAverageDurationMs"));
  var row=pages.calls(f.stranger,Map.of("view","provided","callId",f.call)).items().getFirst();
  assertEquals("MODEL",row.get("capabilityType"));
  assertEquals(timing,f.json.readValue(row.get("performance").toString(),Map.class));
  assertEquals(row.get("sessionKey"),f.service.detail(f.stranger,f.call).get("sessionKey"));
  f.db.update("UPDATE call_record SET metadata_json=? WHERE call_id=?",
      f.json.writeValueAsString(Map.of("durationMs",600,"firstBodyMs",40)),f.call);
  var nonstream=summary(f.stranger,"provided");
  assertNull(nonstream.get("modelAverageFirstOutputMs"));
  assertNull(nonstream.get("modelPostFirstTokenRate"));
  f.db.update("UPDATE capability SET type='HTTP' WHERE id=?",cap);
  f.db.update("UPDATE call_record SET usage_json=NULL WHERE call_id=?",f.call);
  var http=summary(f.stranger,"provided");
  assertEquals(600,((Number)http.get("httpAverageDurationMs")).intValue());
  assertEquals(1,count(http,"httpDurationSamples"));
  assertNull(http.get("modelPostFirstTokenRate"));
  f.db.update("UPDATE call_record SET metadata_json='{}',finished_at=TIMESTAMPADD(SECOND,1,started_at) WHERE call_id=?",f.call);
  assertNull(summary(f.stranger,"provided").get("httpAverageDurationMs"));
 }
}
