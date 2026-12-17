package com.ciic.platform;

import java.util.*;
import java.util.regex.Pattern;

/** Projects the two full mounts using stock Higress Ingress fields; never applies them itself. */
final class LegacyMcpIngress {
 private static final String PREFIX="/mcp-servers/";
 static final String PREVIEW_NAME_PREFIX="platform-probe-";
 static final String JOURNAL_PREFIX="legacy-mcp-ingress:";
 private static final String LABEL="[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
 private static final Pattern NAME=Pattern.compile(LABEL);
 private static final Pattern DOMAIN=Pattern.compile(LABEL+"(?:\\."+LABEL+")*",Pattern.CASE_INSENSITIVE);
 private static final Set<String> NATIVE_METADATA=Set.of("name","namespace","labels","annotations","uid",
  "resourceVersion","creationTimestamp","generation","managedFields","deletionTimestamp");
 private final NativeGatewayConnection connection;

 LegacyMcpIngress(NativeGatewayConnection connection){this.connection=connection;}

 record Target(String destination,String dnsHost,boolean tls) {}
 record Route(LegacyMcpRoute mount,String name,Map<String,Object> resource) {}
 record Routes(Route formal,Route preview,Target target) {}
 record Binding(String uid,String digest) {}

 /** Shared by complete-list preflight and named reads before a conditional write. Labels are not ownership. */
 static GatewayInventory.VerifiedIngress verifyOccupant(NativeGatewayConnection connection,String capability,String name,
                       Map<String,Object> live,Binding expected,java.util.function.Function<Map<String,Object>,String> digest){
  if(live==null){
   if(expected!=null&&(expected.uid()!=null||!Objects.equals(expected.digest(),digest.apply(null))))throw ownership();
   return null;
  }
  var identity=readOccupant(connection,capability,name,live);
  if(expected==null||!identity.uid().equals(expected.uid())||!Objects.equals(expected.digest(),digest.apply(live)))throw ownership();
  return identity;
 }

 /** The list observation is single attempt only; Kubernetes UID/RV preconditions then protect the named write. */
 static void requireSameObservation(NativeGatewayConnection connection,String capability,String name,
                         Map<String,Object> live,GatewayInventory.VerifiedIngress fromList){
  if(!Objects.equals(fromList,live==null?null:readOccupant(connection,capability,name,live)))
   throw new ApiException(409,"NATIVE_VERSION_CONFLICT","校验发布范围之后，旧版 MCP 网关路由发生变化；没有覆盖原生配置");
 }

 static GatewayInventory.VerifiedIngress readOccupant(NativeGatewayConnection connection,String capability,String name,
                                                         Map<String,Object> live){
  var metadata=GatewayInventory.map(live.get("metadata"));
  var identity=GatewayInventory.VerifiedIngress.read(metadata);
  var labels=GatewayInventory.map(metadata.get("labels"));
  if(identity==null||!name.equals(identity.name())||!connection.namespace.equals(metadata.get("namespace"))
    ||!"networking.k8s.io/v1".equals(live.get("apiVersion"))||!"Ingress".equals(live.get("kind"))
    ||!(live.get("spec") instanceof Map<?,?>)||!safeMetadata(metadata)
    ||!connection.managedBy.equals(labels.get("platform.ciic.com/managed-by"))||!capability.equals(labels.get("platform.ciic.com/capability")))throw ownership();
  return identity;
 }
 static boolean safeMetadata(Map<String,Object> metadata){return NATIVE_METADATA.containsAll(metadata.keySet());}

 /** Derive the only allowed mount from a stock MCP or a reserved, market-internal route name. */
 static String mountForNativeName(String name){
  if(name==null)return null;
  if(name.startsWith(PREVIEW_NAME_PREFIX)&&name.length()>PREVIEW_NAME_PREFIX.length()&&NAME.matcher(name).matches())return PREFIX+name;
  if(!name.startsWith("mcp-server-")||!name.endsWith(".internal"))return null;
  String slug=name.substring("mcp-server-".length(),name.length()-".internal".length());
  return NAME.matcher(slug).matches()&&!slug.startsWith(PREVIEW_NAME_PREFIX)?PREFIX+slug:null;
 }

 private static ApiException ownership(){return new ApiException(409,"NATIVE_OWNERSHIP_CONFLICT",
   "旧版 MCP 的网关路由已被修改、删除或重建，未覆盖原生配置。请管理员核对该路由与市场版本的关联");}


