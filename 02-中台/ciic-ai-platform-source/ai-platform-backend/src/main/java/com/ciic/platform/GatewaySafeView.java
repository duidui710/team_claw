package com.ciic.platform;
import java.util.*;
import java.util.regex.Pattern;
/** Read-side redaction only. Never used as a write-back document. */
final class GatewaySafeView {
 static final String HIDDEN="[已隐藏凭据]";
 static final Pattern SECRET=Pattern.compile("(?i).*(password|passwd|secret|credential|apitoken|api_token|api.?key|authorization|access.?key|private.?key|client.?secret|signing.?key|capture.?key|context.?keys|signingkey|encrypted|cookie|token).*"),BEARER=Pattern.compile("(?i)Bearer\\s+[^\\s,;\\\"\\r\\n]+" );
 static Object value(String key,Object v){
  if(OperationScope.ANNOTATION.equals(key)&&v instanceof String s){
   try{
    var scope=OperationScope.decode(s);
    if(scope==null)return HIDDEN;
    Object shown=scope.hasSelector()?value(scope.jsonField(),scope.jsonValue()):scope.jsonValue()==null?null:HIDDEN;
    return CapabilityModels.encode(new OperationScope(scope.method(),scope.jsonField(),Objects.toString(shown,null),scope.source()));
   }catch(RuntimeException invalid){return HIDDEN;}
  }
  if("hasCredential".equals(key)){
   if(v instanceof Boolean)return v;
   if(v instanceof Number n&&Set.of(0d,1d).contains(n.doubleValue()))return n.intValue()==1;
  }
  if(Set.of("allowCredentials","allow_credentials").contains(key)&&(v==null||v instanceof Boolean))return v;
  if(!Set.of("allowedCredentialTypes","credentialType").contains(key)&&(key.equalsIgnoreCase("key")||SECRET.matcher(key).matches())&&!(v instanceof Number && (key.matches("(?i).*(?:tokens_per_|max.?tokens|input.?tokens|output.?tokens|total.?tokens|token.?quota).*")||Set.of("tokensPerMinute","tokensPerDay").contains(key))))return HIDDEN;
  if(v instanceof Map<?,?> m){boolean sensitiveField=List.of("name","key","header","field","jsonField").stream().anyMatch(k->m.get(k) instanceof String x&&(SECRET.matcher(x).matches()||x.equalsIgnoreCase("key")));var out=new TreeMap<String,Object>();m.forEach((k,x)->out.put(k.toString(),sensitiveField&&Set.of("value","values","matchValue","jsonValue").contains(k.toString())?HIDDEN:value(k.toString().equals("key")&&(m.containsKey("matchType")||m.containsKey("source")||m.containsKey("value"))?"fieldName":k.toString(),x)));return out;}
  if(v instanceof List<?> l)return l.stream().map(x->value(key,x)).toList();
  if(v instanceof String s){if(s.matches("(?is).*\\b(?:api[-_]?key|authorization|x[-_]?auth[-_]?token|cookie|set-cookie)\\s*[:= ].*"))return HIDDEN;if(s.matches("(?is).*https?://[^/\\s]+@.*")||s.matches("(?is).*[?&](?:token|key|signature|credential)=[^&]+.*"))return HIDDEN;return BEARER.matcher(s).replaceAll("Bearer "+HIDDEN);}
  return v;
 }
 static Map<String,Object> annotations(Map<String,Object> input){var out=new TreeMap<String,Object>();input.forEach((k,v)->{if(!k.equals("kubectl.kubernetes.io/last-applied-configuration"))out.put(k,value(k,v));});return out;}
}
