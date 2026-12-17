package com.ciic.platform;

import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

/** An independent deployment permission for read-only legacy MCP dialogues, never for tools/call. */
final class LegacyMcpReplicaGate {
 private static final String ROOT="/mcp-servers/";
 private static final String LABEL="[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
 private static final Pattern DNS=Pattern.compile(LABEL+"(?:\\."+LABEL+")*",Pattern.CASE_INSENSITIVE);
 private static final Pattern DESTINATION=Pattern.compile(LABEL+"\\.dns:([1-9][0-9]{0,4})");
 private final List<URI> replicas;
 private final Set<Permission> permissions;
 private record Permission(LegacyMcpRoute mount,LegacyMcpIngress.Target target) {}

 LegacyMcpReplicaGate(boolean kubernetes,String gateway,String api,String origins,String targets){
  if(origins.isBlank()&&targets.isBlank()){replicas=List.of();permissions=Set.of();return;}
  if(!kubernetes||origins.isBlank()||targets.isBlank())throw configuration();
  try{replicas=NativeGatewayConnection.replicaOrigins(gateway,api,origins).stream().map(URI::create).toList();}
  catch(IllegalArgumentException invalid){throw configuration();}
  var allowed=new HashSet<Permission>();
  for(String item:targets.split(",",-1)){
   var fields=item.strip().split("\\|",-1);
   if(fields.length!=6||!fields[0].startsWith(ROOT)||fields[0].startsWith(ROOT+LegacyMcpIngress.PREVIEW_NAME_PREFIX)
      ||!(fields[3].equals("HTTP")||fields[3].equals("HTTPS")))throw configuration();
   var destination=DESTINATION.matcher(fields[1]);
   if(!destination.matches()||Integer.parseInt(destination.group(1))>65535
      ||fields[2].length()>253||!DNS.matcher(fields[2]).matches())throw configuration();
   LegacyMcpRoute mount;
   try{mount=LegacyMcpRoute.forPublication(fields[0].substring(ROOT.length()),fields[4],fields[5]);}
   catch(ApiException invalid){throw configuration();}
   if(!allowed.add(new Permission(mount,new LegacyMcpIngress.Target(fields[1],fields[2],fields[3].equals("HTTPS"))))
      ||allowed.size()>128)throw configuration();
  }
  permissions=Set.copyOf(allowed);
 }
 boolean enabled(){return !replicas.isEmpty();}

 /** Call each time after the frozen native dependencies are re-read and rendered. Only that plan is permitted. */
 Approved requireAllowed(LegacyMcpIngress.Routes routes){
  if(!permissions.contains(new Permission(routes.formal().mount(),routes.target())))throw unsupported();
  var formal=routes.formal().mount();
  var preview=routes.preview().mount();
  if(!preview.publicPrefix().equals(ROOT+routes.preview().name())
     ||!routes.preview().name().matches(LegacyMcpIngress.PREVIEW_NAME_PREFIX+"[0-9a-f]{32}")
     ||!preview.upstreamPrefix().equals(formal.upstreamPrefix())||!preview.sseSuffix().equals(formal.sseSuffix())
     ||!formal.publicPrefix().equals(LegacyMcpIngress.mountForNativeName(routes.formal().name())))throw unsupported();
  return new Approved(replicas,formal,preview);
 }
 record Approved(List<URI> origins,LegacyMcpRoute formal,LegacyMcpRoute preview){
  Approved{origins=List.copyOf(origins);}
 }
 private static ApiException unsupported(){return new ApiException(409,"LEGACY_MCP_READ_ONLY_PROBE_UNAVAILABLE",
   "此旧版 MCP 挂载尚无部署方确认的逐副本只读检查目标；没有更改网关");}
 private static IllegalArgumentException configuration(){return new IllegalArgumentException("Invalid legacy MCP replica gate deployment configuration");}
}
