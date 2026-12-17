package com.ciic.platform;

import java.time.LocalDate;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Opaque, user/target-bound MCP sessions; only webpage trials use these SQL reads. */
final class McpTrialSessions {
 static final String STATE_HEADER="X-Platform-Mcp-Session-State";
 final CapabilityCatalog catalog;
 McpTrialSessions(CapabilityCatalog catalog){this.catalog=catalog;}
 boolean mcp(String target){var rows=catalog.db.queryForList("SELECT snapshot_json FROM trial_gateway_revision WHERE id=?",target);if(rows.isEmpty())throw new ApiException(409,"TRIAL_TARGET_STALE","试用目标不可用");var config=tools.jackson.databind.json.JsonMapper.builder().build().readValue(rows.getFirst().get("snapshot_json").toString(),Map.class);return "MCP_STREAMABLE_HTTP".equals(config.get("protocol"));}
 CapturePlans.Protocol publishedProtocol(Map<String,Object> permit){
  var row=catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",String.class,permit.get("revisionId"),permit.get("capabilityId"));
  return decode(row).interfaces().stream().filter(i->i.interfaceId().equals(permit.get("interfaceId"))).findFirst()
   .orElseThrow(PublishedTrial::unavailable).protocol();
 }
 static boolean sid(String value){return value!=null&&!value.isEmpty()&&value.length()<=128&&value.chars().allMatch(c->c>=33&&c<=126);}
 static void version(String value){if(value==null||value.isEmpty())return;try{if(!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw new IllegalArgumentException();LocalDate.parse(value);}catch(Exception e){throw new ApiException(422,"INVALID_MCP_PROTOCOL_VERSION","MCP协议版本须有效日期值");}}
 Map<String,String> headers(String actor,Map<String,Object> permit,String previous,String protocolVersion){
  String target=(String)permit.get("trialGatewayRevisionId");boolean formal=PublishedTrial.isPermit(permit);boolean isMcp=formal?publishedProtocol(permit)==CapturePlans.Protocol.MCP_STREAMABLE_HTTP:mcp(target);boolean reference=previous!=null&&!previous.isBlank();
  if(!isMcp){if(reference||(protocolVersion!=null&&!protocolVersion.isEmpty()))throw new ApiException(422,"INVALID_MCP_TRIAL_SESSION","MCP会话参数仅用于MCP试用");return Map.of();}
  version(protocolVersion);var out=new LinkedHashMap<String,String>();out.put("Accept","application/json, text/event-stream");if(protocolVersion!=null&&!protocolVersion.isEmpty())out.put("MCP-Protocol-Version",protocolVersion);
  if(reference){
   if(!previous.matches("[A-Za-z0-9_-]{1,64}"))throw new ApiException(422,"INVALID_MCP_TRIAL_SESSION","前序调用标识无效");
   if(protocolVersion==null||protocolVersion.isEmpty())throw new ApiException(422,"MCP_PROTOCOL_VERSION_REQUIRED","继续MCP会话需提供实际协商版本");
   var rows=catalog.db.queryForList("SELECT b.encrypted_mcp_session FROM trial_call_binding b JOIN trial_permission p ON p.id=b.permission_id WHERE b.call_id=? AND b.user_id=? AND b.capability_id=? AND b.interface_id=? AND "+(formal?"p.policy_version=0 AND p.revision_id=?":"p.trial_gateway_revision_id=?"),previous,actor,permit.get("capabilityId"),permit.get("interfaceId"),formal?permit.get("revisionId"):target);
   if(rows.isEmpty())throw new ApiException(404,"MCP_TRIAL_SESSION_NOT_FOUND","前序MCP会话不可用");var encrypted=rows.getFirst().get("encrypted_mcp_session");if(encrypted==null)throw new ApiException(409,"MCP_TRIAL_SESSION_NOT_READY","前序调用未建立可用的MCP会话");
   String session=catalog.vault.decrypt(encrypted.toString(),previous);if(!sid(session))throw new ApiException(409,"MCP_TRIAL_SESSION_INVALID","已保存的MCP会话无效");out.put("Mcp-Session-Id",session);
  }
  return Collections.unmodifiableMap(out);
 }
 Map<String,String> subscriptionHeaders(String actor,Map<String,Object> permit,String previous,String version,String lastEventId){
  if(previous==null||previous.isBlank())throw new ApiException(422,"MCP_TRIAL_SESSION_REQUIRED","请先初始化 MCP 会话");
  if(lastEventId!=null&&!sid(lastEventId))throw new ApiException(422,"INVALID_MCP_EVENT_ID","事件标识长度或格式无效");
  var outgoing=new LinkedHashMap<>(headers(actor,permit,previous,version));
  if(!outgoing.containsKey("Mcp-Session-Id"))throw new ApiException(409,"MCP_TRIAL_SESSION_NOT_READY","此会话不支持继续订阅");
  outgoing.put("Accept","text/event-stream");
  if(lastEventId!=null)outgoing.put("Last-Event-ID",lastEventId);
  return Map.copyOf(outgoing);
 }
 String remember(TrialInvocation.Dispatch dispatch,int status,Map<String,String> requestHeaders,Map<String,String> responseHeaders){
  if(!requestHeaders.containsKey("Accept")||status<200||status>=300)return null;
  // Carry the bound SID forward when the server omits its session header on later calls.
  String value=responseHeaders.getOrDefault("Mcp-Session-Id",requestHeaders.get("Mcp-Session-Id"));if(!sid(value))return "stateless";
  try{
   int changed=catalog.db.update("UPDATE trial_call_binding SET encrypted_mcp_session=? WHERE call_id=?",catalog.vault.encrypt(value,dispatch.admission().callId()),dispatch.admission().callId());
   return changed==1?"bound":"unavailable";
  }catch(RuntimeException e){
   org.slf4j.LoggerFactory.getLogger(McpTrialSessions.class).warn("MCP trial session persistence unavailable");
   return "unavailable";
  }
 }
}
