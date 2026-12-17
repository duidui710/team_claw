package com.ciic.platform;
import java.util.*;

/** Two shared observer resources use the existing encrypted intent/rollback journal. */
final class FourViewsNative {
 final CapabilityNativeAdapter n;
 FourViewsNative(CapabilityNativeAdapter n){this.n=n;}
 String observer(){return n.wasm+n.connection.capturePlugin+"-upstream";}
 Map<String,Object> require(String path){var resource=n.request(path,"GET",null);if(resource==null)throw new ApiException(503,"FOUR_VIEWS_UNCONFIGURED","四视角观察组件尚未部署");if(!n.connection.managedBy.equals(n.map(n.map(resource.get("metadata")).getOrDefault("labels",Map.of())).get("platform.ciic.com/managed-by")))throw new ApiException(409,"NATIVE_CAPTURE_OWNERSHIP_CONFLICT","四视角观察组件不属于平台");return resource;}
 void verify(){
  var client=require(n.wasm+n.connection.capturePlugin);var upstream=require(observer());var spec=n.map(client.get("spec"));var other=n.map(upstream.get("spec"));
  if(!Objects.equals(spec.get("url"),other.get("url")))throw new ApiException(503,"FOUR_VIEWS_ARTIFACT_MISMATCH","两端观察组件产物不一致");
  try{new TrialPluginArtifact().verify(n.nativeCaptureVerificationUrl(String.valueOf(spec.get("url"))),"four-views-buffer-v1,late-upstream-v1");}catch(ApiException e){throw new ApiException(503,"FOUR_VIEWS_ARTIFACT_INVALID","四视角组件固定产物验证未通过");}
 }
 void sync(Map<String,Object> job,Runnable lease){
  var client=require(n.wasm+n.connection.capturePlugin);var clientSpec=n.map(client.get("spec"));
  n.step(job,"capture-upstream",observer(),current->{require(observer());var target=n.copy(current);var spec=n.map(target.get("spec"));var config=n.copy(n.map(clientSpec.get("defaultConfig")));config.put("four_views",true);config.put("capture_role","upstream");config.put("accept_signed_scope",true);spec.put("url",clientSpec.get("url"));if(clientSpec.containsKey("sha256"))spec.put("sha256",clientSpec.get("sha256"));spec.put("defaultConfig",config);spec.put("defaultConfigDisable",false);spec.put("phase","UNSPECIFIED_PHASE");spec.put("priority",-100);spec.put("failStrategy","FAIL_OPEN");return target;},true,lease);
 }
}
