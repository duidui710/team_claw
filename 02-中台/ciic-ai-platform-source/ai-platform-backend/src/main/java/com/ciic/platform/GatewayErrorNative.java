package com.ciic.platform;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
/** Exact gateway local-error rules, status preserving. One native rule per resource avoids native rule-order state. */
final class GatewayErrorNative {
 static final String SHA="23683c416ca58dfa58c529ef08ab0f7d96cdd2441ccc6b9907610694d28a298a";
 final CapabilityNativeAdapter n;final PinnedRoutePlugin lifecycle;
 GatewayErrorNative(CapabilityNativeAdapter n){this.n=n;lifecycle=new PinnedRoutePlugin(n);}
 static List<GatewayError> rules(ErrorResponse p){return p==null||p.gatewayErrors()==null?List.of():p.gatewayErrors();}
 static void validate(ErrorResponse p){var values=rules(p);if(values.size()>4)throw ErrorResponseNative.invalid("网关自产错误至多4项精确规则");var seen=new HashSet<String>();for(var r:values)if(r==null||r.status()==null||r.status()<400||r.status()>599||!seen.add(r.status()+"\u0000"+r.matchBody())||r.matchBody()==null||r.matchBody().isBlank()||r.matchBody().getBytes(StandardCharsets.UTF_8).length>4096||r.body()==null||encode(r.body()).getBytes(StandardCharsets.UTF_8).length>16384)throw ErrorResponseNative.invalid("网关自产错误须不同状态/正文匹配组合、精确原正文及有界JSON应答");}
 void verify(){if(!n.captureFourViewsEnabled)throw new ApiException(503,"GATEWAY_ERROR_CAPTURE_REQUIRED","自产错误需要客户端原文采集");PinnedRoutePlugin.url(n.gatewayErrorPluginUrl,SHA,"GATEWAY_ERROR_ARTIFACT_UNCONFIGURED");n.verifyFourViewsArtifact();}
 static Map<String,Object> config(GatewayError r){return Map.of("rules",List.of(Map.of("match",Map.of("statuscode",r.status().toString(),"responsebody",r.matchBody()),"replace",Map.of("statuscode",r.status().toString(),"responsebody",encode(r.body())))),"set_header",List.of(Map.of("content-type","application/json")));}
 void apply(Map<String,Object> job,Interface i,Runnable lease){var values=rules(i.errorResponse());if(values.isEmpty()){remove(job,i,lease);return;}verify();for(int slot=0;slot<4;slot++){String id=i.interfaceId()+":"+slot;if(slot<values.size())lifecycle.write(job,"gwerror",id,n.gatewayErrorPluginUrl,SHA,"AUTHN",1150+slot,n.formalNames(i),config(values.get(slot)),lease);else lifecycle.remove(job,"gwerror",id,lease);}}
 void remove(Map<String,Object> job,Interface i,Runnable lease){if(lifecycle.seen(job,i,x->!rules(x.errorResponse()).isEmpty()))for(int slot=0;slot<4;slot++)lifecycle.remove(job,"gwerror",i.interfaceId()+":"+slot,lease);}
}
