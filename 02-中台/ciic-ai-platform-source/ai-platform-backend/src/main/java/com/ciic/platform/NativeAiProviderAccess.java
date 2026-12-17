package com.ciic.platform;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import static com.ciic.platform.CapabilityModels.*;

/** Market binding for an OpenAI-compatible provider. */
final class NativeAiProviderAccess {
 static final String MARKER="platformStrictPassthrough";
 static final String MARKET_AUTH="platformUpstreamAuthMode";
 static final String DISPLAY_NAME="platformDisplayName";
 enum AddressMode { BASE_URL, ENDPOINT }

 private static final Set<String> DIRECT_PATHS=Set.of(
   "/chat/completions","/completions","/embeddings","/responses","/models",
   "/audio/speech","/audio/transcriptions","/audio/translations","/images/generations",
   "/images/variations","/images/edits","/realtime","/videos","/fine_tuning/jobs","/fine_tuning/checkpoints","/rerank");

 record Address(AddressMode mode,String url,String host,int port,String scheme,String path) {
  UpstreamInput upstream(String name,String authorization) {
   return upstream(name,AuthMode.PASS_THROUGH,authorization);
  }
  UpstreamInput upstream(String name,AuthMode authMode,String authorization) {
   return new UpstreamInput(name,host,port,scheme,authMode,authorization);
  }
 }
 record Registration(Address address,UpstreamInput upstream) {}

 static Address parse(String value,AddressMode mode) {
  if(value==null||value.isBlank()||value.length()>2048||mode==null)throw invalid("请填写有效的模型服务地址");
  URI uri;
  try { uri=URI.create(value.trim()); }
  catch(IllegalArgumentException e) { throw invalid("请填写有效的模型服务地址"); }
  String scheme=Objects.toString(uri.getScheme(),"").toLowerCase(Locale.ROOT);
  String path=Objects.toString(uri.getRawPath(),"");
  if(uri.getHost()==null||!Set.of("http","https").contains(scheme)||uri.getRawUserInfo()!=null
      ||uri.getRawQuery()!=null||uri.getRawFragment()!=null||uri.getPort()==0||uri.getPort()>65535
      ||path.length()>1024||!path.matches("(?:/[a-zA-Z0-9._~-]+)*/?")
      ||Arrays.stream(path.split("/")).anyMatch(Set.of(".","..")::contains))
   throw invalid("请输入 HTTP 或 HTTPS 地址，路径中请去掉查询参数、片段及凭据");
  if(path.endsWith("/"))path=path.substring(0,path.length()-1);
  boolean direct=DIRECT_PATHS.stream().anyMatch(path::endsWith);
  if(mode==AddressMode.BASE_URL&&direct)throw invalid("Base URL 填到 API 前缀为止，例如 https://maas.example.com/v1");
  if(mode==AddressMode.ENDPOINT&&!direct)throw invalid("请填写完整模型接口地址，例如 https://maas.example.com/v1/chat/completions");
  int port=uri.getPort()==-1?(scheme.equals("https")?443:80):uri.getPort();
  return new Address(mode,scheme+"://"+uri.getRawAuthority()+path,uri.getHost(),port,scheme.toUpperCase(Locale.ROOT),path);
 }

 static String validateDisplayName(String value) {
  String label=value.strip();
  if(label.isEmpty()||label.length()>100||label.codePoints().anyMatch(Character::isISOControl))
   throw invalid("请填写 1–100 个字符的提供者名称");
  return label;
 }

 static Map<String,Object> provider(Map<String,Object> submitted,String name,Address address,String displayName) {
  return provider(submitted,name,address,displayName,AuthMode.PASS_THROUGH,null);
 }

