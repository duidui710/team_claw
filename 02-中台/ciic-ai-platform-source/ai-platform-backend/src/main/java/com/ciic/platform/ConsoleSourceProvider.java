package com.ciic.platform;
import java.net.URI;
import java.util.*;

/** A native provider's generated DNS source and its endpoint remain one configuration. */
final class ConsoleSourceProvider {
 record Change(String provider,Map<String,Object> before,Map<String,Object> desired){}
 static boolean generatedProvider(String name){return name.startsWith("llm-")&&name.endsWith(".internal");}
 static boolean proxyEditable(GatewayConsoleOperations ops,String name){
  if(!generatedProvider(name))return true;
  String provider=name.substring(4,name.length()-9);
  try{var item=GatewayInventory.map(ops.nativeApi.call("GET","/v1/ai/providers/"+provider,null).document().get("data"));var raw=GatewayInventory.map(item.get("rawConfigs"));return "openai".equals(item.get("type"))&&raw.get("openaiCustomUrl") instanceof String url&&!url.isBlank();}
  catch(ApiException e){if(e.status==404)return false;throw e;}
 }
 static Change prepare(GatewayConsoleOperations ops,Map<String,Object> before,Map<String,Object> desired){
  String name=before.get("name").toString();if(!generatedProvider(name))return null;
  String provider=name.substring(4,name.length()-9);Map<String,Object> original;
  try{original=GatewayInventory.map(ops.nativeApi.call("GET","/v1/ai/providers/"+provider,null).document().get("data"));}catch(ApiException e){if(e.status==404)return null;throw e;}
  var raw=GatewayInventory.map(original.get("rawConfigs"));if(!"openai".equals(original.get("type"))||!(raw.get("openaiCustomUrl") instanceof String url)||url.isBlank())return null;
  var a=new LinkedHashMap<>(before);var b=new LinkedHashMap<>(desired);a.values().removeIf(Objects::isNull);b.values().removeIf(Objects::isNull);for(String key:List.of("domain","port","protocol","proxyName","version")){a.remove(key);b.remove(key);}if(!ops.hashing.digest(a).equals(ops.hashing.digest(b)))throw CapabilityModels.invalid("此来源的发现参数由模型提供者维护；请在模型提供者中修改连接设置");
  try{
   var uri=URI.create(url);String protocol=Objects.toString(desired.get("protocol"),"");if(protocol.isBlank())protocol=uri.getScheme();
   boolean sameAddress=Objects.equals(before.get("domain"),desired.get("domain"))&&Objects.equals(before.get("port"),desired.get("port"))&&Objects.equals(before.get("protocol"),desired.get("protocol"));
   String endpoint=sameAddress?url:new URI(protocol,uri.getUserInfo(),desired.get("domain").toString(),((Number)desired.get("port")).intValue(),uri.getPath(),uri.getQuery(),uri.getFragment()).toASCIIString();
   var next=new LinkedHashMap<>(original);var options=new LinkedHashMap<>(raw);options.put("openaiCustomUrl",endpoint);
   if(options.get("openaiCustomUrls") instanceof List<?> urls)options.put("openaiCustomUrls",urls.stream().map(value->url.equals(value)?endpoint:value).toList());
   next.put("rawConfigs",options);next.put("proxyName",desired.get("proxyName"));return new Change(provider,original,next);
  }catch(Exception e){throw CapabilityModels.invalid("模型提供者地址不能由当前来源无损转换，请在提供者中修改完整地址");}
 }
 static void apply(GatewayConsoleOperations ops,Change change){ops.nativeApi.call("PUT","/v1/ai/providers/"+change.provider(),change.desired());}
 static void rollback(GatewayConsoleOperations ops,Change change){var current=GatewayInventory.map(ops.nativeApi.call("GET","/v1/ai/providers/"+change.provider(),null).document().get("data"));var actual=new LinkedHashMap<>(current);actual.remove("version");var expected=new LinkedHashMap<>(change.desired());expected.remove("version");if(!ops.hashing.digest(actual).equals(ops.hashing.digest(expected)))throw new ApiException(409,"NATIVE_DRIFT","提供者已被另一操作修改，不能覆盖其凭据或地址");var before=new LinkedHashMap<>(change.before());before.put("version",current.get("version"));ops.nativeApi.call("PUT","/v1/ai/providers/"+change.provider(),before);}
}
