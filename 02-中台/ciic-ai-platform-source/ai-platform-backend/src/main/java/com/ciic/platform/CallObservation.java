package com.ciic.platform;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Bounded management read model. These are recorded calls, not gateway-wide counters. */
@Service
public class CallObservation {
 private static final int LIMIT=10000;
 private static final tools.jackson.databind.json.JsonMapper JSON=tools.jackson.databind.json.JsonMapper.builder().build();
 private final JdbcTemplate db; private final ResourceAccess access;
 CallObservation(JdbcTemplate db,ResourceAccess access){this.db=db;this.access=access;}
 public Map<String,Object> summary(String actor,String app,Instant from,Instant before){
  if(app==null&&!access.isAdmin(actor))throw new ApiException(422,"APPLICATION_REQUIRED","请选择有权限查看的应用");
  if(app!=null){if(!app.matches("[A-Za-z0-9_-]{1,64}"))throw invalid();access.requireView(actor,app);}
  if((from==null)!=(before==null))throw invalid();
  if(before==null){before=Instant.now();from=before.minusSeconds(900);}
  if(from.isBefore(Instant.EPOCH)||!before.isAfter(from)||Duration.between(from,before).compareTo(Duration.ofDays(1))>0||before.isAfter(Instant.now().plusSeconds(60)))throw invalid();
  var params=new ArrayList<Object>();params.add(Timestamp.from(from));params.add(Timestamp.from(before));params.add(actor);
  String scope="";if(app!=null){scope=" AND c.app_id=?";params.add(app);}
  var rows=db.queryForList("SELECT c.status,c.capture_state,c.usage_json FROM call_record c LEFT JOIN application a ON a.id=c.app_id WHERE c.started_at>=? AND c.started_at<? AND "+CallAccess.VISIBLE+scope+" ORDER BY c.started_at,c.call_id LIMIT "+(LIMIT+1),params.toArray());
  var status=counts(List.of("SUCCEEDED","UPSTREAM_ERROR","DENIED","CANCELLED","INCOMPLETE","IN_PROGRESS","UNKNOWN"));
  var capture=counts(List.of("COMPLETE","PARTIAL","TRUNCATED","MISSING","PERSISTED_PREFIX","NOT_REQUESTED","UNKNOWN"));
  int used=Math.min(rows.size(),LIMIT),terminal=0,terminalIncomplete=0,hits=0;
  for(var row:rows.subList(0,used)){
   String state=String.valueOf(row.get("status")),body=String.valueOf(row.get("capture_state"));
   if(row.get("usage_json")!=null)try{var usage=CallUsage.validate(JSON.readValue(row.get("usage_json").toString(),Map.class));if("MODEL_NOT_CALLED".equals(usage.get("state")))hits++;}catch(Exception ignored){}
   increment(status,state);increment(capture,body);
   if(!"IN_PROGRESS".equals(state)){terminal++;if(!Set.of("COMPLETE","NOT_REQUESTED").contains(body))terminalIncomplete++;}
  }
  var result=new LinkedHashMap<String,Object>();result.put("scope","RECORDED_CALLS");result.put("applicationId",app);
  result.put("startedFrom",from.toString());result.put("startedBefore",before.toString());result.put("recordLimit",LIMIT);
  result.put("truncated",rows.size()>LIMIT);result.put("completeRange",rows.size()<=LIMIT);
  result.put("startedCount",used);result.put("terminalCount",terminal);result.put("inProgressCount",status.get("IN_PROGRESS"));
  result.put("terminalIncompleteCaptureCount",terminalIncomplete);result.put("statusCounts",status);result.put("captureStateCounts",capture);
  result.put("responseCache",Map.of("hitCount",hits,"notConfirmedCount",used-hits));
  return result;
 }
 static LinkedHashMap<String,Integer> counts(List<String> names){var out=new LinkedHashMap<String,Integer>();for(String n:names)out.put(n,0);return out;}
 static void increment(Map<String,Integer> counts,String key){String known=counts.containsKey(key)?key:"UNKNOWN";counts.put(known,counts.get(known)+1);}
 static ApiException invalid(){return new ApiException(422,"INVALID_QUERY","观测查询参数或时间范围无效");}
}
