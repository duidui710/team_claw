package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import static com.ciic.platform.CapabilityModels.Interface;
import static com.ciic.platform.RestMcpRouteJournal.Write;

/** Exact formal-route sequence for either REST-to-MCP layout. The release owner must fence
 * serving membership throughout this sequence and conditionally journal the formatter writes.
 * Only the final target is recorded as stable Market intent; these writes do not promote the binding.
 */
final class RestMcpOrderedRouteStage {
 private final CapabilityNativeAdapter n;
 private final RestMcpRouteJournal journal;
 RestMcpOrderedRouteStage(CapabilityNativeAdapter n){this.n=n;this.journal=new RestMcpRouteJournal(n);}

 record Layout(String name,String path,String rewrite,String formatter,String digest) {
  Layout {
   if(name==null||formatter==null||!formatter.matches("platform-mcprest-[0-9a-f]{32}")
      ||digest==null||!digest.matches("[0-9a-f]{64}"))throw RestMcpRouteJournal.conflict();
   new RestMcpFormalObserver.Mount(path,"0".repeat(32),rewrite);
  }
 }
 record FormalTarget(String interfaceId,Map<String,Object> intent) {}

 FormalTarget formalTarget(Map<String,Object> job,Interface iface){
  if(!new RestMcpFormalPublication(n).usesObserver(job,iface))throw RestMcpFormalObserver.unavailable();
  return new FormalTarget(iface.interfaceId(),n.route(job,iface,false));
 }

 record Change(Layout old,Layout next,FormalTarget formal) {
  Change {
   if(old==null||next==null||formal==null||formal.intent()==null||!old.name().equals(next.name())||!old.path().equals(next.path())
      ||!old.formatter().equals(next.formatter())||old.digest().equals(next.digest())
      ||(old.rewrite()==null)==(next.rewrite()==null))throw RestMcpRouteJournal.conflict();
  }
 }

 /** Move the old route to a distinct, witnessed stage with no fixed rewrite. */
 RestMcpRouteJournal.Receipt normalize(Map<String,Object> job,Change change,Runnable lease){
  var observer=observer();var chain=chain(job,change,lease);var old=change.old();
  if(journal.needsWrite(job,chain.normalize(),old.name(),lease))
   prove(observer,job,old,chain.original().receipt(),chain.original().marker(),old.rewrite(),lease);
  var neutral=journal.put(job,chain.normalize(),old.name(),chain.original().receipt(),lease);
  prove(observer,job,old,neutral,chain.neutralMarker(),null,lease);
  return neutral;
 }

 /** Re-entry after a confirmed formatter PUT must not require the superseded old formatter. */
 void requireCurrentForwardRoute(Map<String,Object> job,Change change,boolean formatterUntouched,Runnable lease){
  var chain=chain(job,change,lease);var next=change.next();
  var neutral=normalized(job,change,chain,lease);
  boolean beforeTarget=journal.needsWrite(job,chain.apply(),next.name(),lease);
  if(formatterUntouched&&!beforeTarget)throw RestMcpRouteJournal.conflict();
  journal.requireCurrent(job,next.name(),beforeTarget?neutral:target(job,change,chain,neutral,lease),lease);
 }

 /** After a conditional formatter switch, prove it without a fixed rewrite before installing the target layout. */
 RestMcpRouteJournal.Receipt applyTarget(Map<String,Object> job,Change change,Runnable lease){
  var observer=observer();var chain=chain(job,change,lease);var next=change.next();
  var neutral=normalized(job,change,chain,lease);
  if(journal.needsWrite(job,chain.apply(),next.name(),lease))
   prove(observer,job,next,neutral,chain.neutralMarker(),null,lease);
  var target=journal.put(job,chain.apply(),next.name(),neutral,lease);
  prove(observer,job,next,target,chain.targetMarker(),next.rewrite(),lease);
  return target;
 }

