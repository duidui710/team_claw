package com.ciic.platform;

import org.springframework.stereotype.Component;
import static com.ciic.platform.LegacyMcpProtectedReleaseAdmission.OwnerPhase;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Dedicated pre-mount stage: attest the owner, not data-plane readiness. No native or entitlement writes.
 * The next stage must independently re-observe the owner and prove protection before mounting anything. */
@Component
final class LegacyMcpProtectedOwnerStage {
    private final LegacyMcpProtectedReleaseAdmission admission;
    private final LegacyMcpRevision revision;
    private final LegacyMcpReleaseOwnerObserver observer;

    LegacyMcpProtectedOwnerStage(CapabilityCatalog catalog,LegacyMcpReleaseOwnerObserver observer) {
        this.admission=new LegacyMcpProtectedReleaseAdmission(catalog);
        this.revision=new LegacyMcpRevision(catalog);
        this.observer=observer;
    }

    void verifyAndAdvance(String id,String leaseToken) {
        verifyAndAdvance(id,leaseToken,()->{});
    }

    void verifyAndAdvance(String id,String leaseToken,Runnable checkpoint) {
        var check=begin(id,leaseToken,OwnerPhase.VERIFY);
        admission.advanceOwnerCheck(check,leaseToken,attest(check,leaseToken,checkpoint).binding());
    }

    /** Call immediately before each prepare-stage write, never reuse the result across writes.
     * This identifies the approved protected counterpart; it does not prove the dataplane is ready. */
    LegacyMcpProtectedReleaseBinding verifyBeforeMount(String id,String leaseToken) {
        return mountWitness(id,leaseToken).binding();
    }

    record MountWitness(LegacyMcpProtectedReleaseBinding binding,String epoch) {
        MountWitness {
            if(binding==null||epoch==null||!LegacyMcpObserverTransport.HEX.matcher(epoch).matches())
                throw LegacyMcpProtectedReleaseBinding.conflict();
        }
        @Override public String toString(){return "Protected owner mount witness";}
    }

    MountWitness mountWitness(String id,String leaseToken) {
        return mountWitness(id,leaseToken,()->{});
    }

    MountWitness mountWitness(String id,String leaseToken,Runnable checkpoint) {
        var check=begin(id,leaseToken,OwnerPhase.MOUNT);
        var witness=attest(check,leaseToken,checkpoint);
        admission.requireMountCheck(check,leaseToken,witness.binding());
        return witness;
    }

    private LegacyMcpProtectedReleaseAdmission.OwnerCheck begin(String id,String token,OwnerPhase phase) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Protected owner observation requires no surrounding transaction");
        return admission.beginOwnerCheck(id,token,phase);
    }

    private MountWitness attest(LegacyMcpProtectedReleaseAdmission.OwnerCheck check,String leaseToken,Runnable checkpoint) {
        var inputs=check.inputs();
        Runnable stillHeld=()->admission.requireOwnerCheck(check,leaseToken);
        var route=inputs.plan().route().publicRoute();
        checkpoint.run();
        var first=observer.observe(inputs.scope(),route,stillHeld);
        checkpoint.run();
        var binding=revision.verifyProtected(inputs,first.owner());
        // The run generation must also stay stable across the independent native source read.
        // Do not store this ephemeral observation as authority for a later request or restart.
        checkpoint.run();
        first.requireUnchanged(observer.observe(inputs.scope(),route,stillHeld));
        return new MountWitness(binding,first.epoch());
    }
}
