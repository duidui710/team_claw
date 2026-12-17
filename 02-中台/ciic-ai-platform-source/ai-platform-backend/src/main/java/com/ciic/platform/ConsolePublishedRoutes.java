package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Resolve business ownership from the active revision and its recorded ingress binding. */
final class ConsolePublishedRoutes {
 record Published(String capability,String revision,Interface iface,String capabilityName,String uid){}

 static Map<String,Published> find(GatewayConsoleOperations ops,String type,CapturePlans.Protocol protocol){
  return find(ops,type,protocol,null);
 }
 static Published at(GatewayConsoleOperations ops,String route){return find(ops,null,null,route).get(route);}
 private static Map<String,Published> find(GatewayConsoleOperations ops,String type,CapturePlans.Protocol protocol,String exact){
  var result=new LinkedHashMap<String,Published>();
  var rows=ops.catalog.db.queryForList("""
    SELECT c.id,c.name,c.active_revision_id,r.snapshot_json,b.resource_path,b.resource_uid
    FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id AND r.capability_id=c.id
    JOIN capability_native_binding b ON b.capability_id=c.id AND b.resource_uid IS NOT NULL
    WHERE (? IS NULL OR c.type=?) AND c.status IN ('PUBLISHED','PUBLISHING') AND b.resource_path %s ?
    LIMIT 20001
    """.formatted(exact==null?"LIKE":"="),type,type,ops.writer.connection.ingress()+(exact==null?"%":exact));
  if(rows.size()>20000)throw new ApiException(503,"NATIVE_VIEW_TOO_LARGE","已发布接口数量超过本期读取上限");
  String ingress=ops.writer.connection.ingress();
  var snapshots=new HashMap<String,Snapshot>();
  var ambiguous=new HashSet<String>();
  for(var c:rows){
   String cap=c.get("id").toString(),rev=c.get("active_revision_id").toString(),path=c.get("resource_path").toString();
   if(!path.startsWith(ingress))continue;
   for(var i:snapshots.computeIfAbsent(rev,k->decode(c.get("snapshot_json").toString())).interfaces()){
    if(protocol!=null&&i.protocol()!=protocol)continue;
    String route=ops.writer.stable(i);
    if(!path.equals(ingress+route)||ambiguous.contains(route))continue;
    if(result.putIfAbsent(route,new Published(cap,rev,i,c.get("name").toString(),c.get("resource_uid").toString()))!=null){result.remove(route);ambiguous.add(route);}
   }
  }
  return result;
 }

 static Map<String,Object> identify(Map<String,Object> row,Published owner,Map<String,Object> ingress,String managedBy,List<Map<String,Object>> plugins){
  var result=new LinkedHashMap<>(row);
  result.remove("platformConfiguration");
  result.remove(ConsoleBusinessView.FIELD);
  String route=Objects.toString(row.get("name"),"");
  if(owner!=null){
   result.put("platformManaged",true);
   // Preserve the existing shared editor link; the display separately states whether the live binding matches.
   result.put("platformConfiguration",configuration(owner.capability(),owner.revision(),owner.iface().interfaceId()));
   result.put(ConsoleBusinessView.FIELD,ConsoleBusinessView.route(route,owner,ingress,managedBy,plugins));
  }else if(reserved(route)){
   result.put("platformManaged",true); // Protection only; never infer a link from the name.
   result.put(ConsoleBusinessView.FIELD,ConsoleBusinessView.unverified());
  }
  return result;
 }

 static Map<String,String> configuration(String capability,String revision,String iface){
  return Map.of("capabilityId",capability,"revisionId",revision,"interfaceId",iface);
 }
 private static boolean reserved(String name){return name.startsWith("platform-route-");}
 static boolean managed(GatewayConsoleOperations ops,String name){
  if(name==null||name.isBlank())return false;
  return reserved(name)||ops.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE resource_path=? AND resource_uid IS NOT NULL",Integer.class,ops.writer.publicationPath(name))>0;
 }
 static ApiException editInCapability(){return new ApiException(409,"CAPABILITY_FORM_REQUIRED","该接口由中台发布，请从当前控制台打开接口配置并发布");}
 static void requireNativeEdit(GatewayConsoleOperations ops,String name){if(managed(ops,name))throw editInCapability();}
}