 static String normalizeKey(String routeName){return RestMcpRouteJournal.PREFIX+"normalize:"+routeName;}
 static String normalizeKey(Layout layout){return normalizeKey(layout.name());}
 static boolean requireFormalOnlyIfOrdered(CapabilityNativeAdapter n,Map<String,Object> job,String routeName){
  var rows=n.catalog.db.queryForList("""
    SELECT resource_path,state,rest_mcp_route_put_version FROM capability_native_step WHERE job_id=? AND step_key=?
    """,job.get("id"),normalizeKey(routeName));
  if(rows.isEmpty())return false;
  var row=rows.getFirst();
  if(rows.size()!=1||!(n.ingress+routeName).equals(row.get("resource_path"))||!"APPLIED".equals(row.get("state"))
     ||!(row.get("rest_mcp_route_put_version") instanceof String version)||version.isBlank())throw RestMcpFormalObserver.invalid();
  return true;
 }
 static java.util.Set<String> scopedKeys(Change change){
  return java.util.Set.of(normalizeKey(change.old()),RestMcpRouteJournal.PREFIX+key("withdraw",change.next()),
    RestMcpRouteJournal.PREFIX+key("restore",change.old()),"stable:"+change.formal().interfaceId());
 }
 boolean normalizationApplied(Map<String,Object> job,Change change,Runnable lease){
  var chain=chain(job,change,lease);var old=change.old();
  if(!journal.needsWrite(job,chain.normalize(),old.name(),lease)){
   normalized(job,change,chain,lease);
   return true;
  }
  if(!journal.needsWrite(job,chain.apply(),old.name(),lease)||!journal.needsWrite(job,chain.withdraw(),old.name(),lease))
   throw RestMcpRouteJournal.conflict();
  journal.requireCurrent(job,old.name(),chain.original().receipt(),lease);
  return false;
 }

 /** Call before restoring the old formatter. If the target route was written, remove its
  * fixed rewrite while the new formatter is still active. An unknown PUT is not unwritten.
  */
 void prepareRestore(Map<String,Object> job,Change change,Runnable lease){
  var observer=observer();var chain=chain(job,change,lease);var next=change.next();
  var neutral=normalized(job,change,chain,lease);
  if(journal.needsWrite(job,chain.apply(),next.name(),lease)){
   journal.requireCurrent(job,next.name(),neutral,lease);
   return;
  }
  var target=target(job,change,chain,neutral,lease);
  if(journal.needsWrite(job,chain.withdraw(),next.name(),lease))
   prove(observer,job,next,target,chain.targetMarker(),next.rewrite(),lease);
  var withdrawn=journal.put(job,chain.withdraw(),next.name(),target,lease);
  prove(observer,job,next,withdrawn,chain.withdrawnMarker(),null,lease);
 }

 /** Only restore the original route after the old formatter is again active without a fixed rewrite. */
 RestMcpRouteJournal.Receipt restore(Map<String,Object> job,Change change,Runnable lease){
  var observer=observer();var chain=chain(job,change,lease);var old=change.old();var next=change.next();
  var neutral=normalized(job,change,chain,lease);
  String marker=chain.neutralMarker();
  if(!journal.needsWrite(job,chain.apply(),next.name(),lease)){
   var target=target(job,change,chain,neutral,lease);
   neutral=journal.acknowledged(job,chain.withdraw(),next.name(),target,lease);
   marker=chain.withdrawnMarker();
  }
  var write=Write.stage(key("restore",old),current->withProjection(current,chain.original().live()));
  if(journal.needsWrite(job,write,old.name(),lease))prove(observer,job,old,neutral,marker,null,lease);
  var restored=journal.put(job,write,old.name(),neutral,lease);
  if(!chain.original().receipt().uid().equals(restored.uid())||!chain.original().receipt().digest().equals(restored.digest()))
   throw RestMcpRouteJournal.conflict();
  prove(observer,job,old,restored,chain.original().marker(),old.rewrite(),lease);
  return restored;
 }

