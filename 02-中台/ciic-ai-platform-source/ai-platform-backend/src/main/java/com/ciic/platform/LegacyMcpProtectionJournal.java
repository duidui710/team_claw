package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.encode;

/** Journal for the exact legacy mount selectors of the two fail-closed identity filters.
 * Existing foreign plugin instances, including identical replacements, are never adopted. */
final class LegacyMcpProtectionJournal {
 static final String PREFIX="legacy-mcp-protection:";
 private static final List<String> FILTERS=List.of("clean","check");
 enum Phase { PREPARE, REMOVE_PREVIEW }
 private final CapabilityNativeAdapter n;
 private final NativeAuthBoundary plugin;
 LegacyMcpProtectionJournal(CapabilityNativeAdapter n){this.n=n;plugin=new NativeAuthBoundary(n,true);}
 private record Scope(String formal,String preview){
  Set<String> all(){return Set.of(formal,preview);}
  Set<String> wanted(Phase phase){return phase==Phase.PREPARE?all():Set.of(formal);}
 }
 private record Policy(String digest,Set<String> exactRoutes){}
 record Observation(String name,String uid,String resourceVersion){}

 void advance(Map<String,Object> job,LegacyMcpIngress.Routes routes,Phase phase,Runnable lease){
  advance(job,routes,phase,lease,()->{});
 }
 void advance(Map<String,Object> job,LegacyMcpIngress.Routes routes,Phase phase,Runnable lease,Runnable beforeWrite){
  lease.run();Scope scope=scope(job,routes);n.bindTarget();
  for(String filter:FILTERS)advance(job,scope,filter,phase,lease,beforeWrite);
 }

