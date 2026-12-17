package com.ciic.platform;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ciic.platform.LegacyMcpObserverTransport.*;

/** Operator-owned witness. Market sends only stage identities and a digest, never native configuration. */
@Component
final class RestMcpFormalObserver {
 static final String PATH="/v1/rest-mcp-formal-stage";
 private final String cluster,namespace;
 private final LegacyMcpObserverTransport transport;
 private final Clock clock;

 record Mount(String path,String marker,String fixedRewrite,String destination) {
  Mount(String path,String marker){this(path,marker,null,null);}
  Mount(String path,String marker,String fixedRewrite){this(path,marker,fixedRewrite,null);}
  Mount {
   if(!NativePublicationReplicaGate.safePath(path)||path.length()<2||marker==null||!marker.matches("[0-9a-f]{32,64}")
      ||fixedRewrite!=null&&!NativePublicationReplicaGate.safePath(fixedRewrite)
      ||destination!=null&&!destination.matches("[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?:[1-9][0-9]{0,4}"))
    throw invalid();
   if(destination!=null&&Integer.parseInt(destination.substring(destination.lastIndexOf(':')+1))>65535)throw invalid();
  }
  private List<String> wire(){
   String rewrite=fixedRewrite==null?null:projectionDigest("fixed-rewrite",fixedRewrite);
   if(destination==null)return rewrite==null?List.of(path,marker):List.of(path,marker,rewrite);
   return List.of(path,marker,rewrite==null?"":rewrite,projectionDigest("destination",destination));
  }
 }

 static String destination(Map<String,Object> ingress){
  var annotations=GatewayInventory.map(GatewayInventory.map(ingress.get("metadata")).get("annotations"));
  if(!(annotations.get("higress.io/destination") instanceof String destination))throw invalid();
  return destination;
 }

 private static String projectionDigest(String kind,String value){
  try{
   var input=("platform-rest-mcp-"+kind+"-v1\n"+value).getBytes(StandardCharsets.US_ASCII);
   return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
  }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
 }

 @Autowired
 RestMcpFormalObserver(NativeGatewayConnection connection,
   @Value("${platform.capability-native.rest-mcp-formal-observer-origin:}") String origin,
   @Value("${platform.capability-native.rest-mcp-formal-observer-ca-file:}") String ca,
   @Value("${platform.capability-native.rest-mcp-formal-observer-token-file:}") String token){
  this(connection.clusterId,connection.namespace,new LegacyMcpObserverTransport(
   connection.mode==NativeGatewayConnection.Mode.KUBERNETES,connection.base,connection.gateway,origin,ca,token,PATH),
   Clock.systemUTC());
 }

 RestMcpFormalObserver(String cluster,String namespace,LegacyMcpObserverTransport transport,Clock clock){
  this.cluster=cluster;this.namespace=namespace;this.transport=transport;this.clock=clock;
 }

 boolean enabled(){return transport.enabled();}

 List<String> verify(String plugin,Map<String,Mount> mounts,String configDigest,Runnable lease){
  lease.run();
  if(!enabled())throw unavailable();
  var request=challenge(cluster,namespace,plugin,mounts,configDigest,nonce(),clock.instant().getEpochSecond());
  if(!Integer.valueOf(2).equals(request.get("version")))throw invalid();
  var response=transport.post(request,RestMcpFormalObserver::pending,Duration.ofSeconds(22));
  lease.run();
  if(!jsonOk(response))throw pending();
  return validateReceipt(request,response.body());
 }

 static Map<String,Object> challenge(String cluster,String namespace,String plugin,Map<String,Mount> mounts,
                                    String configDigest,String challenge,long issuedAt){
  if(plugin==null||!plugin.matches("platform-mcprest-[0-9a-f]{32}")||mounts==null||mounts.isEmpty()||mounts.size()>2
      ||configDigest==null||!HEX.matcher(configDigest).matches()||challenge==null||!HEX.matcher(challenge).matches())throw invalid();
  var wire=new LinkedHashMap<String,Object>();
  int formal=0;
  for(var entry:mounts.entrySet()){
   var name=entry.getKey();var mount=entry.getValue();
   if(name==null||mount==null)throw invalid();
   if(name.matches("platform-route-[a-z0-9]{1,48}"))formal++;
   else if(!name.matches("platform-probe-[a-z0-9-]{1,42}-[0-9a-f]{6}"))throw invalid();
   wire.put(name,mount.wire());
  }
  if(formal!=1||mounts.values().stream().map(Mount::path).distinct().count()!=mounts.size()
      ||mounts.values().stream().map(Mount::marker).distinct().count()!=mounts.size())throw invalid();
  long bound=mounts.values().stream().filter(mount->mount.destination()!=null).count();
  if(bound!=0&&bound!=mounts.size())throw invalid();
  return Map.of("version",bound==0?1:2,"cluster",cluster,"namespace",namespace,"nonce",challenge,"issuedAt",issuedAt,
                "plugin",plugin,"mounts",wire,"configDigest",configDigest);
 }

