package com.ciic.platform;

import java.util.*;

/** Market ownership is authoritative for the list; native state is an observation, not an inventory to merge. */
final class UpstreamManagement {
 private final CapabilityNativeAdapter gateway;
 UpstreamManagement(CapabilityNativeAdapter gateway){this.gateway=gateway;}

 PagedQueries.Page view(PagedQueries.Page page){
  GatewaySourceRuntime.Selection available=null;
  if(page.items().stream().anyMatch(row->flag(row.get("gatewaySourceLinked")))){
   try{available=GatewaySourceRuntime.selectionSources(gateway);}catch(ApiException ignored){/* native unavailability is not deletion */}
  }
  var selection=available;
  var providers=providers(page);
  var rows=page.items().stream().map(row->row(row,selection,providers)).toList();
  return new PagedQueries.Page(rows,page.nextCursor(),page.hasMore(),page.limit());
 }
 private Map<String,String> providers(PagedQueries.Page page){
  if(gateway.nativeAiConsole==null||page.items().stream().noneMatch(row->row.get("aiProvider")!=null&&!flag(row.get("archived"))))return null;
  try{
   var document=gateway.nativeAiConsole.call("GET","/v1/ai/providers",null).document();
   if(!(document.get("data") instanceof List<?> items))return null;
   var providers=new HashMap<String,String>();
   for(Object raw:items){var provider=GatewayInventory.map(raw);if(provider.get("name") instanceof String name)providers.put(name,NativeAiProviderAccess.configuredMode(provider));}
   return providers;
  }catch(ApiException ignored){return null;}
 }
 private Map<String,Object> row(Map<String,Object> entry,GatewaySourceRuntime.Selection selection,Map<String,String> providers){
  var row=new LinkedHashMap<>(entry);
  String id=entry.get("upstreamId").toString();
  var link=GatewaySourceRuntime.binding(gateway.catalog,id);
  row.put("kind",entry.get("aiAddressMode")!=null?"MODEL":"SERVICE");
  String state="UNCONNECTED";
  if(!link.isEmpty()){
   var nativeState=selection==null?null:selection.state(link);
   if(nativeState!=null)row.put("associationState",nativeState.name());
   state=nativeState==null?"UNKNOWN":switch(nativeState.name()){
    case "MATCHED" -> "CONNECTED";
    case "MISSING","NOT_VISIBLE" -> "MISSING";
    default -> "NEEDS_REVIEW";
   };
   row.put("sourceName",link.get("source_name"));
   row.put("discoveredServiceName",link.get("native_service_name"));
  }
  if(!flag(entry.get("archived"))&&entry.get("aiProvider") instanceof String name){
   if(providers==null)state="UNKNOWN";
   else if(!providers.containsKey(name))state="MISSING";
   else if(!Objects.equals(entry.get("authMode"),providers.get(name)))state="NEEDS_REVIEW";
  }
  row.put("connectionState",flag(entry.get("archived"))?"ARCHIVED":state);
  row.put("activeReferenceCount",gateway.catalog.db.queryForObject("""
      SELECT COUNT(*) FROM capability c WHERE EXISTS (SELECT 1 FROM capability_revision r
      WHERE r.id=c.active_revision_id AND
      """+ProductResources.REFERENCES_UPSTREAM+")",Integer.class,id));
  return row;
 }
 private static boolean flag(Object value){return Boolean.TRUE.equals(value)||value instanceof Number n&&n.intValue()!=0;}
}
