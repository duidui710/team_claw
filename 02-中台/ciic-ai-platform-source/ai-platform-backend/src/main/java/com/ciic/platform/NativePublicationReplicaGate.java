package com.ciic.platform;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.*;
import static com.ciic.platform.CapabilityModels.Interface;

/** Opt-in for a fixed, deployment-attested replica set and explicitly safe HTTP GET targets. */
final class NativePublicationReplicaGate {
 enum Stage { PREVIEW, FORMAL, RETIRE }
 record Target(String path,String host,int port,String upstreamPath) {}
 @FunctionalInterface interface Probe {
  HttpResponse<Void> get(String origin,String path,String key)throws IOException,InterruptedException;
 }
 private final List<String> origins;
 private final Set<Target> targets;

 NativePublicationReplicaGate(boolean kubernetes,String serviceOrigin,String apiOrigin,String replicas,String safeChecks){
  if(replicas.isBlank()&&safeChecks.isBlank()){origins=List.of();targets=Set.of();return;}
  if(!kubernetes||replicas.isBlank()||safeChecks.isBlank())throw configError();
  try{origins=NativeGatewayConnection.replicaOrigins(serviceOrigin,apiOrigin,replicas);}
  catch(IllegalArgumentException invalid){throw configError();}
  var allow=new HashSet<Target>();
  for(String line:safeChecks.split(",",-1)){
   var parts=line.strip().split("\\|",-1);
   if(parts.length!=4||!safePath(parts[0])||!safePath(parts[3])||parts[1].length()>253||
      !parts[1].matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?")||parts[1].contains("..")||!parts[2].matches("[1-9][0-9]{0,4}"))throw configError();
   int port=Integer.parseInt(parts[2]);
   if(port>65535||!allow.add(new Target(parts[0],parts[1],port,parts[3]))||allow.size()>128)throw configError();
  }
  targets=Set.copyOf(allow);
 }
 boolean enabled(){return !origins.isEmpty();}
 boolean hasEndpoint(String origin){return origins.contains(origin);}

 static boolean plainGet(Interface i){
  var p=i.probe();
  return i.protocol()==CapturePlans.Protocol.HTTP&&p!=null&&Boolean.TRUE.equals(p.readOnly())&&"GET".equals(p.method())&&
      p.body()!=null&&(p.body().isBlank()||"{}".equals(p.body().strip()))&&i.upstreamId()!=null&&
      i.equals(new Interface(i.interfaceId(),i.key(),i.path(),i.protocol(),i.upstreamId(),i.upstreamPath(),p));
 }
 void requireSafe(Interface i,Map<String,Object> upstream,boolean hasNativeRouteOptions){
  if(!plainGet(i)||hasNativeRouteOptions||!"HTTP".equals(upstream.get("scheme"))||!"GATEWAY_ONLY".equals(upstream.get("auth_mode"))||
     !"dns".equals(upstream.getOrDefault("discovery_type","dns"))||upstream.get("native_service_name")!=null||
     !(upstream.get("port") instanceof Number port)||
     !targets.contains(new Target(i.path(),Objects.toString(upstream.get("host"),""),port.intValue(),i.upstreamPath())))throw unsupported();
 }
 static ApiException unsupported(){return new ApiException(409,"REPLICA_PROBE_UNSUPPORTED","此发布没有经部署方确认的逐副本只读 HTTP 检查目标");}

 void verify(Stage stage,String path,String temporaryKey,String revision,int expected,Runnable lease,Probe probe){
  if(!enabled()||!safePath(path)||temporaryKey==null||temporaryKey.isBlank()||revision==null||revision.isBlank())throw unsupported();
  String unknownKey="platform-probe-unregistered-"+UUID.randomUUID();
  try{
   for(String origin:origins){
    var response=call(probe,origin,path,temporaryKey,lease);
    if(stage==Stage.RETIRE)deny(response,"PROBE_KEY_STILL_ACTIVE","某个网关副本仍未拒绝临时凭据");
    else {
     var revisions=response.headers().allValues("X-Platform-Revision");
     CapabilityNativeAdapter.verifyProbeResponse(response.statusCode(),expected,
         revisions.size()==1?revisions.getFirst():null,revision,true);
    }
    if(stage!=Stage.PREVIEW){
     deny(call(probe,origin,path,null,lease),"AUTH_NOT_EFFECTIVE","某个网关副本尚未拒绝匿名请求");
     deny(call(probe,origin,path,unknownKey,lease),"AUTH_NOT_EFFECTIVE","某个网关副本尚未拒绝无效凭据");
    }
   }
  }catch(InterruptedException e){
   Thread.currentThread().interrupt();
   throw new ApiException(503,"PROBE_INTERRUPTED","网关副本检查中断");
  }catch(IOException e){throw new ApiException(503,"PROBE_UNAVAILABLE","未能完成所有网关副本的检查");}
 }
 private static HttpResponse<Void> call(Probe probe,String origin,String path,String key,Runnable lease)throws IOException,InterruptedException{
  lease.run();
  var response=probe.get(origin,path,key);
  lease.run();
  return response;
 }
 private static void deny(HttpResponse<Void> response,String code,String message){
  if(response.statusCode()!=401&&response.statusCode()!=403)throw new ApiException(503,code,message);
 }
 static boolean safePath(String path){return path!=null&&path.length()<=512&&path.matches("/[A-Za-z0-9._~/-]*")&&
     !path.contains("//")&&Arrays.stream(path.split("/",-1)).noneMatch(s->s.equals(".")||s.equals(".."));}
 private static IllegalArgumentException configError(){return new IllegalArgumentException("Invalid native publication replica gate deployment configuration");}
}
