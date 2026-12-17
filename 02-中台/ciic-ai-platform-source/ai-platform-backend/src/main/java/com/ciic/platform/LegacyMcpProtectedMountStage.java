package com.ciic.platform;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** First publish only. The deployment observer is a read-only dependency, not a fallback route writer. */
final class LegacyMcpProtectedMountStage {
    private final LegacyMcpProtectedOwnerStage owner;

    interface Protection {
        /** Prove independent target denial without a valid signature before each write, under the
         * current owner binding. A successful signer response or an ingress-level 401 is insufficient. */
        void requireIndependent(LegacyMcpProtectedReleaseBinding binding,String ownerEpoch,Runnable requireWriter);

        /** Prove exact rules and independent signer/target on both current replicas. A Kubernetes
         * object or Ready alone is insufficient. This observation issues no access permit. */
        LegacyMcpProtectedDeliveryObserver.Observation requireMountedDelivery(
            LegacyMcpProtectedReleaseBinding binding,String ownerEpoch,Runnable requireWriter);
    }

    LegacyMcpProtectedMountStage(LegacyMcpProtectedOwnerStage owner){this.owner=Objects.requireNonNull(owner);}

    LegacyMcpProtectedDeliveryObserver.Observation mountAndAdvance(LegacyMcpProtectedNativeJournal journal,String token,
                                                                   NativeMutationLease.Handle writer,Protection protection){
        return mountAndAdvance(journal,token,writer,protection,()->{});
    }

    LegacyMcpProtectedDeliveryObserver.Observation mountAndAdvance(LegacyMcpProtectedNativeJournal journal,String token,
                                                                   NativeMutationLease.Handle writer,Protection protection,Runnable checkpoint){
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        var expected=journal.scope();
        var id=expected.job().jobId();
        Runnable fence=()->writer.requireCurrent(id,false);
        Supplier<LegacyMcpProtectedOwnerStage.MountWitness> requireOwner=()->{
            fence.run();
            var witness=owner.mountWitness(id,token,checkpoint);
            if(!expected.equals(witness.binding())) throw conflict();
            fence.run();
            return witness;
        };
        for(var step:List.of(LegacyMcpProtectedNativeJournal.Step.EXTENSION,LegacyMcpProtectedNativeJournal.Step.FORMAL,
                LegacyMcpProtectedNativeJournal.Step.INTERNAL)) {
            journal.advance(step,token,writer,checkpoint,()->{
                var first=requireOwner.get();
                checkpoint.run();
                protection.requireIndependent(expected,first.epoch(),fence);
                if(!first.equals(requireOwner.get()))throw conflict();
            });
        }
        var mounted=new AtomicReference<LegacyMcpProtectedDeliveryObserver.Observation>();
        journal.enterPreview(token,writer,checkpoint,()->{
            var first=requireOwner.get();
            checkpoint.run();
            var delivery=protection.requireMountedDelivery(expected,first.epoch(),fence);
            if(delivery==null||!first.epoch().equals(delivery.ownerEpoch())||!first.equals(requireOwner.get()))throw conflict();
            mounted.set(delivery);
        });
        return mounted.get();
    }
}
