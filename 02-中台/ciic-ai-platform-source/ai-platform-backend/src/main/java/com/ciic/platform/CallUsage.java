package com.ciic.platform;

import java.util.*;

/** Immutable upstream facts, never estimates or a charge ledger. */
final class CallUsage {
 private static final Set<String> FIELDS=Set.of("state","protocol","extractorVersion","inputTokens","outputTokens","totalTokens");
 private static final Set<String> MEASUREMENTS=Set.of("requests","requestBytes","responseBytes","durationMs","vectors",
     "dimensions","rankedDocuments","reportedTokens","searchUnits","audioMs","characters","images","connections",
     "responseEvents","completedResponses");
 static Map<String,Object> validate(Map<String,Object> usage){
  if(usage==null)throw invalid();
  if("INTERFACE_USAGE_V1".equals(usage.get("protocol")))return interfaceUsage(usage);
  if("GATEWAY_RESPONSE_CACHE_V1".equals(usage.get("protocol"))){
   var fields=new HashSet<>(FIELDS);fields.add("responseCacheStatus");
   if(!usage.keySet().equals(fields)||integer(usage.get("extractorVersion"))!=1||!"MODEL_NOT_CALLED".equals(usage.get("state"))||!"HIT".equals(usage.get("responseCacheStatus")))throw invalid();
   for(String field:List.of("inputTokens","outputTokens","totalTokens"))if(usage.get(field)!=null)throw invalid();
   return new TreeMap<>(usage);
  }
  long version=integer(usage.get("extractorVersion"));
  var fields=new HashSet<>(FIELDS);
  if(version==2)fields.addAll(Set.of("cacheState","cachedInputTokens","uncachedInputTokens"));
  if(!Set.of(1L,2L).contains(version)||!usage.keySet().equals(fields)||!("OPENAI_CHAT_V"+version).equals(usage.get("protocol")))throw invalid();
  String state=String.valueOf(usage.get("state"));
  if(!Set.of("MEASURED","PENDING_USAGE").contains(state))throw invalid();
  var clean=new TreeMap<String,Object>();clean.put("state",state);clean.put("protocol","OPENAI_CHAT_V"+version);clean.put("extractorVersion",(int)version);
  if("PENDING_USAGE".equals(state)){
   for(String field:List.of("inputTokens","outputTokens","totalTokens")){if(usage.get(field)!=null)throw invalid();clean.put(field,null);}
  }else{
   long input=integer(usage.get("inputTokens")),output=integer(usage.get("outputTokens")),total=integer(usage.get("totalTokens"));
   if(input<0||output<0||total<0||input+output!=total)throw invalid();
   clean.put("inputTokens",input);clean.put("outputTokens",output);clean.put("totalTokens",total);
  }
  if(version==2){
   String cache=String.valueOf(usage.get("cacheState"));
   if(!Set.of("MEASURED","UNKNOWN").contains(cache))throw invalid();
   clean.put("cacheState",cache);
   if("UNKNOWN".equals(cache)){
    for(String field:List.of("cachedInputTokens","uncachedInputTokens")){if(usage.get(field)!=null)throw invalid();clean.put(field,null);}
   }else{
    long cached=integer(usage.get("cachedInputTokens")),uncached=integer(usage.get("uncachedInputTokens"));
    if(!"MEASURED".equals(state)||cached<0||uncached<0||cached+uncached!=integer(clean.get("inputTokens")))throw invalid();
    clean.put("cachedInputTokens",cached);clean.put("uncachedInputTokens",uncached);
   }
  }
  return clean;
 }
 private static Map<String,Object> interfaceUsage(Map<String,Object> usage){
  var fields=new HashSet<>(FIELDS);
  fields.addAll(Set.of("interfaceProtocol","measurements"));
  if(!fields.equals(usage.keySet())||integer(usage.get("extractorVersion"))!=1||!"MEASURED".equals(usage.get("state"))
     ||!(usage.get("measurements") instanceof Map<?,?> metrics)||integer(metrics.get("requests"))!=1
     ||!(usage.get("interfaceProtocol") instanceof String protocol)||"MODEL".equals(protocol)
     ||Arrays.stream(CapturePlans.Protocol.values()).noneMatch(p->p.name().equals(protocol)))throw invalid();
  var clean=new TreeMap<String,Object>(usage);
  var measurements=new TreeMap<String,Long>();
  for(var metric:metrics.entrySet()){
   long value=integer(metric.getValue());
   if(!(metric.getKey() instanceof String key)||!MEASUREMENTS.contains(key)||value<0)throw invalid();
   measurements.put(key,value);
  }
  clean.put("measurements",measurements);
  if(usage.get("inputTokens")==null&&usage.get("outputTokens")==null&&usage.get("totalTokens")==null)return clean;
  long input=integer(usage.get("inputTokens")),output=integer(usage.get("outputTokens")),total=integer(usage.get("totalTokens"));
  if(input<0||output<0||total<0||input+output!=total)throw invalid();
  clean.put("inputTokens",input);clean.put("outputTokens",output);clean.put("totalTokens",total);
  return clean;
 }
 /** Enrich an unknown fact, never change already confirmed counts or downgrade its profile. */
 static boolean refinement(Map<String,Object> prior,Map<String,Object> next){
  var old=validate(prior);var fresh=validate(next);
  if("INTERFACE_USAGE_V1".equals(old.get("protocol"))||"INTERFACE_USAGE_V1".equals(fresh.get("protocol")))return false;
  if("MODEL_NOT_CALLED".equals(old.get("state"))||"MODEL_NOT_CALLED".equals(fresh.get("state")))return false;
  if(integer(fresh.get("extractorVersion"))<integer(old.get("extractorVersion")))return false;
  if("PENDING_USAGE".equals(old.get("state")))return "MEASURED".equals(fresh.get("state"))||integer(fresh.get("extractorVersion"))>integer(old.get("extractorVersion"));
  if(!"MEASURED".equals(fresh.get("state")))return false;
  for(String key:List.of("inputTokens","outputTokens","totalTokens"))if(integer(old.get(key))!=integer(fresh.get(key)))return false;
  return !"MEASURED".equals(old.get("cacheState"))&&("MEASURED".equals(fresh.get("cacheState"))||integer(fresh.get("extractorVersion"))>integer(old.get("extractorVersion")));
 }
 private static long integer(Object value){
  if(!(value instanceof Integer||value instanceof Long||value instanceof Short||value instanceof Byte))return -1;
  long n=((Number)value).longValue();return n>=0&&n<=9_000_000_000_000_000L?n:-1;
 }
 private static ApiException invalid(){return new ApiException(422,"INVALID_USAGE","用量事实格式无效");}
}
