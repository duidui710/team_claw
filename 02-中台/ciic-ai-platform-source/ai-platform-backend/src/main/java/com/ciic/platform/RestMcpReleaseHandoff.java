package com.ciic.platform;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.*;

/** Dedicated dispatcher for protected preparation, verified public admission and cancellation. */
final class RestMcpReleaseHandoff {
    static final String PROFILE = "REST_MCP_AGGREGATE";
    static final String WAIT = "REST_MCP_WAIT_DEPLOYMENT";
    static final String VERIFIED = "REST_MCP_DEPLOYMENT_VERIFIED";
    static final String PREPARED = "REST_MCP_NATIVE_PREPARED";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final String NOT_AVAILABLE = "REST_MCP_HANDOFF_UNAVAILABLE";
    private final CapabilityCatalog catalog;
    private final CapabilityNativeAdapter adapter;
    private final CapabilityExecution worker;
    private final RestMcpPublicRecovery recovery;
    private final PublicationDelivery publication;

    @FunctionalInterface interface PublicationDelivery {
        List<String> observe(String job,String path,String formatter,RestMcpStableEntry.Projection projection,
                            boolean enabled,Set<String> gatewayPins,Runnable heartbeat);
    }

    RestMcpReleaseHandoff(CapabilityCatalog catalog, CapabilityNativeAdapter adapter, CapabilityExecution worker) {
        this(catalog,adapter,worker,null,null);
    }

    RestMcpReleaseHandoff(CapabilityCatalog catalog, CapabilityNativeAdapter adapter, CapabilityExecution worker,
        RestMcpPublicRecovery recovery,PublicationDelivery publication) {
        this.catalog = catalog;
        this.adapter = adapter;
        this.worker = worker;
        this.recovery = recovery;
        this.publication = publication;
    }

    /** Called with the capability locked; readiness alone does not authorize a Market grant. */
    static void requireCommittedGrantAdmission(org.springframework.jdbc.core.JdbcTemplate db, String cap,
                                               String revision, Snapshot snapshot) {
        String release = null;
        for (var iface : snapshot.interfaces()) {
            if (!McpRestNative.multipleSources(iface)) throw grantAdmissionUnverified();
            var admitted = db.queryForList("""
                SELECT a.job_id,a.manifest_digest,a.generation,a.owner_config_digest,r.config_digest,v.receipt_json
                  FROM capability_rest_mcp_deployment_admission a
                  JOIN capability_job j ON j.id=a.job_id AND j.capability_id=a.capability_id
                  JOIN capability c ON c.id=a.capability_id AND c.active_revision_id=j.revision_id
                  JOIN capability_revision r ON r.id=j.revision_id AND r.capability_id=c.id AND r.state='RELEASED'
                  JOIN capability_path_claim p ON p.capability_id=c.id AND p.path=?
                  JOIN capability_rest_mcp_deployment_verified v ON v.job_id=a.job_id AND v.interface_id=a.interface_id
                     AND v.manifest_digest=a.manifest_digest AND v.generation=a.generation
                 WHERE c.id=? AND c.type='MCP' AND c.status='PUBLISHED' AND r.id=? AND a.interface_id=?
                   AND j.kind='RELEASE' AND j.execution_profile=? AND j.state='SUCCEEDED' AND j.phase='COMPLETE'
                """,iface.path(),cap,revision,iface.interfaceId(),PROFILE);
            if (admitted.size()!=1) throw grantAdmissionUnverified();
            var row=admitted.getFirst();
            RestMcpOwnerAttestation.Verified receipt;
            try {
                receipt=JSON.readValue((String)row.get("receipt_json"),RestMcpOwnerAttestation.Verified.class);
            } catch (tools.jackson.core.JacksonException invalid) {
                throw grantAdmissionUnverified();
            }
            if (receipt==null || !RestMcpDeploymentStore.jobId(receipt.jobId())
                || (release!=null && !release.equals(receipt.jobId())) || !receipt.jobId().equals(row.get("job_id"))
                || !iface.interfaceId().equals(receipt.interfaceId())
                || !matchesGrantDigest(receipt.configDigest(),row.get("config_digest"))
                || !matchesGrantDigest(receipt.manifestDigest(),row.get("manifest_digest"))
                || !matchesGrantDigest(receipt.generation(),row.get("generation"))
                || !matchesGrantDigest(receipt.ownerConfigDigest(),row.get("owner_config_digest")))
                throw grantAdmissionUnverified();
            release=receipt.jobId();
        }
    }

