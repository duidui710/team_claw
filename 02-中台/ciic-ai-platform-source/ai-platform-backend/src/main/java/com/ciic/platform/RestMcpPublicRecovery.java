package com.ciic.platform;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Objects;
import java.util.Map;
import java.util.Set;

import static com.ciic.platform.RestMcpStableEntry.invalid;
import static com.ciic.platform.CapabilityModels.encode;

/** The public half of a cancelled market release. Does not claim an unacknowledged native write. */
final class RestMcpPublicRecovery {
    private final CapabilityNativeAdapter n;
    private final boolean enabled;
    private final RestMcpStableEntryJournal entries;
    private final RestMcpStableFilterHandoff filters;
    private final RestMcpStableFilterHandoff.RetirementObserver candidateObserver;
    private final RestMcpStableEntryJournal.Withdrawal withdrawalObserver;
    private final RestMcpStableFilterHandoff.RestoredDelivery restoredObserver;

    RestMcpPublicRecovery(CapabilityNativeAdapter adapter,RestMcpStableObserver observer) {
        this(adapter,observer.enabled(),observer::verifyCandidateRetirement,observer::verifyWithdrawal,observer::verifyRestored);
    }

    RestMcpPublicRecovery(CapabilityNativeAdapter adapter,RestMcpStableFilterHandoff.RetirementObserver candidateObserver,
        RestMcpStableEntryJournal.Withdrawal withdrawalObserver,RestMcpStableFilterHandoff.RestoredDelivery restoredObserver) {
        this(adapter,true,candidateObserver,withdrawalObserver,restoredObserver);
    }

    private RestMcpPublicRecovery(CapabilityNativeAdapter adapter,boolean enabled,RestMcpStableFilterHandoff.RetirementObserver candidateObserver,
        RestMcpStableEntryJournal.Withdrawal withdrawalObserver,RestMcpStableFilterHandoff.RestoredDelivery restoredObserver) {
        this.n=adapter; this.enabled=enabled;
        entries=new RestMcpStableEntryJournal(adapter);
        filters=new RestMcpStableFilterHandoff(adapter);
        this.candidateObserver=candidateObserver;
        this.withdrawalObserver=withdrawalObserver;
        this.restoredObserver=restoredObserver;
    }

    private record Recovered(RestMcpStableEntryJournal.RecoveryTarget target,RestMcpStableEntryJournal.VerifiedRestoration entry,
                             RestMcpStableFilterHandoff.Restoration filters) { }
    static final class RecoveredRelease {
        private final String job;
        private final List<Recovered> targets;
        private final Pair pair;
        private RecoveredRelease(String job,List<Recovered> targets,Pair pair) {
            this.job=job; this.targets=List.copyOf(targets); this.pair=pair;
        }
    }

    RecoveredRelease recover(Map<String,Object> job,NativeMutationLease.Handle writer,Runnable renew) {
        return recover(job,writer,renew,new Pair());
    }

    private RecoveredRelease recover(Map<String,Object> job,NativeMutationLease.Handle writer,Runnable renew,Pair pair) {
        if(!enabled)throw new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","网关生效检查尚未配置，未执行入口回退。");
        var targets=entries.recoveryTargets(job,writer,renew);
        var replacement=job.get("previous_revision_id")!=null;
        for(var target:targets)if(target.write()!=RestMcpStableEntryJournal.EntryWrite.ACKNOWLEDGED)
            entries.requireUnswitched(job,target,writer,renew);
        // Prove every affected interface has stopped selecting the candidate before restoring any old entry.
        for(var target:targets)
            pair.require(filters.retireCandidate(job,target.stable(),target.hidden(),writer,renew,candidateObserver));
        var recovered=new ArrayList<Recovered>();
        for(var target:targets) {
            var changed=target.write()==RestMcpStableEntryJournal.EntryWrite.ACKNOWLEDGED;
            if(!replacement) {
                if(changed)entries.withdrawFirstEntry(job,target.entry(),writer,renew,
                    (id,path,stable,lease) -> pair.require(withdrawalObserver.verify(id,path,stable,lease)));
                else {
                    pair.require(withdrawalObserver.verify((String)job.get("id"),target.publicPath(),target.stable(),renew));
                    entries.requireUnswitched(job,target,writer,renew);
                }
                recovered.add(new Recovered(target,null,null));
                continue;
            }
            var restored=changed?entries.restoreReplacementEntry(job,target.entry(),writer,renew):null;
            filters.restoreOld(job,target.stable(),writer,renew,lease ->
                pair.require(filters.retireCandidate(job,target.stable(),target.hidden(),writer,lease,candidateObserver)));
            var verified=changed?entries.verifyRestoredEntry(job,target.entry(),writer,renew,restored,(previous,lease) ->
                pair.require(filters.verifyRestoredDelivery(job,target.stable(),writer,lease,restoredObserver))):null;
            if(!changed) {
                pair.require(filters.verifyRestoredDelivery(job,target.stable(),writer,renew,restoredObserver));
                entries.requireUnswitched(job,target,writer,renew);
            }
            recovered.add(new Recovered(target,verified,filters.requireRestoredOld(job,target.stable(),writer,renew)));
        }
        return new RecoveredRelease((String)job.get("id"),recovered,pair);
    }

