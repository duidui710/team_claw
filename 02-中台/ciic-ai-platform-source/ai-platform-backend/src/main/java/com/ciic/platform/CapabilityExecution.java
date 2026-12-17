package com.ciic.platform;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;

/** A bounded control-plane worker. Native I/O never runs inside a database transaction. */
@Service
public final class CapabilityExecution {
    private final CapabilityCatalog catalog;
    private final CapabilityNativeAdapter adapter;
    private final GatewayInventory inventory;
    private final TrialServiceKeyChange serviceKeys;
    private final RestMcpDeploymentWitness restMcpWitness;
    private final RestMcpPublicRecovery restMcpRecovery;
    private final RestMcpReleaseHandoff.PublicationDelivery restMcpPublication;
    private final AtomicBoolean busy=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"capability-publisher");t.setDaemon(true);return t;});
    @org.springframework.beans.factory.annotation.Autowired
    CapabilityExecution(CapabilityCatalog catalog,CapabilityNativeAdapter adapter,GatewayInventory inventory,
                        RestMcpDeploymentWitness restMcpWitness,RestMcpStableObserver observer){
        this(catalog,adapter,inventory,restMcpWitness,new RestMcpPublicRecovery(adapter,observer),
            observer.enabled()?observer::verifyPublication:null);
    }
    CapabilityExecution(CapabilityCatalog catalog,CapabilityNativeAdapter adapter,GatewayInventory inventory,
                        RestMcpDeploymentWitness restMcpWitness,RestMcpPublicRecovery recovery){
        this(catalog,adapter,inventory,restMcpWitness,recovery,null);
    }
    CapabilityExecution(CapabilityCatalog catalog,CapabilityNativeAdapter adapter,GatewayInventory inventory,
                        RestMcpDeploymentWitness restMcpWitness,RestMcpPublicRecovery recovery,
                        RestMcpReleaseHandoff.PublicationDelivery publication){
        this.catalog=catalog;this.adapter=adapter;this.inventory=inventory;this.serviceKeys=new TrialServiceKeyChange(adapter);
        this.restMcpWitness=restMcpWitness;this.restMcpRecovery=recovery;this.restMcpPublication=publication;
    }
    CapabilityExecution(CapabilityCatalog catalog,CapabilityNativeAdapter adapter,GatewayInventory inventory,RestMcpDeploymentWitness restMcpWitness){
        this(catalog,adapter,inventory,restMcpWitness,(RestMcpPublicRecovery)null);
    }
    CapabilityExecution(CapabilityCatalog catalog,CapabilityNativeAdapter adapter,GatewayInventory inventory){
        this(catalog,adapter,inventory,new RestMcpDeploymentWitness("",""));
    }
    CapabilityExecution(CapabilityCatalog catalog,CapabilityNativeAdapter adapter){this(catalog,adapter,new GatewayInventory(adapter.connection,null));}
    @Scheduled(fixedDelay=1000) public void dispatch(){if(busy.compareAndSet(false,true))executor.execute(()->{try{runOne();}finally{busy.set(false);}});}
    @jakarta.annotation.PreDestroy void close(){executor.shutdownNow();}
    public boolean runOne(){
        String token=KeyVault.id("lease");
        var job=catalog.tx.execute(s->{
            // Claim ordinary jobs and the explicitly dispatched aggregate handoff only.
            // The legacy executor is independent; neither worker claims the other's jobs.
            var rows=catalog.db.queryForList("""
                SELECT * FROM capability_job WHERE (execution_profile='ORDINARY'
                  OR (execution_profile=? AND (phase IN ('PREPARE',?) OR (?=TRUE AND phase=?) OR state IN ('ROLLBACK_REQUESTED','ROLLING_BACK'))))
                  AND state IN ('ACCEPTED','RETRY_WAIT','EXECUTING','ROLLBACK_REQUESTED','ROLLING_BACK')
                  AND next_run_at<=CURRENT_TIMESTAMP(6) AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP(6))
                ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """,RestMcpReleaseHandoff.PROFILE,RestMcpReleaseHandoff.VERIFIED,
                    restMcpPublication!=null && restMcpWitness.enabled() && !adapter.restMcpStableExtAuthUrl.isBlank(),RestMcpReleaseHandoff.PREPARED);
            if(rows.isEmpty())return null;var row=rows.getFirst();
            // Claim the rollback in the same transaction as the lease. A crash before
            // native I/O must leave a rollback resumable, not restart publication.
            catalog.db.update("UPDATE capability_job SET state=CASE WHEN state IN ('ROLLBACK_REQUESTED','ROLLING_BACK') THEN 'ROLLING_BACK' ELSE 'EXECUTING' END,lease_token=?,lease_until=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)),attempts=attempts+1 WHERE id=?",token,row.get("id"));return row;
        });
        if(job==null)return serviceKeys.runOne()||new RestMcpReleaseHandoff(catalog,adapter,this).observeOne(restMcpWitness);String id=(String)job.get("id"),cap=(String)job.get("capability_id");
        NativeMutationLease.Handle writer=null;
        try{
            if(RestMcpAggregateRetirement.matches(job)){
                new RestMcpAggregateRetirement(catalog,adapter,this,restMcpRecovery).run(job,token);
                return true;
            }
            if(RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"))){
                new RestMcpReleaseHandoff(catalog,adapter,this,restMcpRecovery,restMcpPublication).run(job,token,restMcpWitness);
                return true;
            }
            requireOrdinaryJob(job);
            boolean nativeGrant=Set.of("GRANT","REVOKE").contains((String)job.get("kind"))&&catalog.db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=?",Integer.class,cap)>0;
            boolean rollback=Set.of("ROLLBACK_REQUESTED","ROLLING_BACK").contains((String)job.get("state"));
            // The release journal is persisted before native writes. PREPARE can fail
            // reconciliation before that point (e.g. the administrator removed access).
            // Cancelling an untouched release must not require that access to return.
            boolean prewriteRelease=CapabilityNativeAdapter.isReleasePreparation(job);
            boolean emptyRollback=rollback&&(prewriteRelease||job.get("previous_revision_id")==null||"TRIAL_PREPARE".equals(job.get("kind")))
                &&catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id)==0;
            if(!adapter.enabled()&&!emptyRollback)throw new ApiException(503,"NATIVE_ADAPTER_UNAVAILABLE","原生发布适配器未启用");
            writer=new NativeMutationLease(catalog.db,catalog.tx).acquire(id);
            boolean unverifiedPreparationRollback=rollback&&adapter.preparationHasNoNativeWrites(job);
            final NativeMutationLease.Handle held=writer;
            Runnable heartbeat=()->{held.renew();renew(id,token);};
            String context=(String)job.get("encrypted_context");
            if(context==null){context=catalog.vault.encrypt(CapabilityModels.encode(Map.of("probeKey",catalog.vault.generate())),id);catalog.db.update("UPDATE capability_job SET encrypted_context=? WHERE id=? AND lease_token=?",context,id,token);}
            job.put("encrypted_context",context);
            // The claimed row was read before its lease was updated. Pass this claim, not the previous owner.
            job.put("lease_token",token);
            if(rollback){if(!emptyRollback)adapter.rollback(job,heartbeat);}else if(nativeGrant)new NativeExistingGrant(adapter,inventory).apply(job,heartbeat);else if("TRIAL_PREPARE".equals(job.get("kind")))new TrialGatewayNative(adapter).prepare(job,heartbeat);else adapter.execute(job,heartbeat);
            var routeJournal=new RestMcpRouteJournal(adapter);
            var routeAdvances=!rollback&&"RELEASE".equals(job.get("kind"))
                ? routeJournal.verifyPendingBindings(job,heartbeat) : List.<RestMcpRouteJournal.BindingAdvance>of();
            heartbeat.run();
            catalog.tx.executeWithoutResult(s->{
                var lease=catalog.db.queryForList("SELECT state,phase FROM capability_job WHERE id=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6) FOR UPDATE",id,token);
                if(lease.isEmpty())throw new ApiException(409,"LEASE_LOST","发布执行权已变化");
                var c=catalog.db.queryForMap("SELECT * FROM capability WHERE id=? FOR UPDATE",cap);
                if(!id.equals(c.get("active_operation_id")))throw new ApiException(409,"OPERATION_SUPERSEDED","发布操作已被替代");
                if(rollback){
                    ConsoleAuthChanges.finish(adapter,job,true);
                    if("TRIAL_PREPARE".equals(job.get("kind"))||nativeGrant)catalog.db.update("UPDATE capability SET active_operation_id=NULL,version=version+1 WHERE id=?",cap);
                    else if(unverifiedPreparationRollback&&job.get("previous_revision_id")!=null)
                        catalog.db.update("UPDATE capability SET status='PUBLISHED',health_state='UNKNOWN',active_operation_id=NULL,version=version+1 WHERE id=?",cap);
                    else catalog.db.update("UPDATE capability SET status=?,health_state=?,active_operation_id=NULL,version=version+1 WHERE id=?",job.get("previous_revision_id")==null?"OFFLINE":"PUBLISHED",job.get("previous_revision_id")==null?"UNKNOWN":"HEALTHY",cap);
                    if("RELEASE".equals(job.get("kind"))){
                        // Cancelling a re-release must not turn a previously released revision into a draft candidate.
                        boolean wasReleased=Objects.equals(job.get("revision_id"),job.get("previous_revision_id"))
                            || !catalog.db.queryForList("SELECT id FROM capability_job WHERE capability_id=? AND revision_id=? AND kind='RELEASE' AND state='SUCCEEDED' LIMIT 1",String.class,cap,job.get("revision_id")).isEmpty();
                        catalog.db.update("UPDATE capability_revision SET state=? WHERE id=?",wasReleased?"RELEASED":"READY",job.get("revision_id"));
                        finishOperationClaims(cap,(String)job.get("previous_revision_id"));
                    }
                    if(Set.of("GRANT","REVOKE").contains((String)job.get("kind")))catalog.db.update("UPDATE capability_grant SET state=? WHERE id=?","GRANT".equals(job.get("kind"))?"REQUESTED":"ACTIVE",adapter.context(job).get("grantId"));
                    catalog.db.update("UPDATE capability_job SET state='CANCELLED',phase='RESTORED',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",id);catalog.audit((String)job.get("actor_id"),"capability.operation.restored",cap);return;
                }
                switch((String)job.get("kind")){
                    case "RELEASE" -> {
                        if(!routeAdvances.isEmpty()){
                            var locked=lease.getFirst();
                            if(!"EXECUTING".equals(locked.get("state"))||!"CLEANUP".equals(locked.get("phase"))
                              ||!Objects.equals(job.get("previous_revision_id"),c.get("active_revision_id")))throw RestMcpRouteJournal.conflict();
                            routeJournal.advanceBindings(job,routeAdvances);
                        }
                        catalog.db.update("UPDATE capability SET active_revision_id=?,status='PUBLISHED',health_state='HEALTHY',first_review_approved=TRUE,active_operation_id=NULL,version=version+1 WHERE id=?",job.get("revision_id"),cap);
                        catalog.db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",job.get("revision_id"));
                        finishOperationClaims(cap,(String)job.get("revision_id"));
                    }
                    case "UNPUBLISH" -> {
                        finishOperationClaims(cap,null);
                        catalog.db.update("DELETE FROM interface_trial_gateway WHERE capability_id=?",cap);
                        catalog.db.update("UPDATE trial_permission SET state='REVOKED' WHERE capability_id=? AND state='ISSUED'",cap);
                        catalog.db.update("UPDATE capability SET active_revision_id=NULL,status='OFFLINE',health_state='UNKNOWN',active_operation_id=NULL,version=version+1 WHERE id=?",cap);
                    }
                    case "TRIAL_PREPARE" -> catalog.db.update("UPDATE capability SET active_operation_id=NULL,version=version+1 WHERE id=?",cap);
                    case "GRANT","REVOKE" -> {
                        var data=adapter.context(job);String grant=(String)data.get("grantId");
                        catalog.db.update("UPDATE capability_grant SET state=? WHERE id=?", "GRANT".equals(job.get("kind"))?"ACTIVE":"REVOKED",grant);
                        catalog.db.update("UPDATE capability SET active_operation_id=NULL,version=version+1 WHERE id=?",cap);
                    }
                    default -> throw new IllegalStateException("Unknown capability operation");
                }
                ConsoleAuthChanges.finish(adapter,job,false);
                catalog.db.update("UPDATE capability_job SET state='SUCCEEDED',phase='COMPLETE',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",id);
                catalog.audit((String)job.get("actor_id"),"capability."+job.get("kind").toString().toLowerCase(Locale.ROOT)+".complete",cap);
            });
        }catch(Exception e){
            String code=e instanceof ApiException a?a.code:"NATIVE_EXECUTION_FAILED";
            // Old, already accepted down requests can resume after replica checks are configured.
            boolean blocked=code.contains("CONFLICT")||Set.of("NATIVE_DRIFT","REPLICA_PROBE_UNSUPPORTED",
                "REST_MCP_RETIREMENT_SCOPE_UNVERIFIED",EntryProtectionNative.EXACT_RUNTIME_UNVERIFIED,LegacyMcpRevision.PUBLICATION_UNAVAILABLE,
                McpRestNative.TRANSITION_BLOCKED,McpRestNative.MULTI_SOURCE_UNVERIFIED,RestMcpReleaseHandoff.NOT_AVAILABLE,"REST_MCP_TARGET_INVALID").contains(code)||NativeRegistryLink.isConflict(code);
            catalog.db.update("UPDATE capability_job SET state=?,error_code=?,lease_until=NULL,lease_token=NULL,next_run_at=TIMESTAMPADD(SECOND,5,CURRENT_TIMESTAMP(6)) WHERE id=? AND lease_token=?",blocked?"BLOCKED":Set.of("ROLLBACK_REQUESTED","ROLLING_BACK").contains((String)job.get("state"))?"ROLLBACK_REQUESTED":"RETRY_WAIT",code,id,token);
        }finally{if(writer!=null)writer.close();}
        return true;
    }
    /** Dedicated work never enters exact-route apply or rollback, even before its first receipt. */
    private void requireOrdinaryJob(Map<String,Object> job){
        if(!"ORDINARY".equals(job.get("execution_profile")) || job.get("legacy_mcp_protected_binding") != null
           ||Objects.toString(job.get("phase"),"").startsWith("LEGACY_")||catalog.db.queryForObject("""
           SELECT EXISTS(SELECT 1 FROM capability_native_step WHERE job_id=? AND step_key LIKE 'legacy-mcp-%')
           """,Boolean.class,job.get("id")))
            throw new ApiException(409,"LEGACY_MCP_EXECUTOR_CONFLICT","此操作需要旧版 MCP 专用恢复流程，未更改原生网关");
        if("UNPUBLISH".equals(job.get("kind")) && decode(catalog.db.queryForObject(
            "SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",String.class,job.get("revision_id"),job.get("capability_id")))
            .interfaces().stream().anyMatch(McpRestNative::multipleSources)) throw RestMcpAggregateRetirement.conflict();
    }
    void renew(String id,String token){if(catalog.db.update("UPDATE capability_job SET lease_until=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(6)) WHERE id=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)",id,token)!=1)throw new ApiException(409,"LEASE_LOST","发布执行权已变化");}
    void finishOperationClaims(String capability, String revision) {
        var active=revision==null ? new CapabilityModels.Snapshot(List.of())
            : CapabilityModels.decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,revision));
        var legacy=LegacyMcpRevision.hasLegacy(active) ? new LegacyMcpRevision(catalog).load(revision,active)
            : LegacyMcpRevision.Intent.empty();
        new OperationClaims(catalog).finish(capability,LegacyMcpRevision.exact(active),legacy.mounts());
    }
}
