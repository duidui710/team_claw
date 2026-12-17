package com.ciic.platform;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseAdmission.*;

/** Dispatches untouched protected first releases only. Cancellation is a separate fenced job path. */
@Service
@ConditionalOnProperty(name="platform.capability-native.legacy-mcp-protected-release-enabled",havingValue="true")
final class LegacyMcpProtectedReleaseWorker implements AutoCloseable {
    private final CapabilityCatalog catalog;
    private final LegacyMcpProtectedQueue queue;
    private final NativeMutationLease writer;
    private final CapabilityNativeAdapter adapter;
    private final GatewayInventory inventory;
    private final LegacyMcpProtectedNativeProjection projection;
    private final LegacyMcpReleaseOwnerObserver owner;
    private final LegacyMcpProtectedDeliveryObserver delivery;
    private final LegacyMcpProtectedOwnerStage ownerStage;
    private final LegacyMcpProtectedFirstRelease firstRelease;
    private final AtomicBoolean busy=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"legacy-mcp-protected-release");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired LegacyMcpProtectedReleaseWorker(CapabilityNativeAdapter adapter,GatewayInventory inventory,
        LegacyMcpReleaseOwnerObserver owner,LegacyMcpProtectedOwnerStage ownerStage,
        @Value("${platform.capability-native.gateway-ca-file:}") String gatewayCa,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-observer-origin:}") String origin,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-observer-ca-file:}") String ca,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-observer-token-file:}") String token,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-replica-origins:}") String replicas,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-wasm-url:}") String artifact,
        LegacyMcpProtectedRecoveryWorker recovery) {
        this(adapter,inventory,owner,ownerStage,new LegacyMcpProtectedNativeProjection(adapter.connection,URI.create(artifact)),
            new LegacyMcpProtectedDeliveryObserver(adapter.connection,origin,ca,token,
                new LegacyMcpProtectedReplicaPair(Arrays.stream(replicas.split(",",-1)).map(String::strip).map(URI::create).toList())),
            new LegacyMcpProtectedPreviewStage(new LegacyMcpReleaseProbePermit(adapter.catalog.db,adapter.catalog.vault),
                NativeGatewayConnection.trust(gatewayCa),Duration.ofSeconds(28)));
        if(!owner.enabled())throw new IllegalArgumentException("Protected release requires an independent owner observer");
        delivery.requireReplicaPair();
        // Recovery must be installed before admitting any release that can leave a native effect.
        java.util.Objects.requireNonNull(recovery);
    }

    LegacyMcpProtectedReleaseWorker(CapabilityNativeAdapter adapter,GatewayInventory inventory,
        LegacyMcpReleaseOwnerObserver owner,LegacyMcpProtectedOwnerStage ownerStage,
        LegacyMcpProtectedNativeProjection projection,LegacyMcpProtectedDeliveryObserver delivery,
        LegacyMcpProtectedPreviewStage preview) {
        if(adapter.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)
            throw new IllegalArgumentException("Protected MCP release requires a configured native gateway");
        this.catalog=adapter.catalog;
        this.adapter=adapter;
        this.inventory=inventory;
        this.owner=owner;
        this.ownerStage=ownerStage;
        this.projection=projection;
        this.delivery=delivery;
        this.queue=new LegacyMcpProtectedQueue(catalog);
        this.writer=new NativeMutationLease(catalog.db,catalog.tx);
        this.firstRelease=new LegacyMcpProtectedFirstRelease(queue,new LegacyMcpProtectedMountStage(ownerStage),preview,delivery);
    }

    /** Network reads cannot run under the catalog lock. The second locked admission rechecks the inputs. */
    LegacyMcpProtectedReleaseBinding attest(LegacyMcpRevision.ReleaseInputs inputs) {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected admission observation requires no surrounding transaction");
        delivery.requireReplicaPair();
        var route=inputs.plan().route().publicRoute();
        Runnable unleased=()->{};
        var first=owner.observe(inputs.scope(),route,unleased);
        String job=delivery.resolveEnrollment(first.owner(),unleased);
        var binding=new LegacyMcpRevision(catalog).verifyProtected(inputs.forJob(job),first.owner());
        first.requireUnchanged(owner.observe(inputs.scope(),route,unleased));
        return binding;
    }

    @Scheduled(fixedDelay=1000) void dispatch() {
        if(!busy.compareAndSet(false,true))return;
        executor.execute(()->{
            try { runOne(); }
            catch(RuntimeException error) {
                LoggerFactory.getLogger(getClass()).warn("Protected legacy MCP release stopped; type={}",error.getClass().getSimpleName());
            } finally { busy.set(false); }
        });
    }

    @Override @jakarta.annotation.PreDestroy public void close(){executor.shutdownNow();}

    boolean runOne() {
        delivery.requireReplicaPair();
        var lease=queue.claim();
        if(lease==null)return false;
        try(var held=writer.acquire(lease.id())) {
            Runnable checkpoint=()->queue.renew(lease,held);
            checkpoint.run();
            if(PHASE.equals(lease.phase()))ownerStage.verifyAndAdvance(lease.id(),lease.token(),checkpoint);
            var check=new LegacyMcpProtectedReleaseAdmission(catalog).beginOwnerCheck(lease.id(),lease.token(),OwnerPhase.MOUNT);
            var binding=LegacyMcpProtectedReleaseBinding.open(catalog.vault,check.inputs().scope(),check.seal());
            if(!check.inputs().plan().equals(binding.approved()))throw LegacyMcpProtectedReleaseBinding.conflict();
            firstRelease.runPrepared(new LegacyMcpProtectedNativeJournal(adapter,inventory,projection,binding),lease,held);
        } catch(ApiException e) {
            if(!"LEASE_LOST".equals(e.code))queue.fail(lease,e.code,e.status>=500);
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt(); // Expired uncertain work remains parked; do not resume in this process.
        } catch(IOException e) {
            queue.fail(lease,"LEGACY_MCP_PROTECTED_DELIVERY_UNAVAILABLE",true);
        }
        return true;
    }
}
