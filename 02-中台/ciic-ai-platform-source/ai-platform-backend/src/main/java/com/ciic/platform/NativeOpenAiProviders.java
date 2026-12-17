package com.ciic.platform;

import java.net.URI;
import java.util.*;

/** Strict read adapter for the explicit-URL OpenAI contract of the official 2.2.5 distribution. */
final class NativeOpenAiProviders {
 private static final Set<String> VERIFIED_FIELDS=Set.of("id","type","protocol","openaiCustomUrl","apiTokens");
 private final CapabilityNativeAdapter api;
 NativeOpenAiProviders(CapabilityNativeAdapter api){this.api=api;}

 record Snapshot(Map<String,Object> plugin,NativeServiceSources.Snapshot sources,Map<String,Map<String,Object>> providers){}

 Snapshot read(String selected){
  if(api.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)throw unsupported();
  var path=api.connection.wasm()+NativeProviderLocation.NAME;
  var plugin=api.request(path,"GET",null);
  var entries=entries(api.connection.namespace,plugin);
  var sources=entries.isEmpty()||selected!=null&&!entries.containsKey(selected)
      ?null:new NativeServiceSources(api).read();
  if(sources!=null&&!sameRevision(plugin,api.request(path,"GET",null)))
   throw new ApiException(409,"NATIVE_PROVIDER_READ_CHANGED","读取服务来源期间提供者已变化，请刷新后重试");
  var forms=new LinkedHashMap<String,Map<String,Object>>();
  for(var item:entries.entrySet()){
   if(selected==null||selected.equals(item.getKey())){
    String sourceName="llm-"+item.getKey()+".internal";
    forms.put(item.getKey(),project(item.getValue(),sources.row(sourceName)));
   }
  }
  return new Snapshot(plugin,sources,Collections.unmodifiableMap(forms));
 }

 static Map<String,Map<String,Object>> entries(String namespace,Map<String,Object> plugin){
  var entries=new TreeMap<String,Map<String,Object>>();
  if(plugin==null)return entries;
  if(!NativeProviderLocation.officialPlugin(namespace,plugin))throw unsupported();
  var meta=GatewayInventory.map(plugin.get("metadata"));
  var labels=GatewayInventory.map(meta.get("labels"));
  if(!"2.0.3".equals(labels.get("higress.io/wasm-plugin-version"))||
     !(meta.get("resourceVersion") instanceof String version)||version.isBlank())throw unsupported();
  if(!(plugin.get("spec") instanceof Map<?,?> spec))throw unsupported();
  Object config=spec.get("defaultConfig");
  if(config==null||config instanceof Map<?,?> map&&!map.containsKey("providers"))return entries;
  if(!(config instanceof Map<?,?> map)||!(map.get("providers") instanceof List<?> list))throw unsupported();
  for(Object value:list){
   var entry=GatewayInventory.map(value);
   if(!(entry.get("id") instanceof String name)||!name.matches("[a-z0-9](?:[a-z0-9-]{0,48}[a-z0-9])?")||
      entries.putIfAbsent(name,entry)!=null)throw unsupported();
  }
  return entries;
 }

 static boolean sameRevision(Map<String,Object> before,Map<String,Object> after){
  if(before==null||after==null)return false;
  var a=GatewayInventory.map(before.get("metadata"));var b=GatewayInventory.map(after.get("metadata"));
  return a.get("uid") instanceof String uid&&!uid.isBlank()&&uid.equals(b.get("uid"))&&
      a.get("resourceVersion") instanceof String version&&!version.isBlank()&&version.equals(b.get("resourceVersion"));
 }

 static Map<String,Object> project(Map<String,Object> entry,Map<String,Object> source){
  if(!"openai".equals(entry.get("type"))||!"openai".equals(entry.get("protocol"))||
     !VERIFIED_FIELDS.equals(entry.keySet())||
     !(entry.get("openaiCustomUrl") instanceof String url)||
     !(entry.get("apiTokens") instanceof List<?> tokens)||tokens.stream().anyMatch(token->!(token instanceof String)))throw unsupported();
  URI uri;
  try{uri=URI.create(url);}catch(IllegalArgumentException e){throw unsupported();}
  String protocol=Objects.toString(uri.getScheme(),"");
  if(!Set.of("http","https").contains(protocol)||uri.getHost()==null||uri.getUserInfo()!=null||
     uri.getRawQuery()!=null||uri.getRawFragment()!=null||uri.getPort()==0||uri.getPort()>65535)throw unsupported();
  int port=uri.getPort()<0?(protocol.equals("https")?443:80):uri.getPort();
  if(!("llm-"+entry.get("id")+".internal").equals(source.get("name"))||!"dns".equals(source.get("type"))||
     !uri.getHost().equals(source.get("domain"))||!(source.get("port") instanceof Number n)||n.doubleValue()!=port||
     !protocol.equals(source.get("protocol"))||source.get("proxyName")!=null&&!(source.get("proxyName") instanceof String))
   throw new ApiException(409,"NATIVE_PROVIDER_SOURCE_MISMATCH","提供者与其原生服务来源不一致，请核对网关配置");
  var form=new LinkedHashMap<String,Object>();
  form.put("name",entry.get("id"));form.put("type","openai");form.put("protocol","openai/v1");
  form.put("tokens",tokens);form.put("tokenFailoverConfig",null);form.put("proxyName",source.get("proxyName"));
  form.put("rawConfigs",entry);
  return form;
 }

 private static ApiException unsupported(){
  return new ApiException(503,"NATIVE_PROVIDER_CONTRACT_UNVERIFIED","当前提供者配置不在已验证的原生读取范围内");
 }
}
