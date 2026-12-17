package com.ciic.platform;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
/** The global authentication drawer edits route grants, not generated Key tables. */
final class ConsolePluginAccess {
 final GatewayConsoleOperations ops;
 ConsolePluginAccess(GatewayConsoleOperations ops){this.ops=ops;}
 Map<String,Object> rules(){var out=new TreeMap<String,Object>();var reply=ops.readNative("/v1/routes");for(var raw:(List<?>)reply.getOrDefault("data",List.of())){var route=GatewayInventory.map(raw);String name=Objects.toString(route.get("name"),"");if(name.startsWith("platform-route-"))out.put(name,route.getOrDefault("authConfig",Map.of()));}return out;}
 String version(Map<String,Object> plugin,Map<String,Object> rules){return ConfigurationVersion.of(ops.catalog.vault,List.of(new ConsoleManagedPlugins(ops).version(plugin),rules));}
 Map<String,Object> decorate(Map<String,Object> plugin,Map<String,Object> base){var out=new LinkedHashMap<>(base);var rules=rules();var document=Map.of("accessRules",rules,"liveConfiguration",base.get("configurations"));out.put("rawConfigurations",encode(document));out.put("configurations",document);out.put("readOnly",false);out.put("configurationFormat","platform-access-rules-v1");out.put("version",version(plugin,rules));out.put("editNotice","在当前表单选择路由并维护应用授权，每次保存一个路由；应用Key及认证内部映射自动管理。");return out;}
 Map<String,Object> schema(){
  var options=new ArrayList<String>();for(var raw:(List<?>)ops.readNative("/v1/consumers").getOrDefault("data",List.of())){String name=Objects.toString(GatewayInventory.map(raw).get("name"),"");if(name.startsWith("platform-")&&!name.startsWith("platform-probe-")&&!name.startsWith("platform-trial-"))options.add(name);}
  var auth=Map.<String,Object>of("type","object","title","应用授权","properties",Map.of("enabled",Map.of("type","boolean","title","应用鉴权（保持开启）"),"allowedConsumers",Map.of("type","array","title","允许访问的应用","items",Map.of("type","string","enum",options)),"allowedCredentialTypes",Map.of("type","array","title","认证类型","items",Map.of("type","string","enum",List.of("key-auth")))));
  var properties=new LinkedHashMap<String,Object>();for(String route:rules().keySet()){var row=new LinkedHashMap<>(auth);row.put("title","仅此路由生效 · "+route);properties.put(route,row);}
  return Map.of("type","object","title","各路由应用授权（每次保存一个路由）","properties",properties);
 }
 Map<String,Object> write(String actor,Map<String,Object> plugin,Map<String,Object> input){
  ops.catalog.active(actor);if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","全局授权配置需要平台管理员权限");
  var before=rules();if(!version(plugin,before).equals(input.get("version")))throw new ApiException(409,"VERSION_CONFLICT","授权已变化，请刷新后编辑");
  if(!Boolean.TRUE.equals(input.get("enabled")))throw invalid("不能关闭应用鉴权；请修改具体路由的应用授权");var document=ConsoleResourceConfigurations.settings(input.get("rawConfigurations"));
  if(!document.containsKey("accessRules")||!Set.of("accessRules","liveConfiguration").containsAll(document.keySet())||document.containsKey("liveConfiguration")&&!ConsoleReadSnapshot.matches(ConsoleManagedPlugins.instance(plugin,"GLOBAL",null,new ConsoleManagedPlugins(ops).version(plugin)).get("configurations"),document.get("liveConfiguration")))throw invalid("仅编辑accessRules，保留运行快照");
  var submitted=GatewayInventory.map(document.get("accessRules"));if(!submitted.keySet().equals(before.keySet()))throw invalid("路由目录自动生成，不能增加或删除路由");var after=GatewayInventory.map(ConsoleMaskedEdit.merge(before,submitted));if(!after.keySet().equals(before.keySet()))throw invalid("路由目录自动生成，请修改现有路由授权");var changed=before.keySet().stream().filter(k->!Objects.equals(before.get(k),after.get(k))).toList();
  if(changed.isEmpty())return Map.of("state","SUCCEEDED","kind","UNCHANGED_AUTHORIZATION");if(changed.size()!=1)throw invalid("每次保存一个路由的授权，避免多个能力发布互相覆盖");String route=changed.getFirst();
  var current=GatewayInventory.map(ops.route(actor,route).get("configuration"));String expected=current.get("version").toString();if(!Objects.equals(current.get("authConfig"),before.get(route)))throw new ApiException(409,"VERSION_CONFLICT","路由授权已变化");current.put("authConfig",after.get(route));
  return new ConsoleRouteWrite(ops,ops.writer).submit(actor,route,expected,"native-access-"+ops.catalog.vault.fingerprint(encode(Arrays.asList(actor,input))),current);
 }
}