    /** Persist baseline versions only in the same transaction that can finish cancellation. */
    void carry(Map<String,Object> job,NativeMutationLease.Handle writer,RecoveredRelease recovered) {
        if(recovered==null || !recovered.job.equals(job.get("id")))throw invalid();
        for(var result:recovered.targets) {
            var target=result.target();
            if(result.entry()!=null)entries.carryRestoredEntry(job,target.entry(),writer,result.entry());
            else if(target.write()!=RestMcpStableEntryJournal.EntryWrite.ACKNOWLEDGED)entries.carryUnswitched(job,target,writer);
            if(result.filters()!=null)filters.carryRestoredOld(job,target.stable(),writer,result.filters());
        }
    }

    static boolean hasPublicWork(List<String> keys) {
        return keys.stream().anyMatch(key->key.startsWith(RestMcpStableEntryJournal.PREFIX)
            || key.startsWith(RestMcpStablePluginJournal.ENABLE_PREFIX) || key.startsWith("rest-mcp-retire-old:"));
    }

    /** Finish the production rollback without deleting anything the public recovery did not authorize. */
    void finish(Map<String,Object> job,NativeMutationLease.Handle writer,Runnable renew,Runnable finishCancellation) {
        String id=(String)job.get("id"),cap=(String)job.get("capability_id");
        var claimant=new RestMcpStablePluginJournal(n);
        Runnable lease=()->{renew.run();claimant.requireRollbackClaim(job,writer);};
        lease.run();
        n.bindTarget();
        var recovered=recover(job,writer,renew);
        var targets=new ArrayList<RestMcpPrivateCleanup.Target>();
        var rowsToClose=new HashSet<String>();
        for(var result:recovered.targets) {
            var target=result.target();
            targets.addAll(filters.cleanupTargets(job,target.stable(),target.hidden(),lease));
            var batch=RestMcpAggregateStage.batchSuffix(n,job,target.hidden());
            for(var role:RestMcpStableFilter.Role.values()) {
                var name=role.name(batch);
                rowsToClose.add(RestMcpStableFilterHandoff.RETIRE_CANDIDATE+name);
                if(role==RestMcpStableFilter.Role.AUTHORIZER)rowsToClose.add(RestMcpStableEntryJournal.PREFIX+name);
                else {
                    rowsToClose.add(RestMcpAggregateStage.protectedStep(name));
                    rowsToClose.add(RestMcpStablePluginJournal.PREFIX+name);
                    if(role==RestMcpStableFilter.Role.ROUTER)rowsToClose.add(RestMcpStablePluginJournal.ENABLE_PREFIX+name);
                }
            }
            for(var name:target.members()) {
                var key=RestMcpAggregateStage.protectedStep(name);
                rowsToClose.add(key);
                targets.add(RestMcpPrivateCleanup.member(n,id,cap,key,n.ingress+name));
            }
        }
        var cleanup=new RestMcpPrivateCleanup(n);
        cleanup.remove(id,targets,lease);
        var verified=recover(job,writer,renew,recovered.pair);
        targets.forEach(target->cleanup.check(id,target,lease));
        n.catalog.tx.executeWithoutResult(tx->{
            claimant.requireRollbackClaim(job,writer);
            carry(job,writer,verified);
            for(var key:rowsToClose)n.catalog.db.update("""
                UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state IN ('APPLIED','PLANNED')
                """,id,key);
            finishCancellation.run();
        });
    }

    RestMcpStableEntryJournal.Withdrawal retirementObserver() {return enabled?withdrawalObserver:null;}

    private static final class Pair {
        private Set<String> observed;
        List<String> require(List<String> pair) {
            if(pair==null || pair.size()!=2 || pair.stream().anyMatch(p->p==null || !p.matches("[0-9a-f]{64}"))
                || pair.getFirst().equals(pair.getLast()))throw invalid();
            var current=Set.copyOf(pair);
            if(observed==null)observed=current;
            else if(!observed.equals(current))throw invalid();
            return pair;
        }
    }
}
