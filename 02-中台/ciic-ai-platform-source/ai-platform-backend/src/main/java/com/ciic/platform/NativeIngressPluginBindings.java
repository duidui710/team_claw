package com.ciic.platform;

import java.util.*;

/** Selected-route evidence, not an evaluation of Wasm or of the gateway's effective authorization. */
final class NativeIngressPluginBindings {
 private static final String API="extensions.higress.io/v1alpha1";
 private static final Set<String> SELECTORS=Set.of("ingress","domain","service");
 private static final Set<String> RULE_FIELDS=Set.of("ingress","domain","service","config","configDisable");
 private static final Set<String> AUTH_PHASES=Set.of("AUTHN","AUTHZ");
 private static final Set<String> AUTH_NAMES=Set.of("key-auth","jwt-auth","basic-auth","hmac-auth","hmac-auth-apisix","oauth2","ext-auth");
 private NativeIngressPluginBindings(){}

 record Catalog(String version,Map<String,List<String>> members,List<Plugin> plugins){}
 record Plugin(String name,String uid,String resourceVersion,String pluginName,String pluginVersion,String authentication,List<Rule> rules){}
 record Rule(int index,List<String> scopes,String declaredState,String globalAuthentication,String consumerList){}

 static Catalog inspect(Map<String,Object> document,String namespace,String route,Set<String> hosts,boolean hostUncertain,String service,String authPlugin){
  var collection=GatewayInventory.map(document.get("metadata"));
  if(!API.equals(document.get("apiVersion"))||!"WasmPluginList".equals(document.get("kind"))||
     !Objects.toString(collection.get("continue"),"").isEmpty()||!(document.get("items") instanceof List<?> items)||items.size()>2000)throw incomplete();
  String version=identity(collection.get("resourceVersion"));
  var members=new TreeMap<String,List<String>>();var uids=new HashSet<String>();var plugins=new ArrayList<Plugin>();
  for(var raw:items){
   var item=GatewayInventory.map(raw);var m=GatewayInventory.map(item.get("metadata"));var labels=GatewayInventory.map(m.get("labels"));
   String name=label(m.get("name"));String uid=identity(m.get("uid"));String rv=identity(m.get("resourceVersion"));
   if(!API.equals(item.getOrDefault("apiVersion",API))||!"WasmPlugin".equals(item.getOrDefault("kind","WasmPlugin"))||
      !namespace.equals(m.get("namespace"))||name.isEmpty()||members.putIfAbsent(name,List.of(uid,rv))!=null||!uids.add(uid)||m.get("deletionTimestamp")!=null||
      !(item.get("spec") instanceof Map<?,?>)||!(GatewayInventory.map(item.get("spec")).getOrDefault("matchRules",List.of()) instanceof List<?> matches)||matches.size()>2000)throw incomplete();
   var spec=GatewayInventory.map(item.get("spec"));
   String pluginName=label(labels.get("higress.io/wasm-plugin-name"));String pluginVersion=label(labels.get("higress.io/wasm-plugin-version"));
   String authentication=authPlugin.equals(name)||"key-auth.internal".equals(name)?"CONSOLE_KEY_AUTH":
       AUTH_NAMES.contains(pluginName.isEmpty()?name:pluginName)||AUTH_PHASES.contains(spec.get("phase") instanceof String s?s:"")?"AUTH_PLUGIN":"NOT_CLASSIFIED";
   var rules=new ArrayList<Rule>();
   String global=state(spec,"defaultConfigDisable");
   if(!"DISABLED".equals(global)||spec.containsKey("defaultConfig"))rules.add(rule(0,List.of("GLOBAL"),global,authentication,spec.get("defaultConfig")));
   for(int i=0;i<matches.size();i++){
    if(!(matches.get(i) instanceof Map<?,?>))throw incomplete();
    var rule=GatewayInventory.map(matches.get(i));
    var scopes=new ArrayList<String>();int nonempty=0;
    for(String scope:List.of("ingress","domain","service")){
     if(!rule.containsKey(scope))continue;
     if(!(rule.get(scope) instanceof List<?> selectors)||selectors.stream().anyMatch(x->!(x instanceof String s)||s.isBlank()||s.length()>512))throw incomplete();
     if(selectors.isEmpty())continue;
     nonempty++;
     switch(scope){
      case "ingress" -> {
       if(selectors.contains(route)||selectors.contains(namespace+"/"+route))scopes.add("ROUTE");
       else if(selectors.stream().anyMatch(x->!((String)x).matches("[a-z0-9.-]+(?:/[a-z0-9.-]+)?")))scopes.add("ROUTE_UNVERIFIED");
      }
      case "domain" -> {
       if(selectors.stream().anyMatch(hosts::contains))scopes.add("DOMAIN");
       if(hostUncertain||selectors.stream().anyMatch(x->!((String)x).matches("[a-z0-9.-]+")))scopes.add("DOMAIN_UNVERIFIED");
      }
      // Higress selectors may refer to a resolved service name, not the destination annotation.
      // A nonliteral service cannot be ruled out by comparing strings.
      case "service" -> scopes.add(!service.isEmpty()&&selectors.contains(service)?"SERVICE":"SERVICE_UNVERIFIED");
     }
    }
    String declared=state(rule,"configDisable");
    if(nonempty!=1||!RULE_FIELDS.containsAll(rule.keySet())||!rule.keySet().stream().anyMatch(SELECTORS::contains))scopes.add("MATCH_UNVERIFIED");
    if(!scopes.isEmpty())rules.add(rule(i+1,List.copyOf(scopes),declared,authentication,rule.get("config")));
   }
   if(!rules.isEmpty())plugins.add(new Plugin(name,uid,rv,pluginName,pluginVersion,authentication,List.copyOf(rules)));
  }
  plugins.sort(Comparator.comparing(Plugin::name));
  return new Catalog(version,Map.copyOf(members),List.copyOf(plugins));
 }
 private static Rule rule(int index,List<String> scopes,String declared,String authentication,Object rawConfig){
  String global="UNDECLARED",consumers="UNDECLARED";
  if("CONSOLE_KEY_AUTH".equals(authentication)){
   var config=GatewayInventory.map(rawConfig);
   if(rawConfig!=null&&!(rawConfig instanceof Map<?,?>))global=consumers="UNVERIFIED";
   if(config.containsKey("global_auth"))global=config.get("global_auth") instanceof Boolean b?(b?"ENABLED":"DISABLED"):"UNVERIFIED";
   if(config.containsKey("allow"))consumers=config.get("allow") instanceof List<?> list&&list.stream().allMatch(x->x instanceof String s&&!s.isBlank())
      ?(list.isEmpty()?"EMPTY":"PRESENT"):"UNVERIFIED";
  }
  return new Rule(index,scopes,declared,global,consumers);
 }
 private static String state(Map<String,Object> document,String field){
  if(!document.containsKey(field))return "UNDECLARED";
  if(!(document.get(field) instanceof Boolean value))throw incomplete();
  return value?"DISABLED":"ENABLED";
 }
 private static String identity(Object field){
  if(!(field instanceof String s)||s.length()>128||!s.matches("[a-zA-Z0-9._:-]+"))throw incomplete();
  return s;
 }
 private static String label(Object field){return field instanceof String s&&s.length()<=253&&s.matches("[a-z0-9][a-z0-9._-]*")?s:"";}
 private static ApiException incomplete(){return new ApiException(503,"NATIVE_HTTP_PLUGIN_LIST_INCOMPLETE","无法读取完整的原生插件声明，不能据此判断没有插件或无需鉴权");}
}
