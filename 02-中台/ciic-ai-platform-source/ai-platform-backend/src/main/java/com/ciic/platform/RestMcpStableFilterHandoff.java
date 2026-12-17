package com.ciic.platform;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static com.ciic.platform.CapabilityModels.encode;
import static com.ciic.platform.RestMcpStableFilter.Role.*;
import static com.ciic.platform.RestMcpStablePluginJournal.conflict;

/** Keeps the admitted batch's public filter changes in the replacement's own native journal. */
final class RestMcpStableFilterHandoff {
    private static final String RETIRE="rest-mcp-retire-old:";
    private static final String RESTORE="rest-mcp-restore-old:";
    static final String RETIRE_CANDIDATE="rest-mcp-retire-candidate:";
    private final CapabilityNativeAdapter n;
    private final RestMcpStablePluginJournal claimant;

    RestMcpStableFilterHandoff(CapabilityNativeAdapter n) {
        this.n=n; claimant=new RestMcpStablePluginJournal(n);
    }

    private record Head(String key,RestMcpStableFilter filter,RestMcpStableNativeObjects.Identity identity,String digest) { }
    private record Batch(String job,String hidden,List<Head> heads) { }
    private record Move(Head head,RestMcpStableNativeObjects.Identity start,RestMcpStableNativeObjects.Identity done) { }
    private record State(Head head,Move retirement,Move restoration) { }
    private record Result(Head head,RestMcpStableNativeObjects.Identity identity,boolean changed) { }

    static final class Restoration {
        private final String job, previous;
        private final List<Result> results;
        private Restoration(String job,String previous,List<Result> results) {
            this.job=job; this.previous=previous; this.results=List.copyOf(results);
        }
    }

    @FunctionalInterface interface CandidateRetired {
        List<String> verify(Runnable lease);
    }

    @FunctionalInterface interface RetirementObserver {
        List<String> verify(String stable,String formatter,String hidden,Runnable lease);
    }

    /** Detach an unadmitted candidate. The private preparation remains for cleanup after old delivery. */
    List<String> retireCandidate(Map<String,Object> job,String stable,String hidden,NativeMutationLease.Handle writer,Runnable renew,
                                 RetirementObserver observer) {
        outsideTransaction();
        if(observer==null)throw conflict();
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        lease.run();
        var batch=candidateBatch(job,stable,hidden);
        var moves=preflightCandidate(batch,lease,false);
        for(var move:moves)move(batch.job(),batch.hidden(),move,true,RETIRE_CANDIDATE,lease);
        preflightCandidate(batch,lease,true);
        var epochs=observer.verify(stable,batch.formatter(),batch.hidden(),lease);
        requirePair(epochs);
        preflightCandidate(batch,lease,true);
        return List.copyOf(epochs);
    }

    private record CandidateHead(Head head,boolean alreadyPrivate) { }
    private record CandidateBatch(String job,String hidden,String formatter,List<CandidateHead> heads) { }

