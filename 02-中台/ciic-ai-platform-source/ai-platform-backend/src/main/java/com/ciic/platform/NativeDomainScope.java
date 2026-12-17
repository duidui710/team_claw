package com.ciic.platform;

import java.util.*;

/** A deliberately narrow case: single-route rules precede simple domain rules. */
final class NativeDomainScope {
 private NativeDomainScope(){}

 static boolean supports(List<?> rules,Collection<String> targets){
  if(rules==null||targets==null||targets.isEmpty()||new HashSet<>(targets).size()!=targets.size())return false;
  var found=new HashSet<String>();var seenSelectors=new HashSet<String>();boolean domains=false;
  for(Object raw:rules){
   if(!(raw instanceof Map<?,?>))return false;var rule=GatewayInventory.map(raw);
   if(!Set.of("ingress","domain","config","configDisable").containsAll(rule.keySet()))return false;
   if(rule.containsKey("configDisable")&&!(rule.get("configDisable") instanceof Boolean))return false;
   if(!(rule.get("config") instanceof Map<?,?>))return false;
   if(rule.containsKey("ingress")&&(!(rule.get("ingress") instanceof List<?> values)||values.stream().anyMatch(x->!(x instanceof String))))return false;
   if(rule.containsKey("domain")&&(!(rule.get("domain") instanceof List<?> values)||values.stream().anyMatch(x->!(x instanceof String))))return false;
   var ingress=GatewayConsoleOperations.strings(rule.get("ingress"));var domain=GatewayConsoleOperations.strings(rule.get("domain"));
   if((ingress.size()==1)==(domain.size()==1)||ingress.size()>1||domain.size()>1)return false;
   String selector=ingress.isEmpty()?domain.getFirst():ingress.getFirst();if(selector.isBlank())return false;
   if(!seenSelectors.add((ingress.isEmpty()?"domain:":"ingress:")+selector))return false;
   if(!ingress.isEmpty()){
    if(domains)return false;
    if(targets.contains(selector)){
     if(!Boolean.FALSE.equals(rule.get("configDisable")))return false;
     Object allow=GatewayInventory.map(rule.get("config")).get("allow");
     if(!(allow instanceof List<?> values)||values.isEmpty()||values.stream().anyMatch(x->!(x instanceof String s)||s.isBlank())||new HashSet<>(values).size()!=values.size())return false;
     found.add(selector);
    }
   }else{
    domains=true;
   }
  }
  return domains&&found.containsAll(targets);
 }
}
