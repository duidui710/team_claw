package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Stable capture identity only; the live gateway remains the source of routing configuration. */
final class NativeCaptureIdentity {
 private NativeCaptureIdentity() {}
 static String administrator(CapabilityCatalog catalog){
  var rows=catalog.db.queryForList("SELECT id FROM platform_user WHERE role='PLATFORM_ADMIN' AND status='ACTIVE' ORDER BY id LIMIT 1");
  if(rows.isEmpty())throw new ApiException(503,"PLATFORM_ADMIN_UNAVAILABLE","平台管理员账户不可用");
  return rows.getFirst().get("id").toString();
 }

 /** Called inside the caller's transaction. This records identity and ownership only. */
 static void register(CapabilityCatalog catalog,MarketCapabilities.NativeReference ref,String administrator){
  var rows=catalog.db.queryForList("SELECT * FROM native_capability_business_identity WHERE capability_id=?",ref.id());
  if(!rows.isEmpty()){
   requireSame(ref,rows.getFirst());
   return;
  }
  String owner=administrator==null?administrator(catalog):administrator;
  // Serialize first registration on the capability's unique ID before locking its identity row.
  int created=catalog.db.update("INSERT IGNORE INTO capability(id,owner_id,name,type,visibility,status,first_review_approved) VALUES(?,?,?,?,?,'PUBLISHED',TRUE)",ref.id(),owner,ref.displayName(),ref.type(),ref.visibility());
  if(created==0){
   var current=catalog.db.queryForList("SELECT * FROM native_capability_business_identity WHERE capability_id=? FOR UPDATE",ref.id());
   if(current.isEmpty())throw new ApiException(409,"NATIVE_IDENTITY_CONFLICT","能力身份已被其他资源使用");
   requireSame(ref,current.getFirst());
   return;
  }
  catalog.db.update("INSERT INTO native_capability_business_identity(capability_id,route_kind,route_name,route_uid) VALUES(?,?,?,?)",ref.id(),ref.kind(),ref.physicalName(),ref.uid());
 }

 private static void requireSame(MarketCapabilities.NativeReference ref,Map<String,Object> row){
  if(!ref.kind().equals(row.get("route_kind"))||!ref.physicalName().equals(row.get("route_name"))||!ref.uid().equals(row.get("route_uid")))throw new ApiException(409,"NATIVE_IDENTITY_CHANGED","原有接口已被替换，请重新核对");
 }

 static Map<String,Object> forCapability(JdbcTemplate db,KeyVault vault,String capability){
  if(!MarketCapabilities.nativeId(capability))return Map.of();
  var rows=db.queryForList("SELECT n.capability_id,n.route_kind,n.route_name,n.route_uid,c.type FROM native_capability_business_identity n JOIN capability c ON c.id=n.capability_id WHERE n.capability_id=?",capability);
  if(rows.size()!=1)return Map.of();
  try{return profile(vault,rows.getFirst());}catch(ApiException ignored){return Map.of();}
 }

 static boolean matches(Map<String,Object> profile,String iface,Object revision){
  return !profile.isEmpty()&&Objects.equals(profile.get("interfaceId"),iface)&&Objects.equals(profile.get("revisionId"),revision);
 }

 static Map<String,Object> profile(KeyVault vault,Map<String,Object> row){
  String capability=Objects.toString(row.get("capability_id"),""),kind=Objects.toString(row.get("route_kind"),""),name=Objects.toString(row.get("route_name"),""),uid=Objects.toString(row.get("route_uid"),""),type=Objects.toString(row.get("type"),"");
  if(!MarketCapabilities.nativeId(capability)||kind.isBlank()||name.isBlank()||uid.isBlank())throw new ApiException(409,"NATIVE_CAPTURE_IDENTITY_INVALID","已有接口的记录身份不完整，请先核对接口。");
  String protocol=switch(kind+":"+type){case "routes:HTTP"->"HTTP";case "ai-routes:MODEL"->"MODEL";case "mcp-servers:MCP"->"MCP_STREAMABLE_HTTP";default->throw new ApiException(409,"NATIVE_CAPTURE_IDENTITY_INVALID","已有接口类型与记录身份不一致，请先核对接口。");};
  String iface="nativeiface_"+vault.fingerprint(capability+":0").substring(0,32);
  String revision="native_revision_"+vault.fingerprint(CapabilityModels.encode(List.of(capability,kind,name,uid))).substring(0,32);
  return Map.of("interfaceId",iface,"revisionId",revision,"protocol",protocol);
 }
}