 static Target verifiedDirectTarget(LegacyMcpPublication.Source source,Map<String,Object> registry,Map<String,Object> upstream){
  if(!source.upstreamId().equals(upstream.get("id")))throw invalidTarget();
  // Stage only the credential boundary that will never forward the platform application key.
  if(!"GATEWAY_ONLY".equals(upstream.get("auth_mode")))throw invalidTarget();
  if(!(registry.get("type") instanceof String type)||!(type.equals("dns")||type.equals("static"))
     ||!source.sourceName().equals(registry.get("name"))||!NAME.matcher(source.sourceName()).matches())throw invalidTarget();
  String name=source.sourceName()+"."+type;
  if(source.serviceName()!=null&&!name.equals(source.serviceName()))throw invalidTarget();
  int port=port(registry.get("port"));
  if(port!=port(upstream.get("port")))throw invalidTarget();
  Object rawProtocol=registry.getOrDefault("protocol","HTTP");
  if(!(rawProtocol instanceof String raw))throw invalidTarget();
  String protocol=raw.toUpperCase(Locale.ROOT);
  if(!(protocol.equals("HTTP")||protocol.equals("HTTPS"))||!protocol.equals(upstream.get("scheme")))throw invalidTarget();
  String dnsHost=null;
  if(type.equals("dns")){
   if(!(registry.get("domain") instanceof String host)||host.length()>253||!DOMAIN.matcher(host).matches())throw invalidTarget();
   // Stock DirectRoutingSaveStrategy uses the DNS registry domain for HTTP Host, including plain HTTP.
   // Do not use the market display host, public ingress host, or registry SNI for this field.
   dnsHost=host;
  }
  return new Target(name+":"+port,dnsHost,protocol.equals("HTTPS"));
 }

 private static int port(Object value){
  if(!(value instanceof Number number)||number.doubleValue()!=number.intValue()
     ||number.intValue()<1||number.intValue()>65535)throw invalidTarget();
  return number.intValue();
 }

 Routes routes(LegacyMcpPublication.Plan plan,Target target,String capability,String revision,String previewName){
  var formal=plan.publicRoute();
  if(previewName==null||!previewName.startsWith(PREVIEW_NAME_PREFIX)
      ||formal.publicPrefix().startsWith(PREFIX+PREVIEW_NAME_PREFIX))throw new ApiException(409,"INVALID_LEGACY_MCP_ROUTE",
   "旧版 MCP 的正式地址不能使用平台保留的内部验收路径");
  var preview=plan.preview(previewName);
  return new Routes(build(formal,target,capability,revision,false),build(preview,target,capability,revision,true),target);
 }

 private Route build(LegacyMcpRoute route,Target target,String capability,String revision,boolean preview){
  // Use native console's DIRECT_ROUTE name and labels so the standard details and edit form can find the formal route.
  String mountName=route.publicPrefix().substring(PREFIX.length());
  String name=preview?mountName:"mcp-server-"+mountName+".internal";
  var labels=new LinkedHashMap<String,String>(Map.of("platform.ciic.com/managed-by",connection.managedBy,
   "platform.ciic.com/capability",capability,"higress.io/resource-definer","higress","higress.io/internal","true",
   "higress.io/domain_higress-default-domain","true"));
  // The stock MCP directory selects by biz-type. Validation mounts must not appear as offerable services.
  if(!preview){labels.put("higress.io/biz-type","mcp-server");labels.put("higress.io/mcp-server-type","DIRECT_ROUTE");}
  var annotations=new LinkedHashMap<>(route.annotations(List.of()));
  annotations.put("higress.io/resource-description",preview?"市场发布内部验收（旧版 MCP）":"由市场发布（旧版 MCP）");
  annotations.put("higress.io/destination",target.destination());
  if(target.dnsHost()!=null)annotations.put("higress.io/upstream-vhost",target.dnsHost());
  if(target.tls())annotations.put("higress.io/backend-protocol","HTTPS");
  annotations.put("higress.io/request-header-control-remove","Authorization");
  annotations.put("higress.io/proxy-next-upstream","off");
  annotations.put(CallGuidePublication.RESPONSE_HEADER,"X-Platform-Revision "+revision);
  var path=Map.of("path",route.publicPrefix(),"pathType","Prefix","backend",Map.of("resource",Map.of(
   "apiGroup","networking.higress.io","kind","McpBridge","name",connection.bridgeName)));
  return new Route(route,name,Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","metadata",
   Map.of("name",name,"namespace",connection.namespace,"labels",Map.copyOf(labels),"annotations",Map.copyOf(annotations)),
   "spec",Map.of("ingressClassName",connection.ingressClass,"rules",List.of(Map.of("http",Map.of("paths",List.of(path)))))));
 }

 private static ApiException invalidTarget(){return new ApiException(409,"LEGACY_MCP_TARGET_UNVERIFIED",
  "旧版 MCP 的网关来源、服务端口、连接协议或凭据边界未能确认；没有更改网关");}
}
