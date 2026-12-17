package com.ciic.platform;

import java.net.URI;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** One owned extension, journaled by the existing publisher; never a request-path service. */
final class GrantValidityNative {
 final CapabilityNativeAdapter n;
 GrantValidityNative(CapabilityNativeAdapter nativeApi){n=nativeApi;}
 String name(Map<String,Object> job){return n.name("platform-grants-",((String)job.get("capability_id")).substring(4));}
 String path(Map<String,Object> job){return n.wasm+name(job);}
 boolean required(Map<String,Object> job){return !n.catalog.db.queryForList("SELECT resource_path FROM capability_native_binding WHERE capability_id=? AND resource_path=?",job.get("capability_id"),path(job)).isEmpty()||n.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND state IN ('ACTIVE','APPLYING','REVOKING') AND (valid_from IS NOT NULL OR expires_at IS NOT NULL)",Integer.class,job.get("capability_id"))>0;}
 String digest(){try{var u=URI.create(n.grantValidityPluginUrl);var p=u.getPath();if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||p==null||!p.matches(".*/[a-f0-9]{64}\\.wasm"))throw new IllegalArgumentException();return p.substring(p.length()-69,p.length()-5);}catch(Exception e){throw new ApiException(503,"GRANT_ARTIFACT_UNCONFIGURED","授权期限插件需配置带SHA256文件名的固定产物地址");}}
 Map<String,Object> configuration(Map<String,Object> job,Snapshot snapshot,boolean probing){
  var consumers=new TreeMap<String,String>();var routes=new TreeMap<String,Object>();var grants=n.grants(job);int total=0;
  boolean byRouteName=snapshot.interfaces().stream().anyMatch(i->i.operation()!=null);
  for(var i:snapshot.interfaces()){
   var apps=new TreeMap<String,List<Map<String,Object>>>();
   for(var g:grants){String app=(String)g.get("app_id");consumers.put(NativeCredentialGateway.consumer(app),app);if(n.json.readValue((String)g.get("scope_json"),List.class).contains(i.interfaceId())){var periods=apps.computeIfAbsent(app,k->new ArrayList<>());var window=GrantValidity.window(g);if(!periods.contains(window)){periods.add(window);total++;}if(periods.size()>16)throw capacity();}}
   var trial=MarketTrialConsumer.formal(n.catalog,i);
   if(trial!=null){
    String market=trial.consumer();consumers.put(market,market);apps.put(market,List.of(Map.of()));total++;
   }
   if(probing){String probe=n.probeIdentity(job,i).consumer();consumers.put(probe,probe);if(apps.put(probe,List.of(Map.of()))==null)total++;}
   if(apps.size()>1000)throw capacity();
   if(byRouteName)for(String name:n.formalNames(i))routes.put(name,apps);
   else routes.put(i.path(),apps);
  }
  var cfg=Map.<String,Object>of("version",1,"consumers",consumers,byRouteName?"native_routes":"routes",routes);
  if(routes.isEmpty()||routes.size()>64||consumers.size()>1000||total>4096||encode(cfg).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>900000)throw capacity();return cfg;
 }
 ApiException capacity(){return new ApiException(409,"GRANT_CAPACITY_CONFLICT","授权期限规则超过当前插件容量");}
 void apply(Map<String,Object> job,Snapshot snapshot,boolean probing,Runnable lease,String key){
  if(!required(job))return;
  if("UNPUBLISH".equals(job.get("kind"))){n.step(job,key,path(job),c->null,false,lease);return;}
  String sha=digest();
  var rules=new ArrayList<Map<String,Object>>();
  var distinct=snapshot.interfaces().stream().anyMatch(i->i.operation()!=null);
  List<Snapshot> scopes=distinct?snapshot.interfaces().stream().map(i->new Snapshot(List.of(i))).toList():List.of(snapshot);
  for(var scope:scopes)rules.add(Map.of("ingress",scope.interfaces().stream().flatMap(i->n.formalNames(i).stream()).toList(),
      "configDisable",false,"config",configuration(job,scope,probing)));
  var spec=Map.of("url",n.grantValidityPluginUrl,"sha256",sha,"phase","AUTHN","priority",200,"failStrategy","FAIL_CLOSE",
      "defaultConfigDisable",true,"defaultConfig",rules.getFirst().get("config"),"matchRules",rules);
  n.step(job,key,path(job),c->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(job),(String)job.get("capability_id"),spec,Map.of()),false,lease);
 }
 boolean permits(Map<String,Object> job,Interface i,String app,java.time.Instant now){return n.grants(job).stream().anyMatch(g->app.equals(g.get("app_id"))&&n.json.readValue((String)g.get("scope_json"),List.class).contains(i.interfaceId())&&GrantValidity.permits(g,now));}
}
