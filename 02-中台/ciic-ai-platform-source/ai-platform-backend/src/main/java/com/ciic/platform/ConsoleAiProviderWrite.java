package com.ciic.platform;
import java.net.URI;import java.util.*;import static com.ciic.platform.CapabilityModels.*;
/** Native provider edits create an immutable source version and publish the owning deployment atomically. */
final class ConsoleAiProviderWrite {
 final ConsoleAiRoutes ai;final GatewayConsoleOperations ops;
 ConsoleAiProviderWrite(ConsoleAiRoutes ai){this.ai=ai;ops=ai.ops;}
 Map<String,Object> submit(String actor,ConsoleAiRoutes.Provider provider,Map<String,Object> input){
  String name=provider.name();if(!name.equals(input.get("name")))throw invalid("提供者名称不可变");
  String expected=Objects.toString(input.get("version"),"");String idem="native-provider-"+ops.catalog.vault.fingerprint(encode(Arrays.asList(actor,name,input)));
  return ops.catalog.tx.execute(tx->{
   ops.catalog.owned(actor,provider.capability(),true);var current=ai.route(actor,provider.route());
   if(!expected.equals(current.get("version")))throw new ApiException(409,"VERSION_CONFLICT","关联模型部署已变化，请刷新提供者后重新编辑");
   var projected=ai.provider(actor,provider);var raw=new LinkedHashMap<>(GatewayInventory.map(input.get("rawConfigs")));
   if(!"openai".equals(input.get("type")))throw invalid("该部署使用OpenAI兼容协议，不能忽略提供者类型改变");
   if(input.get("proxyName")!=null&&!input.get("proxyName").toString().isBlank())throw invalid("当前部署未配置代理服务器，不能忽略此设置");
   var failover=GatewayInventory.map(input.get("tokenFailoverConfig"));if(Boolean.TRUE.equals(failover.get("enabled")))throw invalid("当前单凭据部署未启用Token故障转移");
   var priorRaw=GatewayInventory.map(projected.get("rawConfigs"));for(var entry:raw.entrySet()){
    if(Set.of("id","type","protocol","openaiCustomUrl","apiTokens").contains(entry.getKey()))continue;if(entry.getKey().equals("openaiCustomUrls")&&Objects.equals(entry.getValue(),List.of(raw.getOrDefault("openaiCustomUrl",priorRaw.get("openaiCustomUrl")))))continue;if(entry.getKey().equals("openaiExtraCustomUrls")&&Objects.equals(entry.getValue(),List.of()))continue;
    if(!Objects.equals(priorRaw.get(entry.getKey()),entry.getValue())&&entry.getValue()!=null)throw invalid("该提供者设置尚不能无损转换："+entry.getKey());
   }
   String endpoint=Objects.toString(raw.getOrDefault("openaiCustomUrl",priorRaw.get("openaiCustomUrl")),"");URI uri;
   try{uri=URI.create(endpoint);}catch(IllegalArgumentException e){throw invalid("提供者地址无效");}
   if(!Set.of("http","https").contains(Objects.toString(uri.getScheme(),""))||uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null)throw invalid("提供者地址须为无凭据、查询参数和片段的HTTP或HTTPS地址");
   String path=uri.getRawPath();if(path==null||!path.endsWith("/v1/chat/completions"))throw invalid("该模型部署使用完整聊天接口地址，须以/v1/chat/completions结尾");
   String scheme=uri.getScheme().toUpperCase(Locale.ROOT);int port=uri.getPort()<0?("HTTPS".equals(scheme)?443:80):uri.getPort();
   if(input.get("protocol")!=null&&!"openai/v1".equals(input.get("protocol")))throw invalid("该模型部署使用openai/v1协议");
   String credential=null;Object tokenValue=input.get("tokens");if(tokenValue==null)tokenValue=raw.get("apiTokens");
   if(tokenValue!=null){if(!(tokenValue instanceof List<?> tokens)||tokens.size()!=1)throw invalid("每个部署使用一个固定Bearer凭据，不能为空或多个");String token=Objects.toString(tokens.getFirst(),"");if(!GatewaySafeView.HIDDEN.equals(token))credential=token.startsWith("Bearer ")?token:"Bearer "+token;}
   var u=provider.upstream();String next=provider.deployment().upstreamId();
   boolean moved=!Objects.equals(u.get("host"),uri.getHost())||((Number)u.get("port")).intValue()!=port||!Objects.equals(u.get("scheme"),scheme);
   String shared="static".equals(u.get("discovery_type"))?GatewaySourceRuntime.linkedSource(ops.catalog,next):null;
   if(shared!=null&&moved)throw invalid("此模型复用共享固定地址 "+shared+"，请从服务来源修改实际端点");
   if(moved||credential!=null){
    next=new ProductResources(ops.catalog).createVersion(actor,next,idem,new UpstreamInput(u.get("name").toString(),uri.getHost(),port,scheme,AuthMode.FIXED_UPSTREAM_CREDENTIAL,credential)).get("upstreamId").toString();
    if(shared!=null)ops.catalog.db.update("INSERT IGNORE INTO gateway_upstream_source(upstream_id,source_name,created_by) VALUES(?,?,?)",next,shared,actor);
   }
   var prior=provider.iface().aiRouting();var deployments=new ArrayList<AiDeployment>();for(var d:prior.deployments())deployments.add(d.deploymentId().equals(provider.deployment().deploymentId())?new AiDeployment(d.deploymentId(),next,path,d.upstreamModel(),d.weight()):d);
   var pool=new AiRouting(prior.logicalModel(),deployments,prior.sessionAffinity(),prior.loadBalancing(),prior.primaryDeploymentId());
   return new ConsoleRouteWrite(ops,ops.writer).submit(actor,provider.route(),expected,idem,current,pool);
  });
 }
}
