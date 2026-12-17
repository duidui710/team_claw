package com.ciic.platform;

import java.util.*;

/** Identity of an individual registry entry, not ownership of the shared McpBridge. */
record NativeRegistryLink(String target,String parentUid,String scope,String version) {
 static final String SCOPE="spec.registries";
 enum State { MATCHED, UNVERIFIED, TARGET_CHANGED, RECREATED, MISSING, CHANGED }

 static NativeRegistryLink observed(NativeServiceSources sources,String uid,Map<String,Object> row){
  return new NativeRegistryLink(sources.target(),uid,SCOPE,sources.version(uid,row));
 }
 static State state(Map<String,Object> binding,NativeRegistryLink live,boolean present){
  if(binding.get("native_target_digest")==null||binding.get("native_parent_uid")==null||binding.get("native_entry_scope")==null||binding.get("native_entry_version")==null)return State.UNVERIFIED;
  if(!live.target.equals(binding.get("native_target_digest"))||!live.scope.equals(binding.get("native_entry_scope")))return State.TARGET_CHANGED;
  if(!live.parentUid.equals(binding.get("native_parent_uid")))return State.RECREATED;
  if(!present)return State.MISSING;
  return live.version.equals(binding.get("native_entry_version"))?State.MATCHED:State.CHANGED;
 }
 static Map<String,Object> require(NativeServiceSources sources,NativeServiceSources.Snapshot snapshot,Map<String,Object> binding){
  var row=snapshot.row(binding.get("source_name").toString());
  var state=state(binding,observed(sources,snapshot.uid(),row),!row.isEmpty());
  if(state!=State.MATCHED)throw conflict(state);
  return row;
 }
 static ApiException conflict(State state){
  return new ApiException(409,"UPSTREAM_SOURCE_"+state,"原生服务来源关联需要核对，请到上游服务资源重新确认");
 }
 static boolean isConflict(String code){
  return Arrays.stream(State.values()).anyMatch(state->state!=State.MATCHED&&code.equals("UPSTREAM_SOURCE_"+state));
 }
 void insert(CapabilityCatalog c,String upstream,String name,String service,String actor){
  c.db.update("INSERT INTO gateway_upstream_source(upstream_id,source_name,native_service_name,created_by,native_target_digest,native_parent_uid,native_entry_scope,native_entry_version) VALUES(?,?,?,?,?,?,?,?)",
    upstream,name,service,actor,target,parentUid,scope,version);
 }
 void confirm(CapabilityCatalog c,String upstream){
  c.db.update("UPDATE gateway_upstream_source SET native_target_digest=?,native_parent_uid=?,native_entry_scope=?,native_entry_version=? WHERE upstream_id=?",target,parentUid,scope,version,upstream);
 }
 void advance(CapabilityCatalog c,String source,String previous){
  c.db.update("UPDATE gateway_upstream_source SET native_entry_version=? WHERE source_name=? AND native_target_digest=? AND native_parent_uid=? AND native_entry_scope=? AND native_entry_version=?",
    version,source,target,parentUid,scope,previous);
 }
}
