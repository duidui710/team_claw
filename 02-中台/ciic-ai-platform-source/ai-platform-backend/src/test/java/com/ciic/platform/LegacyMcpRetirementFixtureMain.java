package com.ciic.platform;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** Isolated fixture subprocess. All credentials and protocol targets stay in memory; stdout is a token channel. */
final class LegacyMcpRetirementFixtureMain {
 private LegacyMcpRetirementFixtureMain() {}
 public static void main(String[] args) throws Exception {
  try(var input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8))){
   var config=JsonMapper.builder().build().readTree(input.readLine());
   if(config.path("origins").size()!=2)throw new IllegalArgumentException();
   var readiness=new LegacyMcpReadiness(NativeGatewayConnection.client(
    NativeGatewayConnection.trust(config.path("caFile").asText())),Duration.ofSeconds(4));
   String prefix=config.path("mount").asText(),key=config.path("key").asText(),revision=config.path("revision").asText();
   URI first=URI.create(config.path("origins").get(0).asText()),second=URI.create(config.path("origins").get(1).asText());
   if(first.equals(second))throw new IllegalArgumentException();
   if(args.length==1&&"observer".equals(args[0])){
    var observer=new LegacyMcpRouteObserver(true,"legacy-isolation","higress-boundary","https://native.invalid",first.toString(),
      config.path("observerOrigin").asText(),config.path("observerCaFile").asText(),config.path("observerTokenFile").asText());
    var preview=new LegacyMcpRoute(prefix,"/legacy","/sse");
    try{
     var instances=observer.requireAbsent(new LegacyMcpReplicaGate.Approved(List.of(first,second),preview,preview),()->{});
     if(instances.size()!=2)throw new IllegalArgumentException();
     System.out.println("ABSENT");
    }catch(ApiException e){
     if(!"LEGACY_MCP_PREVIEW_STILL_LOADED".equals(e.code))throw e;
     System.out.println("LOADED");
    }
    return;
   }
   if(args.length==1&&"entry-absent".equals(args[0])){
    readiness.verifyEntryAbsent(first,prefix,"/sse",key);
    readiness.verifyEntryAbsent(second,prefix,"/sse",key);
    System.out.println("ABSENT");System.out.flush();
    return;
   }
   if(args.length!=0)throw new IllegalArgumentException();
   try(var a=readiness.prepareRetirement(first,prefix,"/sse",key,revision);
       var b=readiness.prepareRetirement(second,prefix,"/sse",key,revision)){
    System.out.println("READY");System.out.flush();
    if(!"VERIFY".equals(input.readLine()))throw new IllegalArgumentException();
    LegacyMcpStageReadiness.awaitWithdrawal(a,()->{});
    LegacyMcpStageReadiness.awaitWithdrawal(b,()->{});
   }
   System.out.println("VERIFIED");System.out.flush();
  }catch(Exception unavailable){
   // Errors may wrap network details. Return only a fixed token to the fixture driver.
   System.out.println("FAILED");System.out.flush();
   System.exit(1);
  }
 }
}
