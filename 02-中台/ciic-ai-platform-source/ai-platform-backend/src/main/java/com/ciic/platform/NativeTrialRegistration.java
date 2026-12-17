package com.ciic.platform;

import java.util.List;
import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;

/** Registers a trial-only source revision. Formal route and authorization stay in Higress. */
@Service
final class NativeTrialRegistration {
 private final MarketCapabilities market;
 private final CapabilityCatalog catalog;

 NativeTrialRegistration(MarketCapabilities market,CapabilityCatalog catalog){
  this.market=market;this.catalog=catalog;
 }

 MarketCapabilities.NativeTrialSource current(String actor,String cap,String iface){
  return MarketCapabilities.nativeId(cap)?market.nativeTrialSource(actor,cap,iface):null;
 }

 String revision(MarketCapabilities.NativeTrialSource source){
  var ref=source.reference();
  return "native_trial_"+catalog.vault.fingerprint(ref.id()+":"+ref.uid()).substring(0,32);
 }

 /** Called within the policy write transaction, never on a catalog read. */
 void register(String actor,MarketCapabilities.NativeTrialSource source){
  if(source==null)return;
  if(!catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","已有能力的试用由平台管理员配置");
  var ref=source.reference();
  NativeCaptureIdentity.register(catalog,ref,actor);
  var capability=catalog.owned(actor,ref.id(),true);
  String revision=revision(source);
  Object existing=capability.get("active_revision_id");
  if(revision.equals(existing))return;
  if(existing!=null)throw new ApiException(409,"NATIVE_IDENTITY_CHANGED","当前接口的试用配置无法确认，请重新核对");
  String snapshot=encode(new Snapshot(List.of(source.declaration())));
  catalog.db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json,config_digest) VALUES(?,?,1,'RELEASED',?,?)",
   revision,ref.id(),snapshot,catalog.vault.fingerprint(snapshot));
  catalog.db.update("UPDATE capability SET active_revision_id=? WHERE id=?",revision,ref.id());
 }
}
