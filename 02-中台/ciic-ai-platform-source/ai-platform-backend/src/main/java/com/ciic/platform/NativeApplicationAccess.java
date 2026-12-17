package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import org.springframework.stereotype.Service;

/** Projects administrator-granted application access directly from the current native rules. */
@Service final class NativeApplicationAccess {
 final CapabilityCatalog catalog;final Function<String,List<MarketCapabilities.NativeReference>> references;final GatewayInventory inventory;final PagedQueries pages;
 @org.springframework.beans.factory.annotation.Autowired
 NativeApplicationAccess(CapabilityCatalog catalog,MarketCapabilities market,GatewayInventory inventory,PagedQueries pages){this(catalog,market::nativeReferences,inventory,pages);}
 NativeApplicationAccess(CapabilityCatalog catalog,Function<String,List<MarketCapabilities.NativeReference>> references,GatewayInventory inventory,PagedQueries pages){this.catalog=catalog;this.references=references;this.inventory=inventory;this.pages=pages;}
 record CapabilityPage(PagedQueries.Page page,boolean hasUnrestrictedTarget){}

 /** Administrator view of direct grants, derived from the same live authorization rules. */
 CapabilityPage capabilityPage(String actor,String cap,Map<String,String> input){
  catalog.active(actor);if(!catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","只有平台管理员可查看此能力的应用配置");
  var query=pages.normalize(input,Set.of("limit","cursor"));int limit=pages.limit(query);
  String scope=pages.scope(actor,"capability-native-access:"+cap,query,limit);var last=pages.position(query.get("cursor"),scope);
  if(last!=null&&!last.time().equals(Instant.EPOCH))throw pages.badCursor();
  var ref=references.apply(actor).stream().filter(x->x.id().equals(cap)).findFirst().orElseThrow(()->new ApiException(404,"NOT_FOUND","能力不存在"));
  try{
   var routes=inventory.list(inventory.connection.ingress().replaceAll("/$",""));var plugins=inventory.list(inventory.connection.wasm().replaceAll("/$",""));
   String diagnostic=NativeGrantEffectiveView.effective("app-"+"0".repeat(32),ref.physicalName(),ref.uid(),ref.kind(),routes,plugins);
   if(Set.of("UNKNOWN","UNAVAILABLE").contains(diagnostic))throw new ApiException(503,"NATIVE_ACCESS_UNAVAILABLE","当前访问配置暂不可确认，请稍后重试");
   var physical=new HashSet<String>();for(var route:routes)physical.add(Objects.toString(GatewayInventory.map(route.get("metadata")).get("name"),""));
   var targets=new ArrayList<String>();targets.add(ref.physicalName());
   if(ref.kind().equals("ai-routes")&&ref.physicalName().startsWith("ai-route-")&&ref.physicalName().endsWith(".internal")){
    String fallback=ref.physicalName().substring(0,ref.physicalName().length()-".internal".length())+".fallback.internal";if(physical.contains(fallback))targets.add(fallback);
   }
   boolean unrestricted=false;var candidates=new TreeSet<String>(Comparator.reverseOrder());
   for(String target:targets){var current=GatewayNativeProjection.auth(target,List.of(),List.of(),plugins);
    if(!Boolean.TRUE.equals(current.get("enabled"))){unrestricted=true;continue;}
    for(String value:GatewayConsoleOperations.strings(current.get("allowedConsumers")))if(value.matches("platform-[a-f0-9]{32}")){
     String app="app-"+value.substring("platform-".length());if(last==null||app.compareTo(last.id())<0)candidates.add(app);
    }
   }
   var ordered=new ArrayList<>(candidates);var result=new ArrayList<Map<String,Object>>();
   for(int start=0;start<ordered.size()&&result.size()<=limit;start+=200){
    var batch=ordered.subList(start,Math.min(start+200,ordered.size()));String placeholders=String.join(",",Collections.nCopies(batch.size(),"?"));var args=new ArrayList<Object>();args.add(cap);args.addAll(batch);
    var apps=catalog.db.queryForList("SELECT a.id,a.name FROM application a WHERE NOT EXISTS (SELECT 1 FROM capability_grant g WHERE g.capability_id=? AND g.app_id=a.id AND g.state IN ('ACTIVE','APPLYING','REVOKING')) AND a.id IN ("+placeholders+") ORDER BY a.id DESC",args.toArray());
    for(var app:apps){String id=app.get("id").toString();String effective=NativeGrantEffectiveView.effective(id,ref.physicalName(),ref.uid(),ref.kind(),routes,plugins);
     if(Set.of("UNKNOWN","UNAVAILABLE").contains(effective))throw new ApiException(503,"NATIVE_ACCESS_UNAVAILABLE","当前访问配置暂不可确认，请稍后重试");
     if(Set.of("ALLOWED","PARTIAL").contains(effective))result.add(Map.of("applicationId",id,"applicationName",app.get("name"),"origin","ADMIN_CONFIGURED","nativeAccessConfiguration",effective));
     if(result.size()>limit)break;
    }
   }
   boolean more=result.size()>limit;var selected=List.copyOf(result.subList(0,Math.min(limit,result.size())));
   String next=more?pages.cursor(new PagedQueries.Position(Instant.EPOCH,selected.getLast().get("applicationId").toString()),scope):null;
   return new CapabilityPage(new PagedQueries.Page(selected,next,more,limit),unrestricted);
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","读取访问配置中断");}catch(Exception e){throw new ApiException(503,"NATIVE_ACCESS_UNAVAILABLE","当前访问配置暂不可确认，请稍后重试");}
 }
 PagedQueries.Page page(String actor,String app,Map<String,String> input){
  catalog.access.requireView(actor,app);var q=pages.normalize(input,Set.of("limit","cursor"));int limit=pages.limit(q);
  String scope=pages.scope(actor,"application-native-access:"+app,q,limit);var last=pages.position(q.get("cursor"),scope);
  if(last!=null&&!last.time().equals(Instant.EPOCH))throw pages.badCursor();
  var known=new HashSet<>(catalog.db.queryForList("SELECT DISTINCT capability_id FROM capability_grant WHERE app_id=? AND state IN ('ACTIVE','APPLYING','REVOKING')",String.class,app));
  try{
   var available=references.apply(actor);var routes=inventory.list(inventory.connection.ingress().replaceAll("/$",""));var plugins=inventory.list(inventory.connection.wasm().replaceAll("/$",""));
   var result=new ArrayList<Map<String,Object>>();
   for(var ref:available){
    if(known.contains(ref.id())||(last!=null&&ref.id().compareTo(last.id())>=0))continue;
    String effective=NativeGrantEffectiveView.effective(app,ref.physicalName(),ref.uid(),ref.kind(),routes,plugins);
    if(Set.of("UNKNOWN","UNAVAILABLE").contains(effective))throw new ApiException(503,"NATIVE_ACCESS_UNAVAILABLE","当前访问配置暂不可确认，请稍后重试");
    if(!Set.of("ALLOWED","PARTIAL").contains(effective))continue;
    String iface="nativeiface_"+catalog.vault.fingerprint(ref.id()+":0").substring(0,32);
    var item=new LinkedHashMap<String,Object>();item.put("grantId","nativeaccess_"+catalog.vault.fingerprint(app+":"+ref.id()).substring(0,32));
    item.put("applicationId",app);item.put("capabilityId",ref.id());item.put("capabilityName",ref.displayName());item.put("interfaceIds",List.of(iface));
    item.put("state","ACTIVE");item.put("origin","ADMIN_CONFIGURED");item.put("nativeAccessConfiguration",effective);item.put("validFrom",null);item.put("expiresAt",null);result.add(item);
   }
   result.sort(Comparator.comparing((Map<String,Object> x)->x.get("capabilityId").toString()).reversed());boolean more=result.size()>limit;
   var selected=List.copyOf(result.subList(0,Math.min(limit,result.size())));
   String next=more?pages.cursor(new PagedQueries.Position(Instant.EPOCH,selected.getLast().get("capabilityId").toString()),scope):null;
   return new PagedQueries.Page(selected,next,more,limit);
  }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(503,"NATIVE_INTERRUPTED","读取访问配置中断");}catch(Exception e){throw new ApiException(503,"NATIVE_ACCESS_UNAVAILABLE","当前访问配置暂不可确认，请稍后重试");}
 }
}
