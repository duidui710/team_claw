package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;

/** Immutable control-plane target drafts; no native write or readiness is implied. */
@Service
public final class TrialGatewayConfiguration {
 @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) public record Input(String upstreamId,String upstreamPath,String upstreamModel){public Input(String upstreamId,String upstreamPath){this(upstreamId,upstreamPath,null);}}
 @org.springframework.beans.factory.annotation.Value("${platform.trial.enabled:false}") boolean trialEnabled;
 @org.springframework.beans.factory.annotation.Autowired NativeTrialRegistration nativeTrials;
 final CapabilityCatalog catalog;final JdbcTemplate db;
 TrialGatewayConfiguration(CapabilityCatalog catalog,JdbcTemplate db){this.catalog=catalog;this.db=db;}
 public Map<String,Object> configure(String actor,String cap,String iface,long version,String idem,Input input){
  if(cap==null||iface==null||!cap.matches("[A-Za-z0-9_-]{1,64}")||!iface.matches("[A-Za-z0-9_-]{1,64}")||input==null||input.upstreamId()==null||input.upstreamId().isBlank()||input.upstreamId().length()>64)throw invalid("请选择试用服务");
  requireCurrentNative(actor,cap,iface);
  String digest=catalog.vault.fingerprint(encode(input.upstreamModel()==null?Arrays.asList(cap,iface,input.upstreamId(),input.upstreamPath()):Arrays.asList(cap,iface,input.upstreamId(),input.upstreamPath(),input.upstreamModel())));
  return catalog.tx.execute(s->{
   catalog.actorLock(actor);var c=catalog.owned(actor,cap,true);String route="trial.gateway.configure:"+iface;
   String old=catalog.replay(actor,route,idem,digest);if(old!=null)return revision(actor,cap,iface,old);
   catalog.expected(c,version);catalog.idle(c);
   if(!"PUBLISHED".equals(c.get("status"))||c.get("active_revision_id")==null)throw new ApiException(409,"TRIAL_CAPABILITY_UNAVAILABLE","试用目标需稳定发布版本");
   var snapshot=decode(db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,c.get("active_revision_id")));
   var i=snapshot.interfaces().stream().filter(x->Objects.equals(x.interfaceId(),iface)).findFirst().orElseThrow(()->new ApiException(404,"NOT_FOUND","接口不存在"));
   if(!MarketCapabilities.nativeId(cap)&&PublishedTrial.hasRoute(catalog,cap,i))throw PublishedTrial.separateSetupRemoved();
   if(i.aiRouting()!=null){if(input.upstreamModel()==null||input.upstreamModel().isBlank()||input.upstreamModel().length()>128||input.upstreamModel().chars().anyMatch(v->v<32||v==127))throw invalid("模型部署池试用必须声明实际目标model");}else if(input.upstreamModel()!=null)throw invalid("实际目标model字段仅用于模型部署池试用");
   McpRestNative.requireSharedUpstream(i);
   if(McpRestNative.perToolPaths(i.restMcp())){
    if(input.upstreamPath()!=null)throw invalid("试用沿用各个 MCP 工具的 HTTP 路径，不可设置统一上游路径");
   }else new CapturePlans().preview(List.of(new CapturePlans.Binding(iface,input.upstreamPath(),i.protocol())));
   catalog.lockSelectableUpstream(input.upstreamId());
   var upstream=catalog.capabilityUpstream(actor,cap,input.upstreamId());
   NativeAiProviderAccess.validateTarget(upstream,i.protocol(),input.upstreamPath());
   if(AuthMode.PASS_THROUGH.name().equals(upstream.get("authMode"))&&NativeServiceCredentials.forUpstream(catalog,input.upstreamId())==null)
    throw invalid("透传试用服务需要登记上游签发的联调 Key");
   var policies=db.queryForList("SELECT version,side_effect,ttl_seconds,max_request_bytes FROM interface_trial_policy WHERE capability_id=? AND interface_id=? AND revision_id=?",cap,iface,c.get("active_revision_id"));
   if(policies.isEmpty())throw new ApiException(409,"TRIAL_POLICY_REQUIRED","请先声明当前接口试用策略");
   if(i.aiRouting()!=null){String encrypted=db.queryForObject("SELECT encrypted_credential FROM upstream WHERE id=?",String.class,input.upstreamId());if(!AuthMode.FIXED_UPSTREAM_CREDENTIAL.name().equals(upstream.get("authMode"))||encrypted==null||(!catalog.vault.decrypt(encrypted,input.upstreamId()).startsWith("Bearer ")||catalog.vault.decrypt(encrypted,input.upstreamId()).substring(7).isBlank()))throw invalid("模型试用映射需要已配置的固定 Bearer 凭据");}
   var policy=policies.getFirst();var config=new LinkedHashMap<String,Object>();if(i.aiRouting()!=null){config.put("logicalModel",i.aiRouting().logicalModel());config.put("upstreamModel",input.upstreamModel());}config.put("protocol",i.protocol());config.put("upstreamId",input.upstreamId());config.put("upstreamPath",input.upstreamPath());config.put("authMode",upstream.get("authMode"));config.put("sideEffect",policy.get("side_effect"));config.put("ttlSeconds",policy.get("ttl_seconds"));config.put("maxRequestBytes",policy.get("max_request_bytes"));
   String id=KeyVault.id("trial-gateway"),frozen=encode(config),configurationDigest=catalog.vault.fingerprint(encode(Arrays.asList(cap,iface,c.get("active_revision_id"),policy.get("version"),config)));
   db.update("INSERT INTO trial_gateway_revision(id,capability_id,interface_id,capability_revision_id,policy_version,snapshot_json,configuration_digest) VALUES(?,?,?,?,?,?,?)",id,cap,iface,c.get("active_revision_id"),policy.get("version"),frozen,configurationDigest);
   db.update("INSERT INTO interface_trial_gateway(interface_id,capability_id,current_revision_id) VALUES(?,?,?) ON DUPLICATE KEY UPDATE current_revision_id=VALUES(current_revision_id)",iface,cap,id);
   db.update("INSERT IGNORE INTO capability_upstream_permission(capability_id,upstream_id) VALUES(?,?)",cap,input.upstreamId());
   db.update("UPDATE capability SET version=version+1 WHERE id=?",cap);catalog.remember(actor,route,idem,digest,id);catalog.audit(actor,"trial.gateway.configure",id);return revision(actor,cap,iface,id);
  });
 }
 public Map<String,Object> current(String actor,String cap,String iface){
  requireCurrentNative(actor,cap,iface);
  catalog.owned(actor,cap,false);var rows=db.queryForList("SELECT current_revision_id FROM interface_trial_gateway WHERE capability_id=? AND interface_id=?",cap,iface);
  if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","试用目标尚未配置");return revision(actor,cap,iface,(String)rows.getFirst().get("current_revision_id"));
 }
 public Map<String,Object> configureKeyCheck(String actor,String cap,String iface,String id,Probe probe){
  validateProbe(probe);
  requireCurrentNative(actor,cap,iface);
  return catalog.tx.execute(s->{
   catalog.owned(actor,cap,true);
   var target=revision(actor,cap,iface,id);
   if(!"CONFIGURED".equals(target.get("state")))
    throw new ApiException(409,"TRIAL_TARGET_NOT_CURRENT","请为当前试用目标配置 Key 校验请求。");
   var formal=decode(db.queryForObject("""
      SELECT c.snapshot_json FROM capability_revision c
      JOIN trial_gateway_revision t ON t.capability_revision_id=c.id WHERE t.id=?
      """,String.class,id)).interfaces().stream().filter(i->iface.equals(i.interfaceId())).findFirst().orElseThrow();
   if(UpstreamModelNative.enabled(formal)) formal.operation().validate(formal.protocol(),probe);
   var config=GatewayInventory.map(target.get("configuration"));
   if(!AuthMode.PASS_THROUGH.name().equals(config.get("authMode")))throw invalid("只有透传试用需要联调 Key 校验请求。");
   catalog.lockSelectableUpstream(config.get("upstreamId").toString());
   db.update("UPDATE trial_gateway_revision SET key_check_json=? WHERE id=?",encode(probe),id);
   catalog.audit(actor,"trial.gateway.key-check.update",id);
   return revision(actor,cap,iface,id);
  });
 }
 public Map<String,Object> prepare(String actor,String cap,String iface,String id,long version,String idem){
  requireCurrentNative(actor,cap,iface);
  String digest=catalog.vault.fingerprint(encode(Arrays.asList(cap,iface,id)));
  return catalog.tx.execute(s->{
   catalog.actorLock(actor);var c=catalog.owned(actor,cap,true);String route="trial.gateway.prepare:"+iface;
   String old=catalog.replay(actor,route,idem,digest);if(old!=null)return catalog.operation(actor,old);
   catalog.expected(c,version);catalog.idle(c);
   if(!MarketCapabilities.nativeId(cap)&&c.get("active_revision_id") instanceof String active){
    var entries=decode(db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,active));
    if(entries.interfaces().stream().anyMatch(i->iface.equals(i.interfaceId())&&PublishedTrial.hasRoute(catalog,cap,i)))throw PublishedTrial.separateSetupRemoved();
   }
   if(!"CONFIGURED".equals(revision(actor,cap,iface,id).get("state")))throw new ApiException(409,"TRIAL_TARGET_NOT_CURRENT","只能准备当前且策略未变化的试用目标");
   if(!db.queryForList("SELECT operation_id FROM trial_gateway_preparation WHERE revision_id=?",id).isEmpty())throw new ApiException(409,"TRIAL_TARGET_ALREADY_PREPARED","该修订已有准备操作，请查询或取消原操作");
   String job=KeyVault.id("release");
   var context=new LinkedHashMap<String,Object>();context.put("trialRevisionId",id);context.put("denyConsumer",KeyVault.id("trial-deny"));var targetConfig=tools.jackson.databind.json.JsonMapper.builder().build().readValue(db.queryForObject("SELECT snapshot_json FROM trial_gateway_revision WHERE id=?",String.class,id),Map.class);if(targetConfig.get("logicalModel")!=null)context.put("trialPath","/_platform_trial/"+id+"/v1/chat/completions");
   catalog.lockSelectableUpstream(targetConfig.get("upstreamId").toString());
   var source=decode(db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,c.get("active_revision_id")));if(source.interfaces().stream().anyMatch(i->iface.equals(i.interfaceId())&&i.restMcp()!=null))context.put("mcpRestProbeKey",catalog.vault.generate());
   if(trialEnabled){
    source.interfaces().stream().filter(i->iface.equals(i.interfaceId())&&i.protocol().realtime()).findFirst()
        .ifPresent(i->context.put("realtimeModel",TrialModelRequest.publishedModel(i)));
    String key=NativeServiceCredentials.forUpstream(catalog,targetConfig.get("upstreamId").toString());
    if(AuthMode.PASS_THROUGH.name().equals(targetConfig.get("authMode"))&&key==null)throw invalid("透传试用服务需要登记上游签发的联调 Key");
    var random=new java.security.SecureRandom();byte[] secret=new byte[32];random.nextBytes(secret);
    context.put("trialActive",true);context.put("signingKey",HexFormat.of().formatHex(secret));
    context.put("gatewayKey",key==null?MarketTrialConsumer.key(catalog):key);
    if(key==null)context.put("marketTrialConsumer",true);
    if(key!=null)context.put("sharedServiceKey",true);
   }
   db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,encrypted_context) VALUES(?,?,?,'TRIAL_PREPARE',?,?,?)",job,cap,actor,c.get("active_revision_id"),c.get("active_revision_id"),catalog.vault.encrypt(encode(context),job));
   db.update("INSERT INTO trial_gateway_preparation(revision_id,operation_id) VALUES(?,?)",id,job);
   db.update("UPDATE capability SET active_operation_id=?,version=version+1 WHERE id=?",job,cap);
   catalog.remember(actor,route,idem,digest,job);catalog.audit(actor,"trial.gateway.prepare.reserve",id);return catalog.operation(actor,job);
  });
 }
 public Map<String,Object> revision(String actor,String cap,String iface,String id){
  var c=catalog.owned(actor,cap,false);var rows=db.queryForList("SELECT * FROM trial_gateway_revision WHERE id=? AND capability_id=? AND interface_id=?",id,cap,iface);
  if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","试用目标修订不存在");var r=rows.getFirst();String state="CONFIGURED";
  var policies=db.queryForList("SELECT version,enabled FROM interface_trial_policy WHERE interface_id=?",iface);
  if(!ModelScopeMigration.serves(catalog,c,r.get("capability_revision_id"))||policies.isEmpty()||((Number)policies.getFirst().get("version")).longValue()!=((Number)r.get("policy_version")).longValue())state="STALE";
  var pointer=db.queryForList("SELECT current_revision_id FROM interface_trial_gateway WHERE interface_id=?",iface);
  if(pointer.isEmpty()||!id.equals(pointer.getFirst().get("current_revision_id")))state="SUPERSEDED";
  if(!ModelScopeMigration.serves(catalog,c,c.get("active_revision_id")))state="UNAVAILABLE";
  var jobs=db.queryForList("SELECT j.id,j.state,j.error_code,j.encrypted_context FROM trial_gateway_preparation p JOIN capability_job j ON j.id=p.operation_id WHERE p.revision_id=?",id);
  var out=new LinkedHashMap<String,Object>();out.put("revisionId",r.get("id"));out.put("capabilityId",cap);out.put("interfaceId",iface);out.put("capabilityRevisionId",r.get("capability_revision_id"));out.put("policyVersion",r.get("policy_version"));out.put("configurationDigest",r.get("configuration_digest"));out.put("configuration",tools.jackson.databind.json.JsonMapper.builder().build().readValue(r.get("snapshot_json").toString(),Map.class));if(r.get("key_check_json")!=null)out.put("keyCheck",tools.jackson.databind.json.JsonMapper.builder().build().readValue(r.get("key_check_json").toString(),Probe.class));out.put("state",state);out.put("nativeState",jobs.isEmpty()?"NOT_PUBLISHED":"SUCCEEDED".equals(jobs.getFirst().get("state"))?"PREPARED":jobs.getFirst().get("state"));if(!jobs.isEmpty()){out.put("operationId",jobs.getFirst().get("id"));out.put("errorCode",jobs.getFirst().get("error_code"));}boolean active=false;if(!jobs.isEmpty()&&"SUCCEEDED".equals(jobs.getFirst().get("state"))){var job=jobs.getFirst();active=Boolean.TRUE.equals(tools.jackson.databind.json.JsonMapper.builder().build().readValue(catalog.vault.decrypt((String)job.get("encrypted_context"),(String)job.get("id")),Map.class).get("trialActive"));}if(pointer.isEmpty())out.put("nativeState","NOT_PUBLISHED");else if(active)out.put("nativeState","ACTIVATED");out.put("invocationAvailable",trialEnabled&&active&&"CONFIGURED".equals(state)&&!policies.isEmpty()&&Boolean.TRUE.equals(policies.getFirst().get("enabled")));return out;
 }
 private void requireCurrentNative(String actor,String cap,String iface){if(MarketCapabilities.nativeId(cap))nativeTrials.current(actor,cap,iface);}
 private static ApiException invalid(String message){return new ApiException(422,"INVALID_TRIAL_TARGET",message);}
}
