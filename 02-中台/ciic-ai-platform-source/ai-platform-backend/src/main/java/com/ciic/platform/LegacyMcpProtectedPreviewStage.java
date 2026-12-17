package com.ciic.platform;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.SSLContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ciic.platform.LegacyMcpProtectedReleaseBinding.conflict;

/** One protected preview attempt; never activates a revision or writes native configuration. */
final class LegacyMcpProtectedPreviewStage {
    private final LegacyMcpReleaseProbePermit permits;
    private final WireFactory wire;
    private final Duration deadline;

    /** Deployment-owned observer, not a console form or a general-purpose URL probe. */
    @FunctionalInterface interface Delivery {
        /** Independently prove mounted negative delivery before reserving the SQL attempt. */
        Mounted observe(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld);
    }
    @FunctionalInterface interface PreviewWindow {
        /** Open the attribution window after attempt reservation but before permit issuance;
         * the callback closes that same window only after withdrawal and both original EOFs. */
        Runnable open(String attempt,Runnable stillHeld);
    }
    record Target(String ownerEpoch,String generation) {
        Target {
            if (ownerEpoch==null || !ownerEpoch.matches("[0-9a-f]{64}") || !LegacyMcpPrivateHttp.validGeneration(generation))
                throw conflict();
        }
        @Override public String toString(){return "Protected preview target identity";}
    }
    record Mounted(List<URI> replicas,Target target,PreviewWindow window) {
        Mounted {
            replicas=List.copyOf(replicas);
            Objects.requireNonNull(window);
            Objects.requireNonNull(target);
        }
        // The callback must prove the same two live generations, both positive GET/POST target
        // deliveries, and no target delivery of the post-withdrawal requests. A status is not proof.
        @Override public String toString(){return "Protected preview mounted witness";}
    }
    interface Transport extends LegacyMcpProtectedPreviewProbe.Wire,AutoCloseable {
        @Override default void close() throws IOException {}
    }
    @FunctionalInterface interface WireFactory { Transport connect(String authority,List<URI> replicas); }

    LegacyMcpProtectedPreviewStage(LegacyMcpReleaseProbePermit permits,SSLContext trust,Duration deadline) {
        this(permits,(authority,replicas)->new LegacyMcpProtectedPreviewHttp(authority,replicas,trust),deadline);
        Objects.requireNonNull(trust);
    }

    LegacyMcpProtectedPreviewStage(LegacyMcpReleaseProbePermit permits,WireFactory wire,Duration deadline) {
        this.permits=Objects.requireNonNull(permits);
        this.wire=Objects.requireNonNull(wire);
        this.deadline=Objects.requireNonNull(deadline);
    }

    void verifyAndAdvance(LegacyMcpProtectedNativeJournal journal,String token,NativeMutationLease.Handle writer,Delivery delivery)
        throws IOException,InterruptedException {
        verifyAndAdvance(journal,token,writer,delivery,()->{});
    }

    void verifyAndAdvance(LegacyMcpProtectedNativeJournal journal,String token,NativeMutationLease.Handle writer,
                          Delivery delivery,Runnable checkpoint) throws IOException,InterruptedException {
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw conflict();
        var binding=journal.scope();
        var id=binding.job().jobId();
        Runnable unstarted=()->journal.requireUnstartedPreview(token,writer);
        checkpoint.run();
        unstarted.run();
        var mounted=delivery.observe(binding,unstarted);
        String attempt=null;
        try {
            Runnable verifyAfterDialogue;
            // Validate pinned transport configuration before reserving an attempt or issuing credentials.
            try(var conn=wire.connect(binding.owner().publicAuthority(),mounted.replicas())) {
                var probe=new LegacyMcpProtectedPreviewProbe(conn,deadline);
                var route=binding.approved().route().preview(LegacyMcpRevision.previewName(id));
                checkpoint.run();
                String reserved=journal.beginPreviewDialogue(token,writer,mounted.target());
                attempt=reserved;
                Runnable fence=()->journal.requirePreviewDialogue(token,writer,reserved);
                fence.run();
                checkpoint.run();
                verifyAfterDialogue=Objects.requireNonNull(mounted.window().open(reserved,fence));
                checkpoint.run();
                fence.run();
                var permit=permits.issue(binding,token,reserved,mounted.target());
                probe.verify(mounted.replicas(),route,permit,fence,()->permits.revoke(id,token,reserved));
                fence.run();
            }
            checkpoint.run();
            journal.requirePreviewDialogue(token,writer,attempt);
            verifyAfterDialogue.run();
            checkpoint.run();
            journal.enterRetirement(token,writer,attempt);
        } catch(IOException | InterruptedException | RuntimeException failure) {
            // Even an issuance whose reply was lost may have committed. Only withdraw this
            // exact attempt under its current job lease. A lost lease is already fail-closed.
            if(attempt!=null) {
                try { permits.revoke(id,token,attempt); }
                catch(RuntimeException cleanup) { failure.addSuppressed(new IOException("Protected preview permit cleanup could not be confirmed")); }
            }
            if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw failure;
        }
    }
}
