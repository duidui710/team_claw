package com.ciic.platform;
import java.util.*;import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;
/** Native AI page DTOs translated to the same immutable model deployment revisions. */
@Service final class ConsoleAiRoutes {
 final GatewayConsoleOperations ops;
 ConsoleAiRoutes(GatewayConsoleOperations ops){this.ops=ops;}
 Map<String,ConsolePublishedRoutes.Published> published(){return ConsolePublishedRoutes.find(ops,null,CapturePlans.Protocol.MODEL);}
 record Provider(String name,String route,String capability,Interface iface,AiDeployment deployment,Map<String,Object> upstream){}
 Map<String,Provider> providers(){var result=new LinkedHashMap<String,Provider>();for(var entry:published().entrySet()){var p=entry.getValue();if(p.iface().aiRouting()==null)continue;for(var d:p.iface().aiRouting().deployments()){String name="platform-model-"+ops.hashing.digest(List.of(p.iface().interfaceId(),d.deploymentId())).substring(0,32);var u=GatewaySourceRuntime.upstream(ops.writer,d.upstreamId(),p.iface().interfaceId(),d.deploymentId());result.put(name,new Provider(name,entry.getKey(),p.capability(),p.iface(),d,u));}}return result;}
 Map<String,Object> route(String actor,String name){if(!published().containsKey(name))throw new ApiException(404,"NOT_FOUND","模型接口不存在");return GatewayInventory.map(ops.route(actor,name).get("configuration"));}
 Map<String,Object> project(String actor,String name){var p=published().get(name);if(p==null)throw new ApiException(404,"NOT_FOUND","模型接口不存在");var document=ops.route(actor,name);var actual=GatewayInventory.map(document.get("configuration"));var out=new LinkedHashMap<String,Object>();out.put("name",name);out.put("version",actual.get("version"));out.put("domains",actual.getOrDefault("domains",List.of()));out.put("pathPredicate",actual.get("path"));out.put("headerPredicates",actual.getOrDefault("headers",List.of()));out.put("urlParamPredicates",actual.getOrDefault("urlParams",List.of()));out.put("authConfig",actual.get("authConfig"));out.put("customConfigs",actual.getOrDefault("customConfigs",Map.of()));out.put("fallbackConfig",Map.of("enabled",false,"upstreams",List.of()));out.put("platformManaged",true);out.put("configuration",actual);if(document.containsKey(ConsoleBusinessView.FIELD))out.put(ConsoleBusinessView.FIELD,document.get(ConsoleBusinessView.FIELD));
  var pool=p.iface().aiRouting();out.put("modelPredicates",pool==null?List.of():List.of(Map.of("matchType","EQUAL","matchValue",pool.logicalModel())));var upstreams=new ArrayList<Map<String,Object>>();for(var provider:providers().values())if(provider.route().equals(name)){var d=provider.deployment();upstreams.add(Map.of("provider",provider.name(),"weight",d.weight(),"modelMapping",Map.of(pool.logicalModel(),d.upstreamModel())));}out.put("upstreams",upstreams);if(pool!=null)out.put("aiRouting",pool);out.put("platformConfiguration",ConsolePublishedRoutes.configuration(p.capability(),p.revision(),p.iface().interfaceId()));return out;
 }
 Map<String,Object> provider(String actor,Provider p){
  var document=ops.route(actor,p.route());
  return providerView(p,ConsolePublishedRoutes.at(ops,p.route()),document);
 }
 Map<String,Object> machineProvider(String actor,Provider p){
  ops.authorize(actor,p.route());
  var owner=ConsolePublishedRoutes.at(ops,p.route());
  if(owner==null||!owner.capability().equals(p.capability())||!owner.iface().equals(p.iface()))
   throw new ApiException(409,"NATIVE_PROVIDER_READ_CHANGED","读取期间市场模型发布已变化，请刷新后重试");
  var ingress=ops.writer.request(ops.writer.connection.ingress()+p.route(),"GET",null);
  var display=ConsoleBusinessView.unverified();
  if(ConsoleBusinessView.owns(owner,ingress,ops.writer.connection.managedBy)){
   var operation=owner.iface().operation();
   var plugins=operation!=null&&operation.hasSelector()?ops.authPlugins():List.<Map<String,Object>>of();
   display=ConsoleBusinessView.route(p.route(),owner,ingress,ops.writer.connection.managedBy,plugins);
  }
  // This read-only Market projection has no native Provider revision. Never use an Ingress RV as one.
  return providerView(p,owner,Map.of(ConsoleBusinessView.FIELD,display));
 }
 private static Map<String,Object> providerView(Provider p,ConsolePublishedRoutes.Published owner,Map<String,Object> document){
  var u=p.upstream();
  String url=u.get("scheme").toString().toLowerCase(Locale.ROOT)+"://"+u.get("host")+":"+u.get("port")+p.deployment().upstreamPath();
  var out=new LinkedHashMap<String,Object>();
  out.put("name",p.name());out.put("type","openai");out.put("protocol","openai/v1");
  out.put("tokens",List.of(GatewaySafeView.HIDDEN));
  if(document.containsKey("configurationVersion"))out.put("version",document.get("configurationVersion"));
  out.put("rawConfigs",Map.of("id",p.name(),"type","openai","protocol","openai/v1","openaiCustomUrl",url,"retryOnFailure",false));
  out.put("platformManaged",true);out.put("upstreamId",p.deployment().upstreamId());
  out.put("routeName",p.route());out.put("deploymentId",p.deployment().deploymentId());
  out.put("hasCredential",u.get("encrypted_credential")!=null);
  var display=new LinkedHashMap<>(GatewayInventory.map(document.get(ConsoleBusinessView.FIELD)));
  if(!display.isEmpty()&&!"UNVERIFIED".equals(display.get("status"))){
   display.put("source","市场 · 模型部署池 / 上游模型名");
   display.put("label",display.get("label")+" · "+ConsoleBusinessView.safe("upstreamModel",p.deployment().upstreamModel()));
  }
  if(!display.isEmpty())out.put(ConsoleBusinessView.FIELD,display);
  out.put("readOnly",true);
  if(owner!=null)out.put("platformConfiguration",ConsolePublishedRoutes.configuration(owner.capability(),owner.revision(),owner.iface().interfaceId()));
  return out;
 }
 String nativePath(String path){var match=java.util.regex.Pattern.compile("^/v1/routes/ai-route-(platform-route-[a-z0-9]+)\\.internal(?=/|\\?|$)").matcher(path);if(!match.find()||!published().containsKey(match.group(1)))return path;return "/v1/routes/"+match.group(1)+path.substring(match.end());}
 Optional<Map<String,Object>> read(String actor,String path){String clean=path.split("\\?",2)[0];if(!clean.startsWith("/v1/ai/routes")&&!clean.startsWith("/v1/ai/providers"))return Optional.empty();if(clean.equals("/v1/ai/providers")){var original=new LinkedHashMap<>(ops.nativeApi.call("GET",path,null).document());var list=new ArrayList<Object>((List<?>)original.getOrDefault("data",List.of()));for(var p:providers().values()){if(list.stream().map(GatewayInventory::map).anyMatch(x->p.name().equals(x.get("name"))))throw new ApiException(409,"AI_PROVIDER_IDENTITY_CONFLICT","原生与中台提供者同名");list.add(provider(actor,p));}original.put("data",list);original.put("total",list.size());return Optional.of(original);}
  if(clean.matches("/v1/ai/providers/[^/]+")){var p=providers().get(clean.substring("/v1/ai/providers/".length()));return p==null?Optional.empty():Optional.of(Map.of("success",true,"data",provider(actor,p)));}
  if(clean.equals("/v1/ai/routes")){var original=new LinkedHashMap<>(ops.nativeApi.call("GET",path,null).document());var routes=ops.ingressResources();var plugins=ops.authPlugins();var list=new ArrayList<Object>();for(var value:(List<?>)original.getOrDefault("data",List.of()))list.add(ConsoleExternalBusinessAuth.projectList("ai-routes",GatewayInventory.map(value),routes,plugins,ops.catalog.vault));for(String name:published().keySet()){if(list.stream().map(GatewayInventory::map).anyMatch(x->name.equals(x.get("name"))))throw new ApiException(409,"AI_ROUTE_IDENTITY_CONFLICT","原生与中台模型接口同名");list.add(project(actor,name));}original.put("data",list);original.put("total",list.size());return Optional.of(original);}
  if(clean.matches("/v1/ai/routes/[^/]+")){String name=clean.substring("/v1/ai/routes/".length());if(published().containsKey(name))return Optional.of(Map.of("success",true,"data",project(actor,name)));var reply=new LinkedHashMap<>(ops.nativeApi.call("GET",path,null).document());var raw=GatewayInventory.map(reply.get("data"));if(!raw.isEmpty())reply.put("data",ops.externalBusiness("ai-routes",raw));return Optional.of(reply);}return Optional.empty();
 }
 Optional<Map<String,Object>> write(String actor,String method,String path,Object raw){String clean=path.split("\\?",2)[0];if("PUT".equals(method)&&clean.matches("/v1/ai/providers/[^/]+")){var provider=providers().get(clean.substring("/v1/ai/providers/".length()));if(provider!=null)return Optional.of(new ConsoleAiProviderWrite(this).submit(actor,provider,GatewayInventory.map(raw)));}if(!"PUT".equals(method)||!clean.matches("/v1/ai/routes/[^/]+"))return Optional.empty();String name=clean.substring("/v1/ai/routes/".length());var published=published();if(!published.containsKey(name))return Optional.empty();var input=GatewayInventory.map(raw);if(!name.equals(input.get("name")))throw invalid("模型接口名称不可改变");var actual=route(actor,name);String expected=Objects.toString(input.get("version"),"");if(!expected.equals(actual.get("version")))throw new ApiException(409,"VERSION_CONFLICT","另一侧模型配置已变化，请刷新重试");var fallback=GatewayInventory.map(input.get("fallbackConfig"));if(Boolean.TRUE.equals(fallback.get("enabled")))throw invalid("首期模型请求失败直接返回，不启用本次自动重试或降级");var source=published.get(name).iface();if(source.aiRouting()==null)throw invalid("该旧模型接口尚未声明部署池，需先补齐模型部署定义");var pool=translatePool(source.aiRouting(),input,providers());var desired=new LinkedHashMap<>(actual);for(var entry:Map.of("domains","domains","pathPredicate","path","headerPredicates","headers","urlParamPredicates","urlParams","authConfig","authConfig","customConfigs","customConfigs").entrySet())if(input.containsKey(entry.getKey()))desired.put(entry.getValue(),input.get(entry.getKey()));String idem="native-ai-"+ops.catalog.vault.fingerprint(encode(Arrays.asList(actor,name,input)));return Optional.of(new ConsoleRouteWrite(ops,ops.writer).submit(actor,name,expected,idem,desired,pool));}
 static AiRouting translatePool(AiRouting prior,Map<String,Object> input,Map<String,Provider> providers){if(!(input.get("modelPredicates") instanceof List<?> predicates)||predicates.size()!=1)throw invalid("当前模型接口须保留一个精确逻辑model");var model=GatewayInventory.map(predicates.getFirst());if(!"EQUAL".equals(model.get("matchType")))throw invalid("当前模型接口使用精确逻辑model");String logical=Objects.toString(model.get("matchValue"),"");if(!(input.get("upstreams") instanceof List<?> list)||list.isEmpty()||list.size()>16)throw invalid("必须声明1至16个配置部署");var deployments=new ArrayList<AiDeployment>();var seen=new HashSet<String>();for(Object row:list){var item=GatewayInventory.map(row);String name=Objects.toString(item.get("provider"),"");var provider=providers.get(name);if(provider==null||!seen.add(name))throw invalid("所选提供者未关联可复用模型部署，或重复选择");var mappings=GatewayInventory.map(item.get("modelMapping"));if(mappings.size()!=1||!mappings.containsKey(logical))throw invalid("当前部署须明确唯一逻辑model到实际上游model的映射");Object weight=item.get("weight");if(!(weight instanceof Number n)||n.doubleValue()!=n.intValue())throw invalid("部署权重必须是整数");String id=provider.deployment().deploymentId();String candidateId=id;if(deployments.stream().anyMatch(d->d.deploymentId().equals(candidateId)))id="d"+provider.name().substring("platform-model-".length(),"platform-model-".length()+31);deployments.add(new AiDeployment(id,provider.deployment().upstreamId(),provider.deployment().upstreamPath(),Objects.toString(mappings.get(logical),""),((Number)weight).intValue()));}Object primary=input.getOrDefault("primaryDeploymentId",prior.primaryDeploymentId());
  if(primary!=null&&!(primary instanceof String))throw invalid("主部署标识须为字符串");
  return new AiRouting(logical,deployments,prior.sessionAffinity(),prior.loadBalancing(),(String)primary);}
}