    private static boolean matchesGrantDigest(String digest,Object expected) {
        return digest!=null && digest.matches("[0-9a-f]{64}") && digest.equals(expected);
    }

    private static ApiException grantAdmissionUnverified() {
        return new ApiException(409,"REST_MCP_GRANT_ADMISSION_UNVERIFIED",
            "当前上线版本尚未确认，暂不能变更授权。请联系能力负责人确认发布状态。");
    }

    void run(Map<String,Object> reserved, String token, RestMcpDeploymentWitness witness) {
        String id = (String) reserved.get("id");
        String cap = (String) reserved.get("capability_id");
        String revision = (String) reserved.get("revision_id");
        if (!"RELEASE".equals(reserved.get("kind")) || revision == null) throw conflict();
        if (Set.of("ROLLBACK_REQUESTED", "ROLLING_BACK").contains(reserved.get("state"))) {
            compensate(reserved, token, id, cap, revision);
            return;
        }
        if (!catalog.restMcpDeploymentHandoffEnabled || adapter.connection.restMcpReceiver == null) throw unsupported();
        if (VERIFIED.equals(reserved.get("phase"))) {
            prepare(reserved, token, id, cap, revision, witness);
            return;
        }
        if (PREPARED.equals(reserved.get("phase"))) {
            publish(reserved,token,id,cap,revision,witness);
            return;
        }
        if (!"PREPARE".equals(reserved.get("phase"))) throw conflict();
        Runnable heartbeat = () -> worker.renew(id, token);
        var frozen = catalog.db.queryForMap("SELECT snapshot_json,config_digest FROM capability_revision WHERE id=? AND capability_id=?", revision, cap);
        var claim = new LinkedHashMap<>(reserved);
        claim.put("lease_token", token);
        var requests = decode((String) frozen.get("snapshot_json")).interfaces().stream()
            .filter(McpRestNative::multipleSources)
            .map(iface -> RestMcpAggregateStage.deploymentRequest(adapter, claim, iface.interfaceId(), heartbeat)).toList();
        if (requests.isEmpty() || requests.stream().anyMatch(r -> !Objects.equals(frozen.get("config_digest"),r.enrollment().release().configurationDigest())))
            throw conflict();
        // Manifest and phase are committed together. Dropping the lease at this point cannot publish or resubmit the job.
        catalog.tx.executeWithoutResult(s -> {
            lock(reserved, token, id, cap, revision, "EXECUTING");
            var current = revision(revision, cap);
            if (!Objects.equals(current.get("config_digest"), frozen.get("config_digest"))
                || !Objects.equals(current.get("snapshot_json"), frozen.get("snapshot_json"))) throw conflict();
            catalog.db.update("INSERT INTO capability_rest_mcp_deployment_request(job_id,manifest_json) VALUES(?,?)",id,encode(requests));
            catalog.db.update("UPDATE capability_job SET phase=?,state='RETRY_WAIT',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",WAIT,id);
        });
    }

