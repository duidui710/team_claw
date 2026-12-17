package com.ciic.platform;

import java.util.*;

/** Checks the stock Console's domain declaration against the Ingress TLS references. No Secret read. */
final class NativeIngressDomainBindings {
 private NativeIngressDomainBindings(){}
 private static final String SSL_REDIRECT="higress.io/ssl-redirect";

 @FunctionalInterface interface Read { Map<String,Object> get(String name)throws Exception; }
 record Domain(String host,String name,String uid,String resourceVersion,String enableHttps,String certificate){ }

 static Map<String,Object> read(String name,String uid,String version,String gateway,String namespace,String ingressClass,
                               Read ingresses,Read configMaps)throws Exception{
  NativeIngressPreview.requireName(name);
  if(uid==null||version==null)throw CapabilityModels.invalid("请先预览并选定原生路由的身份和版本");
  var route=ingresses.get(name);
  var preview=selected(route,name,uid,version,gateway,namespace,ingressClass);
  var spec=GatewayInventory.map(route.get("spec"));
  // Hostless/custom catch-all routing is not evidence for any particular Console domain declaration.
  if(Objects.toString(preview.get("ingressClass"),"").isBlank()||spec.containsKey("defaultBackend")||
      !(spec.get("rules") instanceof List<?> rules)||rules.isEmpty()||rules.size()>8)throw incomplete();
  var hosts=new LinkedHashSet<String>();
  for(var raw:rules){
   var rule=GatewayInventory.map(raw);
   if(!(rule.get("host") instanceof String host)||!hostName(host)||!hosts.add(host)||
       !(GatewayInventory.map(rule.get("http")).get("paths") instanceof List<?> paths)||paths.isEmpty())throw incomplete();
  }
  var domains=new ArrayList<Domain>();
  for(String host:hosts)domains.add(domain(host,namespace,configMaps));
  // Check a bounded, repeatable snapshot before reporting any declaration as matching the route.
  for(var before:domains.reversed())if(!before.equals(domain(before.host(),namespace,configMaps)))throw changed();
  selected(ingresses.get(name),name,uid,version,gateway,namespace,ingressClass);
  requireMatchingTls(route,spec,domains);
  var declared=domains.stream().map(d->Map.of("host",d.host(),"name",d.name(),"uid",d.uid(),"resourceVersion",d.resourceVersion(),
      "enableHttps",d.enableHttps(),"certificateReference",d.certificate())).toList();
  return Map.of("identity",preview.get("identity"),"domains",declared,"readOnly",true);
 }

 private static Map<String,Object> selected(Map<String,Object> route,String name,String uid,String version,String gateway,String ns,String ingressClass){
  return NativeIngressPreview.requireSelection(NativeIngressPreview.view(route,gateway,ns,ingressClass,name),uid,version);
 }

 private static Domain domain(String host,String ns,Read configMaps)throws Exception{
  String name="domain-"+(host.startsWith("*.")?"wildcard"+host.substring(1):host);
  if(!dnsName(name))throw incomplete();
  var doc=configMaps.get(name);
  if(doc==null)throw incomplete();
  var meta=GatewayInventory.map(doc.get("metadata"));
  var data=GatewayInventory.map(doc.get("data"));
  if(!"v1".equals(doc.get("apiVersion"))||!"ConfigMap".equals(doc.get("kind"))||!name.equals(meta.get("name"))||!ns.equals(meta.get("namespace"))||
      meta.get("deletionTimestamp")!=null||!"domain".equals(GatewayInventory.map(meta.get("labels")).get("higress.io/config-map-type"))||
      !(meta.get("uid") instanceof String uid)||uid.isBlank()||uid.length()>128||
      !(meta.get("resourceVersion") instanceof String version)||version.isBlank()||version.length()>128||
      !data.keySet().equals(Set.of("domain","enableHttps","cert"))||!host.equals(data.get("domain"))||
      !(data.get("enableHttps") instanceof String https)||!Set.of("off","on","force").contains(https)||
      !(data.get("cert") instanceof String cert)||!(https.equals("off")?cert.isEmpty():dnsName(cert)))throw incomplete();
  return new Domain(host,name,uid,version,https,cert);
 }

 private static void requireMatchingTls(Map<String,Object> route,Map<String,Object> spec,List<Domain> domains){
  String mode=domains.getFirst().enableHttps();
  if(domains.stream().anyMatch(d->!mode.equals(d.enableHttps())))throw drift();
  var annotations=GatewayInventory.map(GatewayInventory.map(route.get("metadata")).get("annotations"));
  Object redirect=annotations.getOrDefault(SSL_REDIRECT,"false");
  if(!Objects.equals(redirect,mode.equals("force")?"true":"false")||annotations.keySet().stream().anyMatch(
      k->!SSL_REDIRECT.equals(k)&&(k.endsWith("/ssl-redirect")||k.endsWith("/force-ssl-redirect"))))throw drift();
  var expected=new HashMap<String,String>();
  domains.stream().filter(d->!d.certificate().isEmpty()).forEach(d->expected.put(d.host(),d.certificate()));
  if(!(spec.getOrDefault("tls",List.of()) instanceof List<?> tls)||tls.size()>domains.size())throw drift();
  for(var raw:tls){
   var entry=GatewayInventory.map(raw);
   if(!entry.keySet().equals(Set.of("hosts","secretName"))||!(entry.get("hosts") instanceof List<?> names)||names.isEmpty())throw drift();
   for(Object host:names){
    if(!(host instanceof String h)||!expected.containsKey(h)||!expected.remove(h).equals(entry.get("secretName")))throw drift();
   }
  }
  if(!expected.isEmpty())throw drift();
 }
 private static boolean hostName(String host){return dnsName(host.startsWith("*.")?host.substring(2):host);}
 private static boolean dnsName(String name){return name.length()<=253&&Arrays.stream(name.split("\\.",-1)).allMatch(
     label->label.length()<=63&&label.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"));}
 private static ApiException incomplete(){return new ApiException(409,"NATIVE_HTTP_DOMAIN_UNVERIFIED","无法完整核对显式域名及声明，请确认原版域名和市场机器读取权限；不能将未知状态当作关闭 HTTPS");}
 private static ApiException changed(){return new ApiException(409,"NATIVE_HTTP_DOMAIN_CHANGED","读取时原生域名声明已变化，请重新预览和核对");}
 private static ApiException drift(){return new ApiException(409,"NATIVE_HTTP_TLS_MISMATCH","原生域名声明与路由里的 TLS 或跳转配置未对上，请在原版 Higress 核对");}
}
