package com.ciic.platform;

import java.util.*;

/** The business form edits the native route-scoped CORS plugin, never a second policy. */
final class NativeCorsPolicy {
 private NativeCorsPolicy() {}
 private static final Map<String,String> LISTS=Map.of("origins","allow_origins","originPatterns","allow_origin_patterns","methods","allow_methods","headers","allow_headers","exposeHeaders","expose_headers");
 private static final Set<String> CONFIG=Set.of("allow_origins","allow_origin_patterns","allow_methods","allow_headers","expose_headers","allow_credentials","max_age");
 static ApiException complex(){return new ApiException(409,"CORS_CONFIG_COMPLEX","当前跨域规则包含此表单无法安全维护的字段，请使用高级策略配置。");}
 static Map<String,Object> routeContext(List<Map<String,Object>> resources,String target){
  return routeContext(resources,target,true);
 }
 static Map<String,Object> routeContext(List<Map<String,Object>> resources,String target,boolean checkCorsAnnotation){
  var matches=resources.stream().filter(r->target.equals(GatewayInventory.map(r.get("metadata")).get("name"))).toList();
  if(matches.size()!=1)throw new ApiException(409,"CORS_ROUTE_UNAVAILABLE","无法确认当前接口，请刷新后重试。");
  var metadata=GatewayInventory.map(matches.getFirst().get("metadata"));var annotations=GatewayInventory.map(metadata.get("annotations"));
  Object enabled=annotations.get("higress.io/enable-cors");
  if(checkCorsAnnotation&&enabled!=null&&!"false".equalsIgnoreCase(enabled.toString()))throw new ApiException(409,"CORS_ROUTE_CONFLICT","此接口已有另一项跨域设置，请先在高级配置中核对，避免规则冲突。");
  if(!(metadata.get("uid") instanceof String)||!(metadata.get("resourceVersion") instanceof String))throw new ApiException(409,"CORS_ROUTE_UNAVAILABLE","无法确认当前接口版本，请刷新后重试。");
  return Map.of("uid",metadata.get("uid"),"version",metadata.get("resourceVersion"));
 }
 static void checkSettings(Map<String,Object> original){
  if(!CONFIG.containsAll(original.keySet()))throw complex();
  for(String key:LISTS.values())if(original.containsKey(key)){
   if(!(original.get(key) instanceof List<?> values))throw complex();
   for(Object value:values)if(!(value instanceof String text)||text.contains("\n")||text.contains("\r"))throw complex();
  }
  if(original.get("allow_credentials")!=null&&!(original.get("allow_credentials") instanceof Boolean))throw complex();
  if(original.get("max_age")!=null&&(!(original.get("max_age") instanceof Number n)||n.doubleValue()!=Math.rint(n.doubleValue())||n.doubleValue()<0||n.doubleValue()>Integer.MAX_VALUE))throw complex();
 }
 static Map<String,Object> settings(Map<String,Object> original,Map<String,Object> fields){
  checkSettings(original);
  if(fields==null||!Set.of("enabled","origins","originPatterns","methods","headers","exposeHeaders","allowCredentials","maxAge").containsAll(fields.keySet())||!(fields.get("enabled") instanceof Boolean))throw CapabilityModels.invalid("跨域规则格式不正确");
  var result=new LinkedHashMap<>(original);
  for(var entry:LISTS.entrySet()){
   if(!(fields.get(entry.getKey()) instanceof List<?> values)||values.size()>500)throw CapabilityModels.invalid("跨域配置列表格式不正确或数量过多");
   var cleaned=new ArrayList<String>();for(Object value:values){if(!(value instanceof String text)||text.isBlank()||text.length()>4096||text.contains("\n")||text.contains("\r"))throw CapabilityModels.invalid("每条跨域配置须为单行文本");cleaned.add(text);}
   if(cleaned.isEmpty()){if(!(original.get(entry.getValue()) instanceof List<?> old&&old.isEmpty()))result.remove(entry.getValue());}else result.put(entry.getValue(),ConsoleMaskedEdit.merge(original.getOrDefault(entry.getValue(),List.of()),cleaned));
  }
  Object credentials=fields.get("allowCredentials");if(credentials!=null&&!(credentials instanceof Boolean))throw CapabilityModels.invalid("凭据开关格式不正确");
  Object age=fields.get("maxAge");if(age!=null&&(!(age instanceof Integer n)||n<0))throw CapabilityModels.invalid("缓存时间须为非负整数秒");
  if(Boolean.TRUE.equals(credentials)&&((List<?>)fields.get("origins")).contains("*"))throw CapabilityModels.invalid("允许携带凭据时，请在来源模式中使用 *，不能在来源列表中使用 *");
  if(credentials==null)result.remove("allow_credentials");else result.put("allow_credentials",credentials);
  if(age==null)result.remove("max_age");else result.put("max_age",age);
  return result;
 }
}
