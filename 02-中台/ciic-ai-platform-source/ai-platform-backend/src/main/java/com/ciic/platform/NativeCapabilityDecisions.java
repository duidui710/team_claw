package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** Reserves a durable authorization change for an administrator-created capability. */
@Service final class NativeCapabilityDecisions {
 final CapabilityCatalog catalog;final MarketCapabilities market;final CapabilityNativeAdapter nativeApi;final GatewayInventory inventory;
 NativeCapabilityDecisions(CapabilityCatalog catalog,MarketCapabilities market,CapabilityNativeAdapter nativeApi,GatewayInventory inventory){this.catalog=catalog;this.market=market;this.nativeApi=nativeApi;this.inventory=inventory;}

 Map<String,Object> decision(String actor,String grantId,long version,String idem,boolean revoke){
  if(!catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","该能力的授权由平台管理员审核");
  if(!nativeApi.sharedNativeAuth)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","当前能力暂不支持应用授权");
  var rows=catalog.db.queryForList("SELECT g.capability_id,g.app_id,n.route_kind,n.route_name,n.route_uid FROM capability_grant g JOIN native_capability_business_identity n ON n.capability_id=g.capability_id WHERE g.id=?",grantId);
  if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","授权不存在");var row=rows.getFirst();String cap=row.get("capability_id").toString(),app=row.get("app_id").toString();
  var ref=market.nativeReference(actor,cap);
  if(!Objects.equals(ref.kind(),row.get("route_kind"))||!Objects.equals(ref.physicalName(),row.get("route_name"))||!Objects.equals(ref.uid(),row.get("route_uid")))throw new ApiException(409,"NATIVE_IDENTITY_CHANGED","接口已被替换，请重新核对");
  var targets=targets(ref);var validator=new NativeExistingGrant(nativeApi,inventory);validator.validateTargets(targets,!revoke);validator.validateSingleAuth();
  var auth=nativeApi.request(nativeApi.wasm+nativeApi.connection.authPlugin,"GET",null);if(auth==null)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","原生鉴权配置不可用");
  var spec=GatewayInventory.map(auth.get("spec"));nativeApi.requireSafeAuthSpec(spec);
  if(!(spec.get("matchRules") instanceof List<?>))throw new ApiException(409,"NATIVE_AUTH_SCOPE_CONFLICT","现有授权范围无法安全自动修改，请核对实际配置");
  var values=targets.keySet().stream().map(name->new NativeApplicationAuthorization.Target(name,List.of(),List.of())).toList();
  NativeApplicationAuthorization.change(auth,values,NativeCredentialGateway.consumer(app),!revoke); // preflight, no write
  if(!revoke)requireNotAlreadyAuthorized(auth,values,NativeCredentialGateway.consumer(app));
  String authUid=nativeApi.uid(auth),scopeDigest=validator.approvalDigest(auth,targets.keySet());
  if(authUid==null||authUid.isBlank())throw new ApiException(409,"NATIVE_IDENTITY_UNAVAILABLE","无法确认鉴权配置身份");
  String route=(revoke?"grant.revoke:":"grant.approve:")+grantId,digest=catalog.vault.fingerprint(CapabilityModels.encode(List.of(!revoke,revoke)));
  return catalog.tx.execute(tx->{
   var locked=catalog.db.queryForList("SELECT * FROM capability_grant WHERE id=? FOR UPDATE",grantId);if(locked.isEmpty())throw new ApiException(404,"NOT_FOUND","授权不存在");var g=locked.getFirst();
   var capability=catalog.owned(actor,cap,true);String replay=catalog.replay(actor,route,idem,digest);if(replay!=null)return catalog.operation(actor,replay);
   catalog.expected(capability,version);catalog.idle(capability);if(!"PUBLISHED".equals(capability.get("status")))throw new ApiException(409,"NOT_PUBLISHED","能力当前不可授权");
   if(!Objects.equals(g.get("state"),revoke?"ACTIVE":"REQUESTED"))throw new ApiException(409,"GRANT_STATE_CONFLICT","授权状态不支持该操作");
   String iface="nativeiface_"+catalog.vault.fingerprint(cap+":0").substring(0,32);
   if(!List.of(iface).equals(ConsoleRouteOptions.decodeObject(g.get("scope_json").toString())))throw new ApiException(409,"GRANT_SCOPE_CONFLICT","申请范围已不属于当前接口");
   if(!revoke&&(g.get("valid_from")!=null||g.get("expires_at")!=null)&&catalog.existingGrantValidityPluginUrl.isBlank())throw new ApiException(409,"NATIVE_GRANT_VALIDITY_UNAVAILABLE","此接口当前未启用限时授权");
   if(!revoke&&catalog.db.queryForObject("SELECT COUNT(*) FROM application a JOIN credential c ON c.id=a.current_credential_id WHERE a.id=? AND a.status IN ('ACTIVE','ROTATING_KEY') AND c.state='ACTIVE'",Integer.class,app)!=1)throw new ApiException(409,"APPLICATION_KEY_NOT_READY","应用尚无生效Key");
   var routeTargets=targets.entrySet().stream().map(e->Map.of("name",e.getKey(),"uid",e.getValue())).toList();String job=KeyVault.id("release");
   var context=Map.of("grantId",grantId,"applicationId",app,"nativeTargets",routeTargets,"authUid",authUid,"authScopeDigest",scopeDigest);
   catalog.db.update("UPDATE capability_grant SET state=? WHERE id=?",revoke?"REVOKING":"APPLYING",grantId);
   catalog.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,encrypted_context) VALUES(?,?,?,?,?)",job,cap,actor,revoke?"REVOKE":"GRANT",catalog.vault.encrypt(CapabilityModels.encode(context),job));
   catalog.db.update("UPDATE capability SET active_operation_id=?,version=version+1 WHERE id=?",job,cap);catalog.remember(actor,route,idem,digest,job);catalog.audit(actor,revoke?"capability.grant.revoke.reserve":"capability.grant.approve.reserve",grantId);
   return catalog.operation(actor,job);
  });
 }

