package com.ciic.platform;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static com.ciic.platform.CapabilityModels.*;

/** Business transformation contract; native DTO and configuration remain in this adapter. */
final class MessageTransformNative {
 static final Set<String> PROTECTED=Set.of("x-envoy-upstream-service-time","authorization","proxy-authorization","cookie","set-cookie","host","content-length","transfer-encoding","connection","upgrade","mcp-session-id","mcp-protocol-version","x-api-key","api-key");
 final CapabilityNativeAdapter n;
 MessageTransformNative(CapabilityNativeAdapter n){this.n=n;}
 static ApiException invalid(String text){return new ApiException(422,"INVALID_MESSAGE_TRANSFORM",text);}
 static List<TransformRule> rules(List<TransformRule> values){return values==null?List.of():values;}
 static boolean body(MessageTransform p){return p!=null&&java.util.stream.Stream.concat(rules(p.requestRules()).stream(),rules(p.responseRules()).stream()).anyMatch(r->r!=null&&r.target()==TransformTarget.BODY);}
 static boolean requestBody(MessageTransform p){return p!=null&&rules(p.requestRules()).stream().anyMatch(r->r!=null&&r.target()==TransformTarget.BODY);}
 static boolean responseBody(MessageTransform p){return p!=null&&rules(p.responseRules()).stream().anyMatch(r->r!=null&&r.target()==TransformTarget.BODY);}
 static int limit(MessageTransform p){return p.maxBodyBytes()==null?1048576:p.maxBodyBytes();}
 static void validate(MessageTransform p,CapturePlans.Protocol protocol,boolean modelPool){
  if(p==null)return;
  int count=rules(p.requestRules()).size()+rules(p.responseRules()).size();if(count<1||count>64||encode(p).getBytes(StandardCharsets.UTF_8).length>32768)throw invalid("转换规则须1至64项且至多32KiB");
  if(p.maxBodyBytes()!=null&&(!body(p)||p.maxBodyBytes()<1024||p.maxBodyBytes()>16777216))throw invalid("正文转换上限须1KiB至16MiB且仅用于正文规则");
  for(boolean response:List.of(false,true))for(var r:rules(response?p.responseRules():p.requestRules())){
   if(r==null||r.operation()==null||r.target()==null||r.key()==null)throw invalid("转换规则字段不完整");
   if(response&&r.target()==TransformTarget.QUERY)throw invalid("响应不支持查询参数转换");
   key(r.key(),r.target());if(r.newKey()!=null)key(r.newKey(),r.target());
   if(r.operation()==TransformOperation.RENAME){if(r.newKey()==null||r.newKey().equals(r.key())||r.value()!=null)throw invalid("重命名须不同的新字段且不含值");}
   else if(r.newKey()!=null)throw invalid("仅重命名允许新字段");
   if(r.operation()==TransformOperation.REMOVE&&r.value()!=null)throw invalid("删除规则不含值");
   if(r.operation()==TransformOperation.ADD||r.operation()==TransformOperation.REPLACE){
    Object v=r.value();if(v==null||(!(v instanceof String)&&!(v instanceof Boolean)&&!(v instanceof Number)&&!(v instanceof Map)))throw invalid("转换值须字符串/布尔/数值/对象");
    if(r.target()!=TransformTarget.BODY&&!(v instanceof String))throw invalid("请求头/查询参数值须字符串");
    if(encode(v).getBytes(StandardCharsets.UTF_8).length>8192)throw invalid("单字段转换值至多8KiB");
    value(v,0,new int[]{0});if(v instanceof String str&&r.target()!=TransformTarget.BODY&&str.chars().anyMatch(c->c<32||c==127))throw invalid("头/查询参数值不能含控制字符");
   }
   if(r.target()==TransformTarget.BODY){if(protocol==CapturePlans.Protocol.MCP_STREAMABLE_HTTP)throw invalid("MCP正文不使用通用转换");if(modelPool&&!response&&(r.key().equals("model")||"model".equals(r.newKey())))throw invalid("模型池model由部署配置控制");}
  }
 }
 static void key(String key,TransformTarget target){
  boolean valid=target==TransformTarget.HEADER?key.matches("[a-z0-9!#$%&'*+.^_`|~-]{1,128}"):target==TransformTarget.BODY?key.matches("[A-Za-z_][A-Za-z0-9_-]{0,127}"):key.matches("[A-Za-z0-9_.~-]{1,128}");
  if(!valid)throw invalid("转换字段无效；正文首期使用顶层字段，请求头须小写");
  if(target==TransformTarget.HEADER&&(PROTECTED.contains(key)||key.startsWith("x-platform-")||key.startsWith("x-mse-")||key.startsWith(":")))throw invalid("身份、内部上下文与协议头不能改写");
 }
 static void value(Object v,int depth,int[] nodes){
  if(depth>16||++nodes[0]>512)throw invalid("转换值嵌套过深或节点过多");
  if(v instanceof Map<?,?> map)for(var e:map.entrySet()){if(!(e.getKey() instanceof String k)||k.length()>128)throw invalid("对象转换值字段无效");value(e.getValue(),depth+1,nodes);}
  else if(v instanceof List<?> list)for(Object item:list)value(item,depth+1,nodes);
  else if(v!=null&&!(v instanceof String)&&!(v instanceof Boolean)&&!(v instanceof Number))throw invalid("转换值类型无效");
  if(v instanceof Double d&&!Double.isFinite(d)||v instanceof Float f&&!Float.isFinite(f))throw invalid("数值必须有限");
 }
 static Map<String,Object> config(MessageTransform p){var out=new LinkedHashMap<String,Object>();if(!rules(p.requestRules()).isEmpty())out.put("reqRules",nativeRules(p.requestRules()));if(!rules(p.responseRules()).isEmpty())out.put("respRules",nativeRules(p.responseRules()));return out;}
 static List<Map<String,Object>> nativeRules(List<TransformRule> rules){
  var out=new ArrayList<Map<String,Object>>();for(var r:rules){var fields=new LinkedHashMap<String,Object>();
   if(r.operation()==TransformOperation.RENAME){fields.put("oldKey",r.key());fields.put("newKey",r.newKey());}else fields.put("key",r.key());
   if(r.operation()==TransformOperation.ADD||r.operation()==TransformOperation.REPLACE){Object v=r.value();fields.put(r.operation()==TransformOperation.ADD?"value":"newValue",v instanceof String?v:encode(v));if(r.target()==TransformTarget.BODY)fields.put("value_type",v instanceof Boolean?"boolean":v instanceof Number?"number":v instanceof Map?"object":"string");}
   out.add(Map.of("operate",r.operation().name().toLowerCase(Locale.ROOT),switch(r.target()){case HEADER->"headers";case QUERY->"querys";case BODY->"body";},List.of(fields)));
  }return out;
 }
 String name(Interface i){return "platform-transform-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
 void verifyConfiguration(){
  try{var uri=java.net.URI.create(n.messageTransformPluginUrl);if(!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||!uri.getPath().endsWith("/transformer/2.0.3/plugin.wasm"))throw new IllegalArgumentException();}catch(Exception e){throw new ApiException(503,"TRANSFORM_ARTIFACT_UNCONFIGURED","转换插件固定版本尚未配置");}
  if(!n.captureFourViewsEnabled)throw new ApiException(503,"TRANSFORM_CAPTURE_UNCONFIGURED","转换须先启用四视角采集组件");
  n.verifyFourViewsArtifact();
 }
 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.messageTransform()==null){remove(job,i,lease);return;}
  var spec=Map.<String,Object>of("url",n.messageTransformPluginUrl,"phase","AUTHN","priority",200,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",n.formalNames(i),"configDisable",false,"config",config(i.messageTransform()))));
  n.step(job,"transform:"+i.interfaceId(),n.wasm+name(i),current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
 }
 String previewName(Map<String,Object> job,Interface i){return "platform-transform-"+n.hashing.digest(List.of(job.get("id"),i.key())).substring(0,32);}
 Map<String,Object> previewConfig(MessageTransform p){return config(new MessageTransform(p.requestRules(),rules(p.responseRules()).stream().filter(r->r.target()==TransformTarget.HEADER).toList(),null));}
 void preview(Map<String,Object> job,Interface i,Runnable lease){
  if(i.messageTransform()==null)return;var cfg=previewConfig(i.messageTransform());if(cfg.isEmpty())return;
  var spec=Map.<String,Object>of("url",n.messageTransformPluginUrl,"phase","AUTHN","priority",200,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.of(n.hidden(job,i)),"configDisable",false,"config",cfg)));
  n.step(job,"transform-preview:"+i.key(),n.wasm+previewName(job,i),current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",previewName(job,i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
  if(requestBody(i.messageTransform()))new RequestValidationNative(n).preview(job,i,lease);
 }
 void cleanPreview(Map<String,Object> job,Interface i,Runnable lease){if(i.messageTransform()==null||previewConfig(i.messageTransform()).isEmpty())return;n.step(job,"transform-preview-clean:"+i.key(),n.wasm+previewName(job,i),current->null,false,lease);if(requestBody(i.messageTransform()))new RequestValidationNative(n).cleanPreview(job,i,lease);}
 void remove(Map<String,Object> job,Interface i,Runnable lease){boolean seen=i.messageTransform()!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&old.messageTransform()!=null));if(seen)n.step(job,"transform-remove:"+i.interfaceId(),n.wasm+name(i),current->null,false,lease);}
}
