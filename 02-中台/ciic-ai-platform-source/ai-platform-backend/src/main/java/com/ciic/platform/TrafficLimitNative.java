package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Revision policy translated to native plugins; no management service on the data path. */
final class TrafficLimitNative {
 final CapabilityNativeAdapter n;TrafficLimitNative(CapabilityNativeAdapter n){this.n=n;}
 static void validate(TrafficLimits t,CapturePlans.Protocol protocol){
  if(t==null)return;var values=Arrays.asList(t.requestsPerMinute(),t.requestsPerDay(),t.tokensPerMinute(),t.tokensPerDay());
  if(values.stream().allMatch(Objects::isNull)||values.stream().anyMatch(v->v!=null&&(v<1||v>1000000000)))throw invalid("限流至少声明一个有界正整数阈值");
  if(t.requestsPerMinute()!=null&&t.requestsPerDay()!=null||t.tokensPerMinute()!=null&&t.tokensPerDay()!=null)throw invalid("首期每类限流选择分钟或日窗口之一");
  if(protocol!=CapturePlans.Protocol.MODEL&&(t.tokensPerMinute()!=null||t.tokensPerDay()!=null))throw invalid("Token限流仅适用于MODEL接口");
  if(t.applicationOverrides()!=null){if(t.applicationOverrides().isEmpty()||t.applicationOverrides().size()>64)throw invalid("应用差异限额须1至64项");for(var entry:t.applicationOverrides().entrySet()){var o=entry.getValue();if(entry.getKey()==null||!entry.getKey().matches("[A-Za-z][A-Za-z0-9_-]{0,63}")||o==null||o.applicationOverrides()!=null)throw invalid("应用差异限额标识或嵌套无效");validate(o,protocol);validate(effective(t,o),protocol);}}

 }
 static TrafficLimits effective(TrafficLimits base,TrafficLimits override){if(override==null)return new TrafficLimits(base.requestsPerMinute(),base.requestsPerDay(),base.tokensPerMinute(),base.tokensPerDay());boolean req=override.requestsPerMinute()!=null||override.requestsPerDay()!=null,tok=override.tokensPerMinute()!=null||override.tokensPerDay()!=null;return new TrafficLimits(req?override.requestsPerMinute():base.requestsPerMinute(),req?override.requestsPerDay():base.requestsPerDay(),tok?override.tokensPerMinute():base.tokensPerMinute(),tok?override.tokensPerDay():base.tokensPerDay());}
 void verifyConfiguration(){GovernanceRedisRegistry.requireConfigured(n,"LIMIT_REDIS_UNCONFIGURED");if(n.limitRequestPluginUrl.isBlank()||n.limitTokenPluginUrl.isBlank()||n.limitStatisticsPluginUrl.isBlank())throw new ApiException(503,"LIMIT_ARTIFACT_UNCONFIGURED","限流固定插件地址未配置");}
 String name(Interface i,String type){return "platform-limit-"+type+"-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 void remove(Map<String,Object> job,Interface i,Runnable lease){
  boolean seen=i.trafficLimits()!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&old.trafficLimits()!=null));
  if(!seen)return;for(String type:List.of("requests","tokens","statistics"))n.step(job,"limit-remove:"+i.interfaceId()+":"+type,n.wasm+name(i,type),c->null,false,lease);
 }
 void apply(Map<String,Object> job,Interface i,Runnable lease){
  var t=i.trafficLimits();if(t==null){remove(job,i,lease);return;}verifyConfiguration();validate(t,i.protocol());
  ensureRedis(job,lease);
  var limits=new ArrayList<TrafficLimits>();limits.add(t);if(t.applicationOverrides()!=null)limits.addAll(t.applicationOverrides().values());boolean request=limits.stream().anyMatch(x->x.requestsPerMinute()!=null||x.requestsPerDay()!=null),token=limits.stream().anyMatch(x->x.tokensPerMinute()!=null||x.tokensPerDay()!=null);
  for(String type:List.of("requests","tokens","statistics")){
   boolean enabled=type.equals("requests")?request:token;
   n.step(job,"limit:"+i.interfaceId()+":"+type,n.wasm+name(i,type),c->enabled?resource(job,i,type):null,false,lease);
  }
 }
 void ensureRedis(Map<String,Object> job,Runnable lease){
  GovernanceRedisRegistry.requireConfigured(n,"LIMIT_REDIS_UNCONFIGURED");
  n.step(job,"limit-redis",n.bridge,c->{if(c==null)throw new ApiException(503,"NATIVE_REGISTRY_UNAVAILABLE","原生来源缺失");var target=n.copy(c);var spec=n.map(target.get("spec"));var entries=new ArrayList<Object>((List<?>)spec.getOrDefault("registries",List.of()));var value=Map.of("name","platform-governance-redis","type","dns","domain",n.limitRedisHost,"port",n.limitRedisPort);var existing=entries.stream().map(n::map).filter(r->"platform-governance-redis".equals(r.get("name"))).findFirst();if(existing.isPresent()&&!n.hashing.digest(value).equals(n.hashing.digest(existing.get())))throw new ApiException(409,"LIMIT_REDIS_CONFLICT","治理Redis来源与声明不同");if(existing.isEmpty())entries.add(value);spec.put("registries",entries);return target;},true,lease);
 }
 static Map<String,Object> key(String consumer,TrafficLimits limits,String type){var out=new LinkedHashMap<String,Object>();out.put("key",consumer);if(type.equals("requests")){if(limits.requestsPerMinute()!=null)out.put("query_per_minute",limits.requestsPerMinute());if(limits.requestsPerDay()!=null)out.put("query_per_day",limits.requestsPerDay());}else{if(limits.tokensPerMinute()!=null)out.put("token_per_minute",limits.tokensPerMinute());if(limits.tokensPerDay()!=null)out.put("token_per_day",limits.tokensPerDay());}return out;}
 Map<String,Object> resource(Map<String,Object> job,Interface i,String type){
  var t=i.trafficLimits();Map<String,Object> config;String url;int priority;
  if(type.equals("statistics")){
   var attrs=new ArrayList<Map<String,Object>>();for(String source:List.of("response_body","response_streaming_body"))for(var field:List.of(Map.entry("input_token","usage.prompt_tokens"),Map.entry("output_token","usage.completion_tokens"),Map.entry("total_token","usage.total_tokens"))){var a=new HashMap<String,Object>(Map.of("key",field.getKey(),"value_source",source,"value",field.getValue(),"apply_to_log",true));if(source.equals("response_streaming_body"))a.put("rule","replace");attrs.add(a);}config=Map.of("use_default_response_attributes",false,"attributes",attrs);url=n.limitStatisticsPluginUrl;priority=900;
  }else{
   var limitKeys=new ArrayList<Map<String,Object>>();
   if(t.applicationOverrides()==null)limitKeys.add(key("regexp:^platform-[0-9a-f]{32}$",t,type));
   else {var seenConsumers=new HashSet<String>();for(var grant:n.grants(job)){var scope=n.json.readValue(grant.get("scope_json").toString(),List.class);if(!scope.contains(i.interfaceId()))continue;String app=grant.get("app_id").toString();if(!seenConsumers.add(app))continue;var effective=effective(t,t.applicationOverrides().get(app));var value=key("regexp:^"+NativeCredentialGateway.consumer(app)+"$",effective,type);if(value.size()>1)limitKeys.add(value);}}
   // An empty authorized set is already denied by Key auth; keep a valid nonmatching rule.
   if(limitKeys.isEmpty())limitKeys.add(Map.of("key","regexp:^platform-deny-ungranted$",type.equals("requests")?"query_per_minute":"token_per_minute",1));
   if(type.equals("requests")){url=n.limitRequestPluginUrl;priority=20;}else{url=n.limitTokenPluginUrl;priority=600;}
   config=Map.of("rule_name",name(i,type),"rule_items",List.of(Map.of("limit_by_per_consumer","","limit_keys",limitKeys)),"redis",Map.of("service_name","platform-governance-redis.dns","service_port",n.limitRedisPort,"password",n.limitRedisPassword,"timeout",300));
  }
  var spec=new LinkedHashMap<String,Object>(Map.<String,Object>of("url",url,"priority",priority,"failStrategy",type.equals("statistics")?"FAIL_OPEN":"FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",n.formalNames(i),"configDisable",false,"config",config))));if(type.equals("requests"))spec.put("phase","AUTHN");else if(type.equals("tokens"))spec.put("phase","AUTHZ");
  return n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(i,type),(String)job.get("capability_id"),spec,Map.of());
 }
}
