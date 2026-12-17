package com.ciic.platform;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

/** Route and formatter convergence checks against explicitly configured gateway replicas. */
final class RestMcpRouteWitness {
 static final String HEADER="X-Platform-Route-Stage";
 private final List<String> origins;

 @FunctionalInterface interface AnonymousProbe {
  HttpResponse<Void> initialize(String origin,String path)throws IOException,InterruptedException;
 }
 @FunctionalInterface interface FormatterProbe {
  NativeGatewayConnection.ProbeContent initialize(String origin,String path,String body)throws IOException,InterruptedException;
 }

 RestMcpRouteWitness(boolean kubernetes,String serviceOrigin,String apiOrigin,String endpoints){
  if(endpoints.isBlank()){origins=List.of();return;}
  if(!kubernetes)throw new IllegalArgumentException("REST MCP route witness requires a native Kubernetes gateway");
  origins=NativeGatewayConnection.replicaOrigins(serviceOrigin,apiOrigin,endpoints);
 }

 boolean enabled(){return !origins.isEmpty();}

 // An empty 404 on a request outside the old match cannot attest that the route disappeared.
 static void requireRetirementScope(Map<String,Object> options){
  for(String name:List.of("domains","headers","urlParams"))
   if(options.get(name) instanceof List<?> values&&!values.isEmpty())throw unsupportedScope();
  if(options.get("methods") instanceof List<?> methods&&!methods.isEmpty()&&!methods.contains("POST"))
   throw unsupportedScope();
  if(!"EQUAL".equals(ConsoleRouteOptions.map(options.get("path")).getOrDefault("matchType","EQUAL")))
   throw unsupportedScope();
  if(ConsoleRouteOptions.map(options.get("customConfigs")).keySet().stream().anyMatch(RestMcpRouteWitness::matchAnnotation))
   throw unsupportedScope();
 }

 private static boolean matchAnnotation(String key){
  return key.startsWith("higress.io/")&&(key.contains("-match-")||key.startsWith("higress.io/match-")||key.equals("higress.io/use-regex"));
 }

 private static ApiException unsupportedScope(){
  return new ApiException(409,"REST_MCP_RETIREMENT_SCOPE_UNVERIFIED",
   "当前 MCP 入口使用特殊匹配条件，平台无法确认网关全部下架，未提交下架。请联系管理员。");
 }

 void verify(String path,String marker,Runnable lease,AnonymousProbe probe){
  requirePublicationWitness();
  if(!NativePublicationReplicaGate.safePath(path)||marker==null||!marker.matches("[0-9a-f]{32,64}"))
   throw new ApiException(409,"REST_MCP_ROUTE_WITNESS_INVALID","无法确认当前 MCP 路由的发布步骤");
  for(String origin:origins)try{
   lease.run();
   var response=probe.initialize(origin,path);
   lease.run();
   if(response.statusCode()!=401&&response.statusCode()!=403)
    throw new ApiException(503,"REST_MCP_AUTH_NOT_CONFIRMED","部分网关尚未确认拒绝匿名 MCP 请求，未继续切换");
   if(!response.headers().allValues(HEADER).equals(List.of(marker)))throw pending();
  }catch(InterruptedException interrupted){
   Thread.currentThread().interrupt();
   throw pending();
  }catch(IOException unavailable){throw pending();}
 }

 void requirePublicationWitness(){
  if(!enabled())throw new ApiException(409,"REST_MCP_REPLICA_WITNESS_UNCONFIGURED",
    "暂不能确认所有网关副本，未切换 MCP 工具。请部署管理员配置逐副本检查。");
 }

 // Initialization is local to the formatter. A correlated response proves which formatter
 // revision answered, not where a tool call would go or whether anonymous calls are denied.
 void verifyFormatter(String path,String serverName,Runnable lease,FormatterProbe probe){
  requirePublicationWitness();
  if(!NativePublicationReplicaGate.safePath(path)||serverName==null||!serverName.matches("platform-rest-[0-9a-f]{24}"))
   throw new ApiException(409,"REST_MCP_ROUTE_WITNESS_INVALID","无法确认待检查的 MCP 工具版本");
  for(String origin:origins)try{
   var attempt=RestMcpInitialization.attempt();
   lease.run();
   var response=probe.initialize(origin,path,attempt.body());
   lease.run();
   if(response.status()!=200||!attempt.ready(response.body(),serverName))throw formatterPending();
  }catch(InterruptedException interrupted){
   Thread.currentThread().interrupt();
   throw formatterPending();
  }catch(IOException|java.io.UncheckedIOException unavailable){throw formatterPending();}
 }

 void requireRetirementWitness(){
  if(!enabled())throw new ApiException(409,"REST_MCP_RETIREMENT_WITNESS_UNCONFIGURED",
   "无法确认所有网关都已下架。请部署管理员配置网关检查后再重试。");
 }

 void verifyRetired(String path,Runnable lease,AnonymousProbe probe){
  requireRetirementWitness();
  if(!NativePublicationReplicaGate.safePath(path))
   throw new ApiException(409,"REST_MCP_ROUTE_WITNESS_INVALID","无法确认待下架的 MCP 入口");
  for(String origin:origins)try{
   lease.run();
   var response=probe.initialize(origin,path);
   lease.run();
   // Auth denial alone also happens while approved keys can still use the old route.
   if(!CapabilityNativeAdapter.unmatchedGatewayRoute(response.statusCode(),response.headers())
       ||!response.headers().allValues(HEADER).isEmpty())throw retirementPending();
  }catch(InterruptedException interrupted){
   Thread.currentThread().interrupt();
   throw retirementPending();
  }catch(IOException unavailable){throw retirementPending();}
 }

 private static ApiException retirementPending(){
  return new ApiException(503,"REST_MCP_RETIREMENT_PENDING","正在确认所有网关的 MCP 入口均已关闭，系统会自动重试");
 }

 private static ApiException pending(){
  return new ApiException(503,"REST_MCP_ROUTE_STAGE_PENDING","部分网关尚未确认路由的新设置，系统会重试");
 }

 private static ApiException formatterPending(){
  return new ApiException(503,"REST_MCP_FORMATTER_STAGE_PENDING","部分网关尚未确认 MCP 工具的配置版本，系统会重试");
 }
}