 static Map<String,Object> provider(Map<String,Object> submitted,String name,Address address,String displayName,AuthMode mode,String token) {
  if(name.startsWith("platform-")||!name.matches("[a-z0-9](?:[a-z0-9-]{0,48}[a-z0-9])?"))
   throw invalid("透传提供者名称须使用 1–50 个小写英文字母、数字或连字符，首尾使用字母或数字");
  if(!"openai".equals(submitted.get("type"))||!"openai/v1".equals(submitted.get("protocol")))
   throw invalid("严格透传适用于 OpenAI 兼容服务");
  var raw=new LinkedHashMap<>(Map.<String,Object>of("id",name,"type","openai","protocol","openai/v1","openaiCustomUrl",address.url(),
    "authHeaderKey","Authorization","retryOnFailure",false));
  if(mode==AuthMode.PASS_THROUGH)raw.put(MARKER,true);
  else raw.put(MARKET_AUTH,mode.name());
  if(displayName!=null)raw.put(DISPLAY_NAME,displayName);
  return Map.of("name",name,"type","openai","protocol","openai/v1","tokens",token==null?List.of():List.of(token),"rawConfigs",raw,"version",0);
 }

 static boolean marked(Map<String,Object> provider) {
  return configuredMode(provider)!=null;
 }

 static String configuredMode(Map<String,Object> provider) {
  var raw=GatewayInventory.map(provider.get("rawConfigs"));
  if(Boolean.TRUE.equals(raw.get(MARKER)))return AuthMode.PASS_THROUGH.name();
  Object mode=raw.get(MARKET_AUTH);
  return AuthMode.GATEWAY_ONLY.name().equals(mode)||AuthMode.FIXED_UPSTREAM_CREDENTIAL.name().equals(mode)?mode.toString():null;
 }

 static String source(String name) { return "llm-"+name+".internal"; }

 static Map<String,Object> byProvider(CapabilityCatalog catalog,String name) {
  var rows=catalog.db.queryForList("""
    SELECT b.upstream_id AS upstreamId,b.ai_address_mode AS addressMode,u.version AS upstreamVersion,u.auth_mode AS authMode,
           k.phase AS serviceKeyState,k.error_code AS serviceKeyIssue,
           EXISTS (SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id) AS archived,
           u.encrypted_credential IS NOT NULL AS hasTrialKey
    FROM gateway_upstream_source b JOIN upstream u ON u.id=b.upstream_id
      LEFT JOIN upstream_service_key_change k ON k.upstream_id=u.id
    WHERE b.ai_provider=?
    """,name);
  return rows.isEmpty()?Map.of():rows.getFirst();
 }

 static boolean strict(CapabilityCatalog catalog,String upstream) {
  return upstream!=null&&catalog.db.queryForObject(
    "SELECT COUNT(*) FROM gateway_upstream_source b JOIN upstream u ON b.upstream_id=u.id WHERE u.id=? AND b.ai_provider IS NOT NULL AND u.auth_mode='PASS_THROUGH'",Integer.class,upstream)>0;
 }

 static boolean rewritesInAiProxy(Map<String,Object> upstream,CapturePlans.Protocol protocol,String requestPath) {
  Object mode=upstream.get("ai_address_mode");
  return "ENDPOINT".equals(mode)||"BASE_URL".equals(mode)&&protocol.path!=null&&requestPath.endsWith(protocol.path);
 }

 static String probeKey(CapabilityCatalog catalog,String upstream) {
  String key=NativeServiceCredentials.forUpstream(catalog,upstream);
  if(key==null&&strict(catalog,upstream))throw invalid("请先为透传 AI 服务提供者登记联调 Key，供上线检查使用");
  return key;
 }

 static Map<String,Object> attach(CapabilityCatalog catalog,String actor,String name,String idem,
                                 Address address,UpstreamInput input,NativeRegistryLink identity) {
  return catalog.tx.execute(tx->{
   String registration=catalog.vault.fingerprint(encode(List.of("ai-provider",name,idem)));
   var upstream=GatewayResourceDirectory.link(catalog,actor,source(name),null,registration,input,identity);
   String id=upstream.get("upstreamId").toString();
   catalog.db.update("UPDATE gateway_upstream_source SET ai_provider=?,ai_address_mode=?,ai_address_path=? WHERE upstream_id=?",
      name,address.mode().name(),address.path(),id);
   return Map.of("upstreamId",id,"authMode",input.authMode(),"addressMode",address.mode());
  });
 }

