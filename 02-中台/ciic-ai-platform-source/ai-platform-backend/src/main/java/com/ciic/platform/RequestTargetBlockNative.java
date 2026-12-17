package com.ciic.platform;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Independently pinned fallback for a request-target rule the official plugin cannot execute. */
final class RequestTargetBlockNative {
 static final String KIND="request-target-block";
 static final String CAPABILITY="request-target-block-v1";
 private static final Pattern DIGEST_PATH=Pattern.compile("/(?:[A-Za-z0-9_-]+/)*([a-f0-9]{64})\\.wasm");
 private RequestTargetBlockNative(){}

 static boolean ownedName(String name){
  return name!=null&&name.matches("platform-"+KIND+"-[a-f0-9]{32}");
 }

 static Artifact artifact(String value){
  try{
   URI uri=URI.create(value);
   var match=DIGEST_PATH.matcher(uri.getRawPath());
   if(Set.of("http","https").contains(uri.getScheme())&&uri.getHost()!=null&&uri.getUserInfo()==null&&
      uri.getRawQuery()==null&&uri.getRawFragment()==null&&match.matches())return new Artifact(value,match.group(1));
  }catch(IllegalArgumentException|NullPointerException ignored){}
  throw new ApiException(503,"REQUEST_TARGET_BLOCK_UNCONFIGURED","独立 URL 精确屏蔽插件未部署；本次未发布。");
 }

 static void validate(List<String> urls,int status,boolean caseSensitive){
  if(urls==null||urls.isEmpty()||urls.size()>64||status<=100||status>599)throw CapabilityModels.invalid("精确屏蔽须包含 1 至 64 条规则，状态码须为 101 至 599");
  var unique=new HashSet<String>();
  for(String raw:urls){
   if(raw==null||!raw.startsWith("/")||raw.getBytes(StandardCharsets.UTF_8).length>256||
      raw.codePoints().anyMatch(c->c<=' '||c==127||c=='#'||(c>=0xD800&&c<=0xDFFF)))throw CapabilityModels.invalid("精确 URL 须为 256 字节以内、以 / 开头且不含空格或片段的原始请求目标");
   String key=raw;
   if(!caseSensitive){
    var folded=new StringBuilder(raw.length());
    raw.codePoints().map(Character::toLowerCase).forEach(folded::appendCodePoint);
    key=folded.toString();
   }
   if(!unique.add(key))throw CapabilityModels.invalid("精确 URL 在所选大小写模式下有重复项");
  }
 }

 record Artifact(String url,String sha256){
  void verify(){
   try{new TrialPluginArtifact().verify(url,CAPABILITY);}
   catch(ApiException e){throw new ApiException(503,"REQUEST_TARGET_BLOCK_ARTIFACT_INVALID","精确屏蔽插件尚未通过下载、固定摘要与 ABI 校验；本次未发布。");}
  }
  Map<String,Object> spec(List<String> routes,Map<String,Object> configuration){
   return Map.of("url",url,"sha256",sha256,"phase","AUTHZ","priority",321,"failStrategy","FAIL_CLOSE",
     "defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",List.copyOf(routes),"configDisable",false,"config",configuration)));
  }
 }
}
