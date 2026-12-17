package com.ciic.platform;
import java.util.*;
import java.util.regex.Pattern;
import static com.ciic.platform.CapabilityModels.*;
/** Rewrites within a fixed authorized route and upstream; never selects arbitrary destinations. */
final class PathRewriteNative {
 static final String SHA="8bb0d99457f4bc698fa77bc54b47448bd303552c80ca7397321743e57b11abb7";
 final CapabilityNativeAdapter n;final PinnedRoutePlugin lifecycle;
 PathRewriteNative(CapabilityNativeAdapter n){this.n=n;lifecycle=new PinnedRoutePlugin(n);}
 static ApiException invalid(){return new ApiException(422,"INVALID_PATH_REWRITE","路径改写规则或保护字段无效");}
 static void validate(PathRewrite p,InterfaceInput i){
  if(p==null)return;
  if(i.aiRouting()!=null||i.protocol()==CapturePlans.Protocol.MODEL||i.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP||i.staticResponse()!=null)throw invalid();
  validateRules(p);
 }
 static void validateRules(PathRewrite p){
  if(p.rules()==null||p.rules().isEmpty()||p.rules().size()>8||encode(p).length()>16384)throw invalid();
  for(var r:p.rules()){
   if(r==null||r.pattern()==null||r.pattern().length()>256||!r.pattern().startsWith("^")||!r.pattern().endsWith("$")||r.pattern().contains("(?")||r.pattern().matches(".*\\\\[1-9].*")||r.replacement()==null||r.replacement().length()>512||!r.replacement().matches("/[A-Za-z0-9/._~$-]*")||r.replacement().contains("//")||Arrays.asList(r.replacement().split("/",-1)).contains("..")||r.queryAppend()!=null&&r.queryTemplate()!=null)throw invalid();
   int groups;try{groups=Pattern.compile(r.pattern()).matcher("").groupCount();}catch(Exception e){throw invalid();}
   template(r.replacement(),groups);
   for(String query:Arrays.asList(r.queryAppend(),r.queryTemplate()))if(query!=null){if(query.length()>1024||!query.matches("[A-Za-z0-9_.~%=&$/:+,-]*"))throw invalid();template(query,groups);}
   if(r.variables()!=null){if(r.variables().size()>16)throw invalid();for(var v:r.variables()){
    if(v==null||v.target()==null||v.target()==TransformTarget.BODY||v.name()==null||v.captureGroup()==null||v.captureGroup()<0||v.captureGroup()>groups)throw invalid();
    try{MessageTransformNative.key(v.name(),v.target());}catch(ApiException e){throw invalid();}
    if(v.name().startsWith("x-higress-")||Set.of("api_key","apikey","access_token","authorization").contains(v.name().toLowerCase(Locale.ROOT)))throw invalid();
   }}
  }
 }
 static void template(String text,int groups){var m=Pattern.compile("\\$([0-9]+)").matcher(text);while(m.find()){try{if(Integer.parseInt(m.group(1))>groups)throw invalid();}catch(NumberFormatException e){throw invalid();}}if(text.replaceAll("\\$[0-9]+","").contains("$"))throw invalid();}
 void verify(){if(!n.captureFourViewsEnabled)throw new ApiException(503,"REWRITE_CAPTURE_REQUIRED","改写需要四视角原文采集");PinnedRoutePlugin.url(n.pathRewritePluginUrl,SHA,"REWRITE_ARTIFACT_UNCONFIGURED");n.verifyFourViewsArtifact();}
 static Map<String,Object> config(PathRewrite p){return Map.of("rules",p.rules().stream().map(r->{var cfg=new LinkedHashMap<String,Object>();cfg.put("regex",r.pattern());cfg.put("replacement",r.replacement());cfg.put("mode",Boolean.TRUE.equals(r.continueMatching())?"last":"break");if(r.queryAppend()!=null)cfg.put("query_append",r.queryAppend());if(r.queryTemplate()!=null)cfg.put("query_template",r.queryTemplate());if(r.variables()!=null)cfg.put("set_vars",r.variables().stream().map(v->Map.<String,Object>of("name",(v.target()==TransformTarget.HEADER?"http_":"arg_")+(v.target()==TransformTarget.HEADER?v.name().replace('-','_'):v.name()),"capture_group",v.captureGroup())).toList());cfg.put("pass_to_upstream",false);return cfg;}).toList());}
 static boolean aiRerank(Interface i){return MarketNativeAiRoute.uses(i)&&i.protocol().isRerank();}
 static Map<String,Object> aiRerankConfig(Interface i){
  CapturePlans.validateRoute(i.upstreamPath(),i.protocol());
  // The Ingress scope already selects the exact public path, method and model.
  // Run after ai-proxy so a provider's full endpoint cannot override this path.
  return Map.of("rules",List.of(Map.of("regex","^/.*$","replacement",i.upstreamPath(),"mode","break")));
 }
 void apply(Map<String,Object> job,Interface i,Runnable lease){
  if(aiRerank(i)){
   verify();
   lifecycle.write(job,"pathrewrite",i.interfaceId(),n.pathRewritePluginUrl,SHA,"UNSPECIFIED_PHASE",90,n.formalNames(i),aiRerankConfig(i),lease);
  }else if(i.pathRewrite()!=null){
   verify();
   lifecycle.write(job,"pathrewrite",i.interfaceId(),n.pathRewritePluginUrl,SHA,"UNSPECIFIED_PHASE",100,n.formalNames(i),config(i.pathRewrite()),lease);
  }else remove(job,i,lease);
 }
 void remove(Map<String,Object> job,Interface i,Runnable lease){if(lifecycle.seen(job,i,x->x.pathRewrite()!=null||aiRerank(x)))lifecycle.remove(job,"pathrewrite",i.interfaceId(),lease);}
}
