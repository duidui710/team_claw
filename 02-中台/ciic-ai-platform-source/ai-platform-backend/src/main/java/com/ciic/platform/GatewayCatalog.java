package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** Business metadata links to existing native objects; routing is never copied into a second authority. */
@Service final class GatewayCatalog {
 final GatewayInventory inventory;
 final CapabilityCatalog catalog;
 GatewayCatalog(GatewayInventory inventory,CapabilityCatalog catalog){this.inventory=inventory;this.catalog=catalog;}
 record Registration(String routeName,String name,String type,String visibility){}

 Map<String,Object> register(String actor,Registration input){
  if(!catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","只有管理员可关联已有网关能力");
  if(input==null||input.name()==null||input.name().isBlank()||input.name().length()>100||input.type()==null
      ||!Set.of("MODEL","HTTP","MCP").contains(input.type())||input.visibility()==null||!Set.of("PRIVATE","PLATFORM").contains(input.visibility()))
   throw CapabilityModels.invalid("关联名称、类型和可见范围无效");
  validateName(input.routeName());
  return catalog.tx.execute(tx->{
   catalog.actorLock(actor);
   var existing=catalog.db.queryForList("SELECT * FROM gateway_catalog_link WHERE route_name=?",input.routeName());
   if(!existing.isEmpty()){
    var linked=inspect(existing.getFirst(),true);
    requireConnected(linked);
    if(!input.name().equals(linked.get("name"))||!input.type().equals(linked.get("type"))||!input.visibility().equals(linked.get("visibility")))
     throw new ApiException(409,"LINK_ALREADY_EXISTS","该路由已经关联，不会覆盖已有名称或可见范围");
    return linked;
   }
   if(!"HTTP".equals(input.type())||GatewayResourceDirectory.internal(input.routeName()))
    throw new ApiException(409,"NATIVE_LINK_TYPE_UNSUPPORTED","此入口只能登记普通 HTTP 路由；不能通过路由名登记原生 AI 或 MCP 配置");
   var route=live(input.routeName());
   if(Boolean.TRUE.equals(route.get("managed"))||Boolean.TRUE.equals(route.get("internal")))
    throw new ApiException(409,"ALREADY_MANAGED","只能关联已有外部业务路由");
   String uid=Objects.toString(route.get("uid"),"");
   if(uid.isBlank())throw NativeDirectoryIdentity.unavailable("IDENTITY_UNAVAILABLE");
   String id=KeyVault.id("gatewaycap");
   catalog.db.update("INSERT INTO gateway_catalog_link(id,owner_id,name,capability_type,visibility,route_name,route_uid) VALUES(?,?,?,?,?,?,?)",
       id,actor,input.name(),input.type(),input.visibility(),input.routeName(),uid);
   var linked=get(actor,id);
   requireConnected(linked);
   catalog.audit(actor,"gateway.capability.link",id);
   return linked;
  });
 }

 private static void requireConnected(Map<String,Object> linked){
  String state=linked.get("state").toString();
  if(!"CONNECTED".equals(state))throw NativeDirectoryIdentity.unavailable(state);
 }

 List<Map<String,Object>> list(String actor){
  catalog.active(actor);boolean admin=catalog.access.isAdmin(actor);
  var views=new ArrayList<Map<String,Object>>();
  for(var row:catalog.db.queryForList("SELECT * FROM gateway_catalog_link WHERE visibility='PLATFORM' OR owner_id=? OR ?=TRUE ORDER BY created_at,id",actor,admin)){
   var view=inspect(row,admin||actor.equals(row.get("owner_id")));
   if(NativeDirectoryIdentity.mayInspectLink(actor,admin,row,view.get("state").toString()))views.add(view);
  }
  return views;
 }

 Map<String,Object> get(String actor,String id){
  catalog.active(actor);boolean admin=catalog.access.isAdmin(actor);
  var rows=catalog.db.queryForList("SELECT * FROM gateway_catalog_link WHERE id=? AND (visibility='PLATFORM' OR owner_id=? OR ?=TRUE)",id,actor,admin);
  if(rows.isEmpty())throw notFound();
  var row=rows.getFirst();var view=inspect(row,admin||actor.equals(row.get("owner_id")));
  if(!NativeDirectoryIdentity.mayInspectLink(actor,admin,row,view.get("state").toString()))throw notFound();
  return view;
 }

 private Map<String,Object> inspect(Map<String,Object> row,boolean adminOrOwner){
  String physicalName=row.get("route_name").toString();
  var out=new LinkedHashMap<String,Object>();
  out.put("capabilityId",row.get("id"));out.put("name",row.get("name"));out.put("type",row.get("capability_type"));
  out.put("ownerId",row.get("owner_id"));out.put("visibility",row.get("visibility"));out.put("origin","EXISTING_GATEWAY");
  out.put("authorizationMode","EXISTING_GATEWAY_AUTHORIZATION");out.put("platformGrantManaged",false);out.put("publicGatewayUrl",inventory.publicUrl);
  out.put("routeName",physicalName);out.put("paths",List.of());
  try{
   var route=live(physicalName);
   String state=NativeDirectoryIdentity.state(physicalName,NativeDirectoryIdentity.ingressType(physicalName),Objects.toString(route.get("uid"),""),false,row);
   if("CONNECTED".equals(state)&&Boolean.TRUE.equals(route.get("managed")))state="TYPE_MISMATCH";
   out.put("state",state);
   if("CONNECTED".equals(state)){
    out.put("paths",route.get("paths"));out.put("destination",route.get("destination"));
    var conditions=new TreeMap<String,Object>();
    GatewayInventory.map(route.get("annotations")).forEach((k,v)->{if(k.contains("match-")||k.equals("higress.io/ignore-path-case"))conditions.put(k,v);});
    out.put("matchConditions",conditions);
    if(adminOrOwner)out.put("configuration",route);
   }
  }catch(ApiException e){if(e.status!=404)throw e;out.put("state","MISSING");}
  out.put("checkedAt",java.time.Instant.now().toString());return out;
 }

 private static ApiException notFound(){return new ApiException(404,"NOT_FOUND","能力不存在");}
 private static void validateName(String name){if(name==null||!name.matches("[a-z0-9][a-z0-9.-]{0,252}"))throw CapabilityModels.invalid("无效路由名");}
 Map<String,Object> live(String name){
  validateName(name);
  try{
   for(var r:inventory.list(inventory.connection.ingress().replaceAll("/$","")))
    if(name.equals(GatewayInventory.map(r.get("metadata")).get("name")))return GatewayInventory.route(r);
   throw new ApiException(404,"NOT_FOUND","网关路由不存在");
  }catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","读取中断");}
  catch(Exception e){throw new ApiException(503,"GATEWAY_INVENTORY_UNAVAILABLE","无法读取实际配置");}
 }
}