 static void addView(CapabilityCatalog catalog,String name,Map<String,Object> raw,Map<String,Object> view) {
  if(GatewayInventory.map(raw.get("rawConfigs")).get(DISPLAY_NAME) instanceof String label&&!label.isBlank())
   view.put("displayName",label);
  var attachment=byProvider(catalog,name);
  if(attachment.isEmpty()&&!marked(raw))return;
  view.put("authMode",configuredMode(raw));
  view.putAll(attachment);
  view.put("editable",false);
 }

 static String archiveForDeletion(CapabilityCatalog catalog,String actor,String name,String operation) {
  var provider=byProvider(catalog,name);
  if(provider.isEmpty())return null;
  String upstream=provider.get("upstreamId").toString();
  new ProductResources(catalog).setUpstreamArchive(actor,upstream,
      ((Number)provider.get("upstreamVersion")).longValue(),operation,true);
  return upstream;
 }

 static void detach(CapabilityCatalog catalog,String name,String upstream) {
  if(upstream!=null)catalog.db.update(
    "UPDATE gateway_upstream_source SET ai_provider=NULL WHERE upstream_id=? AND ai_provider=?",upstream,name);
 }

 static void validateTarget(Map<String,Object> upstream,CapturePlans.Protocol protocol,String path) {
  if(upstream.get("aiProvider")==null)return;
  if(protocol!=null&&protocol.isRerank()){
   CapturePlans.validateRoute(path,protocol);
   return;
  }
  var mode=AddressMode.valueOf(upstream.get("aiAddressMode").toString());
  String expected=routePath(mode,upstream.get("aiAddressPath").toString(),protocol);
  if(!expected.equals(path))throw invalid("所选 AI 服务提供者的上游路径须为 "+expected);
 }

 static String routePath(AddressMode mode,String path,CapturePlans.Protocol protocol) {
  if(!protocol.acceptsAiService())
   throw invalid("所选接口协议不支持 AI 服务提供者");
  // The registered Base URL already contains the upstream's version/prefix.
  String suffix=protocol.path.substring(protocol.path.indexOf('/',1));
  if(mode==AddressMode.BASE_URL)return path+suffix;
  if(!path.endsWith(suffix))throw invalid("完整接口地址与所选接口协议不匹配");
  return path;
 }

 static void protectNativeRoute(CapabilityCatalog catalog,Map<String,Object> desired) {
  var fallback=GatewayInventory.map(desired.get("fallbackConfig"));
  for(var section:List.of(desired,fallback)) {
   if(!(section.get("upstreams") instanceof List<?> upstreams))continue;
   for(var row:upstreams) {
    String name=Objects.toString(GatewayInventory.map(row).get("provider"),"");
    if(!name.isBlank()&&!byProvider(catalog,name).isEmpty())
     throw new ApiException(409,"AI_PROVIDER_MARKET_AUTH_REQUIRED","请在能力管理中发布使用此模型服务的接口");
   }
  }
 }

 static void protectNativeProvider(CapabilityCatalog catalog,String name,Map<String,Object> current,Map<String,Object> desired) {
  if(marked(current)||marked(desired)||!byProvider(catalog,name).isEmpty())
   throw new ApiException(409,"AI_PROVIDER_MARKET_MANAGED","此模型服务由能力市场维护");
 }

 static Map<String,Object> merge(Map<String,Object> operation,Map<String,Object> attachment) {
  var result=new LinkedHashMap<>(operation);
  result.putAll(attachment);
  return result;
 }
}
