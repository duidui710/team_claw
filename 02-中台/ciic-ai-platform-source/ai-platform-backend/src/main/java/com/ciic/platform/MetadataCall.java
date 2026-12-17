package com.ciic.platform;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Allowlist for the trusted terminal facts adapter; never accepts headers, payloads or IDs supplied by callers. */
final class MetadataCall {
 static final String EVENT = "OBSERVATION", POLICY = "METADATA_ONLY", CAPTURE = "NOT_REQUESTED";
 private static final Set<String> STATES = Set.of("SUCCEEDED", "UPSTREAM_ERROR", "DENIED", "CANCELLED", "INCOMPLETE");
 private static final Set<String> MCP_STATES = Set.of("RESULT", "TOOL_ERROR", "RPC_ERROR", "CANCELLED", "INCOMPLETE");
 private static final Set<String> KEYS = Set.of("configurationRevisionId", "protocol", "durationMs", "requestBytes", "responseBytes",
     "firstOutputMs", "reportsTokens", "model", "mcpTool", "mcpOutcome");
 record Facts(Instant start, Instant finish, String revision, String kind, Map<String,Object> metadata, Map<String,Object> usage) {}

 static Facts validate(CallController.Event e) {
  if(!matches(e.callId(), "obs_[a-f0-9]{40}") || !e.callId().equals(e.eventId()) || !"FORMAL".equals(e.source())
      || !Integer.valueOf(6).equals(e.schemaVersion()) || !POLICY.equals(e.contentPolicy()) || !CAPTURE.equals(e.captureState())
      || !matches(e.capabilityId(), "[A-Za-z0-9_-]{1,64}") || !matches(e.interfaceId(), "[A-Za-z0-9_-]{1,64}")
      || e.applicationId()!=null && !matches(e.applicationId(), "[A-Za-z0-9_-]{1,64}")
      || e.userId()!=null || e.sessionId()!=null || e.externalRequestId()!=null || e.body()!=null || e.part()!=null || e.partManifest()!=null
      || e.status()==null || !STATES.contains(e.status()) || e.httpStatus()!=null && (e.httpStatus()<100 || e.httpStatus()>599)
      || e.metadata()==null || !KEYS.containsAll(e.metadata().keySet())) throw invalid();
  var metadata = new LinkedHashMap<>(e.metadata());
  String revision = text(metadata,"configurationRevisionId","[A-Za-z0-9_-]{1,64}",true);
  String kind = text(metadata,"protocol","HTTP|MODEL|MCP",true);
  long duration = number(metadata,"durationMs",604800000,true);
  number(metadata,"requestBytes",9_000_000_000_000_000L,false);
  number(metadata,"responseBytes",9_000_000_000_000_000L,false);
  var http=e.httpStatus();
  if("MCP".equals(kind)) {
   text(metadata,"mcpTool","[A-Za-z0-9_.:-]{1,128}",true);
   String outcome=text(metadata,"mcpOutcome","[A-Z_]{1,16}",true);
   if(!MCP_STATES.contains(outcome)||metadata.containsKey("model")||metadata.containsKey("firstOutputMs")||metadata.containsKey("reportsTokens")||e.usage()!=null)throw invalid();
   String expected=switch(outcome){case "RESULT"->"SUCCEEDED";case "CANCELLED"->"CANCELLED";case "INCOMPLETE"->"INCOMPLETE";default->"UPSTREAM_ERROR";};
   if(!expected.equals(e.status()) || "RESULT".equals(outcome) && http!=null && (http<200||http>=300))throw invalid();
  }else{
   if(metadata.containsKey("mcpTool")||metadata.containsKey("mcpOutcome"))throw invalid();
   if("MODEL".equals(kind)){
    text(metadata,"model","[A-Za-z0-9_./:-]{1,128}",false);
    number(metadata,"firstOutputMs",duration,false);
    if(metadata.containsKey("reportsTokens")&&!(metadata.get("reportsTokens") instanceof Boolean) ||
        e.usage()!=null&&(!"SUCCEEDED".equals(e.status())||!Boolean.TRUE.equals(metadata.get("reportsTokens"))))throw invalid();
   }else if(e.usage()!=null||metadata.containsKey("model")||metadata.containsKey("firstOutputMs")||metadata.containsKey("reportsTokens"))throw invalid();
   if("SUCCEEDED".equals(e.status()) && (http==null||http<200||http>=400) || "DENIED".equals(e.status()) && !Integer.valueOf(401).equals(http) && !Integer.valueOf(403).equals(http))throw invalid();
  }
  var usage=e.usage()==null?null:nativeUsage(e.usage());
  Instant start;
  try { start=Instant.parse(e.startedAt()); } catch(RuntimeException bad){throw invalid();}
  if(start.isBefore(Instant.EPOCH)||start.isAfter(Instant.now().plusSeconds(60)))throw invalid();
  var finish=start.plusMillis(duration);
  if(finish.isAfter(Instant.now().plusSeconds(60)))throw invalid();
  metadata.put("contentPolicy", POLICY);
  return new Facts(start,finish,revision,kind,metadata,usage);
 }

 private static Map<String,Object> nativeUsage(Map<String,Object> usage){
  if(!usage.keySet().equals(Set.of("state","protocol","extractorVersion","inputTokens","outputTokens","totalTokens"))
      ||!"MEASURED".equals(usage.get("state"))||!"HIGRESS_AI_STATISTICS_V1".equals(usage.get("protocol"))
      ||number(usage,"extractorVersion",1,true)!=1)throw invalid();
  long max=9_000_000_000_000_000L;
  if(number(usage,"inputTokens",max,true)+number(usage,"outputTokens",max,true)!=number(usage,"totalTokens",max,true))throw invalid();
  return Map.copyOf(usage);
 }

 static boolean sameProtocol(String family, String protocol) {
  return switch(family) {
   case "MCP" -> Set.of("MCP_STREAMABLE_HTTP","MCP_LEGACY_HTTP_SSE").contains(protocol);
   case "MODEL" -> "MODEL".equals(protocol)||protocol.startsWith("OPENAI_")||protocol.endsWith("_RERANK");
   case "HTTP" -> Set.of("HTTP","OCR").contains(protocol);
   default -> false;
  };
 }
 private static long number(Map<String,Object> metadata,String key,long max,boolean required){
  if(!metadata.containsKey(key)&&!required)return -1;
  Object n=metadata.get(key);
  if(!(n instanceof Integer||n instanceof Long)||((Number)n).longValue()<0||((Number)n).longValue()>max)throw invalid();
  return ((Number)n).longValue();
 }
 private static boolean matches(String value,String rule){return value!=null&&value.matches(rule);}
 private static String text(Map<String,Object> metadata,String key,String rule,boolean required){
  if(!metadata.containsKey(key)&&!required)return null;
  if(!(metadata.get(key) instanceof String s)||!matches(s,rule))throw invalid();
  return s;
 }
 private static ApiException invalid(){return new ApiException(422,"INVALID_CALL_OBSERVATION","基础调用记录格式无效");}
}
