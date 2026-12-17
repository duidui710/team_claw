package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/** Register the market identity on startup, independently of route publication. */
@Component
final class MarketTrialConsumerBootstrap implements SmartInitializingSingleton {
 private final GatewayConsoleOperations ops;

 MarketTrialConsumerBootstrap(GatewayConsoleOperations ops){this.ops=ops;}

 @Override public void afterSingletonsInstantiated(){
  if(!ops.nativeConsumerMachine())return;
  var store=new NativeConsumerStore(ops);
  String token=MarketTrialConsumer.key(ops.catalog);
  for(int attempt=0;;attempt++){
   var before=store.read();
   try{
    store.save(before,registration(before,token));
    LoggerFactory.getLogger(MarketTrialConsumerBootstrap.class).info("Market trial consumer registered");
    return;
   }catch(ApiException e){
    if(attempt>=3||!"NATIVE_VERSION_CONFLICT".equals(e.code))throw e;
   }
  }
 }

 static Map<String,Object> registration(NativeConsumerStore.Snapshot before,String token){
  String name=MarketTrialConsumer.NAME;
  var current=before.entry(name);
  if(!current.isEmpty()){
   if(!NativeServiceCredentials.consumer(name,token).equals(current))
    throw new ApiException(409,"MARKET_TRIAL_CONSUMER_CONFLICT","网关已存在同名市场试用消费者，配置不一致");
   return before.resource;
  }
  if(!Boolean.FALSE.equals(before.defaults.get("global_auth"))||grantsOnRegistration(before.defaults))throw scopeConflict();
  for(var rule:NativeConsumerStore.list(before.spec,"matchRules")){
   var config=NativeConsumerStore.object(GatewayInventory.map(rule),"config");
   if(grantsOnRegistration(config))throw scopeConflict();
  }
  // Adds only a registry entry; existing allow lists and match rules are never rewritten.
  return before.change(name,"POST",Map.of("credentials",List.of(Map.of("source","BEARER","values",List.of(token)))));
 }

 private static boolean grantsOnRegistration(Map<String,Object> config){
  return (config.containsKey("global_auth")&&!Boolean.FALSE.equals(config.get("global_auth")))
    ||NativeConsumerStore.list(config,"allow").contains(MarketTrialConsumer.NAME);
 }

 private static ApiException scopeConflict(){
  return new ApiException(409,"MARKET_TRIAL_CONSUMER_SCOPE_CONFLICT","登记市场试用消费者会自动获得现有访问权限，请先核对网关授权");
 }
}