    private void prepare(Map<String,Object> job, String token, String id, String cap, String revision, RestMcpDeploymentWitness witness) {
        if (!witness.enabled() || adapter.restMcpStageRouterUrl.isBlank() || adapter.mcpRestPluginUrl.isBlank())
            throw new ApiException(503,"REST_MCP_PREPARATION_UNAVAILABLE","尚未配置多上游工具的网关准备条件，未开放入口。");
        var store=new RestMcpDeploymentStore(catalog.db);
        var claims=pending(store,id,false);
        List<RestMcpOwnerAttestation.Verified> seen;
        try { seen=witness.verify(claims,adapter.connection.restMcpReceiver); }
        catch (IOException unavailable) { throw new ApiException(503,"REST_MCP_RECEIVER_NOT_READY","尚未确认工具私有服务仍可用，未继续准备网关。"); }
        var router=adapter.restMcpStageRouterUrl;
        var scoped=new LinkedHashMap<>(job);
        scoped.put("lease_token",token);
        try (var writer=new NativeMutationLease(catalog.db,catalog.tx).acquire(id)) {
            Runnable heartbeat=() -> { worker.renew(id,token); writer.renew(); };
            catalog.tx.executeWithoutResult(s -> verifyLocked(job,token,id,cap,revision,writer,store,claims,seen));
            heartbeat.run();
            adapter.bindTarget();
            // Compare all sources against the original frozen manifest before any object can be created.
            for (var claim:claims) {
                var original=claim.request();
                var iface=original.enrollment().release().interfaceId();
                if (!original.equals(RestMcpAggregateStage.deploymentRequest(adapter,scoped,iface,heartbeat))) throw conflict();
            }
            boolean stableConfigured=!adapter.restMcpStableExtAuthUrl.isBlank();
            if (seen.stream().anyMatch(e -> (e.issuerRoute()!=null)!=stableConfigured)) throw RestMcpStableEntry.invalid();
            if (stableConfigured) {
                // Do not count a partial batch as prepared for activation: this worker has no ordinary
                // interface writer and cannot silently skip an ordinary interface from a mixed release.
                if (decode((String)catalog.db.queryForMap("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
                    revision,cap).get("snapshot_json")).interfaces().size()!=claims.size()) throw RestMcpStableEntry.invalid();
            }
            for (int i=0;i<claims.size();i++) {
                var request=claims.get(i).request();
                var evidence=seen.get(i);
                // Version derivation is peer-independent; all gateway identities are still compared against V70.
                var representative=evidence.gatewayPins().stream().min(String::compareTo).orElseThrow(RestMcpReleaseHandoff::conflict);
                var binding=RestMcpDeploymentBindings.protectedBindings(request.enrollment(),representative,
                    adapter.connection.restMcpReceiver.authority(),evidence.generation());
                var stable=stableConfigured ? new RestMcpStableEntry.Inputs(request,evidence,adapter.restMcpStableExtAuthUrl,
                    adapter.restMcpStableTlsSecret) : null;
                RestMcpAggregateStage.prepareProtected(adapter,scoped,request.enrollment().release().interfaceId(),router,binding,stable,heartbeat);
            }
            catalog.tx.executeWithoutResult(s -> {
                verifyLocked(job,token,id,cap,revision,writer,store,claims,seen);
                // Prepared is not published. Stable entry and V69 are deliberately untouched.
                catalog.db.update("UPDATE capability_job SET phase=?,state='RETRY_WAIT',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",PREPARED,id);
            });
        }
    }

    private record Candidate(RestMcpAggregateStage.DeploymentRequest request, RestMcpOwnerAttestation.Verified owner,
                             RestMcpAggregateStage.ProtectedBindings bindings, RestMcpStableEntry.Inputs inputs,
                             RestMcpAggregateStage.StablePreparation prepared, RestMcpStableNativeObjects objects) { }

