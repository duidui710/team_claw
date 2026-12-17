package com.ciic.platform;

import java.util.*;

/** A direct administrator edit which removes access also closes the corresponding business grant. */
final class NativeDirectGrantReconciler {
 private NativeDirectGrantReconciler(){}

 static void reconcile(GatewayConsoleOperations ops,String actor,String kind,String name){reconcile(ops,actor,kind,name,"capability.grant.native-admin-revoked",null);}
 static void reconcile(GatewayConsoleOperations ops,String actor,String kind,String name,String action,String application){
  List<String> targets=switch(kind){
   case "routes" -> List.of(name);
   case "ai-routes" -> List.of("ai-route-"+name+".internal");
   case "mcp-servers" -> List.of("mcp-server-"+name+".internal","mcp-server-"+name);
   default -> List.of();
  };
  if(targets.isEmpty())return;
  String parameters=String.join(",",Collections.nCopies(targets.size(),"?"));var args=new ArrayList<Object>();args.add(kind);args.addAll(targets);if(application!=null)args.add(application);
  var rows=ops.catalog.db.queryForList("SELECT n.route_name,n.route_uid,g.id,g.app_id FROM native_capability_business_identity n JOIN capability_grant g ON g.capability_id=n.capability_id WHERE n.route_kind=? AND n.route_name IN ("+parameters+") AND g.state='ACTIVE'"+(application==null?"":" AND g.app_id=?"),args.toArray());
  if(rows.isEmpty())return;
  var routes=ops.ingressResources();var plugins=ops.authPlugins();
  for(var row:rows){String state=NativeGrantEffectiveView.effective(Objects.toString(row.get("app_id"),""),Objects.toString(row.get("route_name"),""),Objects.toString(row.get("route_uid"),""),kind,routes,plugins);
   if(!"DENIED".equals(state))continue;String id=row.get("id").toString();
   ops.catalog.tx.executeWithoutResult(tx->{int changed=ops.catalog.db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=? AND state='ACTIVE' AND EXISTS (SELECT 1 FROM capability c WHERE c.id=capability_grant.capability_id AND c.active_operation_id IS NULL)",id);if(changed>0)ops.catalog.audit(actor,action,id);});
  }
 }
}
