package com.ciic.platform;
import java.util.*;
import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;
/** Upstream versions, connection maintenance and human review decisions. */
@Service
public class ProductResources {
 // Project only the consumer-facing decision text for a rejected grant, never reviewer data.
 static final String USAGE_REJECTION_REASON = """
     CASE WHEN g.state='REJECTED' THEN (SELECT d.reason FROM product_decision_note d
       WHERE d.resource_id=g.id AND d.kind='USAGE' AND d.approved=FALSE
       ORDER BY d.created_at DESC,d.id DESC LIMIT 1) END AS rejectionReason
     """;
 static final String REFERENCES_UPSTREAM="JSON_SEARCH(r.snapshot_json,'one',?,NULL,'$.interfaces[*].upstreamId','$.interfaces[*].aiRouting.deployments[*].upstreamId','$.interfaces[*].restMcp.tools[*].upstreamId') IS NOT NULL";
 private final CapabilityCatalog catalog;
 ProductResources(CapabilityCatalog catalog){this.catalog=catalog;}
 public Map<String,Object> upstreamVersions(String actor,String id){catalog.upstreamGet(actor,id);String root=root(id);var rows=catalog.db.queryForList("SELECT u.id AS upstreamId,u.name,u.host,u.port,u.scheme,u.auth_mode AS authMode,u.encrypted_credential IS NOT NULL AS hasCredential,COALESCE(v.version_number,1) AS versionNumber FROM upstream u LEFT JOIN upstream_version_family v ON v.upstream_id=u.id WHERE u.id=? OR v.root_id=? ORDER BY versionNumber,u.id",root,root);return Map.of("rootId",root,"items",rows);}
 private String root(String id){var rows=catalog.db.queryForList("SELECT root_id FROM upstream_version_family WHERE upstream_id=?",id);return rows.isEmpty()?id:rows.getFirst().get("root_id").toString();}
 public Map<String,Object> createVersion(String actor,String id,String idem,UpstreamInput input){return catalog.tx.execute(s->{catalog.actorLock(actor);catalog.upstreamGet(actor,id);String root=root(id);catalog.db.queryForMap("SELECT id FROM upstream WHERE id=? FOR UPDATE",root);String digest=catalog.vault.fingerprint(encode(Arrays.asList(id,input)));String route="upstream.version:"+root;String prior=catalog.replay(actor,route,idem,digest);if(prior!=null)return catalog.upstreamGet(actor,prior);var old=catalog.db.queryForMap("SELECT * FROM upstream WHERE id=?",id);String credential=input.credential();if(input.authMode()==AuthMode.FIXED_UPSTREAM_CREDENTIAL&&credential==null&&AuthMode.FIXED_UPSTREAM_CREDENTIAL.name().equals(old.get("auth_mode"))&&old.get("encrypted_credential")!=null)credential=catalog.vault.decrypt(old.get("encrypted_credential").toString(),id);var value=catalog.upstream(actor,new UpstreamInput(input.name(),input.host(),input.port(),input.scheme(),input.authMode(),credential),catalog.vault.fingerprint("upstream.version.internal:"+root+":"+idem));String next=value.get("upstreamId").toString();catalog.db.update("UPDATE upstream SET owner_id=? WHERE id=?",old.get("owner_id"),next);Long version=catalog.db.queryForObject("SELECT COALESCE(MAX(version_number),1)+1 FROM upstream_version_family WHERE root_id=?",Long.class,root);catalog.db.update("INSERT IGNORE INTO upstream_version_family(upstream_id,root_id,version_number,created_by) VALUES(?,?,1,?)",root,root,actor);catalog.db.update("INSERT INTO upstream_version_family(upstream_id,root_id,version_number,created_by) VALUES(?,?,?,?)",next,root,version,actor);catalog.remember(actor,route,idem,digest,next);catalog.audit(actor,"upstream.version.create",next);return value;});}
 public Map<String,Object> impact(String actor,String id){catalog.upstreamGet(actor,id);String predicate="EXISTS (SELECT 1 FROM capability_revision r WHERE r.id=c.active_revision_id AND "+REFERENCES_UPSTREAM+")";var rows=catalog.db.queryForList("SELECT c.id AS capabilityId,c.name,c.active_revision_id AS revisionId FROM capability c WHERE "+predicate+" AND (c.owner_id=? OR ?=TRUE) ORDER BY c.id LIMIT 101",id,actor,catalog.access.isAdmin(actor));int count=catalog.db.queryForObject("SELECT COUNT(*) FROM capability c WHERE "+predicate,Integer.class,id);return Map.of("upstreamId",id,"activeReferenceCount",count,"manageableReferences",rows.subList(0,Math.min(rows.size(),100)),"truncated",rows.size()>100,"changesActiveReferences",false);}

