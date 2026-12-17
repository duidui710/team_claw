package com.ciic.platform;

import java.util.*;
import java.util.function.UnaryOperator;
import static com.ciic.platform.CapabilityModels.encode;

/** Durable, UID-bound key-auth transitions for already sealed mounts. Not a release worker:
 * the caller must independently prove mount ownership, fail-closed filters and replica readiness. */
final class LegacyMcpAuthJournal {
 static final String PREFIX="legacy-mcp-key-auth:";
 private static final String WITHDRAW=PREFIX+"withdraw";
 private final CapabilityNativeAdapter n;
 private final String path;
 LegacyMcpAuthJournal(CapabilityNativeAdapter n){this.n=n;path=n.wasm+LegacyMcpKeyAuth.NAME;}

 private static String step(LegacyMcpKeyAuth.Change change){return PREFIX+change.name().toLowerCase(Locale.ROOT);}
 private static ApiException conflict(){return NativeSharedRouteRules.conflict();}

 /** A lost witness cannot be reconstructed by reissuing the Key after an attempted withdrawal. */
 void requireRetirementNotStarted(Map<String,Object> job){
  if(own(job,LegacyMcpKeyAuth.Change.RETIRE)!=null||row(job,WITHDRAW)!=null)
   throw new ApiException(409,"LEGACY_MCP_RETIREMENT_WITNESS_CONFLICT",
    "上次临时 Key 撤销已开始，但没有完成逐副本确认。不会重新发放该 Key，请回退此发布后重试");
 }

 /** A resumed APPLIED stage still has to match the current native policy, exact scoped rules and consumer. */
 LegacyMcpKeyAuth.Observation verify(Map<String,Object> job,LegacyMcpIngress.Routes routes,LegacyMcpKeyAuth.Change change,Runnable lease){
  lease.run();var scope=scope(job,routes);
  var owned=applied(scope,own(job,change));
  var live=scope.observe(n.request(path,"GET",null));
  if(!owned.equals(live.receipt()))throw conflict();
  lease.run();return live;
 }

 /** Read-only preflight for the removal phase, including a journaled PUT whose response was lost. */
 LegacyMcpKeyAuth.Observation observePreviewCleanup(Map<String,Object> job,LegacyMcpIngress.Routes routes,Runnable lease){
  lease.run();var scope=scope(job,routes);
  if(row(job,WITHDRAW)!=null)throw conflict();
  var retired=applied(scope,own(job,LegacyMcpKeyAuth.Change.RETIRE));
  var row=own(job,LegacyMcpKeyAuth.Change.REMOVE_PREVIEW);
  var live=n.request(path,"GET",null);var observed=scope.observe(live);
  if(row==null){
   if(!retired.equals(observed.receipt()))throw conflict();
  }else if("APPLIED".equals(row.get("state"))){
   if(!applied(scope,row).equals(observed.receipt()))throw conflict();
  }else{
   var baseline=open(row,"baseline");var desired=open(row,"target");
   if(!"PLANNED".equals(row.get("state"))||row.get("applied_uid")!=null||!retired.uid().equals(row.get("resource_uid"))
      ||!n.digest(scope.project(baseline,retired,LegacyMcpKeyAuth.Change.REMOVE_PREVIEW)).equals(n.digest(desired))
      ||(!n.digest(live).equals(n.digest(baseline))&&!n.digest(live).equals(n.digest(desired))))throw conflict();
  }
  lease.run();return observed;
 }

