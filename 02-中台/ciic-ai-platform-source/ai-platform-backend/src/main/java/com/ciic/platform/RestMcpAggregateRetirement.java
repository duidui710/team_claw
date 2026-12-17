package com.ciic.platform;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.ciic.platform.CapabilityModels.decode;

/** Withdraws a committed aggregate. The withdrawal job owns new receipts, not the historical release. */
final class RestMcpAggregateRetirement {
    private final CapabilityCatalog catalog;
    private final CapabilityNativeAdapter n;
    private final CapabilityExecution worker;
    private final RestMcpStableEntryJournal.Withdrawal observer;

    RestMcpAggregateRetirement(CapabilityCatalog catalog,CapabilityNativeAdapter n,CapabilityExecution worker,RestMcpPublicRecovery recovery) {
        this.catalog=catalog;
        this.n=n;
        this.worker=worker;
        this.observer=recovery==null?null:recovery.retirementObserver();
    }

    static boolean matches(Map<String,Object> job) {
        return "UNPUBLISH".equals(job.get("kind")) && RestMcpReleaseHandoff.PROFILE.equals(job.get("execution_profile"));
    }

    static ApiException conflict() {
        return new ApiException(409,"REST_MCP_RETIREMENT_CONFLICT","网关入口或其归属已变化，未接管网关配置。请联系平台管理员核对后重试。");
    }

    private record Entry(String release,String stable,String path) { }

