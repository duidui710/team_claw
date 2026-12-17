package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
/** Own cache artifact and exact capture attribution; stable business policy is revision-scoped. */
final class ResponseCacheNative {
 final CapabilityNativeAdapter n;ResponseCacheNative(CapabilityNativeAdapter n){this.n=n;}
 static void validate(ResponseCache c,CapturePlans.Protocol p){if(c!=null&&((p!=CapturePlans.Protocol.MODEL&&(p==null||!p.isHttp()))||c.ttlSeconds()==null||c.ttlSeconds()<1||c.ttlSeconds()>86400))throw invalid("响应缓存仅支持MODEL或HTTP接口及1至86400秒TTL");}
 String name(Interface i){return "platform-cache-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 String detail(Interface i){return "via_wasm::"+n.connection.namespace+"."+name(i)+"::platform.response-cache.hit";}
 void verifyArtifact(Interface i){GovernanceRedisRegistry.requireConfigured(n,"CACHE_REDIS_UNCONFIGURED");try{new TrialPluginArtifact().verify(n.responseCachePluginUrl,i.protocol()==CapturePlans.Protocol.HTTP?"http-get-json-cache-v2":null);}catch(ApiException e){throw new ApiException(503,"CACHE_ARTIFACT_UNCONFIGURED","精确缓存固定摘要/ABI文件未通过校验");}}
 void remove(Map<String,Object> job,Interface i,Runnable lease){boolean seen=i.responseCache()!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&old.responseCache()!=null));if(seen)n.step(job,"cache-remove:"+i.interfaceId(),n.wasm+name(i),c->null,false,lease);}
 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.responseCache()==null){remove(job,i,lease);return;}validate(i.responseCache(),i.protocol());new TrafficLimitNative(n).ensureRedis(job,lease);
  var consumers=new TreeMap<String,Object>();for(var g:n.grants(job))consumers.put(NativeCredentialGateway.consumer((String)g.get("app_id")),g.get("app_id"));
  var cfg=Map.<String,Object>of("routes",Map.of(i.path(),Map.of("revision",job.get("revision_id"),"ttl",i.responseCache().ttlSeconds(),"protocol",i.protocol().isHttp()?"HTTP":i.protocol().name())),"consumers",consumers,"redis_service","platform-governance-redis","redis_port",n.limitRedisPort,"redis_password",n.limitRedisPassword,"timeout_ms",50);
  String path=java.net.URI.create(n.responseCachePluginUrl).getPath(),sha=path.substring(path.length()-69,path.length()-5);
  var spec=Map.<String,Object>of("url",n.responseCachePluginUrl,"sha256",sha,"phase","AUTHN","priority",10,"failStrategy","FAIL_OPEN","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",n.formalNames(i),"configDisable",false,"config",cfg)));
  n.step(job,"cache:"+i.interfaceId(),n.wasm+name(i),c->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
 }
}