    private void publish(Map<String,Object> job,String token,String id,String cap,String revision,RestMcpDeploymentWitness witness) {
        if(publication==null || !witness.enabled() || adapter.restMcpStageRouterUrl.isBlank() || adapter.restMcpStableExtAuthUrl.isBlank())
            throw unsupported();
        var store=new RestMcpDeploymentStore(catalog.db);
        var claims=pending(store,id,false);
        var seen=observeOwner(witness,claims,()->worker.renew(id,token));
        var scoped=new LinkedHashMap<>(job);
        scoped.put("lease_token",token);
        boolean replacing=job.get("previous_revision_id")!=null;
        try(var writer=new NativeMutationLease(catalog.db,catalog.tx).acquire(id)) {
            Runnable heartbeat=()->{worker.renew(id,token);writer.renew();};
            catalog.tx.executeWithoutResult(s->verifyLocked(job,token,id,cap,revision,writer,store,claims,seen));
            adapter.bindTarget();
            var entries=new RestMcpStableEntryJournal(adapter);
            var filters=new RestMcpStableFilterHandoff(adapter);
            var plugins=new RestMcpStablePluginJournal(adapter);
            var candidates=new ArrayList<Candidate>();
            var previous=new LinkedHashMap<String,String>();
            if(replacing)requireSamePublicScope(job,claims);
            for(int i=0;i<claims.size();i++) {
                var request=claims.get(i).request();
                var owner=seen.get(i);
                var iface=request.enrollment().release().interfaceId();
                if(owner.issuerRoute()==null || !request.equals(RestMcpAggregateStage.deploymentRequest(adapter,scoped,iface,heartbeat)))throw conflict();
                var representative=owner.gatewayPins().stream().min(String::compareTo).orElseThrow(RestMcpReleaseHandoff::conflict);
                var binding=RestMcpDeploymentBindings.protectedBindings(request.enrollment(),representative,
                    adapter.connection.restMcpReceiver.authority(),owner.generation());
                var inputs=new RestMcpStableEntry.Inputs(request,owner,adapter.restMcpStableExtAuthUrl,adapter.restMcpStableTlsSecret);
                var prepared=inspect(scoped,request,binding,inputs,heartbeat);
                var objects=new RestMcpStableNativeObjects(adapter.connection,cap,id,prepared);
                entries.requirePublishable(scoped,objects,heartbeat);
                if(replacing) {
                    var prior=RestMcpPriorAdmission.resolve(adapter,scoped,objects.entry());
                    if(!prior.interfaceId().equals(iface) || !prior.publicPath().equals(request.publicPath()))throw conflict();
                    previous.put(iface,prior.jobId());
                    filters.requireOld(scoped,objects.entry(),writer,heartbeat,false);
                }
                candidates.add(new Candidate(request,owner,binding,inputs,prepared,objects));
            }
            requireAdmission(cap,previous,false);
            for(var c:candidates) {
                if(replacing)filters.retireOld(scoped,c.objects().entry(),writer,heartbeat);
                entries.apply(scoped,c.objects(),RestMcpStableNativeObjects.Resource.AUTHORIZER,writer,heartbeat);
                entries.apply(scoped,c.objects(),RestMcpStableNativeObjects.Resource.ENTRY,writer,heartbeat);
                plugins.promote(scoped,c.prepared(),false,writer,heartbeat);
                plugins.promote(scoped,c.prepared(),true,writer,heartbeat);
            }
            var pair=new ReplicaPair();
            for(var c:candidates)plugins.activateRouter(scoped,c.prepared(),writer,heartbeat,(j,path,formatter,projection,enabled,lease)->
                pair.require(publication.observe(j,path,formatter,projection,enabled,c.owner().gatewayPins(),lease)));
            // Reconfirm the live private owners, then bracket the common data-plane observation with native readback.
            var confirmed=observeOwner(witness,claims,heartbeat);
            if(!seen.equals(confirmed))throw waiting();
            for(var c:candidates) {
                if(!c.prepared().equals(inspect(scoped,c.request(),c.bindings(),c.inputs(),heartbeat)))throw conflict();
                entries.requireClosedReceipts(scoped,c.objects(),heartbeat);
                if(replacing)filters.requireOld(scoped,c.objects().entry(),writer,heartbeat,true);
            }
            heartbeat.run();
            catalog.tx.executeWithoutResult(s->{
                verifyLocked(job,token,id,cap,revision,writer,store,claims,confirmed);
                requireAdmission(cap,previous,true);
                for(var c:candidates) {
                    var owner=c.owner();
                    if(replacing) {
                        if(catalog.db.update("""
                            UPDATE capability_rest_mcp_deployment_admission SET job_id=?,manifest_digest=?,generation=?,owner_config_digest=?
                             WHERE capability_id=? AND interface_id=? AND job_id=?
                            """,id,owner.manifestDigest(),owner.generation(),owner.ownerConfigDigest(),cap,owner.interfaceId(),previous.get(owner.interfaceId()))!=1)throw conflict();
                    } else if(catalog.db.update("""
                        INSERT INTO capability_rest_mcp_deployment_admission(capability_id,interface_id,job_id,manifest_digest,generation,owner_config_digest)
                         VALUES(?,?,?,?,?,?)
                        """,cap,owner.interfaceId(),id,owner.manifestDigest(),owner.generation(),owner.ownerConfigDigest())!=1)throw conflict();
                }
                catalog.db.update("UPDATE capability_revision SET state='RELEASED' WHERE id=?",revision);
                catalog.db.update("""
                    UPDATE capability SET active_revision_id=?,status='PUBLISHED',health_state='UNKNOWN',first_review_approved=TRUE,
                      active_operation_id=NULL,version=version+1 WHERE id=?
                    """,revision,cap);
                worker.finishOperationClaims(cap,revision);
                catalog.db.update("UPDATE capability_job SET state='SUCCEEDED',phase='COMPLETE',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",id);
                catalog.audit((String)job.get("actor_id"),"capability.release.complete",cap);
            });
        }
    }

