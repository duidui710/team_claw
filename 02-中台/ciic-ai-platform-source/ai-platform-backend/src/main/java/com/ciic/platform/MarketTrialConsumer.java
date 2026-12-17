package com.ciic.platform;

/** Browser trial identity. Never use it for a route which forwards caller credentials. */
final class MarketTrialConsumer {
 static final String NAME="platform-market-trial";
 private MarketTrialConsumer(){}
 static String key(CapabilityCatalog catalog){return catalog.vault.fingerprint("higress/market-trial/v1");}
 static boolean allowed(CapabilityCatalog catalog,CapabilityModels.Interface route){
  if(route.upstreamId()==null&&route.aiRouting()==null)return false;
  var upstreams=CapabilityModels.upstreamIds(route);
  if(upstreams.isEmpty())return false;
  var placeholders=String.join(",",java.util.Collections.nCopies(upstreams.size(),"?"));
  return upstreams.size()==catalog.db.queryForObject(
    "SELECT COUNT(*) FROM upstream WHERE auth_mode IN ('GATEWAY_ONLY','FIXED_UPSTREAM_CREDENTIAL') AND id IN ("+placeholders+")",
    Integer.class,upstreams.toArray());
 }
 record Identity(String consumer,String key){}
 static Identity formal(CapabilityCatalog catalog,CapabilityModels.Interface route){
  if(!PublishedTrial.eligible(route))return null;
  if(allowed(catalog,route))return new Identity(NAME,key(catalog));
  var upstreams=CapabilityModels.upstreamIds(route);
  if(upstreams.size()!=1)return null;
  String token=NativeServiceCredentials.forUpstream(catalog,upstreams.getFirst());
  return token==null?null:new Identity(NativeServiceCredentials.name(catalog,token),token);
 }
}
