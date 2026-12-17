package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Optional request metadata, never application identity, authorization or billing. */
final class McpMetadataNative {
 static final List<String> HEADERS=List.of("x-envoy-jsonrpc-id","x-envoy-jsonrpc-method","x-envoy-jsonrpc-params","x-envoy-jsonrpc-result","x-envoy-jsonrpc-error","x-envoy-mcp-tool-name","x-envoy-mcp-tool-arguments","x-envoy-mcp-tool-response","x-envoy-mcp-tool-error");
 final CapabilityNativeAdapter n;
 McpMetadataNative(CapabilityNativeAdapter n){this.n=n;}
 static ApiException invalid(){return new ApiException(422,"INVALID_MCP_METADATA","MCP观测字段或转换组合无效");}
 static List<String> methods(McpMetadata p){return p.methods()==null?List.of("tools/list","tools/call"):p.methods();}
 static int limit(McpMetadata p){return p.maxHeaderBytes()==null?256:p.maxHeaderBytes();}
 static void validate(McpMetadata p,CapturePlans.Protocol protocol,MessageTransform transform){
  if(p==null)return;
  if(protocol!=CapturePlans.Protocol.MCP_STREAMABLE_HTTP||limit(p)<64||limit(p)>1024||methods(p).isEmpty()||methods(p).size()>2||new HashSet<>(methods(p)).size()!=methods(p).size()||methods(p).stream().anyMatch(m->m==null||!Set.of("tools/list","tools/call").contains(m)))throw invalid();
  if(transform!=null)for(var r:MessageTransformNative.rules(transform.requestRules()))if(r!=null&&r.target()==TransformTarget.HEADER&&(HEADERS.contains(r.key())||r.newKey()!=null&&HEADERS.contains(r.newKey())))throw invalid();
 }
 static Map<String,Object> config(McpMetadata p){return Map.of("stage","request","max_header_length",limit(p),"allowed_methods",methods(p));}
 static Map<String,Object> cleanupConfig(){return Map.of("reqRules",List.of(Map.of("operate","remove","headers",HEADERS.stream().map(h->Map.of("key",h)).toList())));}
 void verifyConfiguration(){
  try{var u=java.net.URI.create(n.mcpMetadataPluginUrl);if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||Arrays.asList(u.getPath().split("/")).contains("..")||!u.getPath().matches(".*/(?:json-converter|jsonrpc-converter)/2\\.0\\.3/plugin\\.wasm"))throw new IllegalArgumentException();}
  catch(Exception e){throw new ApiException(503,"MCP_METADATA_ARTIFACT_UNCONFIGURED","MCP观测插件固定版本尚未配置");}
  new MessageTransformNative(n).verifyConfiguration();
 }
 String name(Interface i,boolean cleanup){return "platform-"+(cleanup?"mcpclean":"mcpmeta")+"-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 String previewName(Map<String,Object> job,Interface i,boolean cleanup){return "platform-"+(cleanup?"mcpclean":"mcpmeta")+"-"+n.hashing.digest(List.of(job.get("id"),i.key())).substring(0,32);}
 Map<String,Object> spec(Interface i,List<String> routes,boolean cleanup){return Map.of("url",cleanup?n.messageTransformPluginUrl:n.mcpMetadataPluginUrl,"phase","AUTHN","priority",cleanup?450:410,"failStrategy",cleanup?"FAIL_CLOSE":"FAIL_OPEN","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",routes,"configDisable",false,"config",cleanup?cleanupConfig():config(i.mcpMetadata()))));}
 void write(Map<String,Object> job,Interface i,Runnable lease,boolean preview,boolean cleanup){var name=preview?previewName(job,i,cleanup):name(i,cleanup);var routes=preview?List.of(n.hidden(job,i)):n.formalNames(i);n.step(job,"mcp-metadata:"+(preview?"preview:":"")+(cleanup?"clean:":"extract:")+i.key(),n.wasm+name,current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,(String)job.get("capability_id"),spec(i,routes,cleanup),Map.of()),false,lease);}
 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.mcpMetadata()==null){remove(job,i,lease);return;}write(job,i,lease,false,true);write(job,i,lease,false,false);}
 void preview(Map<String,Object> job,Interface i,Runnable lease){if(i.mcpMetadata()==null)return;write(job,i,lease,true,true);write(job,i,lease,true,false);}
 void cleanPreview(Map<String,Object> job,Interface i,Runnable lease){if(i.mcpMetadata()==null)return;for(boolean cleanup:List.of(false,true))n.step(job,"mcp-metadata-preview-remove:"+i.key()+":"+cleanup,n.wasm+previewName(job,i,cleanup),current->null,false,lease);}
 void remove(Map<String,Object> job,Interface i,Runnable lease){boolean seen=i.mcpMetadata()!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&old.mcpMetadata()!=null));if(seen)for(boolean cleanup:List.of(false,true))n.step(job,"mcp-metadata-remove:"+i.interfaceId()+":"+cleanup,n.wasm+name(i,cleanup),current->null,false,lease);}
}
