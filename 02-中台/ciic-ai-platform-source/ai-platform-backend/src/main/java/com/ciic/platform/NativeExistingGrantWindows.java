package com.ciic.platform;

import java.net.URI;
import java.util.*;

/** Route-scoped time constraints on consumers authenticated by the native Key filter. */
final class NativeExistingGrantWindows {
 private final CapabilityNativeAdapter adapter;

 NativeExistingGrantWindows(CapabilityNativeAdapter adapter){this.adapter=adapter;}

 boolean required(Map<String,Object> job){
  return !adapter.catalog.existingGrantValidityPluginUrl.isBlank()&&adapter.catalog.db.queryForObject(
   "SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND state IN ('ACTIVE','APPLYING','REVOKING','REVOKED') AND (valid_from IS NOT NULL OR expires_at IS NOT NULL)",Integer.class,job.get("capability_id"))>0;
 }

 void prepare(Map<String,Object> job,Map<String,String> targets,String app,Runnable lease){
  if(!required(job)||recorded(job,"native-time-final"))return;
  if(!adapter.autoCredentialProbe)throw unavailable();
  String route=adapter.credentialProbeRoute.isBlank()?"platform-probe-credentials":adapter.credentialProbeRoute;
  new NativeAuthBoundary(adapter).probe(route,false);
  var credential=adapter.catalog.db.queryForList("SELECT c.id,c.encrypted_value FROM application a JOIN credential c ON c.id=a.current_credential_id AND c.app_id=a.id WHERE a.id=? AND c.state='ACTIVE'",app);
  if(credential.size()!=1)throw unavailable();
  String consumer=NativeCredentialGateway.consumer(app),tag=job.get("id").toString();
  var probe=Map.of("probe_route",route,"probe_consumer",consumer,"probe_tag",tag);
  write(job,targets,app,probe,"native-time-probe",lease);
  var row=credential.getFirst();String key=adapter.catalog.vault.decrypt(row.get("encrypted_value").toString(),row.get("id").toString());
  try{
   for(int attempt=0;attempt<12;attempt++){
    lease.run();
    var result=adapter.connection.probe(adapter.credentialProbePath,"POST","{}",key,false);
    if(result.statusCode()==403&&result.headers().firstValue("X-Platform-Grant-Probe").filter(tag::equals).isPresent())return;
    Thread.sleep(250);
   }
  }catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}
  catch(java.io.IOException e){throw unavailable();}
  throw unavailable();
 }

 void finish(Map<String,Object> job,Map<String,String> targets,Runnable lease){
  if(required(job))write(job,targets,null,Map.of(),"native-time-final",lease);
 }

 private boolean recorded(Map<String,Object> job,String step){
  return adapter.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND step_key=?",Integer.class,job.get("id"),step)>0;
 }

 private void write(Map<String,Object> job,Map<String,String> targets,String probeApp,Map<String,String> probe,String step,Runnable lease){
  final String cap=job.get("capability_id").toString();
  var accounts=new TreeMap<String,String>();var windows=new TreeMap<String,List<Map<String,Object>>>();
  // Keep a revoked timed identity closed if old native authorization is still propagating.
  for(String app:adapter.catalog.db.queryForList("SELECT DISTINCT app_id FROM capability_grant WHERE capability_id=? AND state IN ('ACTIVE','APPLYING','REVOKING','REVOKED') AND (valid_from IS NOT NULL OR expires_at IS NOT NULL)",String.class,cap)){
   accounts.put(NativeCredentialGateway.consumer(app),app);windows.put(app,new ArrayList<>());
  }
  for(var grant:adapter.grants(job)){
   var periods=windows.get(grant.get("app_id"));if(periods==null)continue;
   var period=GrantValidity.window(grant);if(!periods.contains(period))periods.add(period);
  }
  var routes=new TreeMap<String,Object>();targets.keySet().forEach(route->routes.put(route,windows));
  if(probeApp!=null){accounts.put(NativeCredentialGateway.consumer(probeApp),probeApp);routes.put(probe.get("probe_route"),Map.of());}
  var config=new LinkedHashMap<String,Object>();config.put("version",1);config.put("consumers",accounts);config.put("native_routes",routes);config.putAll(probe);
  long total=windows.values().stream().mapToLong(List::size).sum()*targets.size();
  if(accounts.size()>1000||total>4096||windows.values().stream().anyMatch(x->x.size()>16)||CapabilityModels.encode(config).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>900000)throw new GrantValidityNative(adapter).capacity();
  String name="platform-grants-"+adapter.hashing.digest(List.of("native",cap)).substring(0,32),url=adapter.catalog.existingGrantValidityPluginUrl;
  String sha=verifiedDigest(url);
  var spec=Map.<String,Object>of("url",url,"sha256",sha,"phase","AUTHN","priority",200,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,
   "defaultConfig",config,"matchRules",List.of(Map.of("ingress",List.copyOf(routes.keySet()),"configDisable",false,"config",config)));
  var owner=targets.entrySet().iterator().next();
  adapter.step(job,step,adapter.wasm+name,current->{
   var resource=adapter.copy(adapter.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,cap,spec,Map.of()));
   adapter.map(resource.get("metadata")).put("ownerReferences",List.of(Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","name",owner.getKey(),"uid",owner.getValue())));
   return resource;
  },false,lease);
 }

 private static String verifiedDigest(String source){
  try{
   var url=URI.create(source);var path=url.getPath();
   if(!Set.of("http","https").contains(url.getScheme())||url.getHost()==null||url.getUserInfo()!=null||url.getQuery()!=null||url.getFragment()!=null||path==null||!path.matches(".*/[a-f0-9]{64}\\.wasm"))throw unavailable();
   return path.substring(path.length()-69,path.length()-5);
  }catch(IllegalArgumentException e){throw unavailable();}
 }

 private static ApiException unavailable(){return new ApiException(503,"NATIVE_GRANT_VALIDITY_PENDING","授权时段保护尚未在网关生效，应用权限暂不扩大");}
}
