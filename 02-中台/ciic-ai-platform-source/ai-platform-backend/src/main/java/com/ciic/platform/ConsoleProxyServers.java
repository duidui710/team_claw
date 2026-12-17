package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;

/** Administrator proxy management uses the native server as the only live configuration. */
@Service final class ConsoleProxyServers {
 final GatewayConsoleOperations ops;final ConsoleServiceSources sources;final GatewayBridgeProxies nativeProxies;
 ConsoleProxyServers(GatewayConsoleOperations ops,ConsoleServiceSources sources){this.ops=ops;this.sources=sources;this.nativeProxies=new GatewayBridgeProxies(ops.writer);}
 Map<String,Object> read(String name){ConsoleServiceSources.name(name);var snapshot=nativeProxies.read();var row=snapshot.find(name);if(row.isEmpty())throw new ApiException(404,"NOT_FOUND","代理服务器不存在");return projected(snapshot,row);}
 Map<String,Object> projected(GatewayBridgeProxies.Snapshot snapshot,Map<String,Object> raw){var out=GatewayBridgeProxies.editable(raw);out.put("version",nativeProxies.version(ops.catalog.vault,snapshot,raw));return out;}
 Map<String,Object> nativeList(){var snapshot=nativeProxies.read();return Map.of("success",true,"data",snapshot.proxies().stream().map(row->projected(snapshot,row)).toList());}
 List<Map<String,Object>> list(String actor){sources.administrator(actor);var snapshot=nativeProxies.read();return snapshot.proxies().stream().map(row->projected(snapshot,row)).toList();}
 Map<String,Object> mutate(String actor,String name,String method,String expected,String idem,Map<String,Object> input){
  sources.administrator(actor);ConsoleServiceSources.name(name);if(method==null||!Set.of("POST","PUT","DELETE").contains(method))throw new ApiException(405,"METHOD_NOT_ALLOWED","不支持该代理操作");if(idem==null||idem.isBlank()||idem.length()>200)throw CapabilityModels.invalid("需要有效幂等标识");
  var c=ops.catalog;String digest=c.vault.fingerprint(CapabilityModels.encode(Arrays.asList(method,expected,input)));String id=c.vault.fingerprint(actor+":proxy:"+name+":"+idem);
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire("console-proxy-"+c.vault.fingerprint(name).substring(0,40))){
   var prior=c.db.queryForList("SELECT request_digest,state FROM console_native_attempt WHERE id=?",id);if(!prior.isEmpty()){
    if(!digest.equals(prior.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","幂等标识已用于其他配置");
    if("SUCCEEDED".equals(prior.getFirst().get("state")))return Map.of("operationId",id,"state","SUCCEEDED","name",name);
    if("REJECTED".equals(prior.getFirst().get("state")))throw new ApiException(409,"VERSION_CONFLICT","代理配置已变化，请刷新后重新编辑");
    throw new ApiException(409,"NATIVE_WRITE_UNCERTAIN","上次提交结果尚未确认，请刷新实际配置后核对");
   }
   var snapshot=nativeProxies.read();var before=snapshot.find(name);
   if("POST".equals(method)){if(!before.isEmpty())throw new ApiException(409,"PROXY_ALREADY_EXISTS","同名代理服务器已存在");}
   else if(before.isEmpty())throw new ApiException(404,"NOT_FOUND","代理服务器不存在");
   else if(!Objects.equals(nativeProxies.version(c.vault,snapshot,before),expected))throw new ApiException(409,"VERSION_CONFLICT","代理配置已变化，请刷新后重新编辑");
   var desired=new LinkedHashMap<String,Object>();if(!"DELETE".equals(method)){
    if(input==null||!name.equals(input.get("name")))throw CapabilityModels.invalid("代理名称不可改变");
    String type=Objects.toString(input.get("type"),"");String address=Objects.toString(input.get("serverAddress"),"").trim();
    if(!"http".equalsIgnoreCase(type)||address.isBlank()||address.length()>253||address.matches(".*[\\s/:?#@].*"))throw CapabilityModels.invalid("请填写有效的 HTTP 代理地址");
    Object port=input.get("serverPort"),timeout=input.get("connectTimeout");if(!(port instanceof Number n)||n.doubleValue()!=n.intValue()||n.intValue()<1||n.intValue()>65535)throw CapabilityModels.invalid("代理端口须为1至65535的整数");
    if(!(timeout instanceof Number t)||t.doubleValue()!=t.intValue()||t.intValue()<1||t.intValue()>60000)throw CapabilityModels.invalid("连接超时须为1至60000毫秒");
    desired.put("name",name);desired.put("type","HTTP");desired.put("serverAddress",address);desired.put("serverPort",port);desired.put("connectTimeout",timeout);
   }
   var document=nativeProxies.change(snapshot,name,"DELETE".equals(method)?null:desired);
   c.db.update("INSERT INTO console_native_attempt(id,actor_id,route_name,request_digest,state,encrypted_before,encrypted_desired) VALUES(?,?,?,?,'STARTED',?,?)",id,actor,"proxy:"+name,digest,c.vault.encrypt(CapabilityModels.encode(before),id+":before"),c.vault.encrypt(CapabilityModels.encode(desired),id+":desired"));
   try{lease.renew();nativeProxies.write(document);c.db.update("UPDATE console_native_attempt SET state='SUCCEEDED' WHERE id=?",id);c.audit(actor,"gateway.proxy."+method.toLowerCase(Locale.ROOT),name);return Map.of("operationId",id,"state","SUCCEEDED","name",name);}
   catch(RuntimeException e){
    if(e instanceof ApiException nativeError&&"NATIVE_VERSION_CONFLICT".equals(nativeError.code)){c.db.update("UPDATE console_native_attempt SET state='REJECTED' WHERE id=?",id);throw new ApiException(409,"VERSION_CONFLICT","代理配置已变化，请刷新后重新编辑");}
    c.db.update("UPDATE console_native_attempt SET state='UNCERTAIN' WHERE id=?",id);throw e;
   }
  }
 }
}
