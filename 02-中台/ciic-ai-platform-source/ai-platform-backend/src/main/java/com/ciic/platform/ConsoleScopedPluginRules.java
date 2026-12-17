package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.GatewayInventory.map;
import static com.ciic.platform.CapabilityModels.*;

/** Edit the selected native scope in place while retaining rule order and other scopes. */
final class ConsoleScopedPluginRules {
 private static final List<String> SELECTORS=List.of("ingress","domain","service");
 private static final Set<String> SUPPORTED=Set.of("cors","request-block","ip-restriction","key-auth");
 private final GatewayConsoleOperations ops;
 private final ScopedGovernance exact;

 ConsoleScopedPluginRules(GatewayConsoleOperations ops){this.ops=ops;exact=new ScopedGovernance(ops);}
 String strictKind(Map<String,Object> plugin){return exact.kind(plugin);}

 boolean supports(Map<String,Object> plugin){
  if(!strictKind(plugin).isEmpty())return true;
  String name=ConsoleManagedPlugins.name(plugin);
  if(SUPPORTED.stream().noneMatch(type->name.equals(type)||name.startsWith(type+"-")||name.equals(type+".internal")))return false;
  if(name.startsWith("key-auth")&&!auth(plugin))return false;
  return !scoped(plugin).isEmpty();
 }

 boolean auth(Map<String,Object> plugin){return ConsoleManagedPlugins.name(plugin).equals(ops.inventory.connection.authPlugin);}

 private static List<?> nativeRules(Map<String,Object> plugin){
  var value=map(plugin.get("spec")).get("matchRules");
  return value instanceof List<?> rules?rules:List.of();
 }

 static Map<String,Object> selectors(Map<String,Object> rule){
  var conditions=new LinkedHashMap<String,Object>();
  for(String key:SELECTORS)if(rule.get(key) instanceof List<?> values&&!values.isEmpty())conditions.put(key,values);
  return conditions;
 }

 static boolean editableScope(Map<String,Object> rule){
  var conditions=selectors(rule);
  return (conditions.containsKey("domain")||conditions.containsKey("service")||
    conditions.get("ingress") instanceof List<?> routes&&routes.size()>1)
    &&conditions.values().stream().flatMap(x->((List<?>)x).stream()).noneMatch(x->x.toString().startsWith("platform-probe-"));
 }

 Map<String,Object> scoped(Map<String,Object> plugin){
  if(!strictKind(plugin).isEmpty())return exact.projection(plugin);
  var entries=new LinkedHashMap<String,Object>();
  var rules=nativeRules(plugin);
  for(int i=0;i<rules.size();i++){
   var row=map(rules.get(i));
   if(!editableScope(row))continue;
   var config=map(row.get("config"));
   Object settings=auth(plugin)?Map.of("allow",GatewayConsoleOperations.strings(config.get("allow"))):GatewaySafeView.value("configuration",config);
   entries.put("rule-"+i,Map.of("conditions",selectors(row),"enabled",!Boolean.TRUE.equals(row.get("configDisable")),"settings",settings));
  }
  return entries;
 }

 Map<String,Object> view(Map<String,Object> plugin,Map<String,Object> instance){
  var output=new LinkedHashMap<>(instance);
  var config=Map.of("scopedRules",scoped(plugin));
  output.put("configurations",config);output.put("rawConfigurations",encode(config));
  output.put("readOnly",false);output.put("configurationFormat","platform-scoped-rules-v1");
  output.put("configurationOrigin","MULTIPLE_SCOPES");output.put("scopedAuthorization",auth(plugin));
  var strictKind=strictKind(plugin);
  if(!strictKind.isEmpty()){output.put("strictScope",true);output.put("policyType",strictKind);}
  output.put("enabled",true);
  return output;
 }

