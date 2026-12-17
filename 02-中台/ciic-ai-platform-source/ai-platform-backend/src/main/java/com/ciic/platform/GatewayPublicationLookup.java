package com.ciic.platform;

import java.util.*;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Market-only reverse lookup; a matching name or label is not proof of a binding. */
@RestController
final class GatewayPublicationLookup {
 private static final Pattern NAME=Pattern.compile("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*");
 final GatewayInventory inventory;
 final CapabilityNativeAdapter writer;
 final CapabilityCatalog catalog;
 GatewayPublicationLookup(GatewayInventory inventory,CapabilityNativeAdapter writer,CapabilityCatalog catalog){
  this.inventory=inventory;this.writer=writer;this.catalog=catalog;
 }
 @GetMapping("/api/v1/platform/gateway/publication-reference")
 ResponseEntity<?> lookup(Authentication actor,@RequestParam String kind,@RequestParam String name,
                          @RequestParam(required=false) String routeName){
  if(!inventory.access.isAdmin(actor.getName()))throw new ApiException(403,"FORBIDDEN","需要管理员权限");
  String prefix=switch(kind){case "Ingress"->inventory.connection.ingress();case "WasmPlugin"->inventory.connection.wasm();default->throw invalid();};
  if(!validName(name)||routeName!=null&&!validName(routeName))throw invalid();
  if(!inventory.connection.enabled())throw new ApiException(503,"NATIVE_ADAPTER_DISABLED","网关连接尚未配置");
  var result=new LinkedHashMap<String,Object>();
  result.put("kind",kind);result.put("name",name);result.put("namespace",inventory.connection.namespace);
  String path=kind.equals("Ingress")?writer.publicationPath(name):prefix+name;
  boolean shared=kind.equals("WasmPlugin")&&writer.sharedNativeAuth
      &&inventory.connection.mode==NativeGatewayConnection.Mode.KUBERNETES
      &&name.equals(inventory.connection.authPlugin)&&name.equals("key-auth.internal");
  if(shared)return response(shared(result,path,routeName));
  if(routeName!=null)throw invalid();
  return response(reference(result,path,kind.equals("Ingress")?name:null));
 }
 Map<String,String> nativeAiReference(String logicalName){
  String runtime=MarketNativeAiRoute.mount(logicalName);
  if(!MarketNativeAiRoute.runtimeName(runtime))return Map.of();
  var result=reference(new LinkedHashMap<>(),writer.publicationPath(runtime),runtime);
  if(!Set.of("IN_SYNC","CHANGED","NATIVE_OVERRIDE","PUBLISHING").contains(result.get("state"))
      ||!(result.get("capabilityId") instanceof String capability)
      ||!(result.get("activeRevisionId") instanceof String revision)
      ||!(result.get("interfaceId") instanceof String iface))return Map.of();
  return ConsolePublishedRoutes.configuration(capability,revision,iface);
 }
 private Map<String,Object> reference(Map<String,Object> result,String path,String routeName){
  if(!verifyTarget()){result.put("state","UNLINKED");return result;}
  var rows=bindings(path);
  if(rows.size()!=1){
   result.put("state",rows.isEmpty()?"UNLINKED":"AMBIGUOUS");
  }else{
   var row=rows.getFirst();var live=writer.publicationResource(path);
   String state=compare(Objects.toString(row.get("resource_uid"),null),row.get("spec_digest"),writer.uid(live),writer.digest(live));
   if(publicationInProgress(row) && state.equals("IN_SYNC"))state="PUBLISHING";
   else if(Set.of("IN_SYNC","CHANGED").contains(state)){
    var differences=writer.routeIntentDifferences(row.get("id").toString(),path,live);
    if(!differences.isEmpty()){
     result.put("changedSections",differences);
     if(state.equals("IN_SYNC"))state="NATIVE_OVERRIDE";
    }
   }
   result.put("state",state);
   if(!state.equals("REPLACED"))addPublication(result,row,routeName);
  }
  return result;
 }
 private List<Map<String,Object>> bindings(String path){
  return catalog.db.queryForList("""
    SELECT c.id,c.name,c.active_operation_id,c.active_revision_id,r.number,r.snapshot_json,b.resource_uid,b.spec_digest,
      CASE WHEN j.kind='RELEASE' AND j.state='BLOCKED' AND j.phase='PREPARE' AND j.error_code=?
        AND NOT EXISTS (SELECT 1 FROM capability_native_step s WHERE s.job_id=j.id)
        THEN j.error_code ELSE NULL END AS prewrite_rejection
    FROM capability_native_binding b JOIN capability c ON c.id=b.capability_id
    LEFT JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id
    LEFT JOIN capability_job j ON j.id=c.active_operation_id AND j.capability_id=c.id
    WHERE b.resource_path=? AND b.resource_uid IS NOT NULL LIMIT 2
    """,EntryProtectionNative.EXACT_RUNTIME_UNVERIFIED,path);
 }
 // A frozen proposal rejected before journaling cannot have changed the live resource.
 // Keep the operation reserved for cancellation, but report the independently observed live state.
 private static boolean publicationInProgress(Map<String,Object> row){
  return row.get("active_operation_id")!=null&&row.get("prewrite_rejection")==null;
 }
 private Map<String,Object> shared(Map<String,Object> result,String path,String routeName){
  result.put("scope","INGRESS_RULES");
  if(routeName==null){result.put("state","SCOPE_REQUIRED");return result;}
  result.put("routeName",routeName);
  result.put("state","UNLINKED");
  if(!verifyTarget())return result;
  String routePath=writer.publicationPath(routeName);
  var routes=bindings(routePath);
  if(routes.size()!=1){if(!routes.isEmpty())result.put("state","AMBIGUOUS");return result;}
  var route=routes.getFirst();
  if(route.get("active_revision_id")==null)return result;
  var routeLive=writer.publicationResource(routePath);
  if(!Objects.equals(route.get("resource_uid"),writer.uid(routeLive))){
   result.put("state",routeLive==null?"SCOPE_ROUTE_MISSING":"SCOPE_ROUTE_REPLACED");return result;
  }
  var history=catalog.db.queryForList("""
    SELECT s.job_id,s.step_key,s.desired_digest,s.encrypted_target,s.applied_uid
    FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
    WHERE j.capability_id=? AND s.resource_path=? AND s.shared_resource=TRUE
      AND s.state='APPLIED' AND j.state='SUCCEEDED'
      AND ((j.kind IN ('RELEASE','GRANT','REVOKE') AND s.step_key='final-auth')
           OR (j.kind='UNPUBLISH' AND s.step_key='offline-auth'))
    ORDER BY s.sequence_id DESC LIMIT 1
    """,route.get("id"),path);
  if(history.isEmpty())return result;
  var entry=history.getFirst();
  var expected=writer.json.readValue(catalog.vault.decrypt((String)entry.get("encrypted_target"),
      entry.get("job_id")+":"+entry.get("step_key")),Map.class);
  if(!Objects.equals(writer.digest(expected),entry.get("desired_digest")))
   throw new ApiException(409,"NATIVE_DRIFT","无法核对上次发布的共享认证记录");
  // Only the committed journal can prove that this particular rule belonged to the publication.
  String state;
  List<Object> rules;
  try{rules=NativeSharedRouteRules.select(expected,Set.of(routeName));}
  catch(ApiException failure){
   if(!"NATIVE_SCOPE_CONFLICT".equals(failure.code))throw failure;
   result.put("state","SCOPE_AMBIGUOUS");return result;
  }
  if(rules.isEmpty()||entry.get("applied_uid")==null)return result;
  try{
   var actual=writer.request(path,"GET",null);
   if(actual==null)state="MISSING";
   else if(!Objects.equals(entry.get("applied_uid"),writer.uid(actual)))state="REPLACED";
   else if(publicationInProgress(route))state="PUBLISHING";
   else state=writer.hashing.digest(rules)
     .equals(writer.hashing.digest(NativeSharedRouteRules.select(actual,Set.of(routeName))))?"IN_SYNC":"CHANGED";
  }catch(ApiException failure){
   if(!"NATIVE_SCOPE_CONFLICT".equals(failure.code))throw failure;
   state="SCOPE_AMBIGUOUS";
  }
  result.put("state",state);
  if(!state.equals("REPLACED"))addPublication(result,route,routeName);
  return result;
 }
 private boolean verifyTarget(){
  var target=catalog.db.queryForList("SELECT target_digest FROM capability_native_target WHERE id=1");
  if(target.isEmpty())return false;
  if(!inventory.connection.targetDigest().equals(target.getFirst().get("target_digest"))){
   throw new ApiException(409,"NATIVE_TARGET_CONFLICT","当前网关与发布记录的目标不一致，无法确认资源关联");
  }
  return true;
 }
 private void addPublication(Map<String,Object> result,Map<String,Object> row,String routeName){
  result.put("capabilityId",row.get("id"));result.put("capabilityName",row.get("name"));
  if(row.get("prewrite_rejection") instanceof String code){
   result.put("pendingPublication",Map.of("state","BLOCKED","phase","PREPARE","errorCode",code));
  }
  if(row.get("active_revision_id")!=null){result.put("activeRevisionId",row.get("active_revision_id"));result.put("activeRevisionNumber",row.get("number"));}
  if(routeName!=null&&row.get("snapshot_json")!=null){
   for(var iface:CapabilityModels.decode(row.get("snapshot_json").toString()).interfaces()){
    if(writer.stable(iface).equals(routeName)){
     result.put("interfaceId",iface.interfaceId());result.put("interfaceKey",iface.key());result.put("publishedPath",iface.path());break;
    }
   }
  }
 }
 private static ResponseEntity<?> response(Map<String,Object> result){
  return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",result));
 }
 private static boolean validName(String name){return name.length()<=253&&NAME.matcher(name).matches();}
 static ApiException invalid(){return new ApiException(422,"INVALID_GATEWAY_RESOURCE","请选择资源类型并输入有效的原生资源名称");}
 static String compare(String expected,Object expectedDigest,String observed,String observedDigest){
  if(!Objects.equals(expected,observed))return observed==null?"MISSING":"REPLACED";
  return Objects.equals(expectedDigest,observedDigest)?"IN_SYNC":"CHANGED";
 }
}
