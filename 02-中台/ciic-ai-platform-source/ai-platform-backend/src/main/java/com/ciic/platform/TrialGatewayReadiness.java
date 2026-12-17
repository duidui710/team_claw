package com.ciic.platform;
import java.util.*;
/** Reuse the safe internal credential endpoint; readiness never executes a business request. */
final class TrialGatewayReadiness {
 final CapabilityNativeAdapter n;TrialGatewayReadiness(CapabilityNativeAdapter n){this.n=n;}
 @SuppressWarnings("unchecked") static void authorize(List<Object> rules,String route,String consumer){var found=rules.stream().map(GatewayInventory::map).filter(r->((List<?>)r.getOrDefault("ingress",List.of())).contains(route)).toList();if(found.size()!=1||!List.of(route).equals(found.getFirst().get("ingress"))||Boolean.TRUE.equals(found.getFirst().get("configDisable")))throw new ApiException(409,"TRIAL_PROBE_SCOPE_CONFLICT","试用准备需要既有独立鉴权探针规则");var rule=new LinkedHashMap<>(found.getFirst());var config=new LinkedHashMap<>(GatewayInventory.map(rule.get("config")));var allow=new TreeSet<String>();for(var x:(List<?>)config.getOrDefault("allow",List.of()))allow.add((String)x);allow.add(consumer);config.put("allow",List.copyOf(allow));rule.put("config",config);rules.set(rules.indexOf(found.getFirst()),rule);}
 static boolean internalProbeScope(boolean enabled,List<?> routes,String probe){return enabled&&List.of(probe).equals(routes);}
 void verify(String key){try{int status=n.connection.probe(n.credentialProbePath,"POST","{}",key,false).statusCode();if(status!=200)throw new ApiException(503,"TRIAL_AUTH_PROPAGATING","网关试用凭据尚未同步，继续等待实际鉴权确认");}catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"TRIAL_AUTH_PROPAGATING","试用凭据确认中断");}catch(Exception e){throw new ApiException(503,"TRIAL_AUTH_PROPAGATING","试用凭据尚未完成实际鉴权确认");}}
}
