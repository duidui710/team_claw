package com.ciic.platform;

import java.util.*;

/** Checks that the simple route editor cannot shadow rules from a wider or ambiguous scope. */
final class NativeRequestBlockScope {
 private NativeRequestBlockScope() {}
 static ApiException complex(){return new ApiException(409,"REQUEST_BLOCK_SCOPE_COMPLEX","当前屏蔽规则包含全局、其他范围或组合条件，请在高级策略中查看和维护。");}
 static ApiException complex(String pluginName){return switch(pluginName){case "request-block"->complex();case "ip-restriction"->new ApiException(409,"IP_RESTRICTION_SCOPE_COMPLEX","当前IP访问规则包含全局、其他范围或组合条件，请在高级策略中查看和维护。");case "cors"->new ApiException(409,"CORS_SCOPE_COMPLEX","当前跨域规则包含全局、其他范围或组合条件，请在高级策略中查看和维护。");default->throw new IllegalArgumentException("Unknown business plugin");};}
 static List<Map<String,Object>> checked(List<Map<String,Object>> resources,String target){return checked(resources,target,"request-block");}
 static List<Map<String,Object>> checked(List<Map<String,Object>> resources,String target,String pluginName){
  var matches=new ArrayList<Map<String,Object>>();
  for(var resource:resources){var metadata=GatewayInventory.map(resource.get("metadata"));var labels=GatewayInventory.map(metadata.get("labels"));if(pluginName.equals(labels.get("higress.io/wasm-plugin-name")))matches.add(resource);}
  if(matches.size()>1)throw complex(pluginName);
  if(matches.isEmpty())return List.of();
  var resource=matches.getFirst();var metadata=GatewayInventory.map(resource.get("metadata"));var spec=GatewayInventory.map(resource.get("spec"));
  if(!Boolean.TRUE.equals(spec.get("defaultConfigDisable"))||!(metadata.get("uid") instanceof String)||!(metadata.get("resourceVersion") instanceof String))throw complex(pluginName);
  Object rawRules=spec.get("matchRules");if(rawRules!=null&&!(rawRules instanceof List<?>))throw complex(pluginName);
  int targetRules=0;
  for(Object entry:rawRules instanceof List<?> rules?rules:List.of()){
   if(!(entry instanceof Map<?,?>))throw complex(pluginName);var rule=GatewayInventory.map(entry);
   if(!Set.of("ingress","config","configDisable").containsAll(rule.keySet()))throw complex(pluginName);
   if(!(rule.get("ingress") instanceof List<?> ingress)||ingress.size()!=1||!(ingress.getFirst() instanceof String name)||name.isBlank())throw complex(pluginName);
   if(name.equals(target)&&++targetRules>1)throw complex(pluginName);
  }
  return List.of(Map.of("uid",metadata.get("uid"),"version",metadata.get("resourceVersion"),"spec",spec));
 }

 static Map<String,Object> settings(Map<String,Object> original,Map<String,Object> fields){
  checkSettings(original);
  if(fields==null||!Set.of("enabled","urls","exactUrls","headers","bodies","statusCode","message","caseSensitive").containsAll(fields.keySet())||!(fields.get("enabled") instanceof Boolean)||!(fields.get("urls") instanceof List<?>))throw CapabilityModels.invalid("请求屏蔽配置格式不正确");
  Object status=fields.get("statusCode");if(status!=null&&(!(status instanceof Integer code)||code<100||code>599))throw CapabilityModels.invalid("拦截状态码必须为 100 至 599 的整数");
  Object sensitive=fields.get("caseSensitive");if(sensitive!=null&&!(sensitive instanceof Boolean))throw CapabilityModels.invalid("大小写匹配格式不正确");
  var result=new LinkedHashMap<>(original);
  for(var field:Map.of("urls","block_urls","exactUrls","block_exact_urls","headers","block_headers","bodies","block_bodies").entrySet())if(fields.containsKey(field.getKey())){
   if(!(fields.get(field.getKey()) instanceof List<?> values)||values.size()>500)throw CapabilityModels.invalid("屏蔽内容格式不正确或数量过多");
   var cleaned=new ArrayList<String>();for(Object value:values){if(!(value instanceof String text)||text.isBlank()||text.length()>4096||text.contains("\n")||text.contains("\r"))throw CapabilityModels.invalid("每条屏蔽内容必须为不超过长度限制的单行文本");cleaned.add(text);}
   if(cleaned.isEmpty())result.remove(field.getValue());else {
    var merged=ConsoleMaskedEdit.merge(original.getOrDefault(field.getValue(),List.of()),cleaned);
    // Validate the effective rule, not the redaction marker sent back at a versioned position.
    if(field.getKey().equals("exactUrls")&&(!(merged instanceof List<?> urls)||urls.stream().anyMatch(x->!(x instanceof String text)||!text.startsWith("/"))))throw CapabilityModels.invalid("精确URL须为以 / 开头的相对请求目标");
    result.put(field.getValue(),merged);
   }
  }
  if(fields.containsKey("message")){
   Object message=fields.get("message");
   if(message==null)result.remove("blocked_message");
   else if(message instanceof String text&&text.length()<=4096)result.put("blocked_message",ConsoleMaskedEdit.merge(original.get("blocked_message"),message));
   else throw CapabilityModels.invalid("拦截提示不得超过 4096 个字符");
  }
  if(status==null)result.remove("blocked_code");else result.put("blocked_code",status);
  if(sensitive==null)result.remove("case_sensitive");else result.put("case_sensitive",sensitive);
  if(Boolean.TRUE.equals(fields.get("enabled")))requireSupportedExact(result.get("block_exact_urls"),result.get("block_urls"));
  return result;
 }
 static void requireSupportedExact(Object exact,Object contains){
  // The pinned native runtime only enters its URL branch when block_urls is nonempty.
  // A header/body rule can load the plugin but cannot make exact URL rules effective.
  if(exact instanceof List<?> urls&&!urls.isEmpty()&&!(contains instanceof List<?> clauses&&
    clauses.stream().anyMatch(x->x instanceof String text&&!text.isBlank())))
   throw new ApiException(422,"NATIVE_EXACT_BLOCK_UNSUPPORTED","当前网关插件不支持独立的 URL 精确屏蔽；请求头或正文规则也不能让它生效。未保存配置。");
 }
 static void checkSettings(Map<String,Object> original){
  if(!Set.of("block_urls","block_exact_urls","block_headers","block_bodies","blocked_code","blocked_message","case_sensitive").containsAll(original.keySet()))throw new ApiException(409,"REQUEST_BLOCK_CONFIG_COMPLEX","当前规则包含此表单无法安全维护的字段，请使用高级策略配置。");
  if(original.containsKey("blocked_message")&&!(original.get("blocked_message") instanceof String))throw new ApiException(409,"REQUEST_BLOCK_CONFIG_COMPLEX","当前拦截提示无法通过此表单安全维护。");
  for(String key:List.of("block_urls","block_exact_urls","block_headers","block_bodies"))if(original.containsKey(key)){
   if(!(original.get(key) instanceof List<?> values))throw new ApiException(409,"REQUEST_BLOCK_CONFIG_COMPLEX","当前屏蔽内容格式无法通过此表单安全维护。");
   for(Object value:values)if(!(value instanceof String text)||text.contains("\n")||text.contains("\r"))throw new ApiException(409,"REQUEST_BLOCK_CONFIG_COMPLEX","多行屏蔽内容请使用高级策略配置。");
  }
 }
}
