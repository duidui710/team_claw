package com.ciic.platform;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;

/** Operator-approved read-only request through the same signed route as a webpage trial. */
final class TrialUpstreamKeyCheck {
 static final String PROBE_USER="platform-trial-key-verification";
 private static final JsonMapper JSON=JsonMapper.builder().build();
 private final CapabilityNativeAdapter nativeApi;

 TrialUpstreamKeyCheck(CapabilityNativeAdapter nativeApi){this.nativeApi=nativeApi;}

 static Probe requestFor(CapabilityCatalog catalog,String operationId){
  var target=target(catalog,operationId);
  if(target.get("key_check_json") instanceof String configured)
   return JSON.readValue(configured,Probe.class);
  var trial=JSON.readValue(target.get("snapshot_json").toString(),Map.class);
  var formal=decode(target.get("formal_snapshot").toString()).interfaces().stream()
      .filter(i->i.interfaceId().equals(target.get("interface_id"))).findFirst().orElseThrow();
  if(!Boolean.FALSE.equals(trial.get("sideEffect"))||formal.restMcp()!=null||formal.upstreamPath()==null
      ||!formal.upstreamPath().equals(trial.get("upstreamPath")))
   throw new ApiException(422,"TRIAL_KEY_CHECK_REQUIRED","请先在当前接口的「试用配置」保存无副作用的联调 Key 校验请求。");
  validateProbe(formal.probe());
  return formal.probe();
 }

 private static Map<String,Object> target(CapabilityCatalog catalog,String operationId){
  return catalog.db.queryForMap("""
      SELECT t.*,r.snapshot_json AS formal_snapshot,j.encrypted_context
      FROM trial_gateway_preparation p
      JOIN trial_gateway_revision t ON t.id=p.revision_id
      JOIN capability_revision r ON r.id=t.capability_revision_id
      JOIN capability_job j ON j.id=p.operation_id AND j.state='SUCCEEDED'
      WHERE p.operation_id=?
      """,operationId);
 }

 void verify(String operationId,String candidate){
  var target=target(nativeApi.catalog,operationId);
  var probe=requestFor(nativeApi.catalog,operationId);
  var cfg=JSON.readValue(target.get("snapshot_json").toString(),Map.class);
  var context=GatewayInventory.map(ConsoleRouteOptions.decodeObject(nativeApi.catalog.vault.decrypt(target.get("encrypted_context").toString(),operationId)));
  String path=Objects.toString(context.get("trialPath"),"/_platform_trial/"+target.get("id"));
  String revision=target.get("capability_revision_id").toString();
  var protocol=CapturePlans.Protocol.valueOf(cfg.get("protocol").toString());
  Instant now=Instant.now().truncatedTo(ChronoUnit.MILLIS);
  var probeIdentity=new TrialPermissions.Admission(KeyVault.id("call"),now.toString(),"internal-key-check",PROBE_USER,
      target.get("capability_id").toString(),target.get("interface_id").toString(),revision,path,protocol,4096);
  var signed=new TrialGatewayContext(context.get("signingKey").toString()).headers(probeIdentity,path,probe.method(),"",now);
  var request=HttpRequest.newBuilder(URI.create(nativeApi.connection.gateway+path)).timeout(Duration.ofSeconds(8))
      .header("Authorization","Bearer "+candidate).header("Content-Type","application/json")
      .header("Accept","application/json, text/event-stream");
  signed.forEach(request::header);
  try{
   var response=nativeApi.connection.business.send(request.method(probe.method(),HttpRequest.BodyPublishers.ofString(probe.body())).build(),
       HttpResponse.BodyHandlers.ofInputStream());
   try(var ignored=response.body()){
    verifyResponse(response.statusCode(),response.headers(),revision,probe.expectedStatus());
   }
  }catch(InterruptedException e){
   Thread.currentThread().interrupt();
   throw interrupted();
  }catch(IOException e){
   throw new ApiException(503,"TRIAL_UPSTREAM_UNAVAILABLE","上游联调 Key 校验请求未完成");
  }
 }

 static void verifyResponse(int status,HttpHeaders headers,String revision,int expectedStatus){
  if(!revision.equals(headers.firstValue("X-Platform-Revision").orElse(null))
      ||headers.firstValueAsLong("X-Envoy-Upstream-Service-Time").orElse(-1)<0)
   throw new ApiException(503,"TRIAL_UPSTREAM_UNCONFIRMED","未能确认校验请求已由当前试用上游响应");
  if(status!=expectedStatus)
   throw new ApiException(422,"TRIAL_UPSTREAM_HTTP_"+status,"上游联调 Key 校验返回 HTTP "+status);
 }

 static ApiException interrupted(){
  return new ApiException(503,"TRIAL_UPSTREAM_CHECK_INTERRUPTED","上游校验中断，当前联调 Key 继续使用");
 }
}