 /** Validate both filters without writes, even if only one filter has completed cleanup. */
 List<Observation> observePreviewCleanup(Map<String,Object> job,LegacyMcpIngress.Routes routes,Runnable lease){
  lease.run();Scope scope=scope(job,routes);var result=new ArrayList<Observation>();
  for(String filter:FILTERS){
   lease.run();String path=path(filter);Object id=job.get("id");Phase phase=Phase.REMOVE_PREVIEW;
   var row=row(id,key(filter,phase));var prepared=row(id,key(filter,Phase.PREPARE));
   var live=n.request(path,"GET",null);
   if(row==null){result.add(verifyApplied(prepared,live,scope,filter,Phase.PREPARE));continue;}
   if("APPLIED".equals(row.get("state"))){result.add(verifyApplied(row,live,scope,filter,phase));continue;}
   var identity=identity(live,filter);var baseline=open(row,path,"baseline");var desired=open(row,path,"target");
   var expected=applied(prepared,scope,filter,scope.all());
   if(!"PLANNED".equals(row.get("state"))||row.get("applied_uid")!=null||identity==null
      ||!identity.uid().equals(row.get("resource_uid"))||!identity.uid().equals(creationUid(path,filter))
      ||!identity.uid().equals(n.uid(baseline))
      ||!n.digest(project(baseline,scope,filter,phase,expected)).equals(n.digest(desired))
      ||(!n.digest(live).equals(n.digest(baseline))&&!n.digest(live).equals(n.digest(desired))))throw plugin.conflict();
   result.add(identity);
  }
  lease.run();return List.copyOf(result);
 }
 List<Observation> verify(Map<String,Object> job,LegacyMcpIngress.Routes routes,Phase phase,Runnable lease){
  lease.run();Scope scope=scope(job,routes);var result=new ArrayList<Observation>();
  for(String filter:FILTERS){
   lease.run();String path=path(filter),key=key(filter,phase);
   var row=row(job.get("id"),key);var live=n.request(path,"GET",null);
   result.add(verifyApplied(row,live,scope,filter,phase));
  }
  lease.run();return List.copyOf(result);
 }
 private void advance(Map<String,Object> job,Scope scope,String filter,Phase phase,Runnable lease,Runnable beforeWrite){
  lease.run();String path=path(filter),key=key(filter,phase);Object id=job.get("id");
  var row=row(id,key);var live=n.request(path,"GET",null);var identity=identity(live,filter);
  if(row!=null&&"APPLIED".equals(row.get("state"))){verifyApplied(row,live,scope,filter,phase);return;}
  String createdUid=creationUid(path,filter);
  var expected=expected(job,scope,filter,phase);
  if(row==null){
   if(live==null?createdUid!=null||expected!=null:!identity.uid().equals(createdUid))throw plugin.conflict();
   var target=project(live,scope,filter,phase,expected);
   lease.run();
   n.catalog.db.update("""
      INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
        baseline_digest,desired_digest,encrypted_baseline,encrypted_target) VALUES(?,?,?,TRUE,?,?,?,?,?)
      """,id,key,path,n.uid(live),n.digest(live),n.digest(target),seal(live,id,key),seal(target,id,key));
   row=row(id,key);
  }
  boolean creating="CREATING".equals(row.get("state"));
  if(!creating&&!"PLANNED".equals(row.get("state")))throw plugin.conflict();
  var baseline=open(row,path,"baseline");var desired=open(row,path,"target");
  if(!Objects.equals(n.uid(baseline),row.get("resource_uid"))
    ||!n.digest(project(baseline,scope,filter,phase,expected)).equals(row.get("desired_digest")))throw plugin.conflict();
  String uid=(String)row.get("resource_uid");boolean create=uid==null;
  if(create){
   // A lost create response is not proof of creation. Never adopt by equal name or body alone.
   uid=(String)row.get("applied_uid");
   if(live==null?(creating||uid!=null||createdUid!=null):(!creating||!identity.uid().equals(uid)))throw plugin.conflict();
  }else if(creating||identity==null||!identity.uid().equals(uid)||!identity.uid().equals(createdUid))throw plugin.conflict();
  if(!n.digest(live).equals(row.get("desired_digest"))){
   if(!n.digest(live).equals(row.get("baseline_digest")))throw plugin.conflict();
   lease.run();beforeWrite.run();
   if(!Objects.equals(identity,identity(n.request(path,"GET",null),filter)))throw versionConflict();
   if(create){
    if(n.catalog.db.update("""
       UPDATE capability_native_step SET state='CREATING' WHERE job_id=? AND step_key=? AND state='PLANNED'
         AND resource_uid IS NULL AND applied_uid IS NULL
       """,id,key)!=1)throw plugin.conflict();
    creating=true;
    lease.run();
    var response=n.request(n.wasm.substring(0,n.wasm.length()-1),"POST",desired);var receipt=identity(response,filter);
    if(receipt==null||!n.digest(response).equals(row.get("desired_digest")))throw plugin.conflict();
    uid=receipt.uid();
    if(n.catalog.db.update("""
       UPDATE capability_native_step SET applied_uid=? WHERE job_id=? AND step_key=? AND state='CREATING'
         AND resource_uid IS NULL AND applied_uid IS NULL
       """,uid,id,key)!=1)throw plugin.conflict();
   }else{
    var replacement=project(live,scope,filter,phase,expected); // retains the observed UID and resourceVersion
    if(!n.digest(replacement).equals(row.get("desired_digest")))throw plugin.conflict();
    n.request(path,"PUT",replacement);
   }
  }
  var actual=n.request(path,"GET",null);var actualIdentity=identity(actual,filter);
  if(actualIdentity==null||!actualIdentity.uid().equals(uid)||!n.digest(actual).equals(row.get("desired_digest")))throw plugin.conflict();
  lease.run();
  if(n.catalog.db.update("""
     UPDATE capability_native_step SET state='APPLIED',applied_uid=? WHERE job_id=? AND step_key=?
       AND state=? AND desired_digest=?
     """,uid,id,key,creating?"CREATING":"PLANNED",row.get("desired_digest"))!=1)throw plugin.conflict();
 }

