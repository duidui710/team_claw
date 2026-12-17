package com.ciic.platform;

import java.util.Map;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;

/** A native write is not authorized by a leased job alone: it must still be the capability's
 * current publication operation and hold both full mounts. Conditional native writes still
 * independently enforce UID/resourceVersion across the market-to-gateway boundary. */
final class LegacyMcpExecutionFence {
 private static final String SCOPE="""
    capability_job j
    JOIN capability c ON c.id=j.capability_id AND c.active_operation_id=j.id
    JOIN capability_revision r ON r.capability_id=c.id AND r.id=j.revision_id
    JOIN capability_mcp_mount_claim formal ON formal.capability_id=c.id AND formal.path=?
    JOIN capability_mcp_mount_claim preview ON preview.capability_id=c.id AND preview.path=?
    """;
 private static final String CURRENT="""
    WHERE j.id=? AND j.capability_id=? AND j.revision_id=? AND j.previous_revision_id <=> ?
      AND c.active_revision_id <=> j.previous_revision_id AND c.status='PUBLISHING' AND r.state='RELEASING'
      AND j.kind='RELEASE' AND j.execution_profile=? AND j.phase=? AND j.state='EXECUTING'
      AND j.lease_token=? AND j.lease_until>CURRENT_TIMESTAMP(6)
    """;

 private final JdbcTemplate db;
 private final String formal,preview,phase,token;
 private final Object id,capability,revision,previous;
 private final Supplier<ApiException> conflict;

 LegacyMcpExecutionFence(JdbcTemplate db,Map<String,Object> job,String phase,String token,
                        LegacyMcpIngress.Routes routes,Supplier<ApiException> conflict){
  this.db=db;this.phase=phase;this.token=token;this.conflict=conflict;
  id=job.get("id");capability=job.get("capability_id");revision=job.get("revision_id");previous=job.get("previous_revision_id");
  formal=routes.formal().mount().publicPrefix();preview=routes.preview().mount().publicPrefix();
  if(!phase.equals(job.get("phase"))||token==null||token.isBlank()||formal.equals(preview))throw conflict.get();
 }

 Runnable guard(Runnable heartbeat){return ()->{heartbeat.run();requireCurrent();};}

 private void requireCurrent(){
  if(db.queryForObject("SELECT COUNT(*) FROM "+SCOPE+CURRENT,Integer.class,
      formal,preview,id,capability,revision,previous,LegacyMcpReleaseAdmission.PROFILE,phase,token)!=1)throw conflict.get();
 }

 void advance(String next){
  if(db.update("UPDATE "+SCOPE+" SET j.phase=?,j.error_code=NULL "+CURRENT,
      formal,preview,next,id,capability,revision,previous,LegacyMcpReleaseAdmission.PROFILE,phase,token)!=1)throw conflict.get();
 }

 /** Database tail only. Call after final native, authorization and runtime checks, with the native
  * write lease still held. There is no network I/O under the SQL locks and this is not a dispatcher. */
 void commitVerifiedPublication(CapabilityCatalog catalog){
  if(catalog.db!=db||!LegacyMcpPreviewRules.NEXT.equals(phase))throw conflict.get();
  catalog.tx.executeWithoutResult(tx->{
   var actors=db.queryForList("SELECT j.actor_id FROM "+SCOPE+CURRENT+" FOR UPDATE",String.class,
       formal,preview,id,capability,revision,previous,LegacyMcpReleaseAdmission.PROFILE,phase,token);
   if(actors.size()!=1)throw conflict.get();
   // At admission the sealed publication is restricted to a single legacy mount. Release only
   // this operation's preview reservation; never mutate another capability's claims.
   if(db.update("DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?",preview,capability)!=1)
    throw conflict.get();
   if(db.update("""
       UPDATE capability_revision SET state='RELEASED' WHERE id=? AND capability_id=? AND state='RELEASING'
       """,revision,capability)!=1)throw conflict.get();
   if(db.update("""
       UPDATE capability SET active_revision_id=?,status='PUBLISHED',health_state='HEALTHY',first_review_approved=TRUE,
         active_operation_id=NULL,version=version+1 WHERE id=? AND active_operation_id=? AND active_revision_id <=> ?
       """,revision,capability,id,previous)!=1)throw conflict.get();
   catalog.audit(actors.getFirst(),"capability.release.complete",(String)capability);
   // Check the SQL clock again after all reversible mutations; an expired lease cannot publish.
   if(db.update("""
       UPDATE capability_job SET state='SUCCEEDED',phase='COMPLETE',error_code=NULL,lease_token=NULL,lease_until=NULL
       WHERE id=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)
       """,id,token)!=1)throw conflict.get();
  });
 }
}
