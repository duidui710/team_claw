package com.ciic.platform;
import java.net.URI;
import java.util.*;
import java.util.function.Predicate;
import static com.ciic.platform.CapabilityModels.*;
/** Common owned-resource lifecycle only; each policy owns its native translation. */
final class PinnedRoutePlugin {
 final CapabilityNativeAdapter n;
 PinnedRoutePlugin(CapabilityNativeAdapter n){this.n=n;}
 static void url(String value,String sha,String code){
  try{var u=URI.create(value);if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||Arrays.asList(u.getPath().split("/")).contains("..")||!u.getPath().endsWith("/"+sha+".wasm"))throw new IllegalArgumentException();}
  catch(Exception e){throw new ApiException(503,code,"固定原生插件产物未配置");}
 }
 String name(String type,String id){return "platform-"+type+"-"+n.hashing.digest(id).substring(0,32);}
 void write(Map<String,Object> job,String type,String id,String url,String sha,String phase,int priority,List<String> routes,Map<String,Object> config,Runnable lease){
  String name=name(type,id);var spec=Map.<String,Object>of("url",url,"sha256",sha,"phase",phase,"priority",priority,"failStrategy",type.equals("gwerror")?"FAIL_OPEN":"FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",routes,"configDisable",false,"config",config)));
  n.step(job,type+":"+id,n.wasm+name,c->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,(String)job.get("capability_id"),spec,Map.of()),false,lease);
 }
 boolean seen(Map<String,Object> job,Interface i,Predicate<Interface> enabled){return enabled.test(i)||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&enabled.test(old)));}
 void remove(Map<String,Object> job,String type,String id,Runnable lease){n.step(job,type+"-remove:"+id,n.wasm+name(type,id),c->null,false,lease);}
}