 private Scope scope(Map<String,Object> job,LegacyMcpIngress.Routes routes){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!n.sharedNativeAuth)throw plugin.conflict();
  new LegacyMcpRevision(n.catalog).requireSealedJob(job,routes,plugin::conflict);
  return new Scope(routes.formal().name(),routes.preview().name());
 }
 private Policy expected(Map<String,Object> job,Scope scope,String filter,Phase phase){
  if(phase==Phase.REMOVE_PREVIEW)return applied(row(job.get("id"),key(filter,Phase.PREPARE)),scope,filter,Set.of(scope.formal(),scope.preview()));
  Object revision=job.get("previous_revision_id");if(revision==null)return null;
  var rows=n.catalog.db.queryForList("""
      SELECT s.* FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
      WHERE j.capability_id=? AND j.revision_id=? AND j.kind='RELEASE' AND j.state='SUCCEEDED'
        AND s.step_key=? AND s.resource_path=? AND s.state='APPLIED'
      ORDER BY s.sequence_id DESC LIMIT 1
      """,job.get("capability_id"),revision,key(filter,Phase.REMOVE_PREVIEW),path(filter));
  if(rows.isEmpty())throw plugin.conflict();
  return applied(rows.getFirst(),scope,filter,Set.of(scope.formal()));
 }
 private Observation verifyApplied(Map<String,Object> row,Map<String,Object> live,Scope scope,String filter,Phase phase){
  var expected=applied(row,scope,filter,scope.wanted(phase));
  var id=identity(live,filter);
  if(id==null||!id.uid().equals(row.get("applied_uid"))||!id.uid().equals(creationUid(path(filter),filter))
    ||!expected.equals(policy(live,scope,filter)))throw plugin.conflict();
  return id;
 }
 private Policy applied(Map<String,Object> row,Scope scope,String filter,Set<String> routes){
  if(row==null||!"APPLIED".equals(row.get("state"))||!(row.get("applied_uid") instanceof String uid)
     ||!uid.equals(creationUid(path(filter),filter))
     ||row.get("resource_uid")!=null&&!uid.equals(row.get("resource_uid")))throw plugin.conflict();
  var result=policy(open(row,path(filter),"target"),scope,filter);
  if(!routes.equals(result.exactRoutes()))throw plugin.conflict();
  return result;
 }
 private Map<String,Object> project(Map<String,Object> current,Scope scope,String filter,Phase phase,Policy expected){
  var before=current==null?null:policy(current,scope,filter);
  if(expected==null?before!=null&&!before.exactRoutes().isEmpty():!expected.equals(before))throw plugin.conflict();
  var projected=plugin.merge(current,filter,scope.all(),Set.of());
  for(String route:new TreeSet<>(scope.wanted(phase)))projected=plugin.merge(projected,filter,Set.of(route),Set.of(route));
  return projected;
 }
 private Policy policy(Map<String,Object> value,Scope scope,String filter){
  if(value==null||!(value.get("spec") instanceof Map<?,?> rawSpec)
     ||!rawSpec.keySet().equals(n.map(plugin.resource(filter).get("spec")).keySet())
     ||!(rawSpec.get("matchRules") instanceof List<?> rules))throw plugin.conflict();
  // Validate the full filter and isolate our two selectors without rewriting other users' rules.
  plugin.merge(value,filter,scope.all(),Set.of());
  var selected=new HashSet<String>();
  for(Object raw:rules){
   var ingress=GatewayConsoleOperations.strings(n.map(raw).get("ingress"));
   if(!Collections.disjoint(ingress,scope.all())){
    if(ingress.size()!=1||!selected.add(ingress.getFirst()))throw plugin.conflict();
   }
  }
  var fixed=n.copy(value);n.map(fixed.get("spec")).remove("matchRules");
  return new Policy(n.digest(fixed),Set.copyOf(selected));
 }
 private Observation identity(Map<String,Object> value,String filter){
  if(value==null)return null;
  var meta=GatewayInventory.map(value.get("metadata"));var id=GatewayInventory.VerifiedIngress.read(meta);
  if(id==null||!plugin.name(filter).equals(id.name())||!n.connection.namespace.equals(meta.get("namespace"))
     ||!"extensions.higress.io/v1alpha1".equals(value.get("apiVersion"))||!"WasmPlugin".equals(value.get("kind")))throw plugin.conflict();
  return new Observation(id.name(),id.uid(),id.resourceVersion());
 }
 private String creationUid(String path,String filter){
  var rows=n.catalog.db.queryForList("""
     SELECT applied_uid FROM capability_native_step WHERE resource_path=? AND step_key=? AND shared_resource=TRUE
       AND state='APPLIED' AND resource_uid IS NULL AND baseline_digest=? ORDER BY sequence_id LIMIT 2
     """,path,key(filter,Phase.PREPARE),n.digest(null));
  if(rows.size()>1||!rows.isEmpty()&&!(rows.getFirst().get("applied_uid") instanceof String))throw plugin.conflict();
  return rows.isEmpty()?null:(String)rows.getFirst().get("applied_uid");
 }
 private Map<String,Object> row(Object id,String key){
  var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  return rows.isEmpty()?null:rows.getFirst();
 }
 private Map<String,Object> open(Map<String,Object> row,String path,String side){
  if(!path.equals(row.get("resource_path"))||!(row.get("encrypted_"+side) instanceof String sealed))throw plugin.conflict();
  var clear=n.json.readValue(n.catalog.vault.decrypt(sealed,row.get("job_id")+":"+row.get("step_key")),Map.class);
  if(!n.digest(clear).equals(row.get(side.equals("target")?"desired_digest":"baseline_digest")))throw plugin.conflict();
  return clear;
 }
 private String seal(Map<String,Object> value,Object id,String key){return n.catalog.vault.encrypt(encode(value),id+":"+key);}
 private String path(String filter){return n.wasm+plugin.name(filter);}
 private static String key(String filter,Phase phase){return PREFIX+phase.name().toLowerCase(Locale.ROOT)+":"+filter;}
 private static ApiException versionConflict(){return new ApiException(409,"NATIVE_VERSION_CONFLICT","核对身份保护后网关资源发生变化，未覆盖原生配置");}
}
