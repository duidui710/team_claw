package com.ciic.platform;

import java.util.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.GatewayInventory.map;

/** Read-only service discovery through the gateway's configured control sources. */
final class GatewayDiscoveredServices {
 private static final Set<String> REGISTRY_TYPES=Set.of("nacos","nacos2","nacos3","consul","eureka","zookeeper");
 private static final Set<String> DIR_TYPES=Set.of("dns","static","nacos","nacos2","nacos3","consul","eureka","zookeeper");
 private static final JsonMapper JSON=JsonMapper.builder().build();
 private GatewayDiscoveredServices(){}

 static boolean external(Map<String,Object> source){return REGISTRY_TYPES.contains(Objects.toString(source.get("type"),""));}

 static List<Map<String,Object>> external(NativeGatewayConnection connection,Map<String,Object> source){
  return externalRows(registryRows(connection),source);
 }

 private static List<?> registryRows(NativeGatewayConnection connection){
  if(connection.registryOrigin.isBlank())throw new ApiException(503,"REGISTRY_DISCOVERY_UNCONFIGURED","原生服务目录连接尚未配置");
  try{
   // Read the same native service directory as the console, with its source labels intact.
   var request=HttpRequest.newBuilder(URI.create(connection.registryOrigin+"/debug/registryz"))
     .timeout(Duration.ofSeconds(5)).GET().build();
   var response=connection.business.send(request,HttpResponse.BodyHandlers.ofInputStream());
   try(var input=response.body()){
    if(response.statusCode()!=200)throw registryUnavailable();
    byte[] bytes=input.readNBytes(4194305);
    if(bytes.length>4194304)throw registryUnavailable();
    var rows=JSON.readValue(bytes,List.class);
    if(rows==null)throw registryUnavailable();
    return rows;
   }
  }catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw registryUnavailable();}
  catch(Exception e){throw registryUnavailable();}
 }

 static List<Map<String,Object>> externalRows(List<?> nativeRows,Map<String,Object> source){
  return registryRows(nativeRows,List.of(source),false);
 }

 static List<Map<String,Object>> registryRows(List<?> nativeRows,List<Map<String,Object>> sources,boolean includeSource){
  var sourcesByName=new HashMap<String,String>();
  for(var source:sources)if(source.get("name") instanceof String name&&source.get("type") instanceof String type
      &&DIR_TYPES.contains(type)&&!GatewayResourceDirectory.internalSource(name))sourcesByName.put(name,type);
  var services=new TreeMap<String,Map<String,Object>>();
  var identities=new HashSet<String>();
  var ambiguous=new HashSet<String>();
  for(var raw:nativeRows){
   var entry=map(raw);
   var attributes=map(entry.get("Attributes"));
   var labels=map(attributes.get("Labels"));
   String host=Objects.toString(entry.get("hostname"),"");
   if(host.length()>253||!host.matches("[A-Za-z0-9][A-Za-z0-9.-]*")||host.contains("..")
     ||GatewayResourceDirectory.internal(host)||GatewayResourceDirectory.internalSource(host)
     ||!(entry.get("ports") instanceof List<?> ports))continue;
   for(var candidate:ports){
    var port=map(candidate);
    if(!(port.get("port") instanceof Number number)||number.doubleValue()!=number.intValue()||number.intValue()<1||number.intValue()>65535)continue;
    int value=number.intValue();
    String key=host.toLowerCase(Locale.ROOT)+":"+value;
    if(!identities.add(key))ambiguous.add(key);
    String protocol=Objects.toString(port.get("protocol"),"").toUpperCase(Locale.ROOT);
    if(!"mcp".equals(attributes.get("Namespace"))||!(labels.get("higress-registry-name") instanceof String name)
       ||!(labels.get("higress-registry-type") instanceof String type)||!type.equals(sourcesByName.get(name))
       ||!Set.of("HTTP","HTTPS").contains(protocol))continue;
    var result=Map.<String,Object>of("name",host,"port",value,"protocol",protocol,"discoveryType",type);
    if(includeSource){
     var withSource=new LinkedHashMap<>(result);
     withSource.put("sourceName",name);
     services.put(key,withSource);
    }else services.put(key,result);
   }
  }
  ambiguous.forEach(services::remove);
  return List.copyOf(services.values());
 }

 static Map<String,Object> requireExternal(NativeGatewayConnection connection,Map<String,Object> source,String service,int port){
  return require(external(connection,source),service,port);
 }

 static List<Map<String,Object>> kubernetes(GatewayInventory inventory){
  String namespace=inventory.connection.namespace;
  if(inventory.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)return List.of();
  try{
   var discovered=new ArrayList<Map<String,Object>>();
   for(var item:inventory.list("/api/v1/namespaces/"+namespace+"/services")){
    var metadata=map(item.get("metadata"));
    String name=Objects.toString(metadata.get("name"),"");
    if(!namespace.equals(metadata.get("namespace"))||!name.matches("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
       ||name.startsWith("higress-")||name.startsWith("platform-")||GatewayResourceDirectory.internalSource(name))continue;
    var spec=map(item.get("spec"));
    if("ExternalName".equals(spec.get("type"))||!(spec.get("ports") instanceof List<?> ports))continue;
    for(var raw:ports){
     var port=map(raw);
     if(!"TCP".equals(port.getOrDefault("protocol","TCP"))||!(port.get("port") instanceof Number value)
        ||value.intValue()<1||value.intValue()>65535)continue;
     String appProtocol=Objects.toString(port.get("appProtocol"),Objects.toString(port.get("name"),""));
     String protocol=appProtocol.equals("https")||appProtocol.startsWith("https-")?"HTTPS":"HTTP";
     discovered.add(Map.of("name",name+"."+namespace+".svc.cluster.local","port",value.intValue(),"protocol",protocol,
      "namespace",namespace,"endpoints",List.of(),"discoveryType","KUBERNETES"));
    }
   }
   discovered.sort(Comparator.comparing((Map<String,Object> row)->row.get("name").toString()).thenComparingInt(row->(int)row.get("port")));
   return List.copyOf(discovered);
  }catch(ApiException e){throw e;}
  catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}
  catch(Exception e){throw unavailable();}
 }

 static Map<String,Object> require(GatewayInventory inventory,String service,int port){
  return require(kubernetes(inventory),service,port);
 }

 private static Map<String,Object> require(List<Map<String,Object>> services,String service,int port){
  return services.stream().filter(row->row.get("name").equals(service)&&row.get("port").equals(port)).findFirst()
   .orElseThrow(()->new ApiException(409,"DISCOVERED_SERVICE_UNAVAILABLE","此服务或端口已不在可用目录，请刷新后重新选择"));
 }

 static Map<String,Object> nativeDirectory(GatewayInventory inventory,CapabilityNativeAdapter api){
  var local=kubernetes(inventory);
  var sources=new NativeServiceSources(api).read().entries().stream()
     .filter(row->row.get("type") instanceof String type&&DIR_TYPES.contains(type)
        &&!GatewayResourceDirectory.internalSource(row.get("name").toString())).toList();
  var external=sources.isEmpty()?List.<Map<String,Object>>of():registryRows(registryRows(inventory.connection),sources,true);
  var data=combine(local,external);
  return Map.of("data",data,"total",data.size());
 }

 static List<Map<String,Object>> combine(List<Map<String,Object>> local,List<Map<String,Object>> external){
  var byIdentity=new LinkedHashMap<String,Map<String,Object>>();
  var collided=new HashSet<String>();
  for(var rows:List.of(local,external))for(var row:rows){
   var identity=row.get("name").toString().toLowerCase(Locale.ROOT)+":"+row.get("port");
   if(byIdentity.putIfAbsent(identity,row)!=null)collided.add(identity);
  }
  collided.forEach(byIdentity::remove);
  return List.copyOf(byIdentity.values());
 }

 private static ApiException unavailable(){return new ApiException(503,"KUBERNETES_DISCOVERY_UNAVAILABLE","暂时无法读取当前网关命名空间的服务");}
 private static ApiException registryUnavailable(){return new ApiException(503,"REGISTRY_DISCOVERY_UNAVAILABLE","暂时无法读取注册中心服务目录");}
}
