package com.ciic.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.CapabilityModels.encode;

/** Durable, conditional PUT for an ordered REST-to-MCP Ingress stage.
 * This journal proves write provenance, not data-plane convergence. The caller must prove
 * convergence before changing the formatter, changing the rewrite again, or finishing rollback.
 */
final class RestMcpRouteJournal {
 static final String PREFIX="rest-mcp-route-stage:";
 record Receipt(String uid,String version,String digest) {}
 record BindingAdvance(String path,Receipt committed,Receipt target) {}
 record CommittedBaseline(Receipt receipt,String headers,String marker,
                          Map<String,Object> live,Map<String,Object> marketIntent) {}
 record Change(String beforePath,String afterPath,String headerBaseline,String beforeMarker,String afterMarker) {}
 // Only the final target uses the ordinary stable key and seals unmerged market intent.
 record Write(String stepKey,Map<String,Object> intent,UnaryOperator<Map<String,Object>> projection) {
  static Write stage(String stage,UnaryOperator<Map<String,Object>> projection){return new Write(key(stage),null,projection);}
  static Write stable(String interfaceId,Map<String,Object> intent,UnaryOperator<Map<String,Object>> projection){
   if(interfaceId==null||!interfaceId.matches("[a-z0-9_-]{1,128}")||intent==null)throw conflict();
   return new Write("stable:"+interfaceId,intent,projection);
  }
 }
 private final CapabilityNativeAdapter n;
 RestMcpRouteJournal(CapabilityNativeAdapter n){this.n=n;}

 Receipt observe(Map<String,Object> job,String name,Runnable lease){
  lease.run();
  var receipt=identity(read(name,capability(job)),name);
  lease.run();
  return receipt;
 }

 /** Resume from this stage's authenticated baseline, not from its live post-write object. */
 Receipt baseline(Map<String,Object> job,String stage,String name,Runnable lease){
  return identity(baselineObject(job,stage,name,lease),name);
 }

 private Map<String,Object> baselineObject(Map<String,Object> job,String stage,String name,Runnable lease){
  String cap=capability(job),id=(String)job.get("id"),key=key(stage),path=path(name);
  lease.run();
  var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  if(!rows.isEmpty()&&!path.equals(rows.getFirst().get("resource_path")))throw conflict();
  var baseline=rows.isEmpty()?read(name,cap):unseal(rows.getFirst(),"encrypted_baseline",id+":"+key);
  var receipt=identity(baseline,name);
  if(!rows.isEmpty()){
   var row=rows.getFirst();
   if(!receipt.uid().equals(row.get("resource_uid"))||!receipt.digest().equals(row.get("baseline_digest")))throw conflict();
  }
  lease.run();
  return baseline;
 }

 /** Start at the committed route, never an adjacent stage or an unacknowledged administrator edit. */
 CommittedBaseline committedBaseline(Map<String,Object> job,String stage,String name,Runnable lease){
  var doc=baselineObject(job,stage,name,lease);
  var receipt=identity(doc,name);
  String cap=capability(job),path=path(name);
  var bindings=n.catalog.db.queryForList("""
    SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?
    """,cap,path);
  if(bindings.size()!=1||!receipt.uid().equals(bindings.getFirst().get("resource_uid"))
    ||!receipt.digest().equals(bindings.getFirst().get("spec_digest")))throw conflict();
  var intent=n.marketRouteIntent(cap,path,receipt.uid());
  if(intent==null)throw conflict();
  var annotation=CallGuidePublication.RESPONSE_HEADER;
  var intended=GatewayInventory.map(GatewayInventory.map(intent.get("metadata")).get("annotations")).get(annotation);
  var live=GatewayInventory.map(GatewayInventory.map(doc.get("metadata")).get("annotations")).get(annotation);
  // Use only a marker from sealed Market intent. Preserve any existing unrelated response header directives.
  var head=RestMcpRouteWitness.HEADER+" ";
  if(!(intended instanceof String previous)||!(live instanceof String actual))throw conflict();
  var line=previous.substring(previous.lastIndexOf('\n')+1);
  if(!line.startsWith(head)||!line.substring(head.length()).matches("[0-9a-f]{32,64}")
    ||!(actual.equals(line)||actual.endsWith("\n"+line)))throw conflict();
  lease.run();
  return new CommittedBaseline(receipt,actual.equals(line)?null:actual.substring(0,actual.length()-line.length()-1),
                          line.substring(head.length()),doc,intent);
 }

