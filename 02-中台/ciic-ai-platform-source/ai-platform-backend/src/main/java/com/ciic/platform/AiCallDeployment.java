package com.ciic.platform;
import java.util.*;import java.nio.charset.StandardCharsets;import java.security.MessageDigest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;
/** Historical evidence resolution in asynchronous ingestion only. */
final class AiCallDeployment {
 private static final JsonMapper JSON=JsonMapper.builder().build();
 static String service(String revision,String iface,String deployment){
  try{return "platform-ai-"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsString(List.of(revision,iface,deployment)).getBytes(StandardCharsets.UTF_8))).substring(0,32);}
  catch(Exception e){throw new IllegalStateException("Deployment identity calculation failed",e);}
 }
 static void resolve(JdbcTemplate db,CallController.Event e,Map<String,Object> metadata){
  if(!metadata.containsKey("upstreamCluster")&&!metadata.containsKey("upstreamAttempts"))return;
  metadata.put("routingFactState","UNKNOWN");
  if(metadata.get("upstreamAttempts") instanceof Number n&&n.longValue()==0){metadata.put("routingFactState","NOT_CALLED");return;}
  if(e.capabilityId()==null||e.interfaceId()==null||!(metadata.get("revisionId") instanceof String rev)||!(metadata.get("upstreamCluster") instanceof String cluster))return;
  var parts=cluster.split("\\|",-1);if(parts.length!=4||!parts[0].equals("outbound")||!parts[1].matches("[0-9]{1,5}")||!parts[2].isEmpty())return;
  var rows=db.queryForList("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=? AND state<>'DRAFT'",rev,e.capabilityId());if(rows.size()!=1)return;
  Snapshot snapshot;try{snapshot=decode(rows.getFirst().get("snapshot_json").toString());}catch(RuntimeException invalid){return;}
  for(var i:snapshot.interfaces())if(e.interfaceId().equals(i.interfaceId())&&i.aiRouting()!=null){
   for(var d:i.aiRouting().deployments())if(deployedService(rev,i.interfaceId(),d.deploymentId(),parts[3])){
    metadata.put("routingFactState","MATCHED");metadata.put("deploymentId",d.deploymentId());metadata.put("upstreamId",d.upstreamId());metadata.put("logicalModel",i.aiRouting().logicalModel());metadata.put("upstreamModel",d.upstreamModel());metadata.put("deploymentRevisionId",rev);return;
   }
  }
 }
 private static boolean deployedService(String revision,String iface,String deployment,String host){
  String base=service(revision,iface,deployment);
  return host.equals(base+".dns")||host.equals(base+".static");
 }
}