 private record Chain(RestMcpRouteJournal.CommittedBaseline original,String neutralMarker,String targetMarker,
                      String withdrawnMarker,Write normalize,Write apply,Write withdraw) {}
 private Chain chain(Map<String,Object> job,Change change,Runnable lease){
  var old=change.old();var next=change.next();
  var original=journal.committedBaseline(job,key("normalize",old),old.name(),lease);
  String target=new RestMcpFormalPublication(n).marker(job,next.name());
  var intent=n.copy(change.formal().intent());
  requireTarget(job,next,intent,target);
  String intentDigest=n.hashing.digest(intent);
  String neutral=marker(job,change,"normalize",intentDigest),withdrawn=marker(job,change,"withdraw",intentDigest);
  // Merge from the committed before-image. Using the neutral route as the live input would
  // confuse this job's temporary rewrite/marker with a competing administrator change.
  var merged=NativeRoutePublicationMerge.merge(original.marketIntent(),original.live(),intent,"NATIVE_DRIFT");
  requireTarget(job,next,merged,target);
  String targetHeaders=withoutMarker(merged,target);
  // While the new formatter is still mounted, withdraw only its fixed rewrite and phase marker.
  // Do not report the old market revision until the old formatter and route are restored.
  var withdraw=new RestMcpRouteJournal.Change(next.rewrite(),null,targetHeaders,target,withdrawn);
  return new Chain(original,neutral,target,withdrawn,
    projectedStage("normalize",old,new RestMcpRouteJournal.Change(old.rewrite(),null,original.headers(),original.marker(),neutral)),
    Write.stable(change.formal().interfaceId(),intent,current->withProjection(current,merged)),
    projectedStage("withdraw",next,withdraw));
 }
 private static Write projectedStage(String stage,Layout layout,RestMcpRouteJournal.Change change){
  return RestMcpRouteJournal.stage(key(stage,layout),change);
 }
 private void requireTarget(Map<String,Object> job,Layout next,Map<String,Object> target,String marker){
  var meta=GatewayInventory.map(target.get("metadata"));
  if(!"RELEASE".equals(job.get("kind"))||!(job.get("revision_id") instanceof String revision)||revision.isBlank()
     ||!next.name().equals(meta.get("name"))||!n.connection.namespace.equals(meta.get("namespace")))throw RestMcpRouteJournal.conflict();
  String plain=withoutMarker(target,marker);
  var revisions=plain.lines().filter(line->line.toLowerCase(Locale.ROOT).matches("x-platform-revision(?:\\s+.*)?")).toList();
  if(!revisions.equals(List.of("X-Platform-Revision "+revision)))throw RestMcpRouteJournal.conflict();
  // Reuse the exact rewrite/competing-header validation without mutating the projection.
  RestMcpTransitionRoute.change(target,next.rewrite(),next.rewrite(),plain,marker,null);
 }
 private static String withoutMarker(Map<String,Object> route,String marker){
  var meta=GatewayInventory.map(route.get("metadata"));
  var header=GatewayInventory.map(meta.get("annotations")).get(CallGuidePublication.RESPONSE_HEADER);
  String markerLine="\n"+RestMcpRouteWitness.HEADER+" "+marker;
  if(!(header instanceof String value)||!value.endsWith(markerLine))throw RestMcpRouteJournal.conflict();
  return value.substring(0,value.length()-markerLine.length());
 }
 private static Map<String,Object> withProjection(Map<String,Object> current,Map<String,Object> projection){
  var next=new LinkedHashMap<>(current);
  var meta=new LinkedHashMap<>(GatewayInventory.map(current.get("metadata")));
  var wanted=GatewayInventory.map(projection.get("metadata"));
  for(String key:List.of("annotations","labels")){
   if(wanted.containsKey(key))meta.put(key,wanted.get(key));else meta.remove(key);
  }
  next.put("metadata",meta);
  next.put("spec",projection.get("spec"));
  next.remove("status");
  return next;
 }
 private RestMcpRouteJournal.Receipt normalized(Map<String,Object> job,Change change,Chain chain,Runnable lease){
  return journal.acknowledged(job,chain.normalize(),change.old().name(),chain.original().receipt(),lease);
 }
 private RestMcpRouteJournal.Receipt target(Map<String,Object> job,Change change,Chain chain,
                                           RestMcpRouteJournal.Receipt predecessor,Runnable lease){
  return journal.acknowledged(job,chain.apply(),change.next().name(),predecessor,lease);
 }
 private RestMcpFormalObserver observer(){
  if(n.restMcpFormalObserver==null||!n.restMcpFormalObserver.enabled())throw RestMcpFormalObserver.unavailable();
  return n.restMcpFormalObserver;
 }
 private void prove(RestMcpFormalObserver observer,Map<String,Object> job,Layout layout,RestMcpRouteJournal.Receipt expected,
                    String marker,String rewrite,Runnable lease){
  var route=journal.requireCurrentDocument(job,layout.name(),expected,lease);
  var mount=new RestMcpFormalObserver.Mount(layout.path(),marker,rewrite,RestMcpFormalObserver.destination(route));
  observer.verify(layout.formatter(),Map.of(layout.name(),mount),layout.digest(),lease);
  journal.requireCurrent(job,layout.name(),expected,lease);
 }
 private String marker(Map<String,Object> job,Change change,String stage,String intentDigest){
  if(!(job.get("id") instanceof String id)||id.isBlank())throw RestMcpRouteJournal.conflict();
  var old=change.old();var next=change.next();
  return n.hashing.digest(List.of("rest-mcp-ordered-route-v2",id,stage,old.name(),old.path(),old.formatter(),
    old.digest(),Objects.toString(old.rewrite(),""),next.digest(),Objects.toString(next.rewrite(),""),intentDigest));
 }
 private static String key(String phase,Layout layout){return phase+":"+layout.name();}
}