 public Map<String,Object> updateServiceKey(String actor,String id,long version,String idem,String credential){
  NativeServiceCredentials.bearerToken(credential);
  String route="upstream.service-key:"+id,digest=catalog.vault.fingerprint(credential);
  return catalog.tx.execute(s->{
   var row=lockConnection(actor,id);
   if(catalog.replay(actor,route,idem,digest)!=null)return row;
   catalog.expected(row,version);
   if(archived(row))throw new ApiException(409,"UPSTREAM_ARCHIVED","请先恢复接入再更新联调 Key。");
   if(!AuthMode.PASS_THROUGH.name().equals(row.get("authMode")))throw invalid("联调 Key 只用于透传入站凭据的接入。");
   TrialServiceKeyChange.requireIdle(row);
   ensureNoPendingOperation(id);
   if(dbUsesPublishedTrialKey(id))throw new ApiException(409,"SERVICE_KEY_USED_BY_PUBLISHED_TRIAL","凭据正在为正式接口的试用提供授权；请创建新上游版本并发布后切换。");
   if(!TrialServiceKeyChange.reserve(catalog,actor,id,credential)){
    catalog.db.update("UPDATE upstream SET encrypted_credential=?,version=version+1 WHERE id=?",catalog.vault.encrypt(credential,id),id);
    catalog.db.update("DELETE FROM upstream_service_key_change WHERE upstream_id=?",id);
    catalog.audit(actor,"upstream.service-key.update",id);
   }
   catalog.remember(actor,route,idem,digest,id);
   return catalog.upstreamGet(actor,id);
  });
 }

 private boolean dbUsesPublishedTrialKey(String id){
  var rows=catalog.db.queryForList("SELECT c.id,r.snapshot_json FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id WHERE "+REFERENCES_UPSTREAM,id);
  for(var row:rows){
   String cap=(String)row.get("id");
   if(MarketCapabilities.nativeId(cap))continue;
   for(var entry:decode(row.get("snapshot_json").toString()).interfaces())
    if(PublishedTrial.eligible(entry)&&upstreamIds(entry).equals(List.of(id))&&PublishedTrial.hasRoute(catalog,cap,entry))return true;
  }
  return false;
 }

 public Map<String,Object> setUpstreamArchive(String actor,String id,long version,String idem,boolean archive){
  String route="upstream.archive:"+id,digest=catalog.vault.fingerprint(Boolean.toString(archive));
  return catalog.tx.execute(s->{
   var row=lockConnection(actor,id);
   if(catalog.replay(actor,route,idem,digest)!=null)return row;
   catalog.expected(row,version);
   if(archive==archived(row))return row;
   if(!archive&&row.get("aiAddressMode")!=null&&row.get("aiProvider")==null)
    throw new ApiException(409,"AI_PROVIDER_REMOVED","此接入对应的 AI 服务提供者已删除，请登记新的提供者。");
   if(archive){
    TrialServiceKeyChange.requireIdle(row);
    ensureNoPendingOperation(id);
    boolean live=catalog.db.queryForObject("""
        SELECT COUNT(*) FROM capability c JOIN capability_revision r ON r.id=c.active_revision_id WHERE
        """+REFERENCES_UPSTREAM,Integer.class,id)>0;
    if(live||TrialPermissions.usesPreparedUpstream(catalog,id))
     throw new ApiException(409,"UPSTREAM_IN_USE","此接入仍被在线接口或已就绪的网页试用使用，请先解除引用。");
    catalog.db.update("INSERT INTO upstream_retirement(upstream_id,retired_by,reason) VALUES(?,?,'手动归档接入配置')",id,actor);
   }else catalog.db.update("DELETE FROM upstream_retirement WHERE upstream_id=?",id);
   catalog.db.update("UPDATE upstream SET version=version+1 WHERE id=?",id);
   catalog.remember(actor,route,idem,digest,id);
   catalog.audit(actor,archive?"upstream.archive":"upstream.restore",id);
   return catalog.upstreamGet(actor,id);
  });
 }