 static void requireNotAlreadyAuthorized(Map<String,Object> auth,List<NativeApplicationAuthorization.Target> targets,String consumer){
  for(var target:targets){var current=GatewayNativeProjection.auth(target.name(),target.domains(),target.services(),List.of(auth));
   if(GatewayConsoleOperations.strings(current.get("allowedConsumers")).contains(consumer))throw new ApiException(409,"APPLICATION_ALREADY_AUTHORIZED","该应用已获此接口授权，请刷新后查看");
  }
 }

 Map<String,String> targets(MarketCapabilities.NativeReference ref){
  try{
   var physical=new HashMap<String,Map<String,Object>>();for(var route:inventory.list(nativeApi.connection.ingress().replaceAll("/$",""))){var meta=GatewayInventory.map(route.get("metadata"));physical.put(Objects.toString(meta.get("name"),""),meta);}
   var result=new LinkedHashMap<String,String>();var primary=physical.get(ref.physicalName());
   if(primary==null||!ref.uid().equals(primary.get("uid")))throw new ApiException(409,"NATIVE_IDENTITY_CHANGED","接口已被替换，请重新核对");
   result.put(ref.physicalName(),ref.uid());
   if(ref.type().equals("MODEL")){String fallback="ai-route-"+ref.name()+".fallback.internal";var meta=physical.get(fallback);if(meta!=null){String uid=Objects.toString(meta.get("uid"),"");if(uid.isBlank())throw new ApiException(409,"NATIVE_IDENTITY_UNAVAILABLE","无法确认备用接口身份");result.put(fallback,uid);}}
   return result;
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","读取接口身份中断");}catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","暂时无法核对接口身份");}
 }
}
