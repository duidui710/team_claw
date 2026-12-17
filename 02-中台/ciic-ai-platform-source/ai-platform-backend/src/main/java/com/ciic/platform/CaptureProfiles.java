package com.ciic.platform;
import java.util.*;import java.nio.charset.StandardCharsets;import java.security.MessageDigest;import org.springframework.stereotype.Service;
/** Trusted control-plane declarations, including frozen history needed by delayed capture. */
@Service final class CaptureProfiles {
 final CapabilityCatalog catalog;CaptureProfiles(CapabilityCatalog c){catalog=c;}
 Map<String,Object> snapshot(){return catalog.tx.execute(s->{
  var rows=catalog.db.queryForList("SELECT r.id,r.snapshot_json FROM capability_revision r JOIN capability c ON c.id=r.capability_id WHERE r.state='RELEASED' OR r.id=c.active_revision_id OR EXISTS(SELECT 1 FROM trial_gateway_revision t WHERE t.capability_revision_id=r.id) ORDER BY r.id LIMIT 4097");
  if(rows.size()>4096)throw capacity();var profiles=new TreeMap<String,Map<String,Object>>();
  for(var row:rows)for(var i:CapabilityModels.decode(row.get("snapshot_json").toString()).interfaces()){String revision=row.get("id").toString();profiles.put(i.interfaceId()+":"+revision,Map.of("interfaceId",i.interfaceId(),"revisionId",revision,"protocol",i.protocol().toString()));if(profiles.size()>4096)throw capacity();}
  var nativeRows=catalog.db.queryForList("SELECT n.capability_id,n.route_kind,n.route_name,n.route_uid,c.type FROM native_capability_business_identity n JOIN capability c ON c.id=n.capability_id WHERE ((n.route_kind='routes' AND c.type='HTTP') OR (n.route_kind='ai-routes' AND c.type='MODEL') OR (n.route_kind='mcp-servers' AND c.type='MCP')) AND (LEFT(n.capability_id,10)='nativecap_' OR LEFT(n.capability_id,11)='gatewaycap-') AND n.route_name<>'' AND n.route_uid<>'' ORDER BY n.capability_id LIMIT 4097");
  if(nativeRows.size()>4096)throw capacity();for(var row:nativeRows){var profile=NativeCaptureIdentity.profile(catalog.vault,row);String key=profile.get("interfaceId")+":"+profile.get("revisionId");var previous=profiles.putIfAbsent(key,profile);if(previous!=null&&!previous.equals(profile))throw new ApiException(409,"CAPTURE_PROFILE_IDENTITY_CONFLICT","采集身份发生冲突，请先核对接口。");if(profiles.size()>4096)throw capacity();}
  var items=List.copyOf(profiles.values());String canonical="capture-profiles-v1\n"+String.join("\n",items.stream().map(i->i.get("interfaceId")+":"+i.get("revisionId")+":"+i.get("protocol")).sorted().toList());
  try{return Map.of("schemaVersion",1,"configurationDigest",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8))),"items",items);}catch(Exception e){throw new IllegalStateException(e);}
 });}
 private ApiException capacity(){return new ApiException(503,"CAPTURE_PROFILE_CAPACITY","采集协议声明超出当前分组容量，不能截断发布");}
}
