package com.ciic.platform;
import java.util.*;
/** Native form schema is generated from the same business records validated by the publisher. */
final class ConsolePluginSchema {
 static final Map<String,String> LABELS=Map.ofEntries(Map.entry("requestsPerMinute","每分钟请求数"),Map.entry("requestsPerDay","每天请求数"),Map.entry("tokensPerMinute","每分钟Token数"),Map.entry("tokensPerDay","每天Token数"),Map.entry("enabled","启用策略"),Map.entry("ttlSeconds","缓存有效期（秒）"),Map.entry("maxBodyBytes","正文上限（字节）"),Map.entry("maxRequestBytes","请求上限（字节）"),Map.entry("strategy","调度策略"),Map.entry("logicalModel","对外模型名称"),Map.entry("deployments","模型部署"),Map.entry("upstreamId","上游服务资源ID"),Map.entry("upstreamPath","上游路径"),Map.entry("upstreamModel","实际模型名称"),Map.entry("deploymentId","部署标识"),Map.entry("weight","部署权重"),Map.entry("sessionAffinity","会话粘连"),Map.entry("loadBalancing","智能负载"),Map.entry("allowCidrs","允许IP/CIDR"),Map.entry("denyCidrs","拒绝IP/CIDR"),Map.entry("bodySchema","正文JSON Schema"),Map.entry("headerSchema","请求头JSON Schema"),Map.entry("denyWords","拒绝关键词"),Map.entry("replacements","文本替换规则"),Map.entry("pattern","匹配内容"),Map.entry("replacement","替换内容"));
 // The upstream table form accepts only primitive array cells and has no arbitrary JSON editor.
 // Use its existing YAML tab for schemas it cannot represent; never render an incomplete form.
 static boolean nativeFormSupported(java.lang.reflect.Type type){
  if(type instanceof Class<?> c&&c.isRecord())return Arrays.stream(c.getRecordComponents()).allMatch(f->nativeFormSupported(f.getGenericType()));
  if(type instanceof java.lang.reflect.ParameterizedType p&&p.getRawType()==List.class){var item=p.getActualTypeArguments()[0];if(item instanceof Class<?> c&&c.isRecord())return Arrays.stream(c.getRecordComponents()).allMatch(f->primitive(f.getGenericType()));return primitive(item);}
  return primitive(type);
 }
 static boolean primitive(java.lang.reflect.Type type){return type instanceof Class<?> c&&(c==String.class||c==Boolean.class||c==Integer.class||c==Long.class||c==boolean.class||c==int.class||c==long.class||c.isEnum());}
 static Map<String,Object> record(java.lang.reflect.Type type,String title){
  var out=new LinkedHashMap<String,Object>();out.put("title",title);
  if(type instanceof Class<?> c&&c.isRecord()){
   out.put("type","object");var properties=new LinkedHashMap<String,Object>();for(var f:c.getRecordComponents())properties.put(f.getName(),record(f.getGenericType(),LABELS.getOrDefault(f.getName(),f.getName())));out.put("properties",properties);out.put("additionalProperties",false);
  }else if(type instanceof java.lang.reflect.ParameterizedType p&&p.getRawType()==List.class){out.put("type","array");out.put("items",record(p.getActualTypeArguments()[0],title+"项"));}
  else if(type==Integer.class||type==Long.class||type==int.class||type==long.class)out.put("type","integer");
  else if(type==Boolean.class||type==boolean.class)out.put("type","boolean");
  else if(type==String.class){out.put("type","string");if(title.equals("调度策略"))out.put("enum",List.of("LEAST_BUSY"));}
  else if(type instanceof Class<?> c&&c.isEnum()){out.put("type","string");out.put("enum",Arrays.stream(c.getEnumConstants()).map(Object::toString).toList());}
  else{out.put("type","object");out.put("additionalProperties",true);}
  return out;
 }
}
