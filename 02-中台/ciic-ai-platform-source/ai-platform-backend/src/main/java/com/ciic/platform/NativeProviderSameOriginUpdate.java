package com.ciic.platform;

import java.net.URI;
import java.util.*;

/** Conditioned edit of one official OpenAI provider: same-origin endpoint or fixed-token rotation. */
final class NativeProviderSameOriginUpdate {
 private final CapabilityNativeAdapter api;
 NativeProviderSameOriginUpdate(CapabilityNativeAdapter api){this.api=api;}

 static final class Plan {
  private final Map<String,Object> before,source,replacement;
  private final String replacementBody;
  private Plan(Map<String,Object> before,Map<String,Object> source,Map<String,Object> replacement){
   this.before=before;this.source=source;this.replacement=replacement;
   this.replacementBody=CapabilityModels.encode(replacement);
  }
  Map<String,Object> before(){return before;}
  Map<String,Object> source(){return source;}
  Map<String,Object> replacement(){return replacement;}
  String replacementBody(){return replacementBody;}
  boolean changed(){return !before.equals(replacement);}
 }

 Plan prepare(NativeOpenAiProviders.Snapshot snapshot,String name,Map<String,Object> submitted){
  var before=snapshot.providers().get(name);
  var raw=GatewayInventory.map(before.get("rawConfigs"));
  var next=new LinkedHashMap<>(GatewayInventory.map(submitted.get("rawConfigs")));
  Object address=next.remove("openaiCustomUrl");
  var expected=new LinkedHashMap<>(raw);
  String original=expected.remove("openaiCustomUrl").toString();
  var expectedForm=new LinkedHashMap<>(before);expectedForm.remove("rawConfigs");
  var proposedForm=new LinkedHashMap<>(submitted);proposedForm.remove("rawConfigs");
  Object originalTokens=expectedForm.remove("tokens");
  Object submittedTokens=proposedForm.remove("tokens");
  if(!expectedForm.equals(proposedForm)||!expected.equals(next)||
     !(originalTokens instanceof List<?> tokens)||tokens.isEmpty()||tokens.stream().anyMatch(value->!(value instanceof String s)||s.isBlank())||
     !Objects.equals(originalTokens,raw.get("apiTokens")))
   throw new ApiException(409,"NATIVE_PROVIDER_SETTINGS_NOT_MIGRATED","当前只支持同源地址修改和上游 Token 轮换，其他字段须保持不变");
  if(!Objects.equals(originalTokens,submittedTokens))validateReplacementTokens(submittedTokens);
  if(!(address instanceof String url)||url.length()>2048)throw CapabilityModels.invalid("请输入有效的 OpenAI 兼容地址");
  // Source identity (scheme, host and port) cannot move in a single-resource operation.
  if(!sameOrigin(original,url))throw new ApiException(409,"NATIVE_PROVIDER_ORIGIN_NOT_MIGRATED","暂不支持跨地址、端口或协议迁移原生提供者");
  var nextEntry=new LinkedHashMap<>(raw);
  nextEntry.put("openaiCustomUrl",url);nextEntry.put("apiTokens",submittedTokens);
  try{NativeOpenAiProviders.project(nextEntry,snapshot.sources().row(NativeAiProviderAccess.source(name)));}
  catch(ApiException e){throw CapabilityModels.invalid("模型地址不应包含查询参数、凭据或片段");}
  var beforePlugin=snapshot.plugin();
  // Build from the actual, supported entry, not just its Market projection.
  var nativeEntry=NativeOpenAiProviders.entries(api.connection.namespace,beforePlugin).get(name);
  if(!raw.equals(nativeEntry))
   throw new ApiException(409,"NATIVE_VERSION_CONFLICT","原生提供者或来源配置无法安全确认");
  if(nativeEntry.equals(nextEntry))return new Plan(beforePlugin,snapshot.sources().document(),beforePlugin);
  var replacement=api.copy(beforePlugin);
  var config=GatewayInventory.map(GatewayInventory.map(replacement.get("spec")).get("defaultConfig"));
  var entries=(List<?>) config.get("providers");
  config.put("providers",entries.stream().map(GatewayInventory::map)
    .map(entry->name.equals(entry.get("id"))?nextEntry:entry).toList());
  return new Plan(beforePlugin,snapshot.sources().document(),replacement);
 }

 private static void validateReplacementTokens(Object value){
  if(!(value instanceof List<?> tokens)||tokens.isEmpty()||tokens.stream().anyMatch(token->
      !(token instanceof String text)||text.isEmpty()||text.length()>4096||text.contains(GatewaySafeView.HIDDEN)||
      text.chars().anyMatch(c->c<=0x20||c>=0x7f)))
   throw CapabilityModels.invalid("请填写有效的新上游 Token；如需保留凭据，请不要勾选更换");
 }

 private static boolean sameOrigin(String before,String after){
  URI a=URI.create(before),b;
  try{b=URI.create(after);}catch(IllegalArgumentException e){throw CapabilityModels.invalid("请输入有效的 OpenAI 兼容地址");}
  return a.getScheme().equals(b.getScheme())&&a.getHost().equals(b.getHost())&&port(a)==port(b);
 }
 private static int port(URI uri){
  return uri.getPort()>=0?uri.getPort():"https".equals(uri.getScheme())?443:80;
 }

 void apply(Plan plan){
  String proxy=api.connection.wasm()+NativeProviderLocation.NAME;
  String bridge=api.connection.bridge();
  if(!NativeOpenAiProviders.sameRevision(plan.before(),api.request(proxy,"GET",null))||
     !NativeOpenAiProviders.sameRevision(plan.source(),api.request(bridge,"GET",null)))
   throw new ApiException(409,"NATIVE_VERSION_CONFLICT","提供者或服务来源在写入前已变化，请刷新后重试");
  if(!plan.changed())return;
  var written=api.updateProviderEndpoint(plan);
  if(!confirmed(plan,written)||!NativeOpenAiProviders.sameRevision(written,api.request(proxy,"GET",null))||
     !NativeOpenAiProviders.sameRevision(plan.source(),api.request(bridge,"GET",null)))
   throw new ApiException(503,"NATIVE_PROVIDER_WRITE_UNCONFIRMED","无法确认原生提供者写入结果，请核对网关实际配置后再操作");
 }

 private boolean confirmed(Plan plan,Map<String,Object> written){
  if(written==null||!NativeProviderLocation.officialPlugin(api.connection.namespace,written))return false;
  var a=GatewayInventory.map(plan.before().get("metadata"));var b=GatewayInventory.map(written.get("metadata"));
  return Objects.equals(a.get("uid"),b.get("uid"))&&b.get("resourceVersion") instanceof String rv&&!rv.isBlank()&&
      !rv.equals(a.get("resourceVersion"))&&Objects.equals(plan.replacement().get("spec"),written.get("spec"));
 }
}
