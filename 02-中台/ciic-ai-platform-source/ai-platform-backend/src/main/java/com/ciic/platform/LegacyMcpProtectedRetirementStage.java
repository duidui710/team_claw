package com.ciic.platform;

import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedNativeJournal.Step;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** Retire the temporary route; the separate publication entry point requires live verification. */
final class LegacyMcpProtectedRetirementStage {
    interface Delivery {
        /** Both fixed replicas still enforce independently closed mounts after the permit withdrawal. */
        void requireClosedAfterWithdrawal(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld);

        /** Both replicas independently observe the exact formal-only selector. The stale preview
         * route cannot use the signer, and its independently protected target still refuses it. */
        void requireNarrowed(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld);

        /** Both full loaded route tables omit the internal mount; the still-uncommitted formal route
         * remains exact and protected, and independent native traffic is unaffected. */
        void requireRetired(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld);
    }

    private final Delivery delivery;
    LegacyMcpProtectedRetirementStage(Delivery delivery){this.delivery=Objects.requireNonNull(delivery);}

    static final class VerifiedRetirement {
        final LegacyMcpProtectedNativeJournal journal;
        final String token,attempt;
        final NativeMutationLease.Handle writer;
        final Map<Step,LegacyMcpProtectedNativeJournal.Receipt> receipts;
        private VerifiedRetirement(LegacyMcpProtectedNativeJournal journal,String token,NativeMutationLease.Handle writer,
                                   String attempt,Map<Step,LegacyMcpProtectedNativeJournal.Receipt> receipts){
            this.journal=journal;this.token=token;this.writer=writer;this.attempt=attempt;this.receipts=receipts;
        }
    }

    void retireAndPublish(LegacyMcpProtectedNativeJournal journal,String token,NativeMutationLease.Handle writer){
        retireAndPublish(journal,token,writer,()->{});
    }

    void retireAndPublish(LegacyMcpProtectedNativeJournal journal,String token,NativeMutationLease.Handle writer,Runnable checkpoint){
        String attempt=journal.retirementAttempt(token,writer);
        var receipts=retireAndVerify(journal,token,writer,checkpoint);
        if(!attempt.equals(journal.retirementAttempt(token,writer))) throw conflict();
        journal.commitRetiredPublication(new VerifiedRetirement(journal,token,writer,attempt,receipts));
    }

    Map<Step,LegacyMcpProtectedNativeJournal.Receipt> retireAndVerify(LegacyMcpProtectedNativeJournal journal,String token,NativeMutationLease.Handle writer){
        return retireAndVerify(journal,token,writer,()->{});
    }

    private Map<Step,LegacyMcpProtectedNativeJournal.Receipt> retireAndVerify(LegacyMcpProtectedNativeJournal journal,String token,
                                                                           NativeMutationLease.Handle writer,Runnable checkpoint){
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        var binding=journal.scope();
        Runnable fence=()->journal.requireRetirement(token,writer);
        journal.advance(Step.NARROW,token,writer,checkpoint,()->delivery.requireClosedAfterWithdrawal(binding,fence));
        journal.advance(Step.REMOVE_INTERNAL,token,writer,checkpoint,()->delivery.requireNarrowed(binding,fence));
        checkpoint.run();
        fence.run();
        journal.verifyRetired(token);
        var receipts=journal.retiredReceipts(false);
        checkpoint.run();
        delivery.requireRetired(binding,fence);
        checkpoint.run();
        journal.verifyRetired(token);
        if(!receipts.equals(journal.retiredReceipts(false))) throw conflict();
        fence.run();
        return receipts;
    }
}
