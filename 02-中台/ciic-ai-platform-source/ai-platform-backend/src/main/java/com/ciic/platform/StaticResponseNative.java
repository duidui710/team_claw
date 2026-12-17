package com.ciic.platform;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** HTTP mock reads the bounded client body before replying, without contacting upstream. */
final class StaticResponseNative {
 final CapabilityNativeAdapter n;
 StaticResponseNative(CapabilityNativeAdapter n){this.n=n;}
 static ApiException invalid(String message){return new ApiException(422,"INVALID_STATIC_RESPONSE",message);}
 static int limit(StaticResponse policy){return policy.maxRequestBytes()==null?1048576:policy.maxRequestBytes();}
 static void validate(StaticResponse policy,CapturePlans.Protocol protocol,Probe probe,MessageTransform transform,ErrorResponse error,ResponseCache cache){
  if(policy==null)return;
  if(protocol==null||!protocol.isHttp())throw invalid("静态应答首期仅支持HTTP接口");
  if(policy.status()==null||policy.status()<200||policy.status()>599||policy.status()==204||policy.status()==304)throw invalid("静态JSON应答状态须200至599且非204/304");
  if(policy.body()==null||encode(policy.body()).getBytes(StandardCharsets.UTF_8).length>65536)throw invalid("须提供不超过64KiB的静态JSON正文");
  if(limit(policy)<1024||limit(policy)>16777216)throw invalid("请求读取上限须1KiB至16MiB");
  if(probe==null||!Objects.equals(probe.expectedStatus(),policy.status()))throw invalid("预检期望状态须与静态应答一致");
  if(transform!=null||error!=null||cache!=null)throw invalid("首期静态应答不与转换、错误格式或响应缓存同时启用");
 }
 void verifyArtifact(){
  if(!n.captureFourViewsEnabled)throw new ApiException(503,"STATIC_CAPTURE_REQUIRED","静态应答需要四视角采集及无上游声明");
  try{new TrialPluginArtifact().verify(n.staticResponsePluginUrl,"static-body-reply-v1");var capture=n.request(n.wasm+n.connection.capturePlugin,"GET",null);if(capture==null)throw new IllegalStateException();new TrialPluginArtifact().verify(String.valueOf(n.map(capture.get("spec")).get("url")),"no-upstream-capture-v1");}
  catch(RuntimeException e){throw new ApiException(503,"STATIC_ARTIFACT_INVALID","静态应答与无上游采集固定产物尚未验证");}
 }
 String name(Interface i){return "platform-static-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 String previewName(Map<String,Object> job,Interface i){return "platform-static-"+n.hashing.digest(List.of("preview",job.get("id"),i.interfaceId())).substring(0,32);}
 Map<String,Object> spec(Interface i,List<String> names){return Map.of("url",n.staticResponsePluginUrl,"phase","AUTHN","priority",200,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",names,"configDisable",false,"config",Map.of("status",i.staticResponse().status(),"body",encode(i.staticResponse().body()),"max_request_bytes",limit(i.staticResponse())))));}
 void write(Map<String,Object> job,Interface i,String name,List<String> names,String step,Runnable lease){n.step(job,step+":"+i.interfaceId(),n.wasm+name,current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,(String)job.get("capability_id"),spec(i,names),Map.of()),false,lease);}
 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.staticResponse()==null){remove(job,i,lease);return;}write(job,i,name(i),n.formalNames(i),"static",lease);}
 void preview(Map<String,Object> job,Interface i,Runnable lease){if(i.staticResponse()!=null)write(job,i,previewName(job,i),List.of(n.hidden(job,i)),"static-preview",lease);}
 void cleanPreview(Map<String,Object> job,Interface i,Runnable lease){if(i.staticResponse()!=null)n.step(job,"static-preview-remove:"+i.interfaceId(),n.wasm+previewName(job,i),current->null,false,lease);}
 void remove(Map<String,Object> job,Interface i,Runnable lease){boolean seen=i.staticResponse()!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(row->decode(row.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&old.staticResponse()!=null));if(seen)n.step(job,"static-remove:"+i.interfaceId(),n.wasm+name(i),current->null,false,lease);}
}
