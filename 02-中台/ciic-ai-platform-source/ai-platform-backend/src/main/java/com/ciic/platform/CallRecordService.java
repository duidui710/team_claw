package com.ciic.platform;
import java.util.*;
import java.time.*;
import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.databind.json.JsonMapper;
@Service
public class CallRecordService {
 private final JdbcTemplate db;private final KeyVault vault;private final CallContents contents;private final NativeRouteCapture nativeCapture;private final JsonMapper json=JsonMapper.builder().build();
 CallRecordService(JdbcTemplate db,KeyVault vault,CallContents contents){this(db,vault,contents,null);}
 @org.springframework.beans.factory.annotation.Autowired CallRecordService(JdbcTemplate db,KeyVault vault,CallContents contents,NativeRouteCapture nativeCapture){this.db=db;this.vault=vault;this.contents=contents;this.nativeCapture=nativeCapture;}
 @Transactional(isolation=Isolation.READ_COMMITTED) public Map<String,Object> ingest(CallController.Event e){
  if(MetadataCall.EVENT.equals(e.type()))return observe(e);
  if(e.callId()!=null&&e.callId().startsWith("obs_"))throw new ApiException(422,"INVALID_CALL_OBSERVATION","基础调用记录不接受正文采集事件");
  var eventMap=json.convertValue(e,Map.class);
  for(String key:List.of("schemaVersion","part","partManifest","contentPolicy"))if(eventMap.get(key)==null)eventMap.remove(key);
  String serialized=json.writeValueAsString(canonical(eventMap));
  if(serialized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>1048576)throw new ApiException(413,"EVENT_TOO_LARGE","单个采集事件超过1MiB限制");String digest=vault.fingerprint(serialized);
  if(!Set.of("START","IDENTITY","BODY_PART","FINAL","USAGE","MCP_SESSION","ARCHIVE_GAP","CAPTURE_PREFIX").contains(e.type()))throw new ApiException(422,"UNSUPPORTED_EVENT","事件类型不支持");
  if(!Set.of("FORMAL","TRIAL").contains(e.source()))throw new ApiException(422,"INVALID_SOURCE","来源不支持");
  if(e.schemaVersion()!=null&&e.schemaVersion()!=2&&e.schemaVersion()!=3&&e.schemaVersion()!=4&&e.schemaVersion()!=5)throw new ApiException(422,"UNSUPPORTED_SCHEMA","事件版本不支持");
  if("USAGE".equals(e.type())!=Objects.equals(e.schemaVersion(),5))throw new ApiException(422,"UNSUPPORTED_SCHEMA","用量补充需要独立版本5事件");
  if(!"USAGE".equals(e.type())&&e.usage()!=null&&"GATEWAY_RESPONSE_CACHE_V1".equals(e.usage().get("protocol")))throw new ApiException(422,"INVALID_CACHE_CONTEXT","缓存事实只能通过独立可信用量事件接收");
  if("BODY_PART".equals(e.type())&&!Set.of(2,3,4).contains(e.schemaVersion()==null?0:e.schemaVersion()))throw new ApiException(422,"UNSUPPORTED_SCHEMA","分块事件需要版本2、3或4");
  boolean original=Objects.equals(e.schemaVersion(),4)||Objects.equals(e.schemaVersion(),5);
  if(original&&(!"FULL_ORIGINAL".equals(e.contentPolicy())||e.body()!=null)||!original&&e.contentPolicy()!=null)throw new ApiException(422,"INVALID_CONTENT_POLICY","原文采集需要明确版本4策略且只允许分块正文");
  TrialCallBindings.validate(db,e);
  boolean trial="TRIAL".equals(e.source());
  // Trial identity was validated against consumed permission; formal callers retain app scope.
  if(!trial){
   if(e.applicationId()==null){if(e.userId()!=null)throw new ApiException(422,"INVALID_ANONYMOUS_IDENTITY","未认证调用归属无效");}
   else if(db.queryForObject("SELECT COUNT(*) FROM application WHERE id=?",Integer.class,e.applicationId())==0)throw new ApiException(422,"UNKNOWN_APPLICATION","应用不存在");
  }
  int reserved=db.update("INSERT IGNORE INTO call_event(producer_id,event_id,call_id,event_type,digest) VALUES('local-review',?,?,?,?)",e.eventId(),e.callId(),e.type(),digest);
  var prior=db.queryForList("SELECT digest FROM call_event WHERE producer_id='local-review' AND event_id=?",e.eventId());
  if(reserved==0){if(!digest.equals(prior.getFirst().get("digest")))throw new ApiException(409,"EVENT_CONFLICT","事件标识冲突");return Map.of("persisted",true,"duplicate",true);}
  Timestamp start;try{start=Timestamp.from(Instant.parse(e.startedAt()));}catch(Exception x){throw new ApiException(422,"INVALID_TIME","开始时间无效");}
  if("START".equals(e.type())){
   if(!trial&&MarketCapabilities.nativeId(e.capabilityId())){
    Object revision=metadata(e.metadata()).get("configurationRevisionId");
    if(!NativeCaptureIdentity.matches(NativeCaptureIdentity.forCapability(db,vault,e.capabilityId()),e.interfaceId(),revision))throw new ApiException(409,"NATIVE_CAPTURE_IDENTITY_INVALID","调用记录与已登记的接口身份不一致");
    if(nativeCapture!=null)nativeCapture.checkStart(revision,start.toInstant());
   }
   String session=trial?TrialCallBindings.sessionKey(vault,e.userId(),e.interfaceId(),e.sessionId()):e.sessionId()==null?null:vault.fingerprint(json.writeValueAsString(Arrays.asList(e.applicationId(),e.source(),e.userId(),e.interfaceId(),e.sessionId())));
   // A collector START enriches the existing trusted transport record once.
   if(trial&&db.update("""
      UPDATE call_record SET producer_id='local-review',external_request_id=?,session_key=?,metadata_json=?,
          last_event_at=CURRENT_TIMESTAMP(6)
      WHERE call_id=? AND producer_id=? AND (session_key IS NULL OR session_key <=> ?)
      """,e.externalRequestId(),session,json.writeValueAsString(startMetadata(e)),e.callId(),
          TrialCallBindings.TRANSPORT_PRODUCER,session)==1)
    return Map.of("persisted",true,"duplicate",false);
   db.update("INSERT INTO call_record(call_id,producer_id,external_request_id,app_id,capability_id,interface_id,source,user_id,session_key,started_at,status,metadata_json,capture_state) VALUES(?,'local-review',?,?,?,?,?,?,?,?, 'IN_PROGRESS',?,'MISSING')",e.callId(),e.externalRequestId(),e.applicationId(),e.capabilityId(),e.interfaceId(),e.source(),e.userId(),session,start,json.writeValueAsString(startMetadata(e)));
   db.update("UPDATE call_record SET body_expires_at=TIMESTAMPADD(DAY,90,started_at) WHERE call_id=?",e.callId());
  }else{
   var rows=db.queryForList("SELECT status,http_status,app_id,capability_id,interface_id,source,user_id,started_at,session_key,final_received,declared_capture_state,body_expires_at,metadata_json,usage_json FROM call_record WHERE call_id=? FOR UPDATE",e.callId());if(rows.isEmpty())throw new ApiException(409,"START_REQUIRED","起始事件尚未到达，请重试");var existing=rows.getFirst();
   var priorMetadata=json.readValue(existing.get("metadata_json").toString(),Map.class);
   if(!Objects.equals(priorMetadata.get("contentPolicy"),e.contentPolicy()))throw new ApiException(409,"CONTENT_POLICY_CONFLICT","同一调用的正文策略不能变更");
   if("MCP_SESSION".equals(e.type())){
    if(!Objects.equals(e.schemaVersion(),4)||trial||e.applicationId()==null||e.userId()!=null||e.sessionId()==null||!e.sessionId().matches("[!-~]{1,128}")||e.httpStatus()==null||e.httpStatus()<200||e.httpStatus()>=300||e.status()!=null||e.captureState()!=null||e.body()!=null||e.part()!=null||e.partManifest()!=null||e.usage()!=null||Boolean.TRUE.equals(existing.get("final_received")))throw new ApiException(409,"INVALID_MCP_SESSION_TRANSITION","MCP会话关联来源或时机无效");
    if(!Objects.equals(existing.get("app_id"),e.applicationId())||!Objects.equals(existing.get("capability_id"),e.capabilityId())||!Objects.equals(existing.get("interface_id"),e.interfaceId())||!Objects.equals(existing.get("source"),e.source())||!Objects.equals(existing.get("user_id"),e.userId())||!Objects.equals(existing.get("started_at"),start)||!Objects.equals(priorMetadata.get("configurationRevisionId"),metadata(e.metadata()).get("configurationRevisionId")))throw new ApiException(409,"IDENTITY_CONFLICT","MCP会话不能改派调用归属");
    if(!declaredMcp(e.capabilityId(),e.interfaceId(),priorMetadata.get("configurationRevisionId")))throw new ApiException(409,"INVALID_MCP_SESSION_TRANSITION","只有已声明MCP接口可关联协议会话");
    String key=vault.fingerprint(json.writeValueAsString(Arrays.asList(e.applicationId(),e.source(),e.userId(),e.interfaceId(),e.sessionId())));if(existing.get("session_key")!=null&&!Objects.equals(existing.get("session_key"),key))throw new ApiException(409,"IDENTITY_CONFLICT","已有会话不能修改");db.update("UPDATE call_record SET session_key=?,last_event_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",key,e.callId());return Map.of("persisted",true,"duplicate",false);
   }
   if("IDENTITY".equals(e.type())){
    if(!Set.of(3,4).contains(e.schemaVersion()==null?0:e.schemaVersion())||e.applicationId()==null||!"FORMAL".equals(e.source())||e.userId()!=null||Boolean.TRUE.equals(existing.get("final_received")))throw new ApiException(409,"INVALID_IDENTITY_TRANSITION","调用归属补充时机或来源无效");
    String oldSession=e.sessionId()==null?null:vault.fingerprint(json.writeValueAsString(Arrays.asList(existing.get("app_id"),e.source(),e.userId(),e.interfaceId(),e.sessionId())));
    if((existing.get("app_id")!=null&&!Objects.equals(existing.get("app_id"),e.applicationId()))||!Objects.equals(existing.get("capability_id"),e.capabilityId())||!Objects.equals(existing.get("interface_id"),e.interfaceId())||!Objects.equals(existing.get("source"),e.source())||!Objects.equals(existing.get("user_id"),e.userId())||!Objects.equals(existing.get("session_key"),oldSession)||!Objects.equals(existing.get("started_at"),start))throw new ApiException(409,"IDENTITY_CONFLICT","调用归属或上下文不能改派");
    String linkedSession=e.sessionId()==null?null:vault.fingerprint(json.writeValueAsString(Arrays.asList(e.applicationId(),e.source(),e.userId(),e.interfaceId(),e.sessionId())));
    db.update("UPDATE call_record SET app_id=?,session_key=?,last_event_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",e.applicationId(),linkedSession,e.callId());
    return Map.of("persisted",true,"duplicate",false);
   }
   if(!Objects.equals(existing.get("app_id"),e.applicationId()))throw new ApiException(409,"IDENTITY_CONFLICT","调用归属不一致");
   String finalSession=trial?TrialCallBindings.sessionKey(vault,e.userId(),e.interfaceId(),e.sessionId()):e.sessionId()==null?null:vault.fingerprint(json.writeValueAsString(Arrays.asList(e.applicationId(),e.source(),e.userId(),e.interfaceId(),e.sessionId())));
   if(!Objects.equals(existing.get("capability_id"),e.capabilityId())||!Objects.equals(existing.get("interface_id"),e.interfaceId())||!Objects.equals(existing.get("source"),e.source())||!Objects.equals(existing.get("user_id"),e.userId())||!Objects.equals(existing.get("session_key"),finalSession)||!Objects.equals(existing.get("started_at"),start))throw new ApiException(409,"IDENTITY_CONFLICT","终结事件的调用归属不一致");
   if("USAGE".equals(e.type())){
    if((!trial&&(e.userId()!=null||e.applicationId()==null&&!declaredNativeModel(e,priorMetadata)))||e.interfaceId()==null||e.status()!=null||e.httpStatus()!=null||e.captureState()!=null||e.body()!=null||e.part()!=null||e.partManifest()!=null)throw new ApiException(422,"INVALID_USAGE_CONTEXT","用量补充上下文无效");
    if(!Boolean.TRUE.equals(existing.get("final_received")))throw new ApiException(409,"FINAL_REQUIRED","调用终结后才能补充用量");
    var supplied=metadata(e.metadata());
    for(String key:List.of("configurationRevisionId","revisionId"))if(!Objects.equals(priorMetadata.get(key),supplied.get(key)))throw new ApiException(409,"REVISION_CONTEXT_CONFLICT","用量不能改派调用版本");
    var validated=CallUsage.validate(e.usage());if("MODEL_NOT_CALLED".equals(validated.get("state"))&&(!(existing.get("http_status") instanceof Number code)||code.intValue()!=200||"DENIED".equals(existing.get("status"))))throw new ApiException(422,"INVALID_CACHE_CONTEXT","缓存命中必须具有成功响应事实");String fact=json.writeValueAsString(validated);
    if(existing.get("usage_json")!=null){
     var priorUsage=json.readValue(existing.get("usage_json").toString(),Map.class);
     if(!fact.equals(json.writeValueAsString(canonical(priorUsage)))){
      boolean late=false;try{late=CallUsage.refinement(priorUsage,validated);}catch(ApiException ignored){}
      if(!late)throw new ApiException(409,"USAGE_CONFLICT","已确认用量不可覆盖");
     }
    }
    db.update("INSERT INTO call_usage_fact(call_id,event_id,fact_json,digest) VALUES(?,?,?,?)",e.callId(),e.eventId(),fact,digest);
    db.update("UPDATE call_record SET usage_json=?,last_event_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",fact,e.callId());
    UsagePricing.enqueue(db,e.callId());TokenQuotas.enqueue(db,e.callId());
    return Map.of("persisted",true,"duplicate",false);
   }
   Timestamp expires=existing.get("body_expires_at")==null?Timestamp.from(start.toInstant().plus(90,java.time.temporal.ChronoUnit.DAYS)):(Timestamp)existing.get("body_expires_at");
   if(Set.of("ARCHIVE_GAP","CAPTURE_PREFIX").contains(e.type())){
    boolean durablePrefix="CAPTURE_PREFIX".equals(e.type());
    if(durablePrefix&&!Boolean.TRUE.equals(priorMetadata.get("durableCapture")))throw new ApiException(422,"INVALID_CAPTURE_PREFIX","此调用未启用持久采集");
    if(!Objects.equals(e.schemaVersion(),4)||e.status()!=null||e.httpStatus()!=null||e.captureState()!=null||e.part()!=null||e.partManifest()!=null||!Objects.equals(priorMetadata.get("configurationRevisionId"),metadata(e.metadata()).get("configurationRevisionId")))throw new ApiException(422,"INVALID_ARCHIVE_GAP","部分归档不能更改调用结果或配置版本");
    if(!Boolean.TRUE.equals(existing.get("final_received")))db.update(
        "UPDATE call_content SET state='PARTIAL' WHERE call_id=? AND expected_chunks IS NULL",e.callId());
    db.update("""
        UPDATE call_record SET capture_state=? WHERE call_id=? AND final_received=FALSE
        AND EXISTS(SELECT 1 FROM call_content_chunk WHERE call_id=?)
        """,durablePrefix?"PERSISTED_PREFIX":"PARTIAL",e.callId(),e.callId());
    return Map.of("persisted",true,"duplicate",false);
   }
   if("BODY_PART".equals(e.type())){
    contents.part(e.callId(),e.part(),expires,Boolean.TRUE.equals(existing.get("final_received")),original);
    String declared=(String)existing.get("declared_capture_state");
    if(declared!=null)db.update("UPDATE call_record SET capture_state=? WHERE call_id=?",contents.capture(e.callId(),declared),e.callId());
    db.update("UPDATE call_record SET last_event_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",e.callId());return Map.of("persisted",true,"duplicate",false);
   }
   if(!trial&&e.applicationId()==null&&!Set.of("DENIED","INCOMPLETE").contains(e.status()==null?"":e.status())&&!NativeCaptureIdentity.matches(NativeCaptureIdentity.forCapability(db,vault,e.capabilityId()),e.interfaceId(),priorMetadata.get("configurationRevisionId")))throw new ApiException(422,"INVALID_ANONYMOUS_STATUS","未确认接口身份的非应用调用不能标记成功");
   if(e.httpStatus()!=null&&(e.httpStatus()<100||e.httpStatus()>599))throw new ApiException(422,"INVALID_HTTP_STATUS","HTTP状态无效");
   if(Boolean.TRUE.equals(existing.get("final_received")))throw new ApiException(409,"ALREADY_FINALIZED","调用已经终结");
   if(e.status()==null||!Set.of("SUCCEEDED","UPSTREAM_ERROR","DENIED","CANCELLED","INCOMPLETE").contains(e.status()))throw new ApiException(422,"INVALID_STATUS","状态不支持");
   if("COMPLETE".equals(e.captureState())&&e.body()==null&&(e.partManifest()==null||e.partManifest().isEmpty()))throw new ApiException(422,"BODY_REQUIRED","完整采集事件需要正文");
   if(e.body()!=null&&!expires.toInstant().isAfter(Instant.now()))throw new ApiException(410,"BODY_EXPIRED","正文已过期");
   String body=e.body()==null?null:vault.encrypt(json.writeValueAsString(redact(e.body(),0)),e.callId());
   if(e.captureState()==null||!Set.of("COMPLETE","PARTIAL","TRUNCATED","MISSING").contains(e.captureState()))throw new ApiException(422,"INVALID_CAPTURE_STATE","完整性状态不支持");
   if(e.partManifest()!=null){
    if(e.body()!=null)throw new ApiException(422,"MIXED_CONTENT_FORMAT","内联正文和分块清单不可混用");
    contents.manifests(e.callId(),e.partManifest(),expires);
   }else if(!contents.catalog(e.callId()).isEmpty())throw new ApiException(409,"PART_MANIFEST_REQUIRED","终结事件需要分块清单");
   var finalMetadata=new LinkedHashMap<String,Object>(priorMetadata);var suppliedMetadata=metadata(e.metadata());
   if(suppliedMetadata.containsKey("configurationRevisionId")&&!Objects.equals(priorMetadata.get("configurationRevisionId"),suppliedMetadata.get("configurationRevisionId")))throw new ApiException(409,"REVISION_CONTEXT_CONFLICT","采集配置版本不能改派");
   if(suppliedMetadata.containsKey("revisionId"))finalMetadata.put("revisionId",suppliedMetadata.get("revisionId"));
   for(String key:List.of("upstreamCluster","responseCodeDetails","upstreamAttempts","durationMs","firstBodyMs","firstOutputMs","outputSpanMs","responseBytes"))if(suppliedMetadata.containsKey(key))finalMetadata.put(key,suppliedMetadata.get(key));
   AiCallDeployment.resolve(db,e,finalMetadata);
   db.update("UPDATE call_record SET metadata_json=? WHERE call_id=?",json.writeValueAsString(finalMetadata),e.callId());
   String capture=contents.capture(e.callId(),e.captureState());
   db.update("UPDATE call_record SET status=?,finished_at=COALESCE(finished_at,CURRENT_TIMESTAMP(6)),http_status=?,usage_json=?,encrypted_body=?,body_expires_at=?,capture_state=?,declared_capture_state=?,final_received=TRUE,last_event_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",e.status(),e.httpStatus(),e.usage()==null?null:json.writeValueAsString(e.usage()),body,expires,capture,e.captureState(),e.callId());
   UsagePricing.enqueue(db,e.callId());TokenQuotas.enqueue(db,e.callId());
  }
return Map.of("persisted",true,"duplicate",false);
 }
 private Map<String,Object> observe(CallController.Event e){
  var fact=MetadataCall.validate(e);
  String digest=vault.fingerprint(json.writeValueAsString(canonical(json.convertValue(e,Map.class))));
  int reserved=db.update("INSERT IGNORE INTO call_event(producer_id,event_id,call_id,event_type,digest) VALUES('gateway-observation',?,?,?,?)",e.eventId(),e.callId(),e.type(),digest);
  if(reserved==0){
   String prior=db.queryForObject("SELECT digest FROM call_event WHERE producer_id='gateway-observation' AND event_id=?",String.class,e.eventId());
   if(!digest.equals(prior))throw new ApiException(409,"EVENT_CONFLICT","事件标识冲突");
   return Map.of("persisted",true,"duplicate",true);
  }
  String protocol;
  if(MarketCapabilities.nativeId(e.capabilityId())){
   var profile=NativeCaptureIdentity.forCapability(db,vault,e.capabilityId());
   if(!NativeCaptureIdentity.matches(profile,e.interfaceId(),fact.revision()))throw invalidObservationIdentity();
   protocol=profile.get("protocol").toString();
  }else{
   var rows=db.queryForList("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=? AND state='RELEASED'",fact.revision(),e.capabilityId());
   if(rows.size()!=1)throw invalidObservationIdentity();
   protocol=CapabilityModels.decode((String)rows.getFirst().get("snapshot_json")).interfaces().stream()
       .filter(i->e.interfaceId().equals(i.interfaceId())).findFirst().orElseThrow(CallRecordService::invalidObservationIdentity).protocol().name();
  }
  if(!MetadataCall.sameProtocol(fact.kind(),protocol))throw invalidObservationIdentity();
  if(e.applicationId()!=null&&db.queryForObject("SELECT COUNT(*) FROM application WHERE id=?",Integer.class,e.applicationId())!=1)throw invalidObservationIdentity();
  var meta=new LinkedHashMap<>(fact.metadata());meta.put("observationSource","MCP".equals(fact.kind())?"MCP_TOOL_RESULT":"NATIVE_ACCESS_LOG");
  db.update("""
      INSERT INTO call_record(call_id,producer_id,app_id,capability_id,interface_id,source,
         started_at,finished_at,status,http_status,usage_json,metadata_json,capture_state,declared_capture_state,final_received)
      VALUES(?,'gateway-observation',?,?,?,'FORMAL',?,?,?,?,?,?,?, ?,TRUE)
      """,e.callId(),e.applicationId(),e.capabilityId(),e.interfaceId(),Timestamp.from(fact.start()),Timestamp.from(fact.finish()),
      e.status(),e.httpStatus(),fact.usage()==null?null:json.writeValueAsString(fact.usage()),json.writeValueAsString(meta),MetadataCall.CAPTURE,MetadataCall.CAPTURE);
  // Operational observations do not independently debit money or quota.
  return Map.of("persisted",true,"duplicate",false);
 }
 private static ApiException invalidObservationIdentity(){return new ApiException(409,"OBSERVATION_IDENTITY_INVALID","调用记录与已登记接口或调用方不一致");}
 private Map<String,Object> startMetadata(CallController.Event e){var result=metadata(e.metadata());for(String key:List.of("upstreamCluster","responseCodeDetails","upstreamAttempts","firstOutputMs","outputSpanMs"))result.remove(key);if(e.contentPolicy()!=null)result.put("contentPolicy",e.contentPolicy());return result;}
 private boolean declaredNativeModel(CallController.Event e,Map<String,Object> prior){
  var profile=NativeCaptureIdentity.forCapability(db,vault,e.capabilityId());
  return "MODEL".equals(profile.get("protocol"))&&NativeCaptureIdentity.matches(profile,e.interfaceId(),prior.get("configurationRevisionId"));
 }
 private boolean declaredMcp(String capability,String iface,Object revision){
  if(MarketCapabilities.nativeId(capability)){
   var profile=NativeCaptureIdentity.forCapability(db,vault,capability);
   return "MCP_STREAMABLE_HTTP".equals(profile.get("protocol"))&&NativeCaptureIdentity.matches(profile,iface,revision);
  }
  var rows=db.queryForList("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",revision,capability);
  return rows.size()==1&&CapabilityModels.decode((String)rows.getFirst().get("snapshot_json")).interfaces().stream().anyMatch(i->i.interfaceId().equals(iface)&&i.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP);
 }
 private Map<String,Object> metadata(Map<String,Object> input){var clean=new LinkedHashMap<String,Object>();if(input==null)return clean;for(String key:List.of("revisionId","configurationRevisionId","model","traceId","requestId","providerId","protocol","durationMs","firstBodyMs","firstOutputMs","outputSpanMs","responseBytes","stream","errorCode","errorCategory","durableCapture","upstreamCluster","responseCodeDetails","upstreamAttempts")){Object value=input.get(key);if(value==null)continue;if(key.equals("upstreamAttempts")&&(!(value instanceof Number)||((Number)value).doubleValue()!=((Number)value).longValue()||((Number)value).longValue()<0||((Number)value).longValue()>16))throw new ApiException(422,"INVALID_UPSTREAM_FACT","上游尝试次数无效");if(Set.of("upstreamCluster","responseCodeDetails").contains(key)&&(!(value instanceof String)||((String)value).chars().anyMatch(c->c<32)))throw new ApiException(422,"INVALID_UPSTREAM_FACT","上游事实格式无效");if(value instanceof String v){if(v.length()>256)throw new ApiException(422,"METADATA_TOO_LONG","元数据字段超过限制");clean.put(key,v);}else if(value instanceof Boolean||value instanceof Number)clean.put(key,value);else throw new ApiException(422,"INVALID_METADATA","元数据字段只允许标量");}return clean;}
 private Object canonical(Object o){if(o instanceof Map<?,?> m){var sorted=new TreeMap<String,Object>();m.forEach((k,v)->sorted.put(k.toString(),canonical(v)));return sorted;}if(o instanceof List<?> l)return l.stream().map(this::canonical).toList();return o;}
 private Object redact(Object o,int depth){if(depth>24)throw new ApiException(422,"NESTING_LIMIT","正文嵌套过深");if(o instanceof Map<?,?> m){var clean=new LinkedHashMap<String,Object>();for(var v:m.entrySet()){String k=v.getKey().toString();String normalized=k.toLowerCase(Locale.ROOT).replace("_","").replace("-","");clean.put(k,Set.of("authorization","cookie","setcookie","password","apikey","accesstoken","secret").contains(normalized)?"[REDACTED]":redact(v.getValue(),depth+1));}return clean;}if(o instanceof List<?> l)return l.stream().map(v->redact(v,depth+1)).toList();return o;}
 public List<Map<String,Object>> list(String user){return db.queryForList("SELECT c.call_id AS callId,c.app_id AS applicationId,c.source,c.user_id AS userId,c.status,c.capture_state AS captureState,c.started_at AS startedAt,c.usage_json AS `usage` FROM call_record c LEFT JOIN application a ON a.id=c.app_id WHERE "+CallAccess.VISIBLE+" ORDER BY c.started_at DESC,c.call_id DESC LIMIT 100",user);}
 public Map<String,Object> detail(String user,String id){
  var rows=db.queryForList("""
      SELECT c.call_id AS callId, c.app_id AS applicationId, a.name AS applicationName,
             c.capability_id AS capabilityId, cap.name AS capabilityName, cap.type AS capabilityType,
             c.interface_id AS interfaceId, i.stable_key AS interfaceName,
             c.started_at AS startedAt, c.finished_at AS finishedAt, c.source, c.user_id AS userId, c.session_key AS sessionKey,
             c.status, c.capture_state AS captureState, c.http_status AS httpStatus,
             c.usage_json AS `usage`, c.metadata_json AS metadata
      FROM call_record c
      LEFT JOIN application a ON a.id=c.app_id
      LEFT JOIN capability cap ON cap.id=c.capability_id
      LEFT JOIN interface_definition i ON i.id=c.interface_id AND i.capability_id=c.capability_id
      WHERE
      """+CallAccess.VISIBLE+" AND c.call_id=?",user,id);
  if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","调用不存在");
  return rows.getFirst();
 }
 @Transactional public Object body(String user,String id){if(MetadataCall.CAPTURE.equals(detail(user,id).get("captureState")))throw new ApiException(404,"BODY_NOT_REQUESTED","该接口仅记录调用信息，未配置正文归档");var row=db.queryForMap("SELECT encrypted_body,body_expires_at FROM call_record WHERE call_id=?",id);if(row.get("body_expires_at")==null||((Timestamp)row.get("body_expires_at")).toInstant().isBefore(Instant.now()))throw new ApiException(410,"BODY_EXPIRED","正文已过期或不可用");if(row.get("encrypted_body")==null){
   var parts=contents.catalog(id);if(parts.isEmpty())throw new ApiException(404,"BODY_MISSING","正文没有采集到");
   db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,'call.body.read',?)",KeyVault.id("audit"),user,id);return Map.of("parts",parts);
  }db.update("INSERT INTO audit_event(id,actor_id,action,resource_id) VALUES(?,?,'call.body.read',?)",KeyVault.id("audit"),user,id);return json.readValue(vault.decrypt((String)row.get("encrypted_body"),id),Object.class);}
}
