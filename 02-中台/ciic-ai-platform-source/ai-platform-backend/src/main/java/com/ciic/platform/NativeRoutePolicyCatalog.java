package com.ciic.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.ciic.platform.GatewayInventory.map;

/** Installation descriptors verified against the official 2.2.5 plugin catalog.
 *  Used only for first installation; existing resources keep their native version and settings.
 */
final class NativeRoutePolicyCatalog {
 private static final String REGISTRY="oci://higress-registry.cn-hangzhou.cr.aliyuncs.com/plugins/";
 private static final Map<String,Descriptor> POLICIES=Map.of(
   "cors",new Descriptor("2.0.4","AUTHZ",340,"跨域资源共享"),
   "ip-restriction",new Descriptor("2.0.3","AUTHN",210,"IP 限制"),
   "request-block",new Descriptor("2.0.0","AUTHZ",320,"请求屏蔽"));

 static Map<String,Object> definition(String plugin,String namespace){
  var p=POLICIES.get(plugin);
  if(p==null)throw new IllegalArgumentException("Unknown business plugin");
  return Map.of("apiVersion","extensions.higress.io/v1alpha1","kind","WasmPlugin","metadata",Map.of(
    "name",plugin+"-"+p.version(),"namespace",namespace,
    "labels",Map.of("higress.io/resource-definer","higress","higress.io/wasm-plugin-built-in","true",
      "higress.io/wasm-plugin-name",plugin,"higress.io/wasm-plugin-version",p.version(),"higress.io/wasm-plugin-category","security"),
    "annotations",Map.of("higress.io/wasm-plugin-title",p.title())),
   "spec",Map.of("url",REGISTRY+plugin+":"+p.version(),"phase",p.phase(),"priority",p.priority(),
     "imagePullPolicy","UNSPECIFIED_POLICY","failStrategy","FAIL_OPEN","defaultConfigDisable",true));
 }
 static Optional<String> pluginForFirstInstallName(String name){
  return POLICIES.entrySet().stream().filter(e->(e.getKey()+"-"+e.getValue().version()).equals(name)).map(Map.Entry::getKey).findFirst();
 }

 /** Only a pinned built-in with one exact Ingress rule may cross the collection POST boundary. */
 static boolean permitsFirstInstall(String plugin,String namespace,Map<String,Object> requested){
  var skeleton=new LinkedHashMap<>(requested);var spec=new LinkedHashMap<>(map(requested.get("spec")));
  Object rules=spec.remove("matchRules");skeleton.put("spec",spec);
  if(!definition(plugin,namespace).equals(skeleton)||!(rules instanceof List<?> rows)||rows.size()!=1)return false;
  var rule=map(rows.getFirst());
  return rule.keySet().equals(Set.of("ingress","configDisable","config"))&&rule.get("configDisable") instanceof Boolean&&
     rule.get("config") instanceof Map<?,?>&&rule.get("ingress") instanceof List<?> names&&names.size()==1&&
     names.getFirst() instanceof String name&&NativeGatewayConnection.dns(name);
 }
 private record Descriptor(String version,String phase,int priority,String title){}
 private NativeRoutePolicyCatalog(){}
}
