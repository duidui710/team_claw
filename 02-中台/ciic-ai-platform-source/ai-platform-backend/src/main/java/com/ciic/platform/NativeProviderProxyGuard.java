package com.ciic.platform;
import java.net.URI;import java.util.*;

/** Apply the same effective proxy limits to native OpenAI-compatible provider forms. */
final class NativeProviderProxyGuard {
 static void verify(Map<String,Object> before,Map<String,Object> desired,String method){
  if(!"openai".equals(desired.get("type"))||Objects.toString(desired.get("proxyName"),"").isBlank())return;
  var current=project(before,false);var next=project(desired,true);ConsoleServiceSources.validateProxy(current,next,method);
 }
 private static Map<String,Object> project(Map<String,Object> provider,boolean required){
  var raw=GatewayInventory.map(provider.get("rawConfigs"));String url=Objects.toString(raw.get("openaiCustomUrl"),"");
  if(url.isBlank()&&raw.get("openaiCustomUrls") instanceof List<?> list&&!list.isEmpty())url=Objects.toString(list.getFirst(),"");
  if(url.isBlank()&&!raw.containsKey("openaiCustomServiceName")&&"openai".equals(provider.get("type")))url="https://api.openai.com/v1";
  if(url.isBlank()){if(required)throw CapabilityModels.invalid("使用代理时必须填写唯一的 HTTPS 服务地址");return Map.of();}
  try{
   URI uri=URI.create(url);String scheme=Objects.toString(uri.getScheme(),"").toLowerCase(Locale.ROOT);if(uri.getHost()==null||uri.getRawUserInfo()!=null||!Set.of("http","https").contains(scheme))throw new IllegalArgumentException();
   var addresses=new LinkedHashSet<String>();addresses.add(uri.getHost());for(String key:List.of("openaiCustomUrls","openaiExtraCustomUrls"))if(raw.get(key) instanceof List<?> list)for(Object item:list){String value=Objects.toString(item,"");if(!value.isBlank()){URI extra=URI.create(value);if(extra.getHost()==null||!value.equals(url))addresses.add(value);}}
   int port=uri.getPort()<0?("https".equals(scheme)?443:80):uri.getPort();var out=new LinkedHashMap<String,Object>();out.put("type",raw.containsKey("openaiCustomServiceName")?"service":"dns");out.put("protocol",scheme);out.put("port",port);out.put("domain",String.join(",",addresses));out.put("proxyName",Objects.toString(provider.get("proxyName"),""));return out;
  }catch(IllegalArgumentException e){if(required)throw CapabilityModels.invalid("使用代理时必须填写唯一的 HTTPS 服务地址");return Map.of();}
 }
}