    private RestMcpAggregateStage.StablePreparation inspect(Map<String,Object> job,RestMcpAggregateStage.DeploymentRequest request,
        RestMcpAggregateStage.ProtectedBindings bindings,RestMcpStableEntry.Inputs inputs,Runnable heartbeat) {
        return RestMcpAggregateStage.inspectProtected(adapter,job,request.enrollment().release().interfaceId(),
            adapter.restMcpStageRouterUrl,bindings,inputs,heartbeat);
    }

    // Replacing an exact stable entry is supported. A changed entry set requires an explicit removal/migration flow.
    private void requireSamePublicScope(Map<String,Object> job,List<RestMcpDeploymentStore.Claimed> claims) {
        var old=decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",String.class,
            job.get("previous_revision_id"),job.get("capability_id"))).interfaces();
        if(old.size()!=claims.size() || old.stream().anyMatch(i->!McpRestNative.multipleSources(i) || claims.stream().noneMatch(c->
            i.interfaceId().equals(c.request().enrollment().release().interfaceId()) && i.path().equals(c.request().publicPath())
                && adapter.stable(i).equals(c.request().stableEntry()))))throw conflict();
    }

    private void requireAdmission(String capability,Map<String,String> previous,boolean lock) {
        var rows=catalog.db.queryForList("SELECT interface_id,job_id FROM capability_rest_mcp_deployment_admission WHERE capability_id=?"
            +(lock?" FOR UPDATE":""),capability);
        if(rows.size()!=previous.size() || rows.stream().anyMatch(r->!Objects.equals(r.get("job_id"),previous.get(r.get("interface_id")))))throw conflict();
    }

    private List<RestMcpOwnerAttestation.Verified> observeOwner(RestMcpDeploymentWitness witness,List<RestMcpDeploymentStore.Claimed> claims,Runnable heartbeat) {
        heartbeat.run();
        try {
            var evidence=witness.verify(claims,adapter.connection.restMcpReceiver);
            heartbeat.run();
            return evidence;
        } catch(IOException unavailable) { throw new ApiException(503,"REST_MCP_RECEIVER_NOT_READY","尚未确认工具私有服务仍可用，未开放工具调用。"); }
    }

    private static final class ReplicaPair {
        private Set<String> observed;
        List<String> require(List<String> pair) {
            if(pair==null || pair.size()!=2 || pair.stream().anyMatch(p->p==null || !p.matches("[0-9a-f]{64}"))
                || pair.getFirst().equals(pair.getLast()))throw waiting();
            var current=Set.copyOf(pair);
            if(observed==null)observed=current;
            else if(!observed.equals(current))throw waiting();
            return List.copyOf(pair);
        }
    }

    private static ApiException waiting() {
        return new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","暂未确认同两台网关已生效，当前发布会继续重试。");
    }

    private void verifyLocked(Map<String,Object> job, String token, String id, String cap, String revision,
                              NativeMutationLease.Handle writer, RestMcpDeploymentStore store,
                              List<RestMcpDeploymentStore.Claimed> claims, List<RestMcpOwnerAttestation.Verified> seen) {
        lock(job,token,id,cap,revision,"EXECUTING");
        writer.requireCurrent(id,true);
        if (!claims.equals(pending(store,id,true)) || claims.size()!=seen.size()) throw conflict();
        var rows=catalog.db.queryForList("""
            SELECT interface_id,manifest_digest,generation,receipt_json
              FROM capability_rest_mcp_deployment_verified WHERE job_id=? FOR UPDATE
            """,id);
        if (rows.size()!=seen.size()) throw conflict();
        var byInterface=new LinkedHashMap<String,Map<String,Object>>();
        rows.forEach(row -> byInterface.put((String)row.get("interface_id"),row));
        for (var proof:seen) {
            var stored=byInterface.remove(proof.interfaceId());
            if (stored==null || !proof.manifestDigest().equals(stored.get("manifest_digest"))
                || !proof.generation().equals(stored.get("generation"))) throw conflict();
            var pinned=JSON.readValue((String)stored.get("receipt_json"),RestMcpOwnerAttestation.Verified.class);
            if (!proof.withIssuerRoute(null).equals(pinned.withIssuerRoute(null))) throw conflict();
            if (!Objects.equals(proof.issuerRoute(),pinned.issuerRoute()))
                throw new ApiException(503,"REST_MCP_ISSUER_ROUTE_NOT_READY","私有授权服务的网关地址与本次发布登记不一致，当前入口不变。");
        }
    }

    private List<RestMcpDeploymentStore.Claimed> pending(RestMcpDeploymentStore store, String id, boolean lock) {
        try {
            var claims=store.pendingBatch(id,lock);
            if (!claims.isEmpty()) return claims;
        } catch (IOException invalid) { /* the original manifest is no longer usable */ }
        throw conflict();
    }

    private void compensate(Map<String,Object> job, String token, String id, String cap, String revision) {
        var steps=catalog.tx.execute(s -> {
            lock(job,token,id,cap,revision,"ROLLING_BACK");
            return catalog.db.queryForList("SELECT step_key FROM capability_native_step WHERE job_id=?",String.class,id);
        });
        if (!steps.isEmpty()) {
            var claimed=new LinkedHashMap<>(job);
            claimed.put("lease_token",token);
            try (var writer=new NativeMutationLease(catalog.db,catalog.tx).acquire(id)) {
                Runnable heartbeat = () -> { worker.renew(id,token); writer.renew(); };
                if(RestMcpPublicRecovery.hasPublicWork(steps)) {
                    if(recovery==null)throw new ApiException(503,"REST_MCP_STABLE_OBSERVER_PENDING","网关生效检查尚未配置，未执行入口回退。");
                    recovery.finish(claimed,writer,heartbeat,()->cancel(claimed,token,id,cap,revision));
                } else {
                    adapter.rollbackRestMcpPreparation(claimed,heartbeat);
                    catalog.tx.executeWithoutResult(s -> {
                        writer.requireCurrent(id,false);
                        cancel(claimed,token,id,cap,revision);
                    });
                }
            }
        } else catalog.tx.executeWithoutResult(s -> cancel(job,token,id,cap,revision));
    }

    boolean observeOne(RestMcpDeploymentWitness witness) {
        if (!catalog.restMcpDeploymentHandoffEnabled || !witness.enabled() || adapter.connection.restMcpReceiver==null) return false;
        // Do not take an execution lease during network observation. Cancel may win while both probes are in flight.
        String id=catalog.tx.execute(s -> {
            var rows=catalog.db.queryForList("""
                SELECT id FROM capability_job WHERE kind='RELEASE' AND execution_profile=? AND state='RETRY_WAIT'
                  AND phase=? AND lease_token IS NULL AND next_run_at<=CURRENT_TIMESTAMP(6)
                ORDER BY next_run_at,created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """,PROFILE,WAIT);
            if (rows.isEmpty()) return null;
            var selected=(String)rows.getFirst().get("id");
            catalog.db.update("UPDATE capability_job SET next_run_at=TIMESTAMPADD(SECOND,20,CURRENT_TIMESTAMP(6)) WHERE id=?",selected);
            return selected;
        });
        if (id==null) return false;
        try {
            var claims=new RestMcpDeploymentStore(catalog.db).waitingBatch(id,false);
            var observed=witness.verify(claims,adapter.connection.restMcpReceiver);
            boolean stableConfigured=!adapter.restMcpStableExtAuthUrl.isBlank();
            if (observed.stream().allMatch(e -> (e.issuerRoute()!=null)==stableConfigured)) confirm(id,claims,observed);
        } catch (IOException unavailable) { /* no evidence: leave the bounded retry and cancellation available */ }
        return true;
    }

    boolean confirm(String id, List<RestMcpDeploymentStore.Claimed> claims, List<RestMcpOwnerAttestation.Verified> observed) {
        if (claims.isEmpty() || claims.size()!=observed.size()) return false;
        for (int i=0;i<claims.size();i++) {
            var claim=claims.get(i);
            var release=claim.request().enrollment().release();
            var seen=observed.get(i);
            if (!id.equals(claim.request().jobId()) || !id.equals(seen.jobId()) || !release.interfaceId().equals(seen.interfaceId())
                || !release.configurationDigest().equals(seen.configDigest()) || !claim.manifestDigest().equals(seen.manifestDigest())) return false;
        }
        return Boolean.TRUE.equals(catalog.tx.execute(s -> {
            // Same lock order as cancel; never use a pre-lock snapshot after another operation advanced the job.
            var row=catalog.db.queryForList("""
                SELECT capability_id FROM capability_job WHERE id=? AND kind='RELEASE' AND execution_profile=?
                  AND state='RETRY_WAIT' AND phase=? AND lease_token IS NULL FOR UPDATE
                """,id,PROFILE,WAIT);
            if (row.isEmpty()) return false;
            catalog.db.queryForMap("SELECT id FROM capability WHERE id=? FOR UPDATE",row.getFirst().get("capability_id"));
            try {
                if (!claims.equals(new RestMcpDeploymentStore(catalog.db).waitingBatch(id,true))) return false;
            } catch (IOException invalid) { return false; }
            for (var receipt:observed) {
                catalog.db.update("""
                    INSERT INTO capability_rest_mcp_deployment_verified(job_id,interface_id,manifest_digest,generation,receipt_json)
                    VALUES(?,?,?,?,?)
                    """,id,receipt.interfaceId(),receipt.manifestDigest(),receipt.generation(),encode(receipt));
            }
            catalog.db.update("UPDATE capability_job SET phase=?,error_code=NULL,next_run_at=CURRENT_TIMESTAMP(6) WHERE id=?",VERIFIED,id);
            return true;
        }));
    }

    private Map<String,Object> revision(String id, String cap) {
        var row = catalog.db.queryForMap("SELECT snapshot_json,config_digest,state FROM capability_revision WHERE id=? AND capability_id=? FOR UPDATE",id,cap);
        if (!"RELEASING".equals(row.get("state"))) throw conflict();
        return row;
    }

    private void lock(Map<String,Object> job, String token, String id, String cap, String revision, String state) {
        var rows = catalog.db.queryForList("""
            SELECT phase FROM capability_job WHERE id=? AND capability_id=? AND revision_id=? AND kind='RELEASE'
              AND execution_profile=? AND state=? AND lease_token=? AND lease_until>CURRENT_TIMESTAMP(6) FOR UPDATE
            """,id,cap,revision,PROFILE,state,token);
        var phase=job.get("phase");
        var allowed="ROLLING_BACK".equals(state) ? Set.of("PREPARE",WAIT,VERIFIED,PREPARED) : Set.of("PREPARE",VERIFIED,PREPARED);
        if (rows.size()!=1 || !allowed.contains(phase) || !phase.equals(rows.getFirst().get("phase"))) throw conflict();
        var owner = catalog.db.queryForMap("SELECT status,active_operation_id,active_revision_id FROM capability WHERE id=? FOR UPDATE",cap);
        if (!"PUBLISHING".equals(owner.get("status")) || !id.equals(owner.get("active_operation_id"))
            || !Objects.equals(job.get("previous_revision_id"),owner.get("active_revision_id"))) throw conflict();
    }

    private void cancel(Map<String,Object> job, String token, String id, String cap, String revision) {
        lock(job, token, id, cap, revision, "ROLLING_BACK");
        revision(revision,cap);
        if (Boolean.TRUE.equals(catalog.db.queryForObject("SELECT EXISTS(SELECT 1 FROM capability_native_step WHERE job_id=? AND state<>'COMPENSATED')",Boolean.class,id)))
            throw conflict(); // Never mark the release restored while native work remains unresolved.
        String previous = (String) job.get("previous_revision_id");
        boolean wasReleased = Objects.equals(revision,previous) || Boolean.TRUE.equals(catalog.db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM capability_job WHERE capability_id=? AND revision_id=? AND kind='RELEASE' AND state='SUCCEEDED')
            """,Boolean.class,cap,revision));
        catalog.db.update("DELETE FROM capability_rest_mcp_deployment_request WHERE job_id=?",id);
        catalog.db.update("UPDATE capability_revision SET state=? WHERE id=?",wasReleased?"RELEASED":"READY",revision);
        catalog.db.update("UPDATE capability SET status=?,active_operation_id=NULL,version=version+1 WHERE id=?",previous==null?"OFFLINE":"PUBLISHED",cap);
        worker.finishOperationClaims(cap,previous);
        catalog.db.update("UPDATE capability_job SET state='CANCELLED',phase='RESTORED',error_code=NULL,lease_token=NULL,lease_until=NULL WHERE id=?",id);
        catalog.audit((String)job.get("actor_id"),"capability.operation.restored",cap);
    }

    static ApiException unsupported() {
        return new ApiException(503,NOT_AVAILABLE,"暂时无法准备多上游工具连接。当前上线版本不变。");
    }

    private static ApiException conflict() {
        return new ApiException(409,"REST_MCP_HANDOFF_CONFLICT","发布状态已变化，未继续准备工具连接。");
    }
}
