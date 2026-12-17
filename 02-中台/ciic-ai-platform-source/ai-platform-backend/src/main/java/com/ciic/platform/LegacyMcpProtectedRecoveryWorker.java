package com.ciic.platform;

import java.net.URI;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Only an explicitly canceled protected first release can enter this worker. It is separate
 * from ordinary execution and uses the existing SQL job and shared native writer fences. */
@Service
@ConditionalOnProperty(name="platform.capability-native.legacy-mcp-protected-recovery-enabled",havingValue="true")
final class LegacyMcpProtectedRecoveryWorker implements AutoCloseable {
    private final CapabilityNativeAdapter adapter;
    private final GatewayInventory inventory;
    private final LegacyMcpProtectedNativeProjection projection;
    private final LegacyMcpProtectedDeliveryObserver observer;
    private final LegacyMcpProtectedQueue queue;
    private final NativeMutationLease writer;
    private final AtomicBoolean busy=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"legacy-mcp-protected-recovery");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired LegacyMcpProtectedRecoveryWorker(CapabilityNativeAdapter adapter,GatewayInventory inventory,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-observer-origin:}") String origin,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-observer-ca-file:}") String ca,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-observer-token-file:}") String token,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-replica-origins:}") String replicas,
        @Value("${platform.capability-native.legacy-mcp-protected-recovery-wasm-url:}") String artifact) {
        this(adapter,inventory,new LegacyMcpProtectedNativeProjection(adapter.connection,URI.create(artifact)),
            new LegacyMcpProtectedDeliveryObserver(adapter.connection,origin,ca,token,
                new LegacyMcpProtectedReplicaPair(Arrays.stream(replicas.split(",",-1)).map(String::strip).map(URI::create).toList())));
        observer.requireReplicaPair();
    }

    LegacyMcpProtectedRecoveryWorker(CapabilityNativeAdapter adapter,GatewayInventory inventory,
        LegacyMcpProtectedNativeProjection projection,LegacyMcpProtectedDeliveryObserver observer) {
        if(adapter.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES)
            throw new IllegalArgumentException("Protected MCP recovery requires a configured native gateway");
        this.adapter=adapter;
        this.inventory=inventory;
        this.projection=projection;
        this.observer=observer;
        this.queue=new LegacyMcpProtectedQueue(adapter.catalog);
        this.writer=new NativeMutationLease(adapter.catalog.db,adapter.catalog.tx);
    }

    @Scheduled(fixedDelay=1000) void dispatch() {
        if(!busy.compareAndSet(false,true)) return;
        executor.execute(()->{
            try { runOne(); }
            catch(RuntimeException error) {
                // Neither observer responses nor native exceptions are suitable for unredacted logs.
                // A failed iteration leaves the lease to expire, without clearing claims or receipts.
                LoggerFactory.getLogger(getClass()).warn("Protected legacy MCP recovery stopped; type={}",error.getClass().getSimpleName());
            } finally { busy.set(false); }
        });
    }

    @Override @jakarta.annotation.PreDestroy public void close() { executor.shutdownNow(); }

    boolean runOne() {
        observer.requireReplicaPair();
        var lease=queue.claimRecovery();
        if(lease==null) return false;
        try(var held=writer.acquire(lease.id())) {
            queue.renewRecovery(lease,held);
            var binding=queue.recoveryBinding(lease);
            var journal=new LegacyMcpProtectedNativeJournal(adapter,inventory,projection,binding);
            LegacyMcpProtectedFirstRelease.runCancellationPrepared(queue,observer,journal,lease,held);
        }
        return true;
    }
}
