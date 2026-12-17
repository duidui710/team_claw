package com.ciic.platform;
import java.util.*;import static com.ciic.platform.CapabilityModels.*;
/** Thin session coordination. Fixed ingress destinations preserve weighted fallback and native AI proxy. */
final class AiSessionNative {
 static final String DYNAMIC_SHA="8213f3391f1bceec877b36d3fb6b69628e8b0a8b97d97d629aaa45c96f3ec202";
 static final String PRIMARY_SHA="a3af2279cb058b2356650b93d0c5b48b4a405035815b29d0c25129c40b352d99";
 final CapabilityNativeAdapter n;AiSessionNative(CapabilityNativeAdapter a){n=a;}
 static boolean enabled(Interface i){
  var pool=i.aiRouting();
  return pool!=null&&(pool.primaryDeploymentId()!=null||pool.sessionAffinity()!=null&&Boolean.TRUE.equals(pool.sessionAffinity().enabled()));
 }
 String plugin(Interface i){return "platform-ai-session-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 String routeName(Interface i,AiDeployment d){return "platform-route-ai-"+n.hashing.digest(List.of(i.interfaceId(),d.deploymentId())).substring(0,32);}
 void verifyArtifact(){try{new TrialPluginArtifact().verify(n.aiSessionPluginUrl);}catch(ApiException e){throw new ApiException(503,"AI_SESSION_ARTIFACT_UNCONFIGURED","会话亲和需已校验的固定WASM产物");}}
 void verifyArtifact(Interface i){
  verifyArtifact();
  String path=java.net.URI.create(n.aiSessionPluginUrl).getPath();
  boolean primaryArtifact=path.endsWith("/"+PRIMARY_SHA+".wasm");
  if(i.aiRouting().primaryDeploymentId()!=null&&!primaryArtifact)throw new ApiException(503,"AI_SESSION_ARTIFACT_UNCONFIGURED","请配置与主备调度版本匹配的固定WASM产物");
  if(AiDynamicNative.enabled(i)&&!primaryArtifact&&!path.endsWith("/"+DYNAMIC_SHA+".wasm"))throw new ApiException(503,"AI_SESSION_ARTIFACT_UNCONFIGURED","联合调度需已验固定会话WASM产物");
 }
 Map<String,Object> route(Map<String,Object> job,Interface i,AiDeployment d){
  var only=new AiDeployment(d.deploymentId(),d.upstreamId(),d.upstreamPath(),d.upstreamModel(),100);var target=new Interface(i.interfaceId(),i.key(),i.path(),i.protocol(),null,null,i.probe(),new AiRouting(i.aiRouting().logicalModel(),List.of(only)),i.cors()).withOperation(i.operation());
  var resource=n.copy(new AiPoolNative(n).route(job,target,false));var metadata=n.map(resource.get("metadata"));metadata.put("name",routeName(i,d));n.map(metadata.get("annotations")).put("higress.io/exact-match-header-x-platform-ai-deployment",d.deploymentId());return resource;
 }
 void apply(Map<String,Object> job,Interface i,Runnable lease){
  var all=new TreeMap<String,AiDeployment>();for(var row:n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")))for(var old:decode(row.get("snapshot_json").toString()).interfaces())if(i.interfaceId().equals(old.interfaceId())&&enabled(old))for(var d:old.aiRouting().deployments())all.put(d.deploymentId(),d);
  if(all.isEmpty()&&!enabled(i))return;
  Set<String> active=enabled(i)?new HashSet<>(i.aiRouting().deployments().stream().map(AiDeployment::deploymentId).toList()):Set.of();
  for(var d:all.values())if(!active.contains(d.deploymentId()))n.step(job,"ai-session-remove:"+i.interfaceId()+":"+d.deploymentId(),n.ingress+routeName(i,d),c->null,false,lease);
  if(!enabled(i)){n.step(job,"ai-session-disable:"+i.interfaceId(),n.wasm+plugin(i),c->null,false,lease);return;}
  for(var d:i.aiRouting().deployments())n.step(job,"ai-session-route:"+i.interfaceId()+":"+d.deploymentId(),n.ingress+routeName(i,d),c->route(job,i,d),false,lease);
  var cfg=new LinkedHashMap<String,Object>(Map.of("interface_id",i.interfaceId(),"logical_model",i.aiRouting().logicalModel(),"deployments",i.aiRouting().deployments().stream().map(d->Map.of("deployment_id",d.deploymentId(),"weight",d.weight())).toList()));
  if(AiDynamicNative.enabled(i))cfg.put("dynamic_fallback",true);
  if(i.aiRouting().primaryDeploymentId()!=null)cfg.put("primary_deployment_id",i.aiRouting().primaryDeploymentId());
  String path=java.net.URI.create(n.aiSessionPluginUrl).getPath(),sha=path.substring(path.length()-69,path.length()-5);
  var spec=Map.<String,Object>of("url",n.aiSessionPluginUrl,"sha256",sha,"phase","AUTHN","priority",300,"failStrategy","FAIL_OPEN","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",n.formalNames(i),"configDisable",false,"config",cfg)));
  n.step(job,"ai-session-context:"+i.interfaceId(),n.wasm+plugin(i),c->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",plugin(i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
 }
 void remove(Map<String,Object> job,Interface i,Runnable lease){var disabled=i.aiRouting()==null?i:new Interface(i.interfaceId(),i.key(),i.path(),i.protocol(),i.upstreamId(),i.upstreamPath(),i.probe(),new AiRouting(i.aiRouting().logicalModel(),i.aiRouting().deployments()));apply(job,disabled,lease);}
}