 /** An attempted PUT without a durable response is never an unwritten stage. */
 boolean needsWrite(Map<String,Object> job,Write write,String name,Runnable lease){
  capability(job);lease.run();
  var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job.get("id"),write.stepKey());
  if(rows.isEmpty())return true;
  var row=rows.getFirst();
  if(!path(name).equals(row.get("resource_path")))throw conflict();
  requireIntent(row,write,job.get("id")+":"+write.stepKey());
  if("PLANNED".equals(row.get("state"))&&row.get("applied_uid")==null&&row.get("rest_mcp_route_put_version")==null)return true;
  if("APPLIED".equals(row.get("state"))&&row.get("applied_uid") instanceof String
    &&row.get("rest_mcp_route_put_version") instanceof String)return false;
  throw conflict();
 }

 /** Read a recorded receipt even after a later stage replaced that state. Not proof of currentness. */
 Receipt acknowledged(Map<String,Object> job,Write write,String name,Receipt predecessor,Runnable lease){
  capability(job);lease.run();
  String id=(String)job.get("id"),key=write.stepKey();
  var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  if(rows.size()!=1)throw conflict();
  var row=rows.getFirst();
  if(!path(name).equals(row.get("resource_path"))||!"APPLIED".equals(row.get("state")))throw conflict();
  requireIntent(row,write,id+":"+key);
  var baseline=unseal(row,"encrypted_baseline",id+":"+key);
  var target=unseal(row,"encrypted_target",id+":"+key);
  var intended=identity(target,name);
  if(!predecessor.uid().equals(row.get("resource_uid"))||!predecessor.digest().equals(row.get("baseline_digest"))
    ||!predecessor.equals(identity(baseline,name))||!Objects.equals(target,write.projection().apply(baseline))
    ||!intended.digest().equals(row.get("desired_digest"))||intended.digest().equals(predecessor.digest()))throw conflict();
  var receipt=writtenReceipt(row,predecessor,intended);
  lease.run();
  return receipt;
 }

 Receipt put(Map<String,Object> job,String stage,String name,Receipt predecessor,Change change,Runnable lease){
  return put(job,stage(stage,change),name,predecessor,lease);
 }

 static Write stage(String stage,Change change){return Write.stage(stage,baseline->project(baseline,change));}

 Receipt put(Map<String,Object> job,Write write,String name,Receipt predecessor,Runnable lease){
  if(predecessor==null)throw conflict();
  // An enclosing transaction could roll the receipt back after Kubernetes already accepted the PUT.
  if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Native route write inside SQL transaction");
  String id=(String)job.get("id"),cap=capability(job),key=write.stepKey(),path=path(name),context=id+":"+key;
  lease.run();
  var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
  Map<String,Object> target;
  if(rows.isEmpty()){
   var baseline=read(name,cap);
   if(!predecessor.equals(identity(baseline,name)))throw conflict();
   target=write.projection().apply(baseline);
   var intended=identity(target,name);
   if(intended.digest().equals(predecessor.digest()))throw conflict();
   lease.run();
   int inserted=n.catalog.db.update("""
     INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
       baseline_digest,desired_digest,encrypted_baseline,encrypted_target,encrypted_market_intent)
     VALUES(?,?,?,FALSE,?,?,?,?,?,?)
     """,id,key,path,predecessor.uid(),predecessor.digest(),intended.digest(),
       n.catalog.vault.encrypt(encode(baseline),context),n.catalog.vault.encrypt(encode(target),context),
       write.intent()==null?null:n.catalog.vault.encrypt(encode(write.intent()),context));
   if(inserted!=1)throw conflict();
  }else{
   var record=rows.getFirst();
   requireIntent(record,write,context);
   if(!path.equals(record.get("resource_path"))||!predecessor.uid().equals(record.get("resource_uid"))
     ||!predecessor.digest().equals(record.get("baseline_digest")))throw conflict();
   var baseline=unseal(record,"encrypted_baseline",context);
   if(!predecessor.equals(identity(baseline,name)))throw conflict();
   target=unseal(record,"encrypted_target",context);
   if(!write.projection().apply(baseline).equals(target))throw conflict();
   var intended=identity(target,name);
   if(!intended.digest().equals(record.get("desired_digest"))||intended.digest().equals(predecessor.digest()))throw conflict();
   if("APPLIED".equals(record.get("state"))){
    var recorded=writtenReceipt(record,predecessor,intended);
    requireCurrent(job,name,recorded,lease);
    return recorded;
   }
   if(!"PLANNED".equals(record.get("state"))||record.get("applied_uid")!=null
      ||record.get("rest_mcp_route_put_version")!=null)throw conflict();
  }
  // Commit the attempt before PUT. If the process loses the response, another worker
  // must not infer authorship from an identical live object, or issue a reverse PUT.
  requireCurrent(job,name,predecessor,lease);
  n.catalog.tx.executeWithoutResult(s->{
   lease.run();
   if(n.catalog.db.update("""
     UPDATE capability_native_step SET state='UPDATING' WHERE job_id=? AND step_key=?
       AND state='PLANNED' AND applied_uid IS NULL AND rest_mcp_route_put_version IS NULL
     """,id,key)!=1)throw conflict();
  });
  lease.run();
  var reply=n.request(path,"PUT",target);
  var written=identity(reply,name);
  if(!predecessor.uid().equals(written.uid())||predecessor.version().equals(written.version())
    ||!identity(target,name).digest().equals(written.digest()))throw conflict();
  n.catalog.tx.executeWithoutResult(s->{
   lease.run();
   if(n.catalog.db.update("""
     UPDATE capability_native_step SET state='APPLIED',applied_uid=?,rest_mcp_route_put_version=?
     WHERE job_id=? AND step_key=? AND state='UPDATING' AND resource_uid=?
       AND desired_digest=? AND applied_uid IS NULL AND rest_mcp_route_put_version IS NULL
     """,written.uid(),written.version(),id,key,predecessor.uid(),written.digest())!=1)throw conflict();
  });
  requireCurrent(job,name,written,lease);
  return written;
 }

 /** Authenticate the two forward records without treating either as a new committed binding.
  * Unexpected reverse stages or incomplete writes are not eligible to finish a release.
  */
 Map<String,BindingAdvance> pendingBindings(Map<String,Object> job){
  String cap=capability(job),id=(String)job.get("id");
  var rows=n.catalog.db.queryForList("""
    SELECT * FROM capability_native_step WHERE job_id=? AND
      (step_key LIKE 'rest-mcp-route-stage:%' OR
       (step_key LIKE 'stable:%' AND rest_mcp_route_put_version IS NOT NULL))
    """,id);
  if(rows.isEmpty())return Map.of();
  if(!"RELEASE".equals(job.get("kind"))||!(job.get("previous_revision_id") instanceof String previous)||previous.isBlank()
    ||!(job.get("revision_id") instanceof String revision)||revision.isBlank())throw conflict();
  var normalized=new LinkedHashMap<String,Map<String,Object>>();
  var targets=new ArrayList<Map<String,Object>>();
  for(var row:rows){
   if(!"APPLIED".equals(row.get("state"))||!Boolean.FALSE.equals(row.get("shared_resource"))
     ||!(row.get("resource_path") instanceof String path)||!path.startsWith(n.ingress))throw conflict();
   String name=path.substring(n.ingress.length());
   if(!path.equals(path(name)))throw conflict();
   String key=(String)row.get("step_key");
   if(key.equals(key("normalize:"+name))){
    if(row.get("encrypted_market_intent")!=null||normalized.put(path,row)!=null)throw conflict();
   }else if(key.matches("stable:[a-z0-9_-]{1,128}")&&name.equals(n.name("platform-route-",key.substring("stable:".length()))))targets.add(row);
   else throw conflict();
  }
  var result=new LinkedHashMap<String,BindingAdvance>();
  for(var target:targets){
   String path=(String)target.get("resource_path"),name=path.substring(n.ingress.length());
   var normalization=normalized.remove(path);
   if(normalization==null)throw conflict();
   var original=openIdentity(normalization,"encrypted_baseline",id,cap,name);
   var neutral=recordedForward(normalization,id,cap,name,original);
   var targetBaseline=openIdentity(target,"encrypted_baseline",id,cap,name);
   if(!neutral.equals(targetBaseline))throw conflict();
   var written=recordedForward(target,id,cap,name,targetBaseline);
   if(written.digest().equals(original.digest())||result.put(path,new BindingAdvance(path,original,written))!=null)
    throw conflict();
   var intent=unseal(target,"encrypted_market_intent",id+":"+target.get("step_key"));
   var metadata=GatewayInventory.map(intent.get("metadata"));
   var headers=GatewayInventory.map(metadata.get("annotations")).get(CallGuidePublication.RESPONSE_HEADER);
   String marker=RestMcpRouteWitness.HEADER+" "+new RestMcpFormalPublication(n).marker(job,name);
   if(!name.equals(metadata.get("name"))||!n.connection.namespace.equals(metadata.get("namespace"))
     ||!(headers instanceof String value)||!value.endsWith("\n"+marker)
     ||value.lines().noneMatch(("X-Platform-Revision "+revision)::equals))throw conflict();
  }
  if(!normalized.isEmpty())throw conflict();
  return Map.copyOf(result);
 }

 /** Native GET stays outside SQL; only the SQL-side CAS is allowed in the success transaction. */
 List<BindingAdvance> verifyPendingBindings(Map<String,Object> job,Runnable lease){
  if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Native route read inside SQL transaction");
  var advances=List.copyOf(pendingBindings(job).values());
  for(var advance:advances)requireCurrent(job,advance.path().substring(n.ingress.length()),advance.target(),lease);
  return advances;
 }

 void advanceBindings(Map<String,Object> job,List<BindingAdvance> advances){
  if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Route binding commit requires SQL transaction");
  String cap=capability(job);
  for(var advance:advances){
   var before=advance.committed();var target=advance.target();
   if(n.catalog.db.update("""
     UPDATE capability_native_binding SET spec_digest=? WHERE capability_id=? AND resource_path=?
       AND resource_uid=? AND spec_digest=?
     """,target.digest(),cap,advance.path(),before.uid(),before.digest())!=1)throw conflict();
  }
 }

 private Receipt recordedForward(Map<String,Object> row,String id,String cap,String name,Receipt baseline){
  var desired=openIdentity(row,"encrypted_target",id,cap,name);
  if(!baseline.uid().equals(row.get("resource_uid"))||!baseline.digest().equals(row.get("baseline_digest"))
    ||!baseline.uid().equals(desired.uid())||!baseline.version().equals(desired.version())
    ||!desired.digest().equals(row.get("desired_digest"))||baseline.digest().equals(desired.digest()))throw conflict();
  return writtenReceipt(row,baseline,desired);
 }
 private Receipt openIdentity(Map<String,Object> row,String field,String id,String cap,String name){
  var document=unseal(row,field,id+":"+row.get("step_key"));
  n.owned(document,cap);
  return identity(document,name);
 }

 private static Receipt writtenReceipt(Map<String,Object> row,Receipt predecessor,Receipt intended){
  if(!predecessor.uid().equals(row.get("applied_uid"))
    ||!(row.get("rest_mcp_route_put_version") instanceof String version)||!version.matches("[\\x21-\\x7e]{1,256}")
    ||predecessor.version().equals(version))throw conflict();
  return new Receipt(predecessor.uid(),version,intended.digest());
 }

 void requireCurrent(Map<String,Object> job,String name,Receipt receipt,Runnable lease){
  if(receipt==null||!receipt.equals(observe(job,name,lease)))throw conflict();
 }

 Map<String,Object> requireCurrentDocument(Map<String,Object> job,String name,Receipt receipt,Runnable lease){
  lease.run();
  var document=read(name,capability(job));
  if(receipt==null||!receipt.equals(identity(document,name)))throw conflict();
  lease.run();
  return document;
 }

 private Map<String,Object> read(String name,String cap){
  var route=n.request(path(name),"GET",null);
  if(route==null)throw conflict();
  n.owned(route,cap);
  return route;
 }
 private static String key(String stage){
  if(stage==null||!stage.matches("[a-z0-9:-]{1,160}"))throw conflict();
  return PREFIX+stage;
 }
 private String path(String name){
  if(name==null||!name.startsWith("platform-route-")||!name.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))throw conflict();
  return n.ingress+name;
 }
 private String capability(Map<String,Object> job){
  if(!(job.get("id") instanceof String id)||id.isBlank()||!(job.get("capability_id") instanceof String cap)||cap.isBlank())throw conflict();
  return cap;
 }
 private Receipt identity(Map<String,Object> route,String name){
  if(route==null||!"networking.k8s.io/v1".equals(route.get("apiVersion"))||!"Ingress".equals(route.get("kind"))
    ||!(route.get("spec") instanceof Map<?,?>)||!(route.get("metadata") instanceof Map<?,?> meta)
    ||!name.equals(meta.get("name"))||!n.connection.namespace.equals(meta.get("namespace"))
    ||!(meta.get("labels") instanceof Map<?,?>)||!(meta.get("annotations") instanceof Map<?,?>)
    ||!(meta.get("uid") instanceof String uid)||uid.isBlank()
    ||!(meta.get("resourceVersion") instanceof String version)||!version.matches("[\\x21-\\x7e]{1,256}"))throw conflict();
  return new Receipt(uid,version,n.digest(route));
 }
 private Map<String,Object> unseal(Map<String,Object> row,String field,String context){
  if(!(row.get(field) instanceof String sealed)||sealed.isBlank())throw conflict();
  return n.json.readValue(n.catalog.vault.decrypt(sealed,context),Map.class);
 }
 private void requireIntent(Map<String,Object> row,Write write,String context){
  if((row.get("encrypted_market_intent")==null)!=(write.intent()==null)
    ||write.intent()!=null&&!write.intent().equals(unseal(row,"encrypted_market_intent",context)))throw conflict();
 }
 private static Map<String,Object> project(Map<String,Object> baseline,Change c){
  return RestMcpTransitionRoute.change(baseline,c.beforePath(),c.afterPath(),c.headerBaseline(),c.beforeMarker(),c.afterMarker());
 }
 static ApiException conflict(){
  return new ApiException(409,"REST_MCP_ROUTE_TRANSITION_CONFLICT",
   "无法确认网关当前路由是本次发布写入的，未继续修改。请管理员核对网关中的路由设置。");
 }
}
