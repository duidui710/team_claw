package com.ciic.platform;
import java.util.*;import org.springframework.stereotype.Service;import static com.ciic.platform.CapabilityModels.*;
/** Native route removal uses the existing reversible publication lifecycle, preserving business history. */
@Service final class ConsoleRouteLifecycle {
 final GatewayConsoleOperations ops;
 ConsoleRouteLifecycle(GatewayConsoleOperations ops){this.ops=ops;}
 Optional<Map<String,Object>> remove(String actor,String method,String path){
  if(!"DELETE".equals(method))return Optional.empty();String clean=path.split("\\?",2)[0];var match=java.util.regex.Pattern.compile("/v1/(routes|ai/routes|mcpServer)/(platform-route-[a-z0-9]+)").matcher(clean);if(!match.matches())return Optional.empty();String name=match.group(2);ops.authorize(actor,name);
  var bindings=ops.catalog.db.queryForList("SELECT capability_id FROM capability_native_binding WHERE resource_path=?",ops.writer.connection.ingress()+name);
  if(bindings.isEmpty())return Optional.empty();if(bindings.size()!=1)throw new ApiException(409,"NATIVE_IDENTITY_CONFLICT","不能猜测待下架路由的能力归属");String cap=bindings.getFirst().get("capability_id").toString();
  return Optional.of(ops.catalog.tx.execute(tx->{
   var current=ops.catalog.owned(actor,cap,true);
   if(current.get("active_operation_id")!=null){var op=ops.catalog.operation(actor,current.get("active_operation_id").toString());String kind=ops.catalog.db.queryForObject("SELECT kind FROM capability_job WHERE id=?",String.class,op.get("operationId"));if("UNPUBLISH".equals(kind)||ops.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_command WHERE route_key=? AND result_id=?",Integer.class,"console.remove:"+name,op.get("operationId"))>0)return op;throw new ApiException(409,"OPERATION_IN_PROGRESS","当前能力正在发布，请等待完成后再删除接口");}
   String revision=Objects.toString(current.get("active_revision_id"),"");
   if(revision.isEmpty()){var previous=ops.catalog.db.queryForList("SELECT id FROM capability_job WHERE capability_id=? AND kind='UNPUBLISH' AND state='SUCCEEDED' ORDER BY created_at DESC,id DESC LIMIT 1",cap);if(!previous.isEmpty())return ops.catalog.operation(actor,previous.getFirst().get("id").toString());throw new ApiException(409,"NOT_PUBLISHED","该能力未发布");}
   var snapshot=decode(ops.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,revision));var found=snapshot.interfaces().stream().filter(i->ops.writer.stable(i).equals(name)).findFirst();if(found.isEmpty()){var previous=ops.catalog.db.queryForList("SELECT j.id FROM capability_command c JOIN capability_job j ON j.id=c.result_id WHERE c.route_key=? AND j.capability_id=? AND j.state='SUCCEEDED' ORDER BY j.created_at DESC LIMIT 1","console.remove:"+name,cap);if(!previous.isEmpty())return ops.catalog.operation(actor,previous.getFirst().get("id").toString());throw new ApiException(404,"NOT_FOUND","当前版本未包含此接口");}var iface=found.get();
   if(match.group(1).equals("mcpServer")&&iface.protocol()!=CapturePlans.Protocol.MCP_STREAMABLE_HTTP||match.group(1).equals("ai/routes")&&iface.protocol()!=CapturePlans.Protocol.MODEL)throw new ApiException(404,"NOT_FOUND","接口类型不匹配");
   if(snapshot.interfaces().size()!=1)return removeInterface(actor,cap,name,current,revision,snapshot,iface);
   String idem="native-offline-"+ops.catalog.vault.fingerprint(encode(List.of(actor,cap,name,revision,current.get("version"))));return ops.catalog.release(actor,cap,null,((Number)current.get("version")).longValue(),idem,true,true);
  }));
 }
 Map<String,Object> removeInterface(String actor,String cap,String name,Map<String,Object> current,String old,Snapshot snapshot,Interface target){
  var n=ops.writer;String digest=ops.catalog.vault.fingerprint(encode(List.of(actor,cap,name,old))),idem="remove-"+digest;var inputs=new ArrayList<InterfaceInput>();for(var iface:snapshot.interfaces())if(!iface.interfaceId().equals(target.interfaceId())){var value=new LinkedHashMap<>(GatewayInventory.map(ConsoleRouteOptions.decodeObject(encode(iface))));value.remove("interfaceId");inputs.add(n.json.convertValue(value,InterfaceInput.class));}
  var revision=ops.catalog.createRevision(actor,cap,((Number)current.get("version")).longValue(),idem,inputs);String id=revision.get("revisionId").toString();ops.catalog.validateRevision(actor,cap,id,((Number)revision.get("version")).longValue());
  var changes=ConsoleAuthChanges.reserve(n,cap,target.interfaceId(),Map.of("enabled",true,"allowedCredentialTypes",List.of("key-auth"),"allowedConsumers",List.of()));var updated=ops.catalog.owned(actor,cap,true);var job=ops.catalog.release(actor,cap,id,((Number)updated.get("version")).longValue(),idem,true,false);String op=job.get("operationId").toString();ops.catalog.db.update("UPDATE capability_job SET encrypted_context=? WHERE id=?",ops.catalog.vault.encrypt(encode(Map.of("probeKey",ops.catalog.vault.generate(),"consoleGrantChanges",changes,"removedInterface",target.interfaceId())),op),op);ops.catalog.remember(actor,"console.remove:"+name,idem,digest,op);ops.catalog.audit(actor,"gateway.interface.remove.reserve",cap);return job;
 }
}