 void advance(Map<String,Object> job,LegacyMcpIngress.Routes routes,LegacyMcpKeyAuth.Change change,Runnable lease){
  advance(job,routes,change,lease,()->{});
 }
 void advance(Map<String,Object> job,LegacyMcpIngress.Routes routes,LegacyMcpKeyAuth.Change change,Runnable lease,Runnable beforeWrite){
  lease.run();n.bindTarget();var scope=scope(job,routes);
  if(row(job,WITHDRAW)!=null)throw conflict(); // A cancelled job must never mint the same Key again.
  var row=own(job,change);
  var live=n.request(path,"GET",null);
  var observation=scope.observe(live);
  if(row!=null&&"APPLIED".equals(row.get("state"))){
   if(!applied(scope,row).equals(observation.receipt()))throw conflict();
   lease.run();return;
  }
  LegacyMcpKeyAuth.Receipt expected=switch(change){
   case PREPARE -> previousRelease(scope,job);
   case SWITCH -> applied(scope,own(job,LegacyMcpKeyAuth.Change.PREPARE));
   case RETIRE -> applied(scope,own(job,LegacyMcpKeyAuth.Change.SWITCH));
   case REMOVE_PREVIEW -> applied(scope,own(job,LegacyMcpKeyAuth.Change.RETIRE));
  };
  apply(job,scope,step(change),row,live,observation,value->scope.project(value,expected,change),lease,beforeWrite);
 }

 /** Do not restore whole-object baselines: they can contain this job's already withdrawn Key. */
 void withdraw(Map<String,Object> job,LegacyMcpIngress.Routes routes,Runnable lease){
  lease.run();n.bindTarget();var scope=scope(job,routes);
  var state=n.catalog.db.queryForObject("SELECT state FROM capability_job WHERE id=?",String.class,job.get("id"));
  if(!"ROLLING_BACK".equals(state))throw conflict();
  var stages=LegacyMcpKeyAuth.Change.values();Map<String,Object> last=null;
  for(int i=stages.length-1;i>=0&&last==null;i--)last=own(job,stages[i]);
  var row=row(job,WITHDRAW);
  if(last==null){if(row!=null)throw conflict();return;}
  var planned=scope.observe(open(last,"target")).receipt();
  if(!planned.uid().equals(last.get("resource_uid")))throw conflict();
  List<LegacyMcpKeyAuth.Receipt> allowed;
  if("APPLIED".equals(last.get("state")))allowed=List.of(applied(scope,last));
  else if("PLANNED".equals(last.get("state"))&&last.get("applied_uid")==null){
   var before=scope.observe(open(last,"baseline")).receipt();
   if(!before.uid().equals(planned.uid()))throw conflict();
   allowed=List.of(before,planned); // Includes a successful write whose response was lost.
  }else throw conflict();
  var live=n.request(path,"GET",null);var observation=scope.observe(live);
  var confirmed=row==null?observation.receipt():scope.observe(open(row,"baseline")).receipt();
  if(!allowed.contains(confirmed))throw conflict();
  UnaryOperator<Map<String,Object>> projection=value->scope.withdraw(value,confirmed);
  if(row!=null&&"APPLIED".equals(row.get("state"))){
   if(!applied(scope,row).equals(observation.receipt())
      ||!n.digest(projection.apply(open(row,"baseline"))).equals(row.get("desired_digest")))throw conflict();
   lease.run();return;
  }
  apply(job,scope,WITHDRAW,row,live,observation,projection,lease,()->{});
 }

 private void apply(Map<String,Object> job,LegacyMcpKeyAuth scope,String key,Map<String,Object> row,
                    Map<String,Object> live,LegacyMcpKeyAuth.Observation observation,
                    UnaryOperator<Map<String,Object>> projection,Runnable lease,Runnable beforeWrite){
  String uid=observation.receipt().uid(),id=(String)job.get("id"),context=id+":"+key;
  if(row==null){
   var target=projection.apply(live);
   lease.run();
   n.catalog.db.update("""
     INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,baseline_digest,
       desired_digest,encrypted_baseline,encrypted_target) VALUES(?,?,?,TRUE,?,?,?,?,?)
     """,id,key,path,uid,n.digest(live),n.digest(target),n.catalog.vault.encrypt(encode(live),context),n.catalog.vault.encrypt(encode(target),context));
   row=row(job,key);
  }
  if(row==null||!"PLANNED".equals(row.get("state"))||!uid.equals(row.get("resource_uid")))throw conflict();
  var baseline=open(row,"baseline");var proposed=open(row,"target");
  // Verify the encrypted intent still represents this transition, including the exact temporary identity.
  var confirmed=projection.apply(baseline);
  if(!n.digest(confirmed).equals(row.get("desired_digest"))||!scope.observe(proposed).receipt().uid().equals(uid))throw conflict();
  var expectedReceipt=scope.observe(proposed).receipt();
  // Only subtraction may resume across disjoint native changes. The scoped receipts include
  // the UID and fixed policy, and CAS still protects the precise reread used for the PUT.
  boolean scoped=WITHDRAW.equals(key);
  if(!matches(scope,live,proposed,scoped)){
   if(!matches(scope,live,baseline,scoped))throw conflict();
   var target=projection.apply(live);
   if(!matches(scope,target,proposed,scoped))throw conflict();
   lease.run();
   beforeWrite.run();
   // Verify the one observation used to project; the replacement also carries this UID and RV.
   LegacyMcpKeyAuth.requireSameObservation(observation,scope.observe(n.request(path,"GET",null)));
   n.request(path,"PUT",target);
  }
  var actual=n.request(path,"GET",null);
  if(!expectedReceipt.equals(scope.observe(actual).receipt())||!matches(scope,actual,proposed,scoped))throw conflict();
  lease.run();
  if(n.catalog.db.update("""
    UPDATE capability_native_step SET state='APPLIED',applied_uid=? WHERE job_id=? AND step_key=?
    AND state='PLANNED' AND resource_uid=? AND desired_digest=?
    """,uid,id,key,uid,row.get("desired_digest"))!=1)throw conflict();
 }

