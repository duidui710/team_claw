package com.ciic.platform;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

final class LegacyMcpProtectedFirstReleaseTest {
    private static final String TOKEN="fixture-lease";
    private static final String ATTEMPT="probe-"+"4".repeat(32);

    private static final LegacyMcpProtectedQueue.Lease LEASE=new LegacyMcpProtectedQueue.Lease(
        "release-"+"1".repeat(32),LegacyMcpProtectedReleaseAdmission.PREPARE,TOKEN);
    private final LegacyMcpProtectedQueue queue=mock(LegacyMcpProtectedQueue.class);
    private final LegacyMcpProtectedMountStage mount=mock(LegacyMcpProtectedMountStage.class);
    private final LegacyMcpProtectedPreviewStage preview=mock(LegacyMcpProtectedPreviewStage.class);
    private final LegacyMcpProtectedDeliveryObserver observer=mock(LegacyMcpProtectedDeliveryObserver.class);
    private final LegacyMcpProtectedNativeJournal journal=mock(LegacyMcpProtectedNativeJournal.class);
    private final NativeMutationLease.Handle writer=mock(NativeMutationLease.Handle.class);
    private final LegacyMcpProtectedPreviewStage.Delivery previewGate=mock(LegacyMcpProtectedPreviewStage.Delivery.class);
    private final LegacyMcpProtectedRetirementStage.Delivery retirementGate=mock(LegacyMcpProtectedRetirementStage.Delivery.class);
    private final LegacyMcpProtectedDeliveryObserver.Observation mounted=new LegacyMcpProtectedDeliveryObserver.Observation(
        "1".repeat(64),List.of("2".repeat(64),"3".repeat(64)));
    private final LegacyMcpProtectedFirstRelease sequence=new LegacyMcpProtectedFirstRelease(queue,mount,preview,observer);

    private final LegacyMcpProtectedReleaseBinding binding=mock(LegacyMcpProtectedReleaseBinding.class);

    @BeforeEach void bindJournalToClaim() {
        var scope=new LegacyMcpProtectedReleaseBinding.Scope(LEASE.id(),"cap-"+"2".repeat(32),
            "revision-"+"3".repeat(32),null,"interface-"+"4".repeat(32));
        when(binding.job()).thenReturn(scope);
        when(journal.scope()).thenReturn(binding);
    }

    private void applyEnrollmentCheckpoint() {
        doAnswer(call->{call.<Runnable>getArgument(1).run();return null;}).when(observer).requireEnrolled(same(binding),any());
    }

    @Test void passesTheOriginalMountWitnessThroughPreviewAndRetirement() throws Exception {
        applyEnrollmentCheckpoint();
        when(mount.mountAndAdvance(eq(journal),eq(TOKEN),eq(writer),eq(observer),any())).thenReturn(mounted);
        when(observer.previewDelivery(mounted)).thenReturn(previewGate);
        when(observer.retirementDelivery(mounted)).thenReturn(retirementGate);
        when(journal.retirementAttempt(TOKEN,writer)).thenReturn(ATTEMPT);
        sequence.runPrepared(journal,LEASE,writer);
        var order=inOrder(queue,mount,preview,observer,retirementGate,journal);
        order.verify(observer).requireReplicaPair();
        var checkpoint=ArgumentCaptor.forClass(Runnable.class);
        order.verify(observer).requireEnrolled(same(binding),checkpoint.capture());
        order.verify(queue).renew(LEASE,writer);
        order.verify(mount).mountAndAdvance(journal,TOKEN,writer,observer,checkpoint.getValue());
        order.verify(observer).previewDelivery(mounted);
        order.verify(preview).verifyAndAdvance(journal,TOKEN,writer,previewGate,checkpoint.getValue());
        order.verify(observer).retirementDelivery(mounted);
        order.verify(retirementGate).requireRetired(same(binding),any());
        var proof=ArgumentCaptor.forClass(LegacyMcpProtectedRetirementStage.VerifiedRetirement.class);
        order.verify(journal).commitRetiredPublication(proof.capture());
        assertSame(writer,proof.getValue().writer);
        assertEquals(ATTEMPT,proof.getValue().attempt);
    }

    @Test void doesNotRequestRetirementOrCommitWhenPreviewLosesItsOriginalStreams() throws Exception {
        when(mount.mountAndAdvance(eq(journal),eq(TOKEN),eq(writer),eq(observer),any())).thenReturn(mounted);
        when(observer.previewDelivery(mounted)).thenReturn(previewGate);
        doThrow(new IOException("Original stream witness lost")).when(preview).verifyAndAdvance(eq(journal),eq(TOKEN),eq(writer),eq(previewGate),any());
        assertThrows(IOException.class,()->sequence.runPrepared(journal,LEASE,writer));
        verify(observer,never()).retirementDelivery(any());
        verify(journal,never()).commitRetiredPublication(any());
    }

    @Test void missingReplicaEnrollmentStopsBeforeAnyMountOrPreview() {
        var unavailable=new ApiException(503,"LEGACY_MCP_PROTECTED_DELIVERY_UNAVAILABLE","Missing replica enrollment");
        doThrow(unavailable).when(observer).requireReplicaPair();
        assertSame(unavailable,assertThrows(ApiException.class,()->sequence.runPrepared(journal,LEASE,writer)));
        verifyNoInteractions(queue,mount,preview,journal,writer);
    }

    @Test void otherJobClaimCannotReachEitherLeaseRenewalOrMount() {
        var other=new LegacyMcpProtectedQueue.Lease("release-"+"5".repeat(32),LEASE.phase(),LEASE.token());
        assertThrows(ApiException.class,()->sequence.runPrepared(journal,other,writer));
        verifyNoInteractions(queue,mount,preview,writer);
    }

    @Test void stoppedClaimCannotReachTheMount() {
        applyEnrollmentCheckpoint();
        var lost=new ApiException(409,"LEASE_LOST","Expired claim");
        doThrow(lost).when(queue).renew(LEASE,writer);
        assertSame(lost,assertThrows(ApiException.class,()->sequence.runPrepared(journal,LEASE,writer)));
        verifyNoInteractions(mount,preview,writer);
    }

    @Test void failedEnrollmentCannotReachTheMountOrWriteAJournalIntent() {
        var unavailable=new ApiException(503,"LEGACY_MCP_PROTECTED_DELIVERY_UNAVAILABLE","Missing job enrollment");
        doThrow(unavailable).when(observer).requireEnrolled(same(binding),any());
        assertSame(unavailable,assertThrows(ApiException.class,()->sequence.runPrepared(journal,LEASE,writer)));
        verify(journal).scope();verifyNoMoreInteractions(journal);
        verifyNoInteractions(mount,preview);
    }

    @Test void doesNotFallbackWhenTheMountStageIsUnconfirmed() {
        assertThrows(ApiException.class,()->sequence.runPrepared(journal,LEASE,writer));
        verify(observer).requireReplicaPair();
        verifyNoInteractions(preview);
        verify(journal,never()).commitRetiredPublication(any());
    }
}
