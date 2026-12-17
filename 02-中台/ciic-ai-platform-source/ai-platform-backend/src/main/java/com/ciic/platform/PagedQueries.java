package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** Bounded metadata queries; cursor position never grants access. */
@Service
public class PagedQueries {
 @org.springframework.beans.factory.annotation.Autowired(required=false) NativeGrantEffectiveView nativeGrantEffectiveView;
 final JdbcTemplate db;final KeyVault vault;final ResourceAccess access;final JsonMapper json=JsonMapper.builder().build();
 PagedQueries(JdbcTemplate db,KeyVault vault,ResourceAccess access){this.db=db;this.vault=vault;this.access=access;}
 public record Page(List<Map<String,Object>> items,String nextCursor,boolean hasMore,int limit){}
 record Position(Instant time,String id){}
 ApiException invalid(){return new ApiException(422,"INVALID_QUERY","分页或筛选参数无效");}
 ApiException badCursor(){return new ApiException(422,"INVALID_CURSOR","分页游标无效、过期或与查询不一致");}
 void active(String actor){if(db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE'",Integer.class,actor)==0)throw new ApiException(403,"FORBIDDEN","账户不可用");}
 Map<String,String> normalize(Map<String,String> input,Set<String> allowed){var result=new TreeMap<String,String>();for(var item:input.entrySet()){String key=item.getKey(),value=item.getValue();if(!allowed.contains(key)||value==null||value.isBlank()||value.length()>(key.equals("cursor")?2048:256))throw invalid();result.put(key,value.strip());}return result;}
 int limit(Map<String,String> query){String value=query.getOrDefault("limit","50");if(!value.matches("[1-9][0-9]{0,2}"))throw invalid();int n=Integer.parseInt(value);if(n>100)throw invalid();return n;}
 String scope(String actor,String kind,Map<String,String> query,int limit){var filters=new TreeMap<>(query);filters.remove("cursor");filters.remove("limit");return vault.fingerprint("page-scope-v1:"+actor+":"+kind+":"+limit+":"+json.writeValueAsString(filters));}
 Position position(String cursor,String scope){if(cursor==null)return null;try{String[] parts=cursor.split("\\.",-1);if(parts.length!=2||parts[0].length()>1800||!parts[1].matches("[a-f0-9]{64}"))throw badCursor();String signature=vault.fingerprint("page-cursor-v1:"+parts[0]);if(!MessageDigest.isEqual(signature.getBytes(StandardCharsets.US_ASCII),parts[1].getBytes(StandardCharsets.US_ASCII)))throw badCursor();var data=json.readValue(Base64.getUrlDecoder().decode(parts[0]),Map.class);if(!"v1".equals(data.get("version"))||!scope.equals(data.get("scope"))||!Instant.parse((String)data.get("expires")).isAfter(Instant.now()))throw badCursor();String id=(String)data.get("id");if(!id.matches("[A-Za-z][A-Za-z0-9_-]{0,63}"))throw badCursor();return new Position(Instant.parse((String)data.get("time")),id);}catch(Exception e){throw badCursor();}}
 String cursor(Position position,String scope){var data=Map.of("version","v1","scope",scope,"time",position.time().toString(),"id",position.id(),"expires",Instant.now().plusSeconds(3600).toString());String raw=Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(data));return raw+"."+vault.fingerprint("page-cursor-v1:"+raw);}
 Instant instant(Object value){if(value instanceof Timestamp t)return t.toInstant();if(value instanceof LocalDateTime t)return t.toInstant(ZoneOffset.UTC);throw new IllegalStateException("Unexpected database timestamp type");}
 void token(Map<String,String> q,String field,int max){String value=q.get(field);if(value!=null&&(value.length()>max||!value.matches("[A-Za-z][A-Za-z0-9_-]*")))throw invalid();}
 void enumeration(Map<String,String> q,String field,Set<String> options){if(q.containsKey(field)&&!options.contains(q.get(field)))throw invalid();}
 Page fetch(String actor,String kind,Map<String,String> query,String select,String where,List<Object> args,String orderTime,String orderId,boolean usage){
  int n=limit(query);String scope=scope(actor,kind,query,n);var position=position(query.get("cursor"),scope);if(position!=null){where+=" AND ("+orderTime+"<? OR ("+orderTime+"=? AND "+orderId+"<?))";args.add(Timestamp.from(position.time()));args.add(Timestamp.from(position.time()));args.add(position.id());}args.add(n+1);
  var rows=db.queryForList(select+" WHERE "+where+" ORDER BY "+orderTime+" DESC,"+orderId+" DESC LIMIT ?",args.toArray());boolean more=rows.size()>n;if(more)rows.removeLast();var items=new ArrayList<Map<String,Object>>();Position last=null;
  for(var row:rows){last=new Position(instant(row.remove("_page_time")),(String)row.remove("_page_id"));row.remove("_session_order");for(String time:List.of("createdAt","startedAt","retireAt","validFrom","expiresAt"))if(row.get(time)!=null)row.put(time,instant(row.get(time)).toString());for(String field:List.of("hasCredential","hasActiveCredential","archivePending"))if(row.get(field) instanceof Number flag)row.put(field,flag.intValue()!=0);if(row.get("interfaceIds")!=null)row.put("interfaceIds",json.readValue(row.get("interfaceIds").toString(),List.class));addInterfaceScopes(row);if(usage&&row.get("usage")!=null)row.put("usage",json.readValue(row.get("usage").toString(),Object.class));items.add(Collections.unmodifiableMap(row));}
  return new Page(List.copyOf(items),more?cursor(last,scope):null,more,n);
 }
 void equal(Map<String,String> query,String key,String column,StringBuilder where,List<Object> args){if(query.containsKey(key)){where.append(" AND ").append(column).append("=?");args.add(query.get(key));}}
 private void addInterfaceScopes(Map<String,Object> row){
  Object snapshot=row.remove("_scope_snapshot");
  if(snapshot==null||!(row.get("interfaceIds") instanceof List<?> requested))return;
  var scopes=new ArrayList<Map<String,Object>>();
  for(var item:CapabilityModels.decode(snapshot.toString()).interfaces()){
   if(!requested.contains(item.interfaceId()))continue;
   var scope=new LinkedHashMap<String,Object>();
   scope.put("interfaceId",item.interfaceId());scope.put("key",item.key());scope.put("path",item.path());
   if(item.protocol()!=null)scope.put("protocol",item.protocol().name());
   if(item.operation()!=null)scope.put("operation",item.operation());
   if(item.protocol()==CapturePlans.Protocol.MODEL&&item.operation()!=null)scope.put("logicalModel",item.operation().jsonValue());
   scopes.add(scope);
  }
  if(!scopes.isEmpty())row.put("interfaceScopes",scopes);
 }
 public Page capabilities(String actor,Map<String,String> input){active(actor);var q=normalize(input,Set.of("limit","cursor","q","type","status","visibility","view"));enumeration(q,"type",Set.of("MODEL","HTTP","OCR","WORKFLOW","MCP"));enumeration(q,"status",Set.of("DRAFT","PUBLISHING","PUBLISHED","UNPUBLISHING","OFFLINE","ARCHIVED"));enumeration(q,"visibility",Set.of("PRIVATE","PLATFORM","ORGANIZATIONS"));if(q.getOrDefault("q","").length()>100)throw invalid();
  var args=new ArrayList<Object>(List.of(actor));if(q.containsKey("view")&&!"managed".equals(q.get("view")))throw invalid();var where=new StringBuilder("managed".equals(q.get("view"))?owner("c"):CapabilityVisibility.VISIBLE);where.append(" AND NOT EXISTS (SELECT 1 FROM native_capability_business_identity n WHERE n.capability_id=c.id)");for(String field:List.of("type","status","visibility"))equal(q,field,"c."+field,where,args);if(q.containsKey("q")){where.append(" AND LOCATE(?,c.name)>0");args.add(q.get("q"));}
  return fetch(actor,"capabilities",q,"SELECT c.id AS capabilityId,c.owner_id AS ownerId,c.name,c.type,c.visibility,c.status,c.health_state AS healthState,c.active_revision_id AS activeRevisionId,c.version,c.active_operation_id AS operationId,c.created_at AS createdAt,c.created_at AS _page_time,c.id AS _page_id FROM capability c",where.toString(),args,"c.created_at","c.id",false);
 }
 public Page upstreams(String actor,Map<String,String> input){return upstreams(actor,input,null);}
 Page upstreams(String actor,Map<String,String> input,GatewaySourceRuntime.Selection availableSources){
  active(actor);
  var q=normalize(input,Set.of("limit","cursor","q","scheme","authMode","includeRetired","state","kind"));
  enumeration(q,"includeRetired",Set.of("true","false"));
  enumeration(q,"state",Set.of("CURRENT","ARCHIVED"));
  enumeration(q,"kind",Set.of("MODEL","SERVICE"));
  enumeration(q,"scheme",Set.of("HTTP","HTTPS"));
  enumeration(q,"authMode",Set.of("GATEWAY_ONLY","PASS_THROUGH","FIXED_UPSTREAM_CREDENTIAL"));
  if(q.getOrDefault("q","").length()>100)throw invalid();
  var args=new ArrayList<Object>(List.of(actor));
  var where=new StringBuilder("EXISTS (SELECT 1 FROM platform_user p WHERE p.id=? AND p.status='ACTIVE' AND (p.role='PLATFORM_ADMIN' OR u.owner_id=p.id))");
  if("ARCHIVED".equals(q.get("state")))where.append(" AND EXISTS (SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id)");
  else if(!"true".equals(q.get("includeRetired")))where.append(" AND NOT EXISTS (SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id)");
  if(q.containsKey("kind"))where.append("MODEL".equals(q.get("kind"))?" AND EXISTS":" AND NOT EXISTS")
      .append(" (SELECT 1 FROM gateway_upstream_source b WHERE b.upstream_id=u.id AND b.ai_address_mode IS NOT NULL)");
  equal(q,"scheme","u.scheme",where,args);
  equal(q,"authMode","u.auth_mode",where,args);
  if(q.containsKey("q")){where.append(" AND (LOCATE(?,u.name)>0 OR LOCATE(?,u.host)>0)");args.add(q.get("q"));args.add(q.get("q"));}
  if(availableSources!=null){
   where.append(" " + """
    AND NOT EXISTS (SELECT 1 FROM gateway_upstream_source link WHERE link.upstream_id=u.id AND NOT (
     (link.source_name='default' AND COALESCE(link.native_service_name LIKE ?,FALSE)) OR
     COALESCE(link.native_target_digest=? AND link.native_parent_uid=? AND link.native_entry_scope=?
       AND link.native_entry_version=JSON_UNQUOTE(JSON_EXTRACT(?,CONCAT('$.',JSON_QUOTE(link.source_name)))),FALSE)
    ))
    """);
   args.add("%"+availableSources.kubernetesSuffix());args.add(availableSources.target());args.add(availableSources.uid());
   args.add(NativeRegistryLink.SCOPE);args.add(json.writeValueAsString(availableSources.versions()));
  }
  String kind=availableSources==null?"upstreams":"upstream-options";
  var page=fetch(actor,kind,q,"SELECT "+CapabilityCatalog.UPSTREAM_FIELDS+
      ",COALESCE(v.version_number,1) AS versionNumber,u.created_at AS createdAt,u.created_at AS _page_time,u.id AS _page_id"+
      " FROM upstream u LEFT JOIN upstream_version_family v ON v.upstream_id=u.id",
      where.toString(),args,"u.created_at","u.id",false);
  return new Page(page.items().stream().map(row->GatewaySourceRuntime.view(db,vault,row.get("upstreamId").toString(),row)).toList(),
      page.nextCursor(),page.hasMore(),page.limit());
 }
 public Page calls(String actor,Map<String,String> input){active(actor);var q=normalize(input,Set.of("limit","cursor","view","applicationId","capabilityId","interfaceId","callId","sessionKey","status","captureState","startedFrom","startedBefore","source","group"));enumeration(q,"source",Set.of("FORMAL","TRIAL"));enumeration(q,"group",Set.of("trialSessions"));for(String f:List.of("applicationId","capabilityId","interfaceId","callId"))token(q,f,64);for(String f:List.of("status","captureState"))token(q,f,32);if(q.containsKey("sessionKey")&&((!q.containsKey("applicationId")&&!"TRIAL".equals(q.get("source")))||!q.get("sessionKey").matches("[a-f0-9]{64}")))throw invalid();Instant from=null,before=null;try{if(q.containsKey("startedFrom")){from=Instant.parse(q.get("startedFrom"));q.put("startedFrom",from.toString());}if(q.containsKey("startedBefore")){before=Instant.parse(q.get("startedBefore"));q.put("startedBefore",before.toString());}}catch(Exception e){throw invalid();}if(from!=null&&before!=null&&!before.isAfter(from))throw invalid();
  var args=new ArrayList<Object>(List.of(actor));if("all".equals(q.get("view"))&&!access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","需要管理员权限");var where=new StringBuilder(CallAccess.forView(q.get("view")));for(var f:Map.of("applicationId","c.app_id","source","c.source","capabilityId","c.capability_id","interfaceId","c.interface_id","callId","c.call_id","sessionKey","c.session_key","status","c.status","captureState","c.capture_state").entrySet())equal(q,f.getKey(),f.getValue(),where,args);if(from!=null){where.append(" AND c.started_at>=?");args.add(Timestamp.from(from));}if(before!=null){where.append(" AND c.started_at<?");args.add(Timestamp.from(before));}
  String columns= "c.call_id AS callId,c.app_id AS applicationId,a.name AS applicationName,c.capability_id AS capabilityId,cap.name AS capabilityName,cap.type AS capabilityType,c.interface_id AS interfaceId,c.source,c.user_id AS userId,c.session_key AS sessionKey,c.status,c.http_status AS httpStatus,c.capture_state AS captureState,(c.capture_state='PARTIAL' AND c.declared_capture_state='COMPLETE') AS archivePending,c.started_at AS startedAt,c.finished_at AS finishedAt,c.usage_json AS `usage`,JSON_OBJECT('durationMs',JSON_EXTRACT(c.metadata_json,'$.durationMs'),'firstBodyMs',JSON_EXTRACT(c.metadata_json,'$.firstBodyMs'),'firstOutputMs',JSON_EXTRACT(c.metadata_json,'$.firstOutputMs'),'outputSpanMs',JSON_EXTRACT(c.metadata_json,'$.outputSpanMs'),'responseBytes',JSON_EXTRACT(c.metadata_json,'$.responseBytes')) AS performance,k.state AS costState,k.amount AS costAmount,k.currency,k.estimate_state AS estimateState,k.estimate_amount AS estimateAmount,JSON_UNQUOTE(JSON_EXTRACT(c.metadata_json,'$.revisionId')) AS revisionId,c.started_at AS _page_time,c.call_id AS _page_id";
  String joins=" FROM call_record c LEFT JOIN application a ON a.id=c.app_id LEFT JOIN capability cap ON cap.id=c.capability_id LEFT JOIN usage_cost k ON k.call_id=c.call_id AND k.calculation_version=(SELECT MAX(latest.calculation_version) FROM usage_cost latest WHERE latest.call_id=c.call_id)";
  if("trialSessions".equals(q.get("group"))){
   String partition="CASE WHEN c.source='TRIAL' AND cap.type='MODEL' AND c.session_key IS NOT NULL THEN CONCAT('session:',c.session_key) ELSE c.call_id END";
   String grouped="SELECT "+columns
       +",COUNT(*) OVER (PARTITION BY "+partition+") AS sessionCallCount"
       +",ROW_NUMBER() OVER (PARTITION BY "+partition+" ORDER BY c.started_at DESC,c.call_id DESC) AS _session_order"
       +joins+" WHERE "+where;
   return fetch(actor,"calls",q,"SELECT grouped.* FROM ("+grouped+") AS grouped","_session_order=1",args,"_page_time","_page_id",true);
  }
  return fetch(actor,"calls",q,"SELECT "+columns+joins,where.toString(),args,"c.started_at","c.call_id",true);
 }

 public Page reviews(String actor,Map<String,String> input){
  active(actor);var q=filters(input,"kind");String kind=q.getOrDefault("kind","usage");
  if(!Set.of("usage","publication").contains(kind))throw invalid();
  var args=new ArrayList<Object>(List.of(actor));
  if(kind.equals("usage"))return fetch(actor,"reviews",q,"""
    SELECT g.id AS grantId,g.app_id AS applicationId,a.name AS applicationName,g.capability_id AS capabilityId,
      c.name AS capabilityName,c.version AS capabilityVersion,g.scope_json AS interfaceIds,r.snapshot_json AS _scope_snapshot,
      CASE WHEN n.capability_id IS NULL THEN 'MARKET' ELSE 'GATEWAY' END AS capabilitySource,
      g.state,g.created_at AS _page_time,g.id AS _page_id
    FROM capability_grant g JOIN capability c ON c.id=g.capability_id JOIN application a ON a.id=g.app_id
    LEFT JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id
    LEFT JOIN native_capability_business_identity n ON n.capability_id=c.id
    """,owner("c")+" AND g.state='REQUESTED'",args,"g.created_at","g.id",false);
  return fetch(actor,"reviews",q,"SELECT r.id AS revisionId,r.capability_id AS capabilityId,c.name AS capabilityName,r.number,r.version,r.review_state AS reviewState,r.created_at AS _page_time,r.id AS _page_id FROM capability_revision r JOIN capability c ON c.id=r.capability_id",owner("c")+" AND r.review_state='PENDING'",args,"r.created_at","r.id",false);
 }
 String owner(String alias){return "EXISTS (SELECT 1 FROM platform_user p WHERE p.id=? AND p.status='ACTIVE' AND (p.role='PLATFORM_ADMIN' OR "+alias+".owner_id=p.id))";}
 Map<String,String> filters(Map<String,String> input,String... fields){var allowed=new HashSet<>(List.of(fields));allowed.addAll(Set.of("limit","cursor"));var q=normalize(input,allowed);for(String field:fields)if(!field.equals("q"))token(q,field,64);if(q.getOrDefault("q","").length()>100)throw invalid();return q;}
 public Page applications(String actor,Map<String,String> input){
  active(actor);
  var q=filters(input,"q","status","view");
  enumeration(q,"view",Set.of("managed"));
  var args=new ArrayList<Object>(List.of(actor));
  var where=new StringBuilder("managed".equals(q.get("view"))?ResourceAccess.MANAGEABLE:ResourceAccess.VISIBLE);
  equal(q,"status","a.status",where,args);
  if(q.containsKey("q")){where.append(" AND LOCATE(?,a.name)>0");args.add(q.get("q"));}
  return fetch(actor,"applications",q,"SELECT a.id AS applicationId,a.name,a.status,a.version,EXISTS(SELECT 1 FROM credential k WHERE k.id=a.current_credential_id AND k.app_id=a.id AND k.state='ACTIVE') AS hasActiveCredential,a.created_at AS createdAt,a.id AS _page_id,a.created_at AS _page_time FROM application a",where.toString(),args,"a.created_at","a.id",false);
 }
 public Page revisions(String actor,String cap,Map<String,String> input){active(actor);var q=filters(input,"state","reviewState");var id=new HashMap<String,String>();id.put("capabilityId",cap);token(id,"capabilityId",64);if(db.queryForObject("SELECT COUNT(*) FROM capability c WHERE c.id=? AND "+owner("c"),Integer.class,cap,actor)==0)throw new ApiException(404,"NOT_FOUND","能力不存在");q.put("capabilityId",cap);var args=new ArrayList<Object>(List.of(actor,cap));var where=new StringBuilder(owner("c")+" AND r.capability_id=?");equal(q,"state","r.state",where,args);equal(q,"reviewState","r.review_state",where,args);return fetch(actor,"revisions",q,"SELECT r.id AS revisionId,r.capability_id AS capabilityId,r.number,r.state,r.version,r.review_state AS reviewState,r.created_at AS createdAt,r.created_at AS _page_time,r.id AS _page_id FROM capability_revision r JOIN capability c ON c.id=r.capability_id",where.toString(),args,"r.created_at","r.id",false);}
 public Page grants(String actor,Map<String,String> input){active(actor);var q=filters(input,"applicationId","capabilityId","state");var args=new ArrayList<Object>(List.of(actor,actor));var where=new StringBuilder("("+owner("c")+" OR "+ResourceAccess.VISIBLE+")");equal(q,"applicationId","g.app_id",where,args);equal(q,"capabilityId","g.capability_id",where,args);equal(q,"state","g.state",where,args);var page=fetch(actor,"grants",q,"SELECT g.id AS grantId,g.app_id AS applicationId,a.name AS applicationName,g.capability_id AS capabilityId,c.name AS capabilityName,c.version AS capabilityVersion,g.scope_json AS interfaceIds,r.snapshot_json AS _scope_snapshot,g.state,"+ProductResources.USAGE_REJECTION_REASON+",g.valid_from AS validFrom,g.expires_at AS expiresAt,g.created_at AS createdAt,n.route_name AS _nativeRoute,n.route_uid AS _nativeUid,n.route_kind AS _nativeKind,g.created_at AS _page_time,g.id AS _page_id FROM capability_grant g JOIN capability c ON c.id=g.capability_id JOIN application a ON a.id=g.app_id LEFT JOIN native_capability_business_identity n ON n.capability_id=g.capability_id LEFT JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id",where.toString(),args,"g.created_at","g.id",false);var items=nativeGrantEffectiveView==null?NativeGrantEffectiveView.unknown(page.items()):nativeGrantEffectiveView.enrich(page.items());return new Page(items,page.nextCursor(),page.hasMore(),page.limit());}
 public Page operations(String actor,Map<String,String> input){active(actor);var q=filters(input,"applicationId","state","kind");var args=new ArrayList<Object>(List.of(actor));var where=new StringBuilder(ResourceAccess.VISIBLE);equal(q,"applicationId","o.app_id",where,args);equal(q,"state","o.state",where,args);equal(q,"kind","o.kind",where,args);return fetch(actor,"operations",q,"SELECT o.id AS operationId,o.app_id AS applicationId,o.kind,o.state,o.error_code AS errorCode,o.execution_phase AS executionPhase,o.retire_at AS retireAt,o.handover_seconds AS handoverSeconds,o.created_at AS createdAt,o.created_at AS _page_time,o.id AS _page_id FROM operation o JOIN application a ON a.id=o.app_id",where.toString(),args,"o.created_at","o.id",false);}
 public Page capabilityOperations(String actor,Map<String,String> input){active(actor);var q=filters(input,"capabilityId","state","kind","phase");var args=new ArrayList<Object>(List.of(actor));var where=new StringBuilder(owner("c"));equal(q,"capabilityId","o.capability_id",where,args);equal(q,"state","o.state",where,args);equal(q,"kind","o.kind",where,args);equal(q,"phase","o.phase",where,args);return fetch(actor,"capability-operations",q,"SELECT o.id AS operationId,o.capability_id AS capabilityId,o.revision_id AS revisionId,o.kind,o.state,o.phase,o.error_code AS errorCode,o.created_at AS createdAt,o.created_at AS _page_time,o.id AS _page_id FROM capability_job o JOIN capability c ON c.id=o.capability_id",where.toString(),args,"o.created_at","o.id",false);}
}