 static List<String> validateReceipt(Map<String,Object> request,byte[] raw){
  try{
   @SuppressWarnings("unchecked") var reply=(Map<String,Object>)JSON.readValue(raw,Map.class);
   if(!(reply.remove("replicas") instanceof List<?> epochs)||epochs.size()!=2
       ||!(epochs.get(0) instanceof String first)||!(epochs.get(1) instanceof String second)
       ||first.equals(second)||!HEX.matcher(first).matches()||!HEX.matcher(second).matches())throw pending();
   // Normalizing the original challenge through the same parser also normalizes integer widths.
   if(!JSON.readValue(JSON.writeValueAsBytes(request),Map.class).equals(reply))throw pending();
   return List.of(first,second);
  }catch(ApiException failure){throw failure;}
   catch(RuntimeException failure){throw pending();}
 }

 static String formatterDigest(Map<String,Object> config){
  if(config==null||!config.keySet().equals(java.util.Set.of("server","tools")))throw invalid();
  var digest=new Digest(false);
  digest.add(config,0);
  return HexFormat.of().formatHex(digest.md.digest());
 }

 static String stablePayloadDigest(Map<String,Object> config){
  var digest=new Digest(true);
  digest.add(config,0);
  return HexFormat.of().formatHex(digest.md.digest());
 }

 private static final class Digest {
  private final MessageDigest md;
  private int length;
  private final boolean stable;
  Digest(boolean stable){
   this.stable=stable;
   try{md=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
   bytes((stable?"platform-rest-mcp-stable-payload-v1\n":"platform-rest-mcp-formatter-v1\n").getBytes(StandardCharsets.US_ASCII));
  }
  void bytes(byte[] bytes){
   if(bytes.length>131072-length)throw invalid();
   length+=bytes.length;
   md.update(bytes);
  }
  void prefix(char type,int size){bytes((type+Integer.toString(size)+":").getBytes(StandardCharsets.US_ASCII));}
  void add(Object value,int depth){
   if(depth>16)throw invalid();
   if(value instanceof String string){
    try{
     var encoded=StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(string));
     var data=new byte[encoded.remaining()];encoded.get(data);
     prefix('s',data.length);bytes(data);
    }catch(CharacterCodingException bad){throw invalid();}
   }else if(value instanceof Boolean bool){bytes(new byte[]{(byte)(bool?'t':'f')});}
   else if(stable&&(value instanceof Integer||value instanceof Long)
       &&((Number)value).longValue()>-(1L<<53)&&((Number)value).longValue()<(1L<<53)){
    var encoded=value.toString().getBytes(StandardCharsets.US_ASCII);prefix('i',encoded.length);bytes(encoded);
   }else if(value instanceof List<?> list){prefix('l',list.size());for(var item:list)add(item,depth+1);}
   else if(value instanceof Map<?,?> map){
    var ordered=new TreeMap<String,Object>();
    for(var entry:map.entrySet()){
     if(!(entry.getKey() instanceof String key)||!stable&&!key.matches("[A-Za-z][A-Za-z0-9_]*"))throw invalid();
     ordered.put(key,entry.getValue());
    }
    prefix('m',ordered.size());
    for(var entry:ordered.entrySet()){add(entry.getKey(),depth+1);add(entry.getValue(),depth+1);}
   }else throw invalid();
  }
 }

 static ApiException unavailable(){return new ApiException(503,"REST_MCP_FORMAL_OBSERVER_UNCONFIGURED",
    "还不能核对所有网关上的正式 MCP 设置。请联系部署管理员；现有入口未自动切换。 ".strip());}
 static ApiException pending(){return new ApiException(503,"REST_MCP_FORMAL_OBSERVER_PENDING",
    "尚未确认所有网关已加载本次 MCP 设置，系统会重试，不会继续切换。 ".strip());}
 static ApiException invalid(){return new ApiException(409,"REST_MCP_FORMAL_OBSERVER_INVALID",
    "无法核对正式 MCP 入口的发布记录，未继续切换。 ".strip());}
}