    void run(Map<String,Object> job,String token) {
        String id=(String)job.get("id"),cap=(String)job.get("capability_id"),revision=(String)job.get("revision_id");
        if(Set.of("ROLLBACK_REQUESTED","ROLLING_BACK").contains(job.get("state"))) {
            // Once a conditional deletion is recorded, no cancellation can recreate it with stale ownership.
            catalog.tx.executeWithoutResult(s->{
                requireClaim(job,token,"ROLLING_BACK",true);
                if(catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,id)!=0)throw conflict();
                catalog.db.update("UPDATE capability SET status='PUBLISHED',active_operation_id=NULL,version=version+1 WHERE id=?",cap);
                catalog.db.update("UPDATE capability_job SET state='CANCELLED',phase='RESTORED',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",id);
                catalog.audit((String)job.get("actor_id"),"capability.unpublish.cancel",cap);
            });
            return;
        }
        if(observer==null)throw pending();
        n.connection.restMcpRoutes.requireRetirementWitness();
        try(var writer=new NativeMutationLease(catalog.db,catalog.tx).acquire(id)) {
            Runnable lease=()->{
                worker.renew(id,token);
                writer.renew();
                requireClaim(job,token,"EXECUTING",false);
            };
            lease.run();
            n.bindTarget();
            var snapshot=decode(catalog.db.queryForObject("""
                SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=? AND state='RELEASED'
                """,String.class,revision,cap));
            var admission=admissions(cap,false);
            if(snapshot.interfaces().isEmpty() || admission.size()!=snapshot.interfaces().size())throw conflict();
            var entries=new ArrayList<Entry>();
            var publicTargets=new ArrayList<RestMcpPrivateCleanup.Target>();
            var ownArtifacts=new ArrayList<RestMcpPrivateCleanup.Target>();
            var entryJournal=new RestMcpStableEntryJournal(n);
            var filterJournal=new RestMcpStableFilterHandoff(n);
            for(var iface:snapshot.interfaces()) {
                if(!McpRestNative.multipleSources(iface))throw conflict();
                RestMcpRouteWitness.requireRetirementScope(ConsoleRouteOptions.get(catalog,revision,iface.interfaceId()));
                var stable=n.stable(iface);
                var prior=RestMcpPriorAdmission.resolve(n,job,stable);
                if(!prior.interfaceId().equals(iface.interfaceId()) || admission.stream().noneMatch(row->
                    iface.interfaceId().equals(row.get("interface_id")) && prior.jobId().equals(row.get("job_id"))))throw conflict();
                entries.add(new Entry(prior.jobId(),stable,iface.path()));
                publicTargets.add(entryJournal.admittedEntry(cap,stable,prior));
                ownArtifacts.addAll(filterJournal.admittedFilters(job,stable,prior.jobId(),lease));
                for(var member:RestMcpAggregateProjection.compile(iface,revision,prior.hidden()).members())
                    ownArtifacts.add(RestMcpPrivateCleanup.member(n,prior.jobId(),cap,
                        RestMcpAggregateStage.protectedStep(member.ingress()),n.ingress+member.ingress()));
            }
            var allTargets=new ArrayList<>(publicTargets);
            allTargets.addAll(ownArtifacts);
            if(allTargets.stream().map(RestMcpPrivateCleanup.Target::key).distinct().count()!=allTargets.size())throw conflict();
            var cleanup=new RestMcpPrivateCleanup(n);
            // Preflight the whole scope before deleting even the first route. A harmless-looking admin edit
            // changes the resource version and is not considered safe to adopt.
            allTargets.forEach(target->cleanup.check(id,target,lease));
            cleanup.remove(id,publicTargets,lease);
            var pair=observe(entries,null,lease);
            cleanup.remove(id,ownArtifacts,lease);
            observe(entries,pair,lease);
            allTargets.forEach(target->cleanup.check(id,target,lease));
            lease.run();
            catalog.tx.executeWithoutResult(s->{
                writer.requireCurrent(id,true);
                requireClaim(job,token,"EXECUTING",true);
                if(!admission.equals(admissions(cap,true)))throw conflict();
                for(var row:admission)if(catalog.db.update("""
                    DELETE FROM capability_rest_mcp_deployment_admission WHERE capability_id=? AND interface_id=? AND job_id=?
                       AND manifest_digest=? AND generation=? AND owner_config_digest=?
                    """,cap,row.get("interface_id"),row.get("job_id"),row.get("manifest_digest"),row.get("generation"),row.get("owner_config_digest"))!=1)throw conflict();
                worker.finishOperationClaims(cap,null);
                catalog.db.update("DELETE FROM interface_trial_gateway WHERE capability_id=?",cap);
                catalog.db.update("UPDATE trial_permission SET state='REVOKED' WHERE capability_id=? AND state='ISSUED'",cap);
                catalog.db.update("""
                    UPDATE capability SET active_revision_id=NULL,status='OFFLINE',health_state='UNKNOWN',active_operation_id=NULL,version=version+1 WHERE id=?
                    """,cap);
                catalog.db.update("UPDATE capability_job SET state='SUCCEEDED',phase='COMPLETE',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",id);
                catalog.audit((String)job.get("actor_id"),"capability.unpublish.complete",cap);
            });
        } catch(ApiException failure) {
            // A mismatched native identity or receipt is not replica convergence. Stop rather
            // than repeatedly evaluating whether an admin-owned resource can be deleted.
            if(RestMcpStableEntry.UNVERIFIED.equals(failure.code))throw conflict();
            throw failure;
        }
    }

    private Set<String> observe(List<Entry> entries,Set<String> pair,Runnable lease) {
        for(var entry:entries) {
            var observed=observer.verify(entry.release(),entry.path(),entry.stable(),lease);
            if(observed==null || observed.size()!=2 || observed.stream().anyMatch(e->e==null || !e.matches("[0-9a-f]{64}")))throw pending();
            var seen=new HashSet<>(observed);
            if(seen.size()!=2 || pair!=null && !pair.equals(seen))throw pending();
            pair=seen;
            n.connection.witnessRestMcpRetired(entry.path(),lease);
        }
        return pair;
    }

    private List<Map<String,Object>> admissions(String cap,boolean lock) {
        return catalog.db.queryForList("""
            SELECT interface_id,job_id,manifest_digest,generation,owner_config_digest FROM capability_rest_mcp_deployment_admission
             WHERE capability_id=? ORDER BY interface_id
            """+(lock?" FOR UPDATE":""),cap);
    }

    private void requireClaim(Map<String,Object> job,String token,String state,boolean lock) {
        String id=(String)job.get("id"),cap=(String)job.get("capability_id"),revision=(String)job.get("revision_id");
        if(revision==null || !Objects.equals(revision,job.get("previous_revision_id")))throw conflict();
        var suffix=lock?" FOR UPDATE":"";
        if(catalog.db.queryForList("""
            SELECT id FROM capability_job WHERE id=? AND capability_id=? AND revision_id=? AND previous_revision_id=? AND
              kind='UNPUBLISH' AND execution_profile=? AND phase='PREPARE' AND state=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6)
            """+suffix,String.class,id,cap,revision,revision,RestMcpReleaseHandoff.PROFILE,state,token).size()!=1
            || catalog.db.queryForList("""
            SELECT id FROM capability WHERE id=? AND active_operation_id=? AND active_revision_id=? AND status='UNPUBLISHING'
            """+suffix,String.class,cap,id,revision).size()!=1)throw conflict();
    }

    private static ApiException pending() {
        return new ApiException(503,"REST_MCP_RETIREMENT_PENDING","正在确认两个网关节点均已下架，系统会自动重试。");
    }
}
