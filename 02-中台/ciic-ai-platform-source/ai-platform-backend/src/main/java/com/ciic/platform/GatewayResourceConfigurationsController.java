package com.ciic.platform;
import java.util.*;import org.springframework.http.ResponseEntity;import org.springframework.security.core.Authentication;import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/v1/platform/gateway/configurations") final class GatewayResourceConfigurationsController {
 final ConsoleResourceConfigurations configurations;GatewayResourceConfigurationsController(ConsoleResourceConfigurations configurations){this.configurations=configurations;}
 record Input(Map<String,Object> configuration){}
 record CreateInput(String name,Map<String,Object> configuration,String credential,
                    NativeAiProviderAccess.AddressMode addressMode,CapabilityModels.AuthMode authMode,
                    String trialCredential,String displayName){}
 record ScopeRuleInput(String policy,String name,Map<String,Object> conditions,Boolean enabled,Map<String,Object> settings){}
 @GetMapping("/shared-rules/route")
 ResponseEntity<?> matchingSharedRules(Authentication actor,@RequestParam String target){
  return data(new ScopedGovernance(configurations.ops).matching(actor.getName(),target));
 }
 @PostMapping("/shared-rules")
 ResponseEntity<?> createSharedRule(Authentication actor,@RequestHeader(value="Idempotency-Key",required=false)String key,
                                    @RequestBody ScopeRuleInput input){
  return data(new ScopedGovernance(configurations.ops).create(actor.getName(),input.policy(),input.name(),input.conditions(),
      input.enabled(),input.settings(),key));
 }
 ResponseEntity<?> data(Object value){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",value));}
 @GetMapping("/capability-plugins") ResponseEntity<?> capabilityPlugins(Authentication actor,@RequestParam String capability,@RequestParam(defaultValue="") String iface){
  return data(new MarketRoutePluginDirectory(configurations).read(actor.getName(),capability,iface));
 }
 record MarketPluginInput(Object configuration,Integer probeExpectedStatus){}
 @GetMapping("/capability-plugins/{name}/policy") ResponseEntity<?> capabilityPolicy(Authentication actor,@PathVariable String name,@RequestParam String capability,@RequestParam String iface){
  return data(new MarketRoutePolicy(configurations).read(actor.getName(),capability,iface,name));
 }
 @PutMapping("/capability-plugins/{name}/policy") ResponseEntity<?> capabilityPolicySave(Authentication actor,@PathVariable String name,@RequestParam String capability,@RequestParam String iface,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody MarketPluginInput input){
  return data(new MarketRoutePolicy(configurations).save(actor.getName(),capability,iface,name,version,idem,input.configuration(),input.probeExpectedStatus()));
 }
 @GetMapping("/capability-plugins/{name}/configuration") ResponseEntity<?> capabilityPluginConfiguration(Authentication actor,@PathVariable String name,@RequestParam String capability,@RequestParam String iface){
  return data(new MarketRoutePluginDirectory(configurations).nativeConfiguration(actor.getName(),capability,iface,name));
 }
 @PutMapping("/capability-plugins/{name}/configuration") ResponseEntity<?> capabilityPluginSave(Authentication actor,@PathVariable String name,@RequestParam String capability,@RequestParam String iface,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Input input){
  return data(new MarketRoutePluginDirectory(configurations).saveNative(actor.getName(),capability,iface,name,version,idem,input.configuration()));
 }
 @GetMapping("/system") ResponseEntity<?> system(Authentication actor){return data(new ConsoleSystemConfiguration(configurations.ops).read(actor.getName()));}
 @PutMapping("/system") ResponseEntity<?> systemWrite(Authentication actor,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Input input){return data(new ConsoleSystemConfiguration(configurations.ops).write(actor.getName(),version,idem,input.configuration()));}
 @GetMapping("/services") ResponseEntity<?> services(Authentication actor){return data(configurations.services(actor.getName()));}
 @GetMapping("/business/request-block") ResponseEntity<?> requestBlock(Authentication actor,@RequestParam String target){return data(configurations.requestBlockRead(actor.getName(),target));}
 @PutMapping("/business/request-block") ResponseEntity<?> requestBlockWrite(Authentication actor,@RequestParam String target,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Input input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return data(configurations.requestBlockUpdate(actor.getName(),target,version,idem,input.configuration()));}
 @GetMapping("/business/ip-restriction") ResponseEntity<?> ipRestriction(Authentication actor,@RequestParam String target){return data(configurations.ipRestrictionRead(actor.getName(),target));}
 @PutMapping("/business/ip-restriction") ResponseEntity<?> ipRestrictionWrite(Authentication actor,@RequestParam String target,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Input input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return data(configurations.ipRestrictionUpdate(actor.getName(),target,version,idem,input.configuration()));}
 @GetMapping("/business/cors") ResponseEntity<?> cors(Authentication actor,@RequestParam String target){return data(configurations.corsRead(actor.getName(),target));}
 @PutMapping("/business/cors") ResponseEntity<?> corsWrite(Authentication actor,@RequestParam String target,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Input input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return data(configurations.corsUpdate(actor.getName(),target,version,idem,input.configuration()));}
 @GetMapping("/plugins/{name}/form") ResponseEntity<?> pluginForm(Authentication actor,@PathVariable String name){return data(configurations.pluginForm(actor.getName(),name));}
 static String marketKind(String kind,boolean write){
  if("certificates".equals(kind)||write&&"domains".equals(kind))
   throw new ApiException(403,"GATEWAY_ONLY_CONFIGURATION","域名 HTTPS 和证书请由超级管理员在 Higress 配置");
  return kind;
 }
 @GetMapping("/{kind}") ResponseEntity<?> list(Authentication actor,@PathVariable String kind,@RequestParam(defaultValue="GLOBAL")String scope,@RequestParam(defaultValue="")String target){return data(configurations.list(actor.getName(),marketKind(kind,false),scope,target));}
 @GetMapping("/{kind}/{name}") ResponseEntity<?> read(Authentication actor,@PathVariable String kind,@PathVariable String name,@RequestParam(defaultValue="GLOBAL")String scope,@RequestParam(defaultValue="")String target){return data(configurations.read(actor.getName(),marketKind(kind,false),scope,target,name));}
 @PutMapping("/{kind}/{name}") ResponseEntity<?> write(Authentication actor,@PathVariable String kind,@PathVariable String name,@RequestParam(defaultValue="GLOBAL")String scope,@RequestParam(defaultValue="")String target,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Input input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return data(configurations.update(actor.getName(),marketKind(kind,true),scope,target,name,version,idem,input.configuration()));}
 @GetMapping("/{kind}/_template") ResponseEntity<?> template(Authentication actor,@PathVariable String kind){return data(configurations.template(actor.getName(),marketKind(kind,true)));}
 record MarketModelInput(String name,String url,NativeAiProviderAccess.AddressMode addressMode,CapabilityModels.AuthMode authMode,String credential){}
 @PostMapping("/market-model-services") ResponseEntity<?> createMarketModel(Authentication actor,
   @RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody MarketModelInput input){
  return data(configurations.createMarketModel(actor.getName(),idem,input.name(),input.url(),input.addressMode(),input.authMode(),input.credential()));
 }
 @PostMapping("/{kind}") ResponseEntity<?> create(Authentication actor,@PathVariable String kind,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody CreateInput input){return data(configurations.create(actor.getName(),marketKind(kind,true),idem,input.name(),input.configuration(),input.credential(),input.addressMode(),input.authMode(),input.trialCredential(),input.displayName()));}
 @DeleteMapping("/{kind}/{name}") ResponseEntity<?> delete(Authentication actor,@PathVariable String kind,@PathVariable String name,@RequestParam(defaultValue="GLOBAL")String scope,@RequestParam(defaultValue="")String target,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return data(configurations.delete(actor.getName(),marketKind(kind,true),scope,target,name,version,idem));}

}