    private List<Move> preflightCandidate(CandidateBatch batch,Runnable lease,boolean requireRetired) {
        checkHidden(batch.hidden(),lease);
        if(Boolean.TRUE.equals(n.catalog.db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM capability_rest_mcp_deployment_admission WHERE job_id=?)",Boolean.class,batch.job())))throw conflict();
        var moves=new ArrayList<Move>();
        for(var candidate:batch.heads()) {
            lease.run();
            var head=candidate.head();
            var retirement=readMove(batch.job(),head,head.identity(),true,RETIRE_CANDIDATE);
            if(candidate.alreadyPrivate()){
                if(row(batch.job(),RETIRE_CANDIDATE+head.filter().name)!=null)throw conflict();
                if(head.identity()==null){
                    if(n.readRestMcpStableFilter(head.filter())!=null)throw conflict();
                }else new RestMcpPrivateCleanup(n).check(batch.job(),cleanupTarget(head,head.identity()),lease);
            }else {
                if(requireRetired && retirement.done()==null)throw conflict();
                var retired=retirement.done();
                if(retired==null)requireCurrent(head.filter(),false,head.identity());
                else new RestMcpPrivateCleanup(n).check(batch.job(),cleanupTarget(head,retired),lease);
                moves.add(retirement);
            }
        }
        lease.run();
        return List.copyOf(moves);
    }

    List<RestMcpPrivateCleanup.Target> cleanupTargets(Map<String,Object> job,String stable,String hidden,Runnable lease) {
        var batch=candidateBatch(job,stable,hidden);
        preflightCandidate(batch,lease,true);
        var targets=new ArrayList<RestMcpPrivateCleanup.Target>();
        for(var candidate:batch.heads()) {
            var head=candidate.head();
            if(head.identity()==null)continue; // Reserved but never sent.
            var expected=candidate.alreadyPrivate()?head.identity():readMove(batch.job(),head,head.identity(),true,RETIRE_CANDIDATE).done();
            if(expected==null)throw conflict();
            targets.add(cleanupTarget(head,expected));
        }
        return List.copyOf(targets);
    }

    private RestMcpPrivateCleanup.Target cleanupTarget(Head head,RestMcpStableNativeObjects.Identity identity) {
        var filter=head.filter();
        return new RestMcpPrivateCleanup.Target(filter.path,n.digest(filter.target(true)),identity,
            () -> {
                var live=n.readRestMcpStableFilter(filter);
                if(live!=null)filter.require(live,true);
                return live;
            }, expected -> n.deleteRestMcpStableFilter(filter,expected));
    }

    private CandidateBatch candidateBatch(Map<String,Object> job,String stable,String hidden) {
        String id=(String)job.get("id"), cap=(String)job.get("capability_id");
        if(hidden==null || !hidden.matches("platform-probe-[a-z0-9-]{1,48}"))throw conflict();
        // Derive the batch name from the frozen interface's hidden selector. One job may prepare several interfaces.
        var batch=RestMcpAggregateStage.batchSuffix(n,job,hidden);
        var heads=new ArrayList<CandidateHead>();
        for(var role:List.of(ROUTER,FORMATTER,AUTHORIZER)) {
            var name=role.name(batch);
            var path=n.wasm+name;
            if(role==AUTHORIZER){
                var authKey=RestMcpStableEntryJournal.PREFIX+name;
                var auth=row(id,authKey);
                if(auth==null)continue; // No market write was reserved. The serving witness still checks this name.
                if(!path.equals(auth.get("resource_path")) || auth.get("resource_uid")!=null
                    || auth.get("rest_mcp_stable_base_version")!=null || !n.digest(null).equals(auth.get("baseline_digest")))throw conflict();
                var saved=content(id,authKey,auth);
                var filter=new RestMcpStableFilter(n.connection,role,batch,cap,stable,hidden,saved);
                boolean planned=unsent(auth,"rest_mcp_stable_write_version");
                var identity=planned?null:applied(auth,"rest_mcp_stable_write_version");
                heads.add(new CandidateHead(new Head(authKey,filter,identity,n.digest(saved)),planned));
                continue;
            }
            var createKey=RestMcpAggregateStage.protectedStep(name);
            var created=row(id,createKey);
            var original=content(id,createKey,created);
            if(!path.equals(created.get("resource_path")) || created.get("resource_uid")!=null
                || !n.digest(null).equals(created.get("baseline_digest")))throw conflict();
            var base=applied(created,"rest_mcp_stage_create_version");
            var promotedKey=RestMcpStablePluginJournal.PREFIX+name;
            var desired=RestMcpStablePluginJournal.move(original,hidden,stable);
            var filter=new RestMcpStableFilter(n.connection,role,batch,cap,stable,hidden,desired);
            if(!n.digest(filter.target(true)).equals(n.digest(original)))throw conflict();
            var promoted=row(id,promotedKey);
            var enableKey=RestMcpStablePluginJournal.ENABLE_PREFIX+name;
            var enabled=role==ROUTER?row(id,enableKey):null;
            boolean privateOnly=promoted==null || unsent(promoted,"rest_mcp_stable_write_version");
            if(promoted!=null)requireLink(id,promotedKey,path,promoted,base,filter,true,filter);
            if(privateOnly){
                if(enabled!=null)throw conflict();
                heads.add(new CandidateHead(new Head(createKey,filter,base,n.digest(original)),true));
                continue;
            }
            var current=advanced(promoted,base);
            String headKey=promotedKey;
            if(enabled!=null){
                var active=content(id,enableKey,enabled);
                var activeFilter=new RestMcpStableFilter(n.connection,role,batch,cap,stable,hidden,active);
                if(!Map.of("enable",true).equals(lastRule(active).get("config"))
                    || !activeFilter.target(true).equals(filter.target(true)))throw conflict();
                requireLink(id,enableKey,path,enabled,current,filter,false,activeFilter);
                if(!unsent(enabled,"rest_mcp_stable_write_version")){
                    current=advanced(enabled,current);
                    filter=activeFilter;
                    headKey=enableKey;
                }
            }
            heads.add(new CandidateHead(new Head(headKey,filter,current,n.digest(filter.target(false))),false));
        }
        return new CandidateBatch(id,hidden,FORMATTER.name(batch),List.copyOf(heads));
    }

    private void requireLink(String id,String key,String path,Map<String,Object> record,RestMcpStableNativeObjects.Identity base,
                             RestMcpStableFilter shape,boolean privateBase,RestMcpStableFilter target) {
        if(!path.equals(record.get("resource_path")) || !base.uid().equals(record.get("resource_uid"))
            || !base.version().equals(record.get("rest_mcp_stable_base_version")))throw conflict();
        var baseline=unseal(record,"encrypted_baseline",id,key);
        if(!base.equals(shape.require(baseline,privateBase)) || !n.digest(baseline).equals(record.get("baseline_digest")))throw conflict();
        var saved=content(id,key,record);
        if(!base.equals(target.require(saved,false)))throw conflict();
    }

    private Map<String,Object> content(String id,String key,Map<String,Object> record) {
        if(record==null || !(Boolean.FALSE.equals(record.get("shared_resource")) || Integer.valueOf(0).equals(record.get("shared_resource"))))throw conflict();
        var saved=unseal(record,"encrypted_target",id,key);
        if(saved==null || !n.digest(saved).equals(record.get("desired_digest")))throw conflict();
        return saved;
    }

    private static boolean unsent(Map<String,Object> record,String versionColumn) {
        if(!"PLANNED".equals(record.get("state")))return false;
        if(record.get("applied_uid")!=null || record.get(versionColumn)!=null)throw conflict();
        return true;
    }

    private static RestMcpStableNativeObjects.Identity applied(Map<String,Object> record,String versionColumn) {
        if(!"APPLIED".equals(record.get("state")) || !(record.get("applied_uid") instanceof String uid) || uid.isBlank()
            || !(record.get(versionColumn) instanceof String version) || version.isBlank())throw conflict();
        return new RestMcpStableNativeObjects.Identity(uid,version);
    }

    private static RestMcpStableNativeObjects.Identity advanced(Map<String,Object> record,RestMcpStableNativeObjects.Identity base) {
        var identity=applied(record,"rest_mcp_stable_write_version");
        if(!base.uid().equals(identity.uid()) || base.version().equals(identity.version()))throw conflict();
        return identity;
    }

    private static void requirePair(List<String> epochs) {
        if(epochs==null || epochs.size()!=2 || epochs.stream().anyMatch(e -> e==null || !e.matches("[0-9a-f]{64}"))
            || epochs.getFirst().equals(epochs.getLast()))throw conflict();
    }

    void requireOld(Map<String,Object> job,String stable,NativeMutationLease.Handle writer,Runnable renew,boolean detached) {
        outsideTransaction();
        Runnable lease=() -> { renew.run(); claimant.requireClaim(job,writer); };
        var states=preflight((String)job.get("id"),oldBatch(job,stable,lease),false,lease);
        if(detached && states.stream().anyMatch(state -> state.retirement().done()==null))throw conflict();
    }

    void retireOld(Map<String,Object> job,String stable,NativeMutationLease.Handle writer,Runnable renew) {
        outsideTransaction();
        Runnable lease=() -> { renew.run(); claimant.requireClaim(job,writer); };
        var id=(String)job.get("id");
        var batch=oldBatch(job,stable,lease);
        var states=preflight(id,batch,false,lease);
        for(var state:states) move(id,batch.hidden(),state.retirement(),true,lease);
        preflight(id,batch,false,lease);
    }

    List<RestMcpPrivateCleanup.Target> admittedFilters(Map<String,Object> job,String stable,String admitted,Runnable lease) {
        var batch=oldBatch(job,stable,lease);
        if(!admitted.equals(batch.job()))throw conflict();
        return batch.heads().stream().map(head->{
            var filter=head.filter();
            return new RestMcpPrivateCleanup.Target(filter.path,head.digest(),head.identity(),()->{
                var live=n.readRestMcpStableFilter(filter);
                if(live!=null)filter.require(live,false);
                return live;
            },expected->n.deleteRestMcpStableFilter(filter,expected));
        }).toList();
    }

    /** Prove the candidate no longer selects the entry before re-attaching any prior filter. */
    Restoration restoreOld(Map<String,Object> job,String stable,NativeMutationLease.Handle writer,Runnable renew,CandidateRetired candidateRetired) {
        outsideTransaction();
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        var id=(String)job.get("id");
        var batch=oldBatch(job,stable,lease);
        var states=preflight(id,batch,true,lease);
        if(states.stream().anyMatch(state -> state.restoration()!=null)) {
            if(candidateRetired==null)throw conflict();
            var epochs=candidateRetired.verify(lease);
            requirePair(epochs);
            // The proof must still refer to the same market admission and known native filter versions.
            if(!batch.job().equals(priorJob(job,stable)))throw conflict();
            states=preflight(id,batch,true,lease);
        }
        var reverse=new ArrayList<>(states);
        Collections.reverse(reverse);
        for(var state:reverse)if(state.restoration()!=null)move(id,batch.hidden(),state.restoration(),false,lease);
        return requireRestored(id,batch,lease);
    }

    /** Re-read the versions after the caller has observed old delivery. No filter will be rewritten. */
    Restoration requireRestoredOld(Map<String,Object> job,String stable,NativeMutationLease.Handle writer,Runnable renew) {
        outsideTransaction();
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        return requireRestored((String)job.get("id"),oldBatch(job,stable,lease),lease);
    }

    @FunctionalInterface interface RestoredDelivery {
        List<String> verify(String jobId,String path,String stable,String formatter,Map<String,Object> format,
            Map<String,Object> router,Map<String,Object> authorizer,Runnable lease);
    }

    /** Observe the exact journaled batch, not a fresh projection requiring the failed deployment to be online. */
    List<String> verifyRestoredDelivery(Map<String,Object> job,String stable,NativeMutationLease.Handle writer,
        Runnable renew,RestoredDelivery observer) {
        outsideTransaction();
        Runnable lease=() -> { renew.run(); claimant.requireRollbackClaim(job,writer); };
        lease.run();
        var prior=RestMcpPriorAdmission.resolve(n,job,stable);
        var batch=oldBatch(job,stable,lease);
        String id=(String)job.get("id");
        var before=requireRestored(id,batch,lease);
        if(!prior.jobId().equals(before.previous))throw conflict();
        var specs=new java.util.EnumMap<RestMcpStableFilter.Role,Map<String,Object>>(RestMcpStableFilter.Role.class);
        for(var role:RestMcpStableFilter.Role.values()) {
            var head=batch.heads().stream().filter(h -> role.name(prior.batch()).equals(h.filter().name)).findFirst().orElseThrow();
            specs.put(role,GatewayInventory.map(head.filter().target(false).get("spec")));
        }
        var epochs=observer.verify(prior.jobId(),prior.publicPath(),stable,FORMATTER.name(prior.batch()),
            specs.get(FORMATTER),specs.get(ROUTER),specs.get(AUTHORIZER),lease);
        requirePair(epochs);
        var after=requireRestored(id,oldBatch(job,stable,lease),lease);
        if(!before.previous.equals(after.previous) || !identities(before).equals(identities(after)))throw conflict();
        return List.copyOf(epochs);
    }

    private static List<RestMcpStableNativeObjects.Identity> identities(Restoration restoration) {
        return restoration.results.stream().map(Result::identity).toList();
    }

    /** Same cancellation transaction as carrying the restored entry and releasing the market operation. */
    void carryRestoredOld(Map<String,Object> job,String stable,NativeMutationLease.Handle writer,Restoration restored) {
        if(!TransactionSynchronizationManager.isActualTransactionActive() || restored==null || !restored.job.equals(job.get("id")))throw conflict();
        claimant.requireRollbackClaim(job,writer);
        if(!restored.previous.equals(priorJob(job,stable)))throw conflict();
        for(var result:restored.results)if(result.changed()){
            var head=result.head();
            if(n.catalog.db.update("""
                UPDATE capability_native_step SET rest_mcp_stable_write_version=? WHERE job_id=? AND step_key=?
                  AND state='APPLIED' AND applied_uid=? AND rest_mcp_stable_write_version=? AND desired_digest=?
                """,result.identity().version(),restored.previous,head.key(),head.identity().uid(),head.identity().version(),head.digest())!=1)
                throw conflict();
            mark(restored.job,RESTORE+head.filter().name,"APPLIED",result.identity());
            mark(restored.job,RETIRE+head.filter().name,"APPLIED",null);
        }
        // A restoration can resume when a planned-but-unsent retirement was interrupted.
        for(var head:restored.results.stream().map(Result::head).toList()){
            var row=row(restored.job,RETIRE+head.filter().name);
            if(row!=null && "PLANNED".equals(row.get("state")))mark(restored.job,RETIRE+head.filter().name,"PLANNED",null);
        }
    }

    private Restoration requireRestored(String id,Batch batch,Runnable lease) {
        var results=new ArrayList<Result>();
        for(var state:preflight(id,batch,true,lease)){
            var restored=state.restoration();
            if(restored!=null && restored.done()==null)throw conflict();
            results.add(new Result(state.head(),restored==null?state.head().identity():restored.done(),restored!=null));
        }
        return new Restoration(id,batch.job(),results);
    }

    private void mark(String id,String key,String state,RestMcpStableNativeObjects.Identity expected) {
        int count=expected==null?n.catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state=?",id,key,state)
            :n.catalog.db.update("""
                UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state=?
                  AND applied_uid=? AND rest_mcp_stable_write_version=?
                """,id,key,state,expected.uid(),expected.version());
        if(count!=1)throw conflict();
    }

    private List<State> preflight(String id,Batch batch,boolean rollingBack,Runnable lease) {
        checkHidden(batch.hidden(),lease);
        var states=new ArrayList<State>();
        for(var head:batch.heads()){
            lease.run();
            var retirement=readMove(id,head,head.identity(),true);
            var restoration=retirement.done()==null?null:readMove(id,head,retirement.done(),false);
            if((restoration==null || !rollingBack) && row(id,RESTORE+head.filter().name)!=null)throw conflict();
            if(!rollingBack)restoration=null;
            boolean detached=retirement.done()!=null && (restoration==null || restoration.done()==null);
            var expected=restoration!=null && restoration.done()!=null?restoration.done():detached?retirement.done():head.identity();
            requireCurrent(head.filter(),detached,expected);
            states.add(new State(head,retirement,restoration));
        }
        lease.run();
        return List.copyOf(states);
    }

    private void checkHidden(String hidden,Runnable lease) {
        lease.run();
        if(n.request(n.ingress+hidden,"GET",null)!=null)throw conflict();
        lease.run();
    }

    private Move readMove(String id,Head head,RestMcpStableNativeObjects.Identity start,boolean retiring) {
        return readMove(id,head,start,retiring,retiring?RETIRE:RESTORE);
    }

    private Move readMove(String id,Head head,RestMcpStableNativeObjects.Identity start,boolean retiring,String prefix) {
        var filter=head.filter();
        var key=prefix+filter.name;
        var recorded=row(id,key);
        if(recorded==null)return new Move(head,start,null);
        if(start==null || !filter.path.equals(recorded.get("resource_path")) || !start.uid().equals(recorded.get("resource_uid"))
            || !start.version().equals(recorded.get("rest_mcp_stable_base_version"))
            || !n.digest(filter.target(!retiring)).equals(recorded.get("baseline_digest"))
            || !n.digest(filter.target(retiring)).equals(recorded.get("desired_digest"))
            || !filter.target(retiring).equals(unseal(recorded,"encrypted_target",id,key)))throw conflict();
        if("PLANNED".equals(recorded.get("state")) && recorded.get("applied_uid")==null && recorded.get("rest_mcp_stable_write_version")==null)
            return new Move(head,start,null);
        if(!"APPLIED".equals(recorded.get("state")) || !start.uid().equals(recorded.get("applied_uid"))
            || !(recorded.get("rest_mcp_stable_write_version") instanceof String version)
            || start.version().equals(version) || head.identity().version().equals(version))throw conflict();
        return new Move(head,start,new RestMcpStableNativeObjects.Identity(start.uid(),version));
    }

    private void move(String id,String hidden,Move move,boolean retiring,Runnable lease) {
        move(id,hidden,move,retiring,retiring?RETIRE:RESTORE,lease);
    }

    private void move(String id,String hidden,Move move,boolean retiring,String prefix,Runnable lease) {
        if(move.done()!=null)return;
        var head=move.head();
        var filter=head.filter();
        var start=move.start();
        var key=prefix+filter.name;
        lease.run();
        requireCurrent(filter,!retiring,start);
        checkHidden(hidden,lease);
        if(row(id,key)==null && n.catalog.db.update("""
            INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,baseline_digest,desired_digest,
              encrypted_target,rest_mcp_stable_base_version) VALUES(?,?,?,FALSE,?,?,?,?,?)
            """,id,key,filter.path,start.uid(),n.digest(filter.target(!retiring)),n.digest(filter.target(retiring)),
            n.catalog.vault.encrypt(encode(filter.target(retiring)),id+":"+key),start.version())!=1)throw conflict();
        if(n.catalog.db.update("UPDATE capability_native_step SET state='STABLE_WRITING' WHERE job_id=? AND step_key=? AND state='PLANNED'",id,key)!=1)
            throw conflict();
        lease.run();
        var done=filter.require(n.writeRestMcpStableFilter(filter,retiring,start),retiring);
        if(!start.uid().equals(done.uid()) || start.version().equals(done.version()) || head.identity().version().equals(done.version()))throw conflict();
        lease.run();
        if(n.catalog.db.update("""
            UPDATE capability_native_step SET state='APPLIED',applied_uid=?,rest_mcp_stable_write_version=?
              WHERE job_id=? AND step_key=? AND state='STABLE_WRITING' AND rest_mcp_stable_write_version IS NULL
            """,done.uid(),done.version(),id,key)!=1)throw conflict();
        requireCurrent(filter,retiring,done);
        lease.run();
    }

    private Batch oldBatch(Map<String,Object> job,String stable,Runnable lease) {
        lease.run();
        String cap=(String)job.get("capability_id");
        var prior=RestMcpPriorAdmission.resolve(n,job,stable);
        var owner=prior.jobId();
        var batch=prior.batch();
        var hidden=prior.hidden();
        var key=RestMcpStablePluginJournal.PREFIX+FORMATTER.name(batch);
        var formatter=row(owner,key);
        if(formatter==null || !hidden.equals(selector(unseal(formatter,"encrypted_baseline",owner,key))))throw conflict();
        var heads=new ArrayList<Head>();
        for(var role:List.of(ROUTER,FORMATTER,AUTHORIZER)){
            String name=role.name(batch);
            String headKey=switch(role){
                case ROUTER -> RestMcpStablePluginJournal.ENABLE_PREFIX+name;
                case FORMATTER -> RestMcpStablePluginJournal.PREFIX+name;
                case AUTHORIZER -> RestMcpStableEntryJournal.PREFIX+name;
            };
            var row=row(owner,headKey);
            if(row==null || !"APPLIED".equals(row.get("state")) || !(n.wasm+name).equals(row.get("resource_path")))throw conflict();
            var content=unseal(row,"encrypted_target",owner,headKey);
            var filter=new RestMcpStableFilter(n.connection,role,batch,cap,stable,hidden,content);
            var digest=n.digest(filter.target(false));
            if(!digest.equals(row.get("desired_digest")))throw conflict();
            if(role==ROUTER && !Map.of("enable",true).equals(lastRule(content).get("config")))throw conflict();
            if(role!=AUTHORIZER){
                var creation=row(owner,RestMcpAggregateStage.protectedStep(name));
                if(creation==null || !"APPLIED".equals(creation.get("state")) || !filter.path.equals(creation.get("resource_path"))
                    || !n.digest(filter.target(true)).equals(creation.get("desired_digest")) || !row.get("applied_uid").equals(creation.get("applied_uid")))
                    throw conflict();
            }
            heads.add(new Head(headKey,filter,new RestMcpStableNativeObjects.Identity((String)row.get("applied_uid"),
                (String)row.get("rest_mcp_stable_write_version")),digest));
        }
        return new Batch(owner,hidden,List.copyOf(heads));
    }

    private String priorJob(Map<String,Object> job,String stable) {
        return RestMcpPriorAdmission.resolve(n,job,stable).jobId();
    }

    private void requireCurrent(RestMcpStableFilter filter,boolean retired,RestMcpStableNativeObjects.Identity expected) {
        if(!expected.equals(filter.require(n.readRestMcpStableFilter(filter),retired)))throw conflict();
    }

    private static Map<String,Object> lastRule(Map<String,Object> plugin) {
        var spec=GatewayInventory.map(plugin.get("spec"));
        if(!(spec.get("matchRules") instanceof List<?> rows) || rows.isEmpty())throw conflict();
        return GatewayInventory.map(rows.getLast());
    }

    private static String selector(Map<String,Object> plugin) {
        if(!(lastRule(plugin).get("ingress") instanceof List<?> entries) || entries.size()!=1 || !(entries.getFirst() instanceof String entry)
            || !entry.matches("platform-probe-[a-z0-9-]+"))throw conflict();
        return entry;
    }

    private Map<String,Object> row(String id,String key) {
        var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
        return rows.isEmpty()?null:rows.getFirst();
    }

    private Map<String,Object> unseal(Map<String,Object> row,String column,String owner,String key) {
        if(!(row.get(column) instanceof String encrypted))throw conflict();
        return n.json.readValue(n.catalog.vault.decrypt(encrypted,owner+":"+key),Map.class);
    }

    private static void outsideTransaction() {
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Native stable filter operation inside SQL transaction");
    }
}