 private boolean matches(LegacyMcpKeyAuth scope,Map<String,Object> live,Map<String,Object> expected,boolean scoped){
  return scoped?scope.observe(live).receipt().equals(scope.observe(expected).receipt()):n.digest(live).equals(n.digest(expected));
 }

 /** Read only the previous successful release of the same active revision, never arbitrary native scope. */
 private LegacyMcpKeyAuth.Receipt previousRelease(LegacyMcpKeyAuth scope,Map<String,Object> job){
  Object revision=job.get("previous_revision_id");if(revision==null)return null;
  var rows=n.catalog.db.queryForList("""
    SELECT s.* FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
    WHERE j.capability_id=? AND j.revision_id=? AND j.kind='RELEASE' AND j.state='SUCCEEDED'
      AND s.step_key=? AND s.resource_path=? AND s.state='APPLIED'
    ORDER BY s.sequence_id DESC LIMIT 1
    """,job.get("capability_id"),revision,step(LegacyMcpKeyAuth.Change.REMOVE_PREVIEW),path);
  if(rows.isEmpty())throw conflict();
  var committed=applied(scope,rows.getFirst());
  if(!scope.hasCommittedFormal(committed)||!scope.noActivePreview(committed))throw conflict();
  return committed;
 }

 private LegacyMcpKeyAuth scope(Map<String,Object> job,LegacyMcpIngress.Routes routes){
  new LegacyMcpRevision(n.catalog).requireSealedJob(job,routes,LegacyMcpAuthJournal::conflict);
  return LegacyMcpKeyAuth.forPublication(n,job,routes);
 }

 private Map<String,Object> own(Map<String,Object> job,LegacyMcpKeyAuth.Change change){return row(job,step(change));}
 private Map<String,Object> row(Map<String,Object> job,String key){
  var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",job.get("id"),key);
  return rows.isEmpty()?null:rows.getFirst();
 }
 private LegacyMcpKeyAuth.Receipt applied(LegacyMcpKeyAuth scope,Map<String,Object> row){
  if(row==null||!"APPLIED".equals(row.get("state"))||!Objects.equals(row.get("applied_uid"),row.get("resource_uid")))throw conflict();
  var receipt=scope.observe(open(row,"target")).receipt();
  if(!receipt.uid().equals(row.get("applied_uid")))throw conflict();
  return receipt;
 }
 private Map<String,Object> open(Map<String,Object> row,String side){
  if(!path.equals(row.get("resource_path"))||!(row.get("encrypted_"+side) instanceof String sealed))throw conflict();
  var clear=n.json.readValue(n.catalog.vault.decrypt(sealed,row.get("job_id")+":"+row.get("step_key")),Map.class);
  if(!n.digest(clear).equals(row.get(side.equals("target")?"desired_digest":"baseline_digest")))throw conflict();
  return clear;
 }
}
