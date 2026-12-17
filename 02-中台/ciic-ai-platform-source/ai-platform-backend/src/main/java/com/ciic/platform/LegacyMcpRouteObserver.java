package com.ciic.platform;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ciic.platform.LegacyMcpObserverTransport.*;

/** Independent observer: no pod, admin port, Kubernetes credential, or configuration dump in this client. */
@Component
final class LegacyMcpRouteObserver implements LegacyMcpPreviewRules.RouteConvergence {
 static final String WITNESS_PATH="/v1/legacy-mcp-preview-absence";
 private static final Pattern MOUNT=Pattern.compile("/mcp-servers/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX+"[0-9a-f]{32}");
 private final String cluster,namespace;
 private final LegacyMcpObserverTransport transport;

 @Autowired
 LegacyMcpRouteObserver(NativeGatewayConnection connection,
   @Value("${platform.capability-native.legacy-mcp-observer-origin:}") String origin,
   @Value("${platform.capability-native.legacy-mcp-observer-ca-file:}") String ca,
   @Value("${platform.capability-native.legacy-mcp-observer-token-file:}") String token){
  this(connection.mode==NativeGatewayConnection.Mode.KUBERNETES&&connection.legacyMcpReplicas.enabled(),
   connection.clusterId,connection.namespace,connection.base,connection.gateway,origin,ca,token);
 }
 LegacyMcpRouteObserver(boolean allowed,String cluster,String namespace,String nativeApi,String gateway,
                        String origin,String ca,String token){
  this.cluster=cluster;this.namespace=namespace;
  transport=new LegacyMcpObserverTransport(allowed,nativeApi,gateway,origin,ca,token,WITNESS_PATH);
 }
 boolean enabled(){return transport.enabled();}
 @Override public Set<String> requireAbsent(LegacyMcpReplicaGate.Approved replicas,Runnable lease){
  lease.run();
  if(!enabled())throw unavailable();
  String mount=replicas.preview().publicPrefix();int count=replicas.origins().size();
  if(!MOUNT.matcher(mount).matches()||count<2||count>16||new HashSet<>(replicas.origins()).size()!=count)throw unavailable();
  Map<String,Object> challenge=Map.of("version",1,"cluster",cluster,"namespace",namespace,"mount",mount,
   "nonce",nonce(),"replicaCount",count);
  var response=transport.post(challenge,LegacyMcpRouteObserver::unavailable);
  if(response.statusCode()==409)throw new ApiException(503,"LEGACY_MCP_PREVIEW_STILL_LOADED","内部试运行入口仍在部分网关生效，暂时保留保护规则");
  if(!jsonOk(response))throw unavailable();
  var instances=evidence(response.body(),challenge,count);
  lease.run();return instances;
 }
 static Set<String> evidence(byte[] bytes,Map<String,Object> challenge,int count){
  if(bytes.length>LIMIT)throw unavailable();
  try{
   var decoded=JSON.readValue(bytes,Map.class);
   var echoed=new LinkedHashMap<>(decoded);
   if(!(echoed.remove("instances") instanceof List<?> ids)||ids.size()!=count||!challenge.equals(echoed))throw unavailable();
   var unique=new HashSet<String>();
   for(Object id:ids)if(!(id instanceof String valid)||!HEX.matcher(valid).matches()||!unique.add(valid))throw unavailable();
   return Set.copyOf(unique);
  }catch(tools.jackson.core.JacksonException|NullPointerException invalid){throw unavailable();}
 }
 private static ApiException unavailable(){return new ApiException(503,"LEGACY_MCP_ROUTE_OBSERVER_UNAVAILABLE",
   "未能确认所有网关已移除内部试运行入口，暂时保留保护规则");}
}
