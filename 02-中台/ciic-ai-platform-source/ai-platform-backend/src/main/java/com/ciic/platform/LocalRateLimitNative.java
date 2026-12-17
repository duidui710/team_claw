package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
/** Local buckets run after authentication and before proxy/transform filters can alter the trusted consumer header. */
final class LocalRateLimitNative {
 static final String SHA="094192da73ede867eac11edf3f2bd2d4463d05d1cbfb1976f9b062ece809d998";
 final CapabilityNativeAdapter n;final PinnedRoutePlugin lifecycle;
 LocalRateLimitNative(CapabilityNativeAdapter n){this.n=n;lifecycle=new PinnedRoutePlugin(n);}
 static void validate(LocalRateLimit p){if(p==null)return;if((p.requestsPerSecond()==null)==(p.requestsPerMinute()==null)||Arrays.asList(p.requestsPerSecond(),p.requestsPerMinute()).stream().anyMatch(v->v!=null&&(v<1||v>1000000000)))throw new ApiException(422,"INVALID_LOCAL_RATE_LIMIT","本地限流须选择每秒或每分钟的一个有界正整数");}
 void verify(){PinnedRoutePlugin.url(n.localRateLimitPluginUrl,SHA,"LOCAL_RATE_ARTIFACT_UNCONFIGURED");}
 Map<String,Object> config(Map<String,Object> job,Interface i){var keys=new ArrayList<Map<String,Object>>();for(String consumer:n.allowed(i,n.grants(job))){var key=new LinkedHashMap<String,Object>();key.put("key",consumer);key.put(i.localRateLimit().requestsPerSecond()!=null?"query_per_second":"query_per_minute",i.localRateLimit().requestsPerSecond()!=null?i.localRateLimit().requestsPerSecond():i.localRateLimit().requestsPerMinute());keys.add(key);}if(keys.isEmpty())keys.add(Map.of("key","platform-deny-ungranted","query_per_minute",1));return Map.of("limit_by_header","x-mse-consumer","limit_keys",keys);}
 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.localRateLimit()==null){remove(job,i,lease);return;}verify();lifecycle.write(job,"localrate",i.interfaceId(),n.localRateLimitPluginUrl,SHA,"AUTHZ",10,n.formalNames(i),config(job,i),lease);}
 void remove(Map<String,Object> job,Interface i,Runnable lease){if(lifecycle.seen(job,i,x->x.localRateLimit()!=null))lifecycle.remove(job,"localrate",i.interfaceId(),lease);}
}