 Map<String,Object> write(String actor,String name,Map<String,Object> input){
  ops.catalog.active(actor);
  if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","编辑作用范围需要平台管理员权限");
  var c=ops.catalog;String path=ops.writer.wasm+name;
  String operation=KeyVault.id("native");
  try(var lease=new NativeMutationLease(c.db,c.tx).acquire(operation)){
   var current=ConsoleSourceRetarget.read(ops,path);
   if(!supports(current)||!new ConsoleManagedPlugins(ops).version(current).equals(input.get("version"))){
    throw new ApiException(409,"VERSION_CONFLICT","作用范围或配置已变化，请刷新后编辑");
   }
   var document=ConsoleResourceConfigurations.settings(input.get("rawConfigurations"));
   var submitted=map(document.get("scopedRules"));var originals=scoped(current);
   if(!Set.of("scopedRules").equals(document.keySet())||!submitted.keySet().equals(originals.keySet()))throw invalid("请编辑现有范围的规则");
   String strict=strictKind(current);
   var normalized=new LinkedHashMap<>(submitted);
   if(!strict.isEmpty())normalized.replaceAll((key,row)->ScopedGovernance.form(strict,row));
   var changed=originals.keySet().stream().filter(key->!Objects.equals(originals.get(key),normalized.get(key))).toList();
   if(changed.isEmpty())return Map.of("state","SUCCEEDED","kind","UNCHANGED_SCOPED_CONFIGURATION");
   if(changed.size()!=1)throw invalid("每次保存一个作用范围");
   String selected=changed.getFirst();var form=map(normalized.get(selected));var prior=map(originals.get(selected));
   if(!strict.isEmpty()){
    lease.renew();
    ConsoleSourceRetarget.apply(ops,actor,operation,List.of(new ConsoleSourceRetarget.Change(
        path,current,exact.replaceRule(current,selected,form))));
    c.audit(actor,"gateway.plugin.scoped-rule.update",name);
    return ScopedGovernance.result(name,selected);
   }
   if(!prior.keySet().equals(form.keySet())||!(form.get("conditions") instanceof Map<?,?>)
      ||!(form.get("enabled") instanceof Boolean enabled)||!(form.get("settings") instanceof Map<?,?>))throw invalid("规则配置格式无效");
   if(!Objects.equals(prior.get("conditions"),form.get("conditions")))throw invalid("已有规则按原作用范围编辑其生效状态与配置");
   var replacement=ops.writer.copy(current);
   var nativeRow=map(nativeRules(replacement).get(Integer.parseInt(selected.substring(5))));
   var originalConfig=map(nativeRow.get("config"));
   var settings=map(form.get("settings"));
   if(auth(current))settings=authorization(originalConfig,settings,enabled,(Boolean)prior.get("enabled"));
   else{
    settings=map(ConsoleMaskedEdit.merge(originalConfig,settings));
    if(name.startsWith("ip-restriction"))NativeIpRestriction.validateNative(Map.of("enabled",enabled,"rawConfigurations",encode(settings)));
   }
   if(nativeRow.containsKey("configDisable")||enabled!=(Boolean)prior.get("enabled"))nativeRow.put("configDisable",!enabled);
   nativeRow.put("config",settings);
   lease.renew();
   ConsoleSourceRetarget.apply(ops,actor,operation,List.of(new ConsoleSourceRetarget.Change(path,current,replacement)));
   c.audit(actor,"gateway.plugin.scoped-rule.update",name);
   return Map.of("state","SUCCEEDED","kind","NATIVE_SCOPED_CONFIGURATION","operationId",operation);
  }
 }

 private Map<String,Object> authorization(Map<String,Object> original,Map<String,Object> submitted,boolean enabled,boolean previouslyEnabled){
  if(enabled!=previouslyEnabled||!submitted.keySet().equals(Set.of("allow"))||!(submitted.get("allow") instanceof List<?> raw)
     ||raw.isEmpty()||raw.size()>1000||raw.stream().anyMatch(x->!(x instanceof String)))throw invalid("鉴权范围仅允许修改已登记的授权名单");
  var allowed=new LinkedHashSet<>(GatewayConsoleOperations.strings(raw));
  if(allowed.size()!=raw.size())throw invalid("请保留有效的业务消费者");
  var old=new HashSet<>(GatewayConsoleOperations.strings(original.get("allow")));
  old.removeAll(allowed);
  if(old.stream().anyMatch(ConsoleScopedPluginRules::systemConsumer))throw invalid("系统内部授权保持原值");
  var added=new HashSet<>(allowed);added.removeAll(GatewayConsoleOperations.strings(original.get("allow")));
  if(added.stream().anyMatch(ConsoleScopedPluginRules::systemConsumer))throw invalid("系统内部授权保持原值");
  ConsoleNativeConsumerGuard.verifyNames(ops,added);
  var next=new LinkedHashMap<>(original);next.put("allow",List.copyOf(allowed));return next;
 }

 private static boolean systemConsumer(String name){return name.startsWith("platform-probe-")||name.startsWith("platform-trial-");}
}
