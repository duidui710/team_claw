package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** Business request metadata for a live native capability. It never writes gateway configuration. */
@Service final class NativeCapabilityRequests {
 final CapabilityCatalog catalog;final MarketCapabilities market;final GatewayConsoleOperations gateway;
 @org.springframework.beans.factory.annotation.Value("${platform.native.existing-model-requests.enabled:false}") boolean nativeModelRequestsEnabled=false;
 @org.springframework.beans.factory.annotation.Value("${platform.native.existing-mcp-requests.enabled:false}") boolean nativeMcpRequestsEnabled=false;
 NativeCapabilityRequests(CapabilityCatalog catalog,MarketCapabilities market,GatewayConsoleOperations gateway){this.catalog=catalog;this.market=market;this.gateway=gateway;}

 Map<String,Object> request(String actor,String capability,String app,List<String> scope,String idem,Instant from,Instant until){
  catalog.access.requireMemberManagement(actor,app);
  var ref=market.nativeReference(actor,capability);
  if(!gateway.writer.sharedNativeAuth)throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","当前能力暂不支持应用申请");
  if(!"HTTP".equals(ref.type())&&!(nativeModelRequestsEnabled&&"MODEL".equals(ref.type()))&&!(nativeMcpRequestsEnabled&&"MCP".equals(ref.type())))throw new ApiException(409,"NATIVE_CAPABILITY_UNSUPPORTED","当前能力类型暂不支持应用申请");
  var data=switch(ref.type()){
   case "HTTP" -> GatewayInventory.map(gateway.readNative("/v1/routes/"+ref.name()).get("data"));
   case "MODEL" -> GatewayInventory.map(gateway.nativeApi.call("GET","/v1/ai/routes/"+ref.name(),null).document().get("data"));
   case "MCP" -> GatewayInventory.map(gateway.nativeApi.call("GET","/v1/mcpServer/"+ref.name(),null).document().get("data"));
   default -> throw new ApiException(409,"NATIVE_CAPABILITY_UNSUPPORTED","当前能力类型暂不支持应用申请");
  };
  var auth=GatewayInventory.map(data.get(ref.type().equals("MCP")?"consumerAuthInfo":"authConfig"));
  if("MCP".equals(ref.type())&&(!"DIRECT_ROUTE".equals(data.get("type"))||!"streamable".equals(GatewayInventory.map(data.get("directRouteConfig")).get("transportType"))))throw NativeMcpConnection.applicationUnsupported();
  if(!Boolean.TRUE.equals(auth.get(ref.type().equals("MCP")?"enable":"enabled")))throw new ApiException(409,"NATIVE_AUTH_DISABLED","该接口尚未启用凭据校验，不能自动改变现有访问方式");
  if("HTTP".equals(ref.type())&&!GatewayConsoleOperations.strings(auth.get("allowedCredentialTypes")).contains("key-auth"))throw new ApiException(409,"NATIVE_AUTH_UNSUPPORTED","该接口当前不支持应用Key授权");
  // A native form's route-only projection can omit higher-level domain/service rules.
  // Resolve all supported types from the same live rules used by the market view.
  try{
   var routes=gateway.inventory.list(gateway.inventory.connection.ingress().replaceAll("/$",""));
   if("MCP".equals(ref.type()))requireStreamableMcp(ref,data,routes);
   String status=NativeGrantEffectiveView.effective(app,ref.physicalName(),ref.uid(),ref.kind(),routes,gateway.authPlugins());
   requireUnassignedAccess(status);
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","读取接口授权配置中断");}catch(Exception e){throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","暂时无法核对接口授权配置");}
  if(catalog.db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND app_id=? AND state='ACTIVE'",Integer.class,ref.id(),app)>0){
   try(var lease=new NativeMutationLease(catalog.db,catalog.tx).acquire("native-observe-"+UUID.randomUUID().toString().replace("-",""))){lease.renew();NativeDirectGrantReconciler.reconcile(gateway,actor,ref.kind(),ref.name(),"capability.grant.native-revocation-observed",app);}
  }
  return reserve(actor,app,scope,idem,from,until,ref);
 }

 static void requireStreamableMcp(MarketCapabilities.NativeReference ref,Map<String,Object> detail,List<Map<String,Object>> routes){
  if(ref.name().equals(detail.get("name"))&&"streamable".equals(GatewayInventory.map(detail.get("directRouteConfig")).get("transportType"))){
   var matches=routes.stream().filter(route->ref.physicalName().equals(GatewayInventory.map(route.get("metadata")).get("name"))).toList();
   if(matches.size()==1&&NativeMcpConnection.streamableIngress(matches.getFirst(),ref.physicalName(),ref.uid())
      &&NativeMcpConnection.read(detail,matches.getFirst(),ref.physicalName()).kind()==NativeMcpConnection.Kind.STREAMABLE)return;
  }
  throw NativeMcpConnection.applicationUnsupported();
 }

 static void requireUnassignedAccess(String status){
  if("DENIED".equals(status))return;
  if("ALLOWED".equals(status)||"PARTIAL".equals(status))throw new ApiException(409,"APPLICATION_ALREADY_AUTHORIZED","该应用已获此接口全部或部分授权，请到应用中查看");
  if("UNRESTRICTED".equals(status))throw new ApiException(409,"NATIVE_AUTH_DISABLED","该接口尚未完整启用凭据校验，不能自动改变现有访问方式");
  throw new ApiException(503,"NATIVE_AUTH_UNAVAILABLE","暂时无法核对接口授权配置");
 }

 Map<String,Object> reserve(String actor,String app,List<String> scope,String idem,Instant from,Instant until,MarketCapabilities.NativeReference ref){
  catalog.access.requireMemberManagement(actor,app);GrantValidity.validate(from,until);
  if((from!=null||until!=null)&&catalog.existingGrantValidityPluginUrl.isBlank())throw new ApiException(422,"NATIVE_GRANT_VALIDITY_UNAVAILABLE","此接口当前未启用限时授权");
  String iface="nativeiface_"+catalog.vault.fingerprint(ref.id()+":0").substring(0,32);
  if(scope==null||!scope.equals(List.of(iface)))throw CapabilityModels.invalid("必须选择当前能力的接口");
  String digest=catalog.vault.fingerprint(CapabilityModels.encode(from==null&&until==null?List.of(app,scope):Arrays.asList(app,scope,from,until)));
  try{return catalog.tx.execute(tx->{
   catalog.actorLock(actor);String route="grant.request:"+ref.id();String replay=catalog.replay(actor,route,idem,digest);
   if(replay!=null)return catalog.grant(actor,replay);
   NativeCaptureIdentity.register(catalog,ref,null);
   var capability=catalog.db.queryForMap("SELECT status FROM capability WHERE id=? FOR UPDATE",ref.id());
   if(!"PUBLISHED".equals(capability.get("status")))throw new ApiException(409,"NOT_PUBLISHED","能力当前不可申请");
   if(catalog.db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND app_id=? AND state IN ('REQUESTED','APPLYING','ACTIVE','REVOKING')",Integer.class,ref.id(),app)>0)throw new ApiException(409,"APPLICATION_REQUEST_EXISTS","该应用已有有效或待处理的申请，请到应用中查看");
   String id=KeyVault.id("grant");catalog.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,valid_from,expires_at) VALUES(?,?,?,?,?,?)",id,app,ref.id(),CapabilityModels.encode(scope),GrantValidity.sql(from),GrantValidity.sql(until));
   catalog.remember(actor,route,idem,digest,id);catalog.audit(actor,"capability.usage.request",id);
   return catalog.grant(actor,id);
  });}catch(DuplicateKeyException e){throw new ApiException(409,"NATIVE_IDENTITY_CONFLICT","能力身份正在变化，请刷新后重试");}
 }
}