 private Map<String,Object> lockConnection(String actor,String id){
  // Publish and trial reservations take the same lock before recording a reference.
  // Acquire it before creating a consistent read view for the dependency checks.
  catalog.db.queryForList("SELECT id FROM upstream WHERE id=? FOR UPDATE",id);
  return catalog.upstreamGet(actor,id);
 }
 private static boolean archived(Map<String,Object> row){
  Object value=row.get("archived");
  return Boolean.TRUE.equals(value)||value instanceof Number n&&n.intValue()!=0;
 }
 private void ensureNoPendingOperation(String id){
  int pending=catalog.db.queryForObject("""
      SELECT COUNT(*) FROM capability c JOIN capability_job j ON j.id=c.active_operation_id
      LEFT JOIN capability_revision r ON r.id=j.revision_id
      LEFT JOIN trial_gateway_preparation p ON p.operation_id=j.id
      LEFT JOIN trial_gateway_revision t ON t.id=p.revision_id
      WHERE
      """+REFERENCES_UPSTREAM+"""
       OR JSON_UNQUOTE(JSON_EXTRACT(t.snapshot_json,'$.upstreamId'))=?
       OR EXISTS (
         SELECT 1 FROM interface_trial_gateway g JOIN trial_gateway_revision current_trial ON current_trial.id=g.current_revision_id
         WHERE g.capability_id=c.id AND JSON_UNQUOTE(JSON_EXTRACT(current_trial.snapshot_json,'$.upstreamId'))=?
       )
      """,Integer.class,id,id,id);
  if(pending>0)throw new ApiException(409,"UPSTREAM_OPERATION_IN_PROGRESS","此接入正在执行发布或试用相关操作，请待操作结束后再修改。");
 }
 private String reason(String reason){if(reason==null||reason.isBlank()||reason.length()>1000)throw invalid("请填写不超过1000字的原因");return reason.strip();}
 public Map<String,Object> review(String actor,String cap,String revision,long version,boolean approved,String supplied){String note=approved?(supplied==null?"":supplied.strip()):reason(supplied);if(note.length()>1000)throw invalid("原因过长");return catalog.tx.execute(s->{var result=catalog.review(actor,cap,revision,version,approved);note(actor,revision,"PUBLICATION",approved,note);return result;});}
 public Map<String,Object> approveAndRelease(String actor,String cap,String revision,long version,String idem,boolean acknowledged){
  if(!catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","首次发布审核需平台管理员");
  if(!acknowledged)throw new ApiException(422,"IMPACT_ACK_REQUIRED","必须确认发布");
  String route="revision.approve-and-release:"+cap,digest=catalog.vault.fingerprint(encode(List.of(revision,version)));
  return catalog.tx.execute(s->{
   var current=catalog.owned(actor,cap,true);
   String previous=catalog.replay(actor,route,idem,digest);
   if(previous!=null)return catalog.operation(actor,previous);
   catalog.idle(current);
   var selected=catalog.revision(actor,cap,revision);
   catalog.expected(selected,version);
   // The protected worker attests to independently enrolled revision identity outside
   // any catalog transaction. Commit review separately; never attest while holding SQL locks.
   if(LegacyMcpRevision.hasLegacy((Snapshot)selected.get("configuration")))
    throw new ApiException(409,"LEGACY_MCP_SEPARATE_APPROVAL_REQUIRED",
     "旧版 MCP 需要先通过审核。请让平台管理员完成该版本的服务登记，再单独发布。");
   review(actor,cap,revision,version,true,null);
   var operation=catalog.release(actor,cap,revision,((Number)current.get("version")).longValue(),idem,true,false);
   catalog.remember(actor,route,idem,digest,operation.get("operationId").toString());
   return operation;
  });
 }
 public Map<String,Object> rejectUsage(String actor,String id,long version,String supplied){String note=reason(supplied);return catalog.tx.execute(s->{var rows=catalog.db.queryForList("SELECT * FROM capability_grant WHERE id=? FOR UPDATE",id);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","申请不存在");var g=rows.getFirst();String cap=g.get("capability_id").toString();var c=catalog.owned(actor,cap,true);catalog.expected(c,version);catalog.idle(c);if(!"REQUESTED".equals(g.get("state")))throw new ApiException(409,"REQUEST_NOT_PENDING","只能拒绝待审批申请");catalog.db.update("UPDATE capability_grant SET state='REJECTED' WHERE id=?",id);catalog.db.update("UPDATE capability SET version=version+1 WHERE id=?",cap);note(actor,id,"USAGE",false,note);catalog.audit(actor,"capability.usage.reject",id);return catalog.grant(actor,id);});}
 private void note(String actor,String id,String kind,boolean approved,String note){catalog.db.update("INSERT INTO product_decision_note(id,resource_id,kind,actor_id,approved,reason) VALUES(?,?,?,?,?,?)",KeyVault.id("decision"),id,kind,actor,approved,note);}
}
