package com.ciic.platform;

import java.io.IOException;
import java.util.Objects;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** Same-generation first-release sequence after owner admission. Only the dedicated worker dispatches it.
 * A resumed preview cannot be re-created from a new observation or a restarted worker. */
final class LegacyMcpProtectedFirstRelease {
    private final LegacyMcpProtectedQueue queue;
    private final LegacyMcpProtectedMountStage mount;
    private final LegacyMcpProtectedPreviewStage preview;
    private final LegacyMcpProtectedDeliveryObserver observer;

    /** The observer owns the same fixed addresses used for both witness and preview traffic. */
    LegacyMcpProtectedFirstRelease(LegacyMcpProtectedQueue queue,LegacyMcpProtectedMountStage mount,
                                  LegacyMcpProtectedPreviewStage preview,LegacyMcpProtectedDeliveryObserver observer){
        this.queue=Objects.requireNonNull(queue);
        this.mount=Objects.requireNonNull(mount);
        this.preview=Objects.requireNonNull(preview);
        this.observer=Objects.requireNonNull(observer);
    }

    void runPrepared(LegacyMcpProtectedNativeJournal journal,LegacyMcpProtectedQueue.Lease lease,NativeMutationLease.Handle writer)
        throws IOException,InterruptedException {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        observer.requireReplicaPair();
        var binding=journal.scope();
        if(!binding.job().jobId().equals(lease.id())) throw conflict();
        var token=lease.token();
        Runnable checkpoint=()->queue.renew(lease,writer);
        observer.requireEnrolled(binding,checkpoint);
        var observation=mount.mountAndAdvance(journal,token,writer,observer,checkpoint);
        if(observation==null) throw conflict();
        preview.verifyAndAdvance(journal,token,writer,observer.previewDelivery(observation),checkpoint);
        // Never get a fresh baseline here: even a healthy replacement cannot stand in for
        // either replica (or the owner process) that witnessed the original preview streams.
        new LegacyMcpProtectedRetirementStage(observer.retirementDelivery(observation)).retireAndPublish(journal,token,writer,checkpoint);
    }

    /** Only for an explicitly canceled, first-release job already claimed by the recovery queue. */
    static void runCancellationPrepared(LegacyMcpProtectedQueue queue,LegacyMcpProtectedDeliveryObserver observer,
                                        LegacyMcpProtectedNativeJournal journal,LegacyMcpProtectedQueue.RecoveryLease lease,
                                        NativeMutationLease.Handle writer) {
        if(TransactionSynchronizationManager.isActualTransactionActive() || !journal.scope().job().jobId().equals(lease.id()))
            throw conflict();
        observer.requireReplicaPair();
        Runnable checkpoint=()->queue.renewRecovery(lease,writer);
        journal.recoverNative(lease,writer,observer,checkpoint);
        journal.completeRecovery(lease,writer,observer,checkpoint);
    }
}
