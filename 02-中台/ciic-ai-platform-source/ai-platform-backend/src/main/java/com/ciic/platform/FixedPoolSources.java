package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Deployment-specific cluster identities share their registered fixed-address source. */
final class FixedPoolSources {
 private FixedPoolSources(){}

 static Map<String,String> activeAliases(CapabilityCatalog catalog){
  var links=new HashMap<String,String>();
  for(var row:catalog.db.queryForList("SELECT upstream_id,source_name FROM gateway_upstream_source WHERE native_service_name IS NULL")){
   links.put((String)row.get("upstream_id"),(String)row.get("source_name"));
  }
  if(links.isEmpty())return Map.of();
  var aliases=new TreeMap<String,String>();
  for(var revision:catalog.db.queryForList("""
   SELECT r.id,r.snapshot_json FROM capability c
   JOIN capability_revision r ON r.id=c.active_revision_id
   WHERE c.status IN ('PUBLISHED','PUBLISHING','UNPUBLISHING')
   """)){
   for(var iface:decode(revision.get("snapshot_json").toString()).interfaces()){
    if(iface.aiRouting()==null)continue;
    for(var deployment:iface.aiRouting().deployments()){
     var source=links.get(deployment.upstreamId());
     if(source!=null)aliases.put(AiCallDeployment.service(revision.get("id").toString(),iface.interfaceId(),deployment.deploymentId()),source);
    }
   }
  }
  return aliases;
 }

 static Set<String> forSource(CapabilityCatalog catalog,String parent){
  var result=new TreeSet<String>();
  activeAliases(catalog).forEach((alias,source)->{if(source.equals(parent))result.add(alias);});
  return result;
 }

 static void update(CapabilityNativeAdapter adapter,String parent,Set<String> aliases,Map<String,Object> input){
  var bridge=adapter.request(adapter.bridge,"GET",null);
  if(bridge==null)throw new ApiException(503,"NATIVE_REGISTRY_UNAVAILABLE","暂时无法读取共享来源");
  var next=adapter.copy(bridge);
  var entries=adapter.map(next.get("spec")).get("registries");
  if(!(entries instanceof List<?> registries))throw conflicting();
  var registered=new LinkedHashMap<String,Map<String,Object>>();
  for(var raw:registries){
   var item=adapter.map(raw);
   registered.put(Objects.toString(item.get("name"),""),item);
  }
  var source=registered.get(parent);
  if(source==null||!"static".equals(source.get("type")))throw conflicting();
  for(String alias:aliases){
   var expected=new LinkedHashMap<>(source);expected.put("name",alias);
   if(!expected.equals(registered.get(alias)))throw conflicting();
  }
  String addresses=Objects.toString(input.get("domain"),"").strip();
  validateAddresses(addresses);
  source.put("domain",addresses);
  aliases.forEach(alias->registered.get(alias).put("domain",addresses));
  if(adapter.digest(bridge).equals(adapter.digest(next)))return;
  adapter.request(adapter.bridge,"PUT",next);
  var actual=adapter.request(adapter.bridge,"GET",null);
  if(!adapter.digest(next).equals(adapter.digest(actual)))throw new ApiException(503,"NATIVE_NOT_APPLIED","固定地址及模型部署的变更尚未确认");
 }

 private static void validateAddresses(String addresses){
  if(addresses.isEmpty()||addresses.length()>8192)throw invalid("请填写固定地址与端口");
  for(String value:addresses.split(",",-1)){
   var entry=value.strip();
   try{
    var address=java.net.URI.create("http://"+entry);
    var host=Objects.toString(address.getHost(),"");
    if(!(host.matches("[0-9]+(?:\\.[0-9]+){3}")||host.matches("\\[[0-9a-fA-F:.]+\\]"))
        ||address.getRawUserInfo()!=null||address.getRawQuery()!=null||address.getRawFragment()!=null
        ||!address.getRawPath().isEmpty()||address.getPort()<1||address.getPort()>65535)throw new IllegalArgumentException();
   }catch(IllegalArgumentException ignored){throw invalid("固定地址须用 IP:端口，多个地址用英文逗号分隔");}
  }
 }

 private static ApiException conflicting(){
  return new ApiException(409,"NATIVE_REGISTRY_CONFLICT","共享固定地址与模型部署地址不同步，请刷新配置");
 }
}
