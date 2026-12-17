package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Fixed native service selection; no Java forwarding, endpoint discovery or global counters. */
final class AiDynamicNative {
 static final String HEADER="x-platform-ai-selected-cluster";
 static final String SHA="e668c800ed7694257c08de71cfc4cffb24e19b40ac2d374b9eb8062edcf33c05";
 final CapabilityNativeAdapter n;
 AiDynamicNative(CapabilityNativeAdapter adapter){n=adapter;}
 static boolean enabled(Interface i){return i.aiRouting()!=null&&i.aiRouting().loadBalancing()!=null;}
 static void validate(AiRouting pool,MessageTransform transform){
  if(pool.loadBalancing()==null)return;
  if(!"LEAST_BUSY".equals(pool.loadBalancing().strategy()))throw invalid();
  if(transform!=null)for(var rule:MessageTransformNative.rules(transform.requestRules()))if(rule!=null&&rule.target()==TransformTarget.HEADER&&(HEADER.equalsIgnoreCase(rule.key())||rule.newKey()!=null&&HEADER.equalsIgnoreCase(rule.newKey())))throw invalid();
 }
 static ApiException invalid(){return new ApiException(422,"INVALID_AI_LOAD_BALANCING","AI动态调度策略或保留Header配置无效");}
 void verifyConfiguration(){
  try{var u=java.net.URI.create(n.aiLoadPluginUrl);if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||Arrays.asList(u.getPath().split("/")).contains("..")||!u.getPath().endsWith("/"+SHA+".wasm"))throw new IllegalArgumentException();}
  catch(Exception e){throw new ApiException(503,"AI_LOAD_ARTIFACT_UNCONFIGURED","AI动态调度已验固定产物尚未配置");}
  new MessageTransformNative(n).verifyConfiguration();
 }
 void verifyConfiguration(Interface i){if(AiSessionNative.enabled(i)){// The configured transformer remains a deployment prerequisite, but is not applied in joint mode.
   verifyConfiguration();new AiSessionNative(n).verifyArtifact(i);
  }else verifyConfiguration();}
 String plugin(Interface i,boolean clean){return "platform-ai-"+(clean?"loadclean":"load")+"-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 String routeName(Interface i,AiDeployment d){return "platform-route-ai-load-"+n.hashing.digest(List.of(i.interfaceId(),d.deploymentId())).substring(0,32);}
 String cluster(Map<String,Object> job,Interface i,AiDeployment d){var pool=new AiPoolNative(n);var upstream=pool.upstream(i,d);return "outbound|"+upstream.get("port")+"||"+pool.target(job,i,d,upstream);}
 Map<String,Object> route(Map<String,Object> job,Interface i,AiDeployment d){
  var only=new AiDeployment(d.deploymentId(),d.upstreamId(),d.upstreamPath(),d.upstreamModel(),100);
  var target=new Interface(i.interfaceId(),i.key(),i.path(),i.protocol(),null,null,i.probe(),new AiRouting(i.aiRouting().logicalModel(),List.of(only)),i.cors()).withOperation(i.operation());
  var resource=n.copy(new AiPoolNative(n).route(job,target,false));var metadata=n.map(resource.get("metadata"));metadata.put("name",routeName(i,d));n.map(metadata.get("annotations")).put("higress.io/exact-match-header-"+HEADER,cluster(job,i,d));return resource;
 }
 Map<String,Object> spec(Map<String,Object> job,Interface i,boolean clean){
  Object cfg=clean?Map.of("reqRules",List.of(Map.of("operate","remove","headers",List.of(Map.of("key",HEADER))))):Map.of("lb_type","cluster","lb_policy","cluster_metrics","lb_config",Map.of("mode","LeastBusy","rate_limit",1,"queue_size",32,"cluster_header",HEADER,"service_list",i.aiRouting().deployments().stream().map(d->cluster(job,i,d)).toList()));
  var matches=new ArrayList<Map<String,Object>>();if(!clean&&AiSessionNative.enabled(i))matches.add(Map.of("ingress",i.aiRouting().deployments().stream().map(d->new AiSessionNative(n).routeName(i,d)).toList(),"configDisable",true));var selectedRoutes=new HashSet<String>();if(!clean&&AiSessionNative.enabled(i))for(var d:i.aiRouting().deployments())selectedRoutes.add(new AiSessionNative(n).routeName(i,d));matches.add(Map.of("ingress",n.formalNames(i).stream().filter(name->!selectedRoutes.contains(name)).toList(),"configDisable",false,"config",cfg));
  var result=new LinkedHashMap<String,Object>();result.put("url",clean?n.messageTransformPluginUrl:n.aiLoadPluginUrl);if(!clean)result.put("sha256",SHA);result.put("phase","AUTHN");result.put("priority",clean?450:200);result.put("failStrategy",clean?"FAIL_CLOSE":"FAIL_OPEN");result.put("defaultConfigDisable",true);result.put("matchRules",matches);return result;
 }
 void apply(Map<String,Object> job,Interface i,Runnable lease){
  var all=new TreeMap<String,AiDeployment>();for(var row:n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")))for(var old:decode(row.get("snapshot_json").toString()).interfaces())if(i.interfaceId().equals(old.interfaceId())&&enabled(old))for(var d:old.aiRouting().deployments())all.put(d.deploymentId(),d);
  if(all.isEmpty()&&!enabled(i))return;
  Set<String> active=enabled(i)?new HashSet<>(i.aiRouting().deployments().stream().map(AiDeployment::deploymentId).toList()):Set.of();
  for(var d:all.values())if(!active.contains(d.deploymentId()))n.step(job,"ai-load-remove:"+i.interfaceId()+":"+d.deploymentId(),n.ingress+routeName(i,d),c->null,false,lease);
  if(enabled(i))for(var d:i.aiRouting().deployments())n.step(job,"ai-load-route:"+i.interfaceId()+":"+d.deploymentId(),n.ingress+routeName(i,d),c->route(job,i,d),false,lease);
  for(boolean clean:List.of(true,false))n.step(job,"ai-load:"+i.interfaceId()+":"+clean,n.wasm+plugin(i,clean),c->enabled(i)&&(!clean||!AiSessionNative.enabled(i))?n.resource("extensions.higress.io/v1alpha1","WasmPlugin",plugin(i,clean),(String)job.get("capability_id"),spec(job,i,clean),Map.of()):null,false,lease);
 }
 void remove(Map<String,Object> job,Interface i,Runnable lease){var disabled=i.aiRouting()==null?i:new Interface(i.interfaceId(),i.key(),i.path(),i.protocol(),null,null,i.probe(),new AiRouting(i.aiRouting().logicalModel(),i.aiRouting().deployments()));apply(job,disabled,lease);}
}
