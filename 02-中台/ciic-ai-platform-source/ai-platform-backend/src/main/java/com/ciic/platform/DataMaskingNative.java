package com.ciic.platform;
import java.util.*;
import java.util.regex.Pattern;
import static com.ciic.platform.CapabilityModels.*;
/** Restricted OpenAI text masking; full originals stay in separate capture views. */
final class DataMaskingNative {
 // Run after auth/schema and strictly before dynamic upstream selection (AUTHN200).
 static final int PRIORITY=210;
 static final String SHA="f0cf4785fec639e3d97350913b2e319fc5e1e7272183a21311493690577f2768";
 final CapabilityNativeAdapter n;final PinnedRoutePlugin lifecycle;
 DataMaskingNative(CapabilityNativeAdapter n){this.n=n;lifecycle=new PinnedRoutePlugin(n);}
 static ApiException invalid(){return new ApiException(422,"INVALID_DATA_MASKING","脱敏规则或组合无效；仅MODEL文本，规则有界，不自动还原");}
 static int limit(DataMasking p){return p.maxBodyBytes()==null?1048576:p.maxBodyBytes();}
 static void validate(DataMasking p,InterfaceInput i){if(p==null)return;var replacements=p.replacements()==null?List.<MaskingRule>of():p.replacements();var words=p.denyWords()==null?List.<String>of():p.denyWords();if(limit(p)<1024||limit(p)>16777216||i.protocol()!=CapturePlans.Protocol.MODEL||i.responseCache()!=null||MessageTransformNative.requestBody(i.messageTransform())||replacements.size()+words.size()<1||replacements.size()>16||words.size()>64||encode(p).length()>16384)throw invalid();for(var rule:replacements){if(rule==null||rule.pattern()==null||rule.pattern().isBlank()||rule.pattern().length()>256||rule.pattern().contains("(?")||rule.pattern().matches(".*\\\\[1-9].*")||rule.replacement()==null||rule.replacement().length()>128||rule.replacement().chars().anyMatch(c->c<32||c==127||c=='"'||c=='\\'||c=='$'))throw invalid();try{Pattern.compile(rule.pattern());}catch(Exception e){throw invalid();}}for(String word:words)if(word==null||word.isBlank()||word.length()>128||word.chars().anyMatch(c->c<32))throw invalid();}
 void verify(){if(!n.captureFourViewsEnabled)throw new ApiException(503,"MASKING_CAPTURE_REQUIRED","脱敏需要四视角原文采集");PinnedRoutePlugin.url(n.dataMaskingPluginUrl,SHA,"MASKING_ARTIFACT_UNCONFIGURED");n.verifyFourViewsArtifact();var auth=n.request(n.wasm+n.connection.authPlugin,"GET",null);var spec=auth==null?Map.<String,Object>of():n.map(auth.get("spec"));if(!"AUTHN".equals(spec.get("phase"))||!(spec.get("priority") instanceof Number order)||order.intValue()<=PRIORITY)throw new ApiException(503,"MASKING_AUTH_ORDER_INVALID","脱敏必须在原生Key认证后执行");}
 static Map<String,Object> config(DataMasking p){return Map.of("max_request_bytes",limit(p),"deny_words",p.denyWords()==null?List.of():p.denyWords(),"replacements",(p.replacements()==null?List.<MaskingRule>of():p.replacements()).stream().map(r->Map.<String,Object>of("pattern",r.pattern(),"replacement",r.replacement())).toList());}

 void apply(Map<String,Object> job,Interface i,Runnable lease){if(i.dataMasking()==null){remove(job,i,lease);return;}verify();lifecycle.write(job,"masking",i.interfaceId(),n.dataMaskingPluginUrl,SHA,"AUTHN",PRIORITY,n.formalNames(i),config(i.dataMasking()),lease);}
 void remove(Map<String,Object> job,Interface i,Runnable lease){if(lifecycle.seen(job,i,x->x.dataMasking()!=null))lifecycle.remove(job,"masking",i.interfaceId(),lease);}
}
