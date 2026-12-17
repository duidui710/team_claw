package com.ciic.platform;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** SQL-only metadata aggregation. No body reads, and no truncated-row totals. */
@Service
public class CallTrends {
 private final JdbcTemplate db;private final ResourceAccess access;
 private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
 private static final String USAGE="JSON_UNQUOTE(JSON_EXTRACT(c.usage_json,'$.state'))";
 private static final String HIT=USAGE+"='MODEL_NOT_CALLED'";
 private static final String MEASURED=USAGE+"='MEASURED'";
 private static final String CONTRACT="NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.usage_json,'$.interfaceProtocol')),'null')";
 private static final String LEGACY_MODEL="(cap.type='MODEL' OR "+USAGE+" IN ('MEASURED','PENDING_USAGE','MODEL_NOT_CALLED'))";
 private static final String OBSERVED_MODEL="JSON_UNQUOTE(JSON_EXTRACT(c.metadata_json,'$.protocol'))='MODEL'";
 private static final String MODEL="(CASE WHEN c.capture_state='NOT_REQUESTED' THEN "+OBSERVED_MODEL+" WHEN "+CONTRACT+" IS NULL THEN "+LEGACY_MODEL+
     " ELSE "+CONTRACT+" NOT IN ('HTTP','OCR','MCP_STREAMABLE_HTTP') END)";
 private static final String MODEL_STREAM="(CASE WHEN c.capture_state='NOT_REQUESTED' THEN "+OBSERVED_MODEL+" WHEN "+CONTRACT+" IS NULL THEN "+LEGACY_MODEL+
     " ELSE "+CONTRACT+" IN ('OPENAI_RESPONSES','OPENAI_REALTIME') END)";
 private static final String EXPECTS_TOKENS="(CASE WHEN c.capture_state='NOT_REQUESTED' THEN JSON_EXTRACT(c.metadata_json,'$.reportsTokens') = TRUE WHEN "+CONTRACT+" IS NULL THEN "+LEGACY_MODEL+
     " ELSE "+CONTRACT+" IN ('OPENAI_RESPONSES','OPENAI_EMBEDDINGS','OPENAI_REALTIME') END)";
 private static final String TOTAL_TOKENS="JSON_EXTRACT(c.usage_json,'$.totalTokens')";
 private static final String CONFIRMED_TOKENS="("+MEASURED+" AND JSON_TYPE("+TOTAL_TOKENS+")='INTEGER')";
 private static final String DURATION=timing("durationMs");
 private static final String FIRST_OUTPUT=timing("firstOutputMs");
 private static final String OUTPUT_SPAN=timing("outputSpanMs");
 private static final String HTTP_TIMED="c.status='SUCCEEDED' AND (CASE WHEN "+CONTRACT+
     " IS NULL AND c.capture_state='NOT_REQUESTED' THEN JSON_UNQUOTE(JSON_EXTRACT(c.metadata_json,'$.protocol'))='HTTP' WHEN "+CONTRACT+" IS NULL THEN cap.type IN ('HTTP','OCR','WORKFLOW') AND COALESCE("+USAGE+
     ",'') NOT IN ('MEASURED','PENDING_USAGE','MODEL_NOT_CALLED') ELSE "+CONTRACT+
     " IN ('HTTP','OCR') END) AND "+DURATION+" BETWEEN 0 AND 86400000";
 private static final String OUTPUT_TOKENS="CAST(JSON_UNQUOTE(JSON_EXTRACT(c.usage_json,'$.outputTokens')) AS DECIMAL(24,0))";
 private static final String MODEL_FIRST="c.status='SUCCEEDED' AND "+MODEL_STREAM+" AND COALESCE("+USAGE+",'') <> 'MODEL_NOT_CALLED'"
     +" AND "+DURATION+" BETWEEN 0 AND 86400000 AND "+FIRST_OUTPUT+" BETWEEN 0 AND "+DURATION;
 private static final String MODEL_TIMED=MODEL_FIRST+" AND "+MEASURED+" AND "+OUTPUT_TOKENS+">1"
     +" AND "+OUTPUT_SPAN+" BETWEEN 1 AND ("+DURATION+" - "+FIRST_OUTPUT+")";
 CallTrends(JdbcTemplate db,ResourceAccess access){this.db=db;this.access=access;}
 static ApiException invalid(){return new ApiException(422,"INVALID_QUERY","趋势范围、粒度、时区或筛选参数无效");}
 private static String sum(String predicate,String alias){return "SUM(CASE WHEN "+predicate+" THEN 1 ELSE 0 END) AS "+alias;}
 private static String timing(String key){
  String field="JSON_EXTRACT(c.metadata_json,'$."+key+"')";
  return "(CASE WHEN JSON_TYPE("+field+")='INTEGER' THEN CAST(JSON_UNQUOTE("+field+") AS DECIMAL(20,0)) END)";
 }
 @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
 public Map<String,Object> query(String actor,Map<String,String> q){
  if(db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE'",Integer.class,actor)==0)throw new ApiException(403,"FORBIDDEN","账户不可用");
  if(!Set.of("view","applicationId","capabilityId","interfaceId","source","startedFrom","startedBefore","granularity","timezone","currency").containsAll(q.keySet())||q.values().stream().anyMatch(v->v==null||v.isBlank()||v.length()>256))throw invalid();
  String view=q.getOrDefault("view","used"),granularity=q.getOrDefault("granularity","day"),currency=q.getOrDefault("currency","CNY");
  if(!Set.of("used","provided","all").contains(view)||!Set.of("hour","day").contains(granularity)||!"Asia/Shanghai".equals(q.getOrDefault("timezone","Asia/Shanghai"))||!currency.matches("[A-Z]{3}"))throw invalid();
  if(view.equals("all")&&!access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","需要管理员权限");
  Instant from,before;try{from=Instant.parse(q.get("startedFrom"));before=Instant.parse(q.get("startedBefore"));}catch(Exception e){throw invalid();}
  if(from.isBefore(Instant.EPOCH)||!before.isAfter(from)||Duration.between(from,before).compareTo(Duration.ofDays(31))>0||before.isAfter(Instant.now().plusSeconds(60))||granularity.equals("hour")&&Duration.between(from,before).compareTo(Duration.ofDays(7))>0)throw invalid();
  var args=new ArrayList<Object>(List.of(actor,Timestamp.from(from),Timestamp.from(before)));
  var where=new StringBuilder(CallAccess.forView(view)+" AND c.started_at>=? AND c.started_at<?");
  for(var field:Map.of("applicationId","app_id","capabilityId","capability_id","interfaceId","interface_id").entrySet()){
   if(!q.containsKey(field.getKey()))continue;
   if(!q.get(field.getKey()).matches("[A-Za-z0-9_-]{1,64}"))throw invalid();
   where.append(" AND c.").append(field.getValue()).append("=?");args.add(q.get(field.getKey()));
  }
  if(q.containsKey("source")){if(!Set.of("FORMAL","TRIAL").contains(q.get("source")))throw invalid();where.append(" AND c.source=?");args.add(q.get("source"));}
  // Cache hits may have no price/currency; they are confirmed zero-cost in any selected currency.
  String confirmed="c.source='FORMAL' AND (k.state='CACHE_HIT' OR (k.amount IS NOT NULL AND k.currency='"+currency+"'))";
  String pending="c.source='FORMAL' AND c.capture_state<>'NOT_REQUESTED' AND k.amount IS NULL AND COALESCE(k.state,'') NOT IN ('CACHE_HIT','DISABLED')";
  String knownUsage="("+CONFIRMED_TOKENS+" OR "+HIT+")";
  String select=String.join(",", "COUNT(*) AS calls",
      sum("c.status='SUCCEEDED'","succeeded"), sum("c.status='CANCELLED'","cancelled"),
      sum("c.status IN ('UPSTREAM_ERROR','DENIED','INCOMPLETE')","failed"),
      sum("c.status='IN_PROGRESS'","inProgress"), sum("c.capture_state NOT IN ('COMPLETE','NOT_REQUESTED')","incompleteCapture"),
      sum(HIT,"responseCacheHits"), sum(MODEL,"modelCalls"), sum(knownUsage,"knownUsageCalls"),
      sum(EXPECTS_TOKENS+" AND NOT COALESCE("+knownUsage+",FALSE)","unknownUsageCalls"),
      "SUM(CASE WHEN "+CONFIRMED_TOKENS+" THEN CAST(JSON_UNQUOTE("+TOTAL_TOKENS+") AS DECIMAL(24,0)) ELSE 0 END) AS knownTokens",
      sum(confirmed,"pricedCalls"), sum(pending,"pendingCostCalls"),
      sum("c.source='FORMAL' AND k.amount IS NOT NULL AND k.currency<>'"+currency+"'","otherCurrencyCalls"),
      "SUM(CASE WHEN "+confirmed+" THEN COALESCE(k.amount,0) ELSE 0 END) AS confirmedCost",
      "SUM(CASE WHEN c.source='TRIAL' AND k.currency='"+currency+"' THEN COALESCE(k.estimate_amount,0) ELSE 0 END) AS trialEstimate");
  select+=",AVG(CASE WHEN "+HTTP_TIMED+" THEN "+DURATION+" END) AS httpAverageDurationMs"
      +",AVG(CASE WHEN "+MODEL_FIRST+" THEN "+FIRST_OUTPUT+" END) AS modelAverageFirstOutputMs"
      +",1000 * SUM(CASE WHEN "+MODEL_TIMED+" THEN ("+OUTPUT_TOKENS+" - 1) END)"
      +" / NULLIF(SUM(CASE WHEN "+MODEL_TIMED+" THEN "+OUTPUT_SPAN+" END),0) AS modelPostFirstTokenRate"
      +","+sum(HTTP_TIMED,"httpDurationSamples")+","+sum(MODEL_FIRST,"modelFirstOutputSamples")+","+sum(MODEL_TIMED,"modelRateSamples");
  String joins=" FROM call_record c LEFT JOIN application a ON a.id=c.app_id LEFT JOIN capability cap ON cap.id=c.capability_id LEFT JOIN usage_cost k ON k.call_id=c.call_id AND k.calculation_version=(SELECT MAX(latest.calculation_version) FROM usage_cost latest WHERE latest.call_id=c.call_id) WHERE "+where;
  var total=metrics(db.queryForMap("SELECT "+select+joins,args.toArray()));
  String datePattern=granularity.equals("hour")?"%Y-%m-%dT%H:00":"%Y-%m-%d";
  var grouped=db.queryForList("SELECT DATE_FORMAT(TIMESTAMPADD(HOUR,8,c.started_at),'"+datePattern+"') AS bucket,"+select+joins+" GROUP BY bucket ORDER BY bucket",args.toArray());
  var byKey=new HashMap<String,Map<String,Object>>();for(var row:grouped)byKey.put(row.get("bucket").toString(),metrics(row));
  var buckets=new ArrayList<Map<String,Object>>();var step=granularity.equals("hour")?ChronoUnit.HOURS:ChronoUnit.DAYS;
  var cursor=from.atZone(ZONE).truncatedTo(granularity.equals("hour")?ChronoUnit.HOURS:ChronoUnit.DAYS);var formatter=DateTimeFormatter.ofPattern(granularity.equals("hour")?"yyyy-MM-dd'T'HH:00":"yyyy-MM-dd");
  while(cursor.toInstant().isBefore(before)){String key=cursor.format(formatter);var b=new LinkedHashMap<String,Object>(byKey.getOrDefault(key,metrics(Map.of())));b.put("bucket",key);b.put("startedFrom",cursor.toInstant().isBefore(from)?from.toString():cursor.toInstant().toString());Instant end=cursor.plus(1,step).toInstant();b.put("startedBefore",end.isAfter(before)?before.toString():end.toString());buckets.add(b);cursor=cursor.plus(1,step);}
  // Rankings use the same predicates, and return no resource secrets.
  String rankField=view.equals("provided")?"c.capability_id":"c.app_id",rankName=view.equals("provided")?"cap.name":"a.name";
  var ranking=db.queryForList("SELECT "+rankField+" AS resourceId,"+rankName+" AS name,COUNT(*) AS calls"+joins+" GROUP BY "+rankField+","+rankName+" ORDER BY calls DESC,resourceId LIMIT 20",args.toArray());
  var consumers=db.queryForList("SELECT c.app_id AS applicationId,a.name AS name,COUNT(*) AS calls"+joins+" GROUP BY c.app_id,a.name ORDER BY calls DESC,c.app_id LIMIT 100",args.toArray());
  return Map.ofEntries(Map.entry("view",view),Map.entry("timezone","Asia/Shanghai"),Map.entry("currency",currency),Map.entry("startedFrom",from.toString()),Map.entry("startedBefore",before.toString()),Map.entry("granularity",granularity),Map.entry("summary",total),Map.entry("buckets",buckets),Map.entry("ranking",ranking),Map.entry("consumers",consumers),Map.entry("completeRange",true),Map.entry("scope","RECORDED_CALLS"));
 }
 private static long count(Map<String,Object> row,String key){Object n=row.get(key);return n instanceof Number v?v.longValue():0;}
 private static Map<String,Object> metrics(Map<String,Object> row){var m=new LinkedHashMap<String,Object>();for(String key:List.of("calls","succeeded","cancelled","failed","inProgress","incompleteCapture","responseCacheHits","modelCalls","knownUsageCalls","unknownUsageCalls","pricedCalls","pendingCostCalls","otherCurrencyCalls","httpDurationSamples","modelFirstOutputSamples","modelRateSamples"))m.put(key,count(row,key));long n=count(row,"calls");m.put("successRate",n==0?null:count(row,"succeeded")*100.0/n);m.put("totalTokens",count(row,"knownUsageCalls")==0?null:count(row,"knownTokens"));m.put("nonModelCalls",n-count(row,"modelCalls"));for(String key:List.of("httpAverageDurationMs","modelAverageFirstOutputMs","modelPostFirstTokenRate"))m.put(key,row.get(key));for(String key:List.of("confirmedCost","trialEstimate"))m.put(key,row.get(key)==null?"0.00000000":new BigDecimal(row.get(key).toString()).toPlainString());return m;}
}
