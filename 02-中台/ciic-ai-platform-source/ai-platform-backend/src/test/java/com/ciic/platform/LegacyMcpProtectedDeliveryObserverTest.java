package com.ciic.platform;

import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import static com.ciic.platform.LegacyMcpObserverTransport.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LegacyMcpProtectedDeliveryObserverTest {
    static final String A="a".repeat(64),B="b".repeat(64),C="c".repeat(64),D="d".repeat(64);
    private static final LegacyMcpProtectedReplicaPair PAIR=new LegacyMcpProtectedReplicaPair(List.of(
        URI.create("https://10.10.4.8:443"),URI.create("https://[2001:db8::9]:443")));
    final Map<String,Object> challenge=Map.ofEntries(Map.entry("version",1),Map.entry("cluster","isolated"),
        Map.entry("namespace","gateway"),Map.entry("nonce",A),Map.entry("issuedAt",1_800_000_000),
        Map.entry("phase","mounted"),Map.entry("jobId","release-"+"1".repeat(32)),Map.entry("capabilityId","cap-"+"2".repeat(32)),
        Map.entry("revisionId","revision-"+"3".repeat(32)),Map.entry("interfaceId","interface-"+"4".repeat(32)),
        Map.entry("publicPath","/mcp-servers/inventory"),Map.entry("ownerConfigSha256",D),Map.entry("replicaPairSha256",PAIR.digest()));

    Map<String,Object> reply() {
        var response=new LinkedHashMap<>(challenge);
        response.put("ownerEpoch",D);response.put("instances",List.of(B,C));
        return response;
    }
    LegacyMcpProtectedDeliveryObserver.Observation read(Map<String,Object> response) {
        return LegacyMcpProtectedDeliveryObserver.evidence(JSON.writeValueAsBytes(response),challenge);
    }
    static void rejected(Executable action) {
        var failure=assertThrows(ApiException.class,action);
        assertEquals(503,failure.status);
        assertEquals("LEGACY_MCP_PROTECTED_DELIVERY_UNAVAILABLE",failure.code);
    }

    @Test void retirementOrRouteAbsenceCannotStandInForCompleteCancellation() {
        var canceled=new LinkedHashMap<>(challenge);
        canceled.put("phase","canceled");
        var reply=reply();
        for(var phase:List.of("retired","cancel-routes-absent")) {
            reply.put("phase",phase);
            rejected(()->LegacyMcpProtectedDeliveryObserver.evidence(JSON.writeValueAsBytes(reply),canceled));
        }
        reply.put("phase","canceled");
        assertEquals(List.of(B,C),LegacyMcpProtectedDeliveryObserver.evidence(JSON.writeValueAsBytes(reply),canceled).instances());
        reply.put("instances",List.of(B,B));
        rejected(()->LegacyMcpProtectedDeliveryObserver.evidence(JSON.writeValueAsBytes(reply),canceled));
    }
    @Test void previewAndRecoveryOnlyAcceptTheExactTargetChallenge() {
        var generation="target-"+"1".repeat(32);
        var open=new LinkedHashMap<>(challenge);
        open.put("phase","preview-target");open.put("ownerEpoch",D);
        var receipt=new LinkedHashMap<>(open);
        receipt.put("targetGeneration",generation);
        assertEquals(new LegacyMcpProtectedPreviewStage.Target(D,generation),
            LegacyMcpProtectedDeliveryObserver.targetEvidence(JSON.writeValueAsBytes(receipt),open));
        receipt.put("ownerEpoch",A);
        rejected(()->LegacyMcpProtectedDeliveryObserver.targetEvidence(JSON.writeValueAsBytes(receipt),open));
        var drain=new LinkedHashMap<>(open);
        drain.put("phase","recovery-drain");drain.put("attemptId","probe-"+"2".repeat(32));drain.put("targetGeneration",generation);
        LegacyMcpProtectedDeliveryObserver.targetEvidence(JSON.writeValueAsBytes(drain),drain);
        for(var field:List.of("ownerEpoch","targetGeneration","nonce","attemptId","jobId")){
            var mismatch=new LinkedHashMap<>(drain);mismatch.put(field,"target-"+"3".repeat(32));
            rejected(()->LegacyMcpProtectedDeliveryObserver.targetEvidence(JSON.writeValueAsBytes(mismatch),drain));
        }
        var duplicate=JSON.writeValueAsString(drain).replaceFirst("^\\{", "{\"targetGeneration\":\""+generation+"\",");
        rejected(()->LegacyMcpProtectedDeliveryObserver.targetEvidence(duplicate.getBytes(StandardCharsets.UTF_8),drain));
    }

    @Test void acceptsOnlyTheCurrentScopeAndOrderedOpaqueGenerations() {
        var observed=read(reply());
        assertEquals(D,observed.ownerEpoch());
        assertEquals(List.of(B,C),observed.instances());
        observed.requireSameGeneration(read(reply()));
        assertFalse(observed.toString().contains(D));
        rejected(()->observed.requireSameGeneration(new LegacyMcpProtectedDeliveryObserver.Observation(D,List.of(C,B))));
        rejected(()->observed.requireSameGeneration(new LegacyMcpProtectedDeliveryObserver.Observation(A,List.of(B,C))));
    }
    @Test void failsForReplayedChallengesMismatchedPhaseAndRawEvidence() {
        for(var field:challenge.keySet()) {
            var response=reply();response.put(field,"stale");
            rejected(()->read(response));
        }
        for(var invalid:List.of(List.of(B,B),List.of(B,443),List.of(B,C,D),List.of(B),List.of(B,"https://gateway.invalid"))) {
            var response=reply();response.put("instances",invalid);
            rejected(()->read(response));
        }
        for(var field:List.of("ownerEpoch","instances")) {
            var response=reply();response.remove(field);
            rejected(()->read(response));
        }
        var response=reply();response.put("configDump",Map.of());
        rejected(()->read(response));
    }
    @Test void preWriteEvidenceNeverAcceptsMountedEvidenceOrAReportedAddress(){
        var before=new LinkedHashMap<>(challenge);before.put("phase","before-native-write");
        var valid=new LinkedHashMap<>(before);valid.put("ownerEpoch",D);
        assertEquals(D,LegacyMcpProtectedDeliveryObserver.independentEvidence(JSON.writeValueAsBytes(valid),before));
        rejected(()->LegacyMcpProtectedDeliveryObserver.evidence(JSON.writeValueAsBytes(valid),before));
        rejected(()->LegacyMcpProtectedDeliveryObserver.independentEvidence(JSON.writeValueAsBytes(reply()),before));
        for(var entry:Map.of("targetIp","10.20.1.25","instances",List.of(B,C),"ownerEpoch","stale","phase","mounted").entrySet()){
            var invalid=new LinkedHashMap<>(valid);invalid.put(entry.getKey(),entry.getValue());
            rejected(()->LegacyMcpProtectedDeliveryObserver.independentEvidence(JSON.writeValueAsBytes(invalid),before));
        }
    }

    @Test void rejectsDuplicateOversizeAndTrailingBody() {
        var data=JSON.writeValueAsString(reply());
        for(var raw:List.of(new byte[4097],(data+"{}").getBytes(StandardCharsets.UTF_8),
            ("{\"nonce\":\"unexpected\","+data.substring(1)).getBytes(StandardCharsets.UTF_8)))
            rejected(()->LegacyMcpProtectedDeliveryObserver.evidence(raw,challenge));
    }

    @Test void dialogueRequiresExactAttemptPhaseNonceAndPriorGenerations(){
        var observed=read(reply());
        String attempt="probe-"+"5".repeat(32);
        var before=LegacyMcpProtectedDeliveryObserver.dialogueChallenge(challenge,attempt,observed,
            LegacyMcpProtectedDeliveryObserver.DialoguePhase.BEFORE);
        var after=LegacyMcpProtectedDeliveryObserver.dialogueChallenge(challenge,attempt,observed,
            LegacyMcpProtectedDeliveryObserver.DialoguePhase.AFTER);
        assertEquals(attempt,before.get("attemptId"));
        assertEquals(D,before.get("ownerEpoch"));assertEquals(List.of(B,C),before.get("instances"));
        LegacyMcpProtectedDeliveryObserver.requireDialogueReceipt(JSON.writeValueAsBytes(before),before);
        LegacyMcpProtectedDeliveryObserver.requireDialogueReceipt(JSON.writeValueAsBytes(after),after);
        rejected(()->LegacyMcpProtectedDeliveryObserver.requireDialogueReceipt(JSON.writeValueAsBytes(before),after));
        for(var change:Map.of("attemptId","probe-"+"6".repeat(32),"nonce",B,"instances",List.of(C,B),
            "ownerEpoch",A,"counters",List.of(7,3,4,0)).entrySet()){
            var altered=new LinkedHashMap<>(after);altered.put(change.getKey(),change.getValue());
            rejected(()->LegacyMcpProtectedDeliveryObserver.requireDialogueReceipt(JSON.writeValueAsBytes(altered),after));
        }
        rejected(()->LegacyMcpProtectedDeliveryObserver.dialogueChallenge(challenge,"not-an-attempt",observed,
            LegacyMcpProtectedDeliveryObserver.DialoguePhase.BEFORE));
    }
    private LegacyMcpProtectedReleaseBinding binding() {
        var scope=new LegacyMcpProtectedReleaseBinding.Scope((String)challenge.get("jobId"),(String)challenge.get("capabilityId"),
            (String)challenge.get("revisionId"),null,(String)challenge.get("interfaceId"));
        var origin=URI.create("https://origin.example.invalid:9443");
        var mount=new LegacyMcpProtectedReleaseBinding.Mount(scope.capabilityId(),scope.revisionId(),scope.interfaceId(),
            "/mcp-servers/inventory","market.example.invalid","/api","/api/sse",origin);
        var signer=new LegacyMcpProtectedReleaseBinding.Peer("signer","owner-ns","00000000-0000-0000-0000-000000000002",8443);
        var target=new LegacyMcpProtectedReleaseBinding.Peer("target","owner-ns","00000000-0000-0000-0000-000000000003",8444);
        var owner=new LegacyMcpProtectedReleaseBinding.Owner("00000000-0000-0000-0000-000000000001",D,mount,signer,target,"/sign","/protected");
        var plan=new LegacyMcpPublication.BoundPlan(new LegacyMcpPublication.Plan(
            LegacyMcpRoute.forPublication("inventory","/api/sse","/sse"),new LegacyMcpPublication.NativeSuffix("stock-config-uid","/sse")),
            new LegacyMcpPublication.Source("upstream-1","inventory","inventory.dns",new NativeRegistryLink(A,"stock-bridge-uid",NativeRegistryLink.SCOPE,B)));
        return new LegacyMcpProtectedReleaseBinding(scope,plan,origin,owner);
    }

    @Test void resolvesOnlyTheAssignedJobForTheExactPrivateChallenge() {
        var binding=binding();
        var transport=mock(LegacyMcpObserverTransport.class);
        when(transport.enabled()).thenReturn(true);
        var observer=new LegacyMcpProtectedDeliveryObserver("isolated","gateway",transport,Clock.systemUTC(),PAIR);
        var assigned=new AtomicReference<>(binding.job().jobId());
        var fences=new AtomicInteger();
        when(transport.post(anyMap(),any(),eq(Duration.ofSeconds(23)))).thenAnswer(call->{
            Map<String,Object> request=call.getArgument(0);
            assertEquals("resolve-enrollment",request.get("phase"));
            assertEquals(PAIR.digest(),request.get("replicaPairSha256"));
            assertFalse(request.containsKey("jobId"));
            for(var key:List.of("capabilityId","revisionId","interfaceId","publicPath","ownerConfigSha256"))
                assertEquals(challenge.get(key),request.get(key));
            var response=new LinkedHashMap<>(request);
            response.put("jobId",assigned.get());response.put("ownerEpoch",D);
            assertEquals(assigned.get(),LegacyMcpProtectedDeliveryObserver.enrolledJob(JSON.writeValueAsBytes(response),request));
            for(var key:List.of("revisionId","replicaPairSha256","nonce","ownerEpoch","jobId")) {
                var wrong=new LinkedHashMap<>(response);wrong.put(key,"wrong");
                rejected(()->LegacyMcpProtectedDeliveryObserver.enrolledJob(JSON.writeValueAsBytes(wrong),request));
            }
            var extra=new LinkedHashMap<>(response);extra.put("targetIp","10.10.4.12");
            rejected(()->LegacyMcpProtectedDeliveryObserver.enrolledJob(JSON.writeValueAsBytes(extra),request));
            @SuppressWarnings("unchecked") HttpResponse<byte[]> http=mock(HttpResponse.class);
            when(http.statusCode()).thenReturn(200);
            when(http.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json")),(key,value)->true));
            when(http.body()).thenReturn(JSON.writeValueAsBytes(response));
            return http;
        });
        observer.requireEnrolled(binding,fences::incrementAndGet);
        assertEquals(2,fences.get());
        assigned.set("release-"+"5".repeat(32));
        rejected(()->observer.requireEnrolled(binding,fences::incrementAndGet));
        assertEquals(4,fences.get());
    }

    @Test void retirementUsesOnlyFencedObservationsFromTheOriginalGeneration() {
        var binding=binding();
        var scope=binding.job();
        var transport=mock(LegacyMcpObserverTransport.class);
        when(transport.enabled()).thenReturn(true);
        var observer=new LegacyMcpProtectedDeliveryObserver("isolated","gateway",transport,Clock.systemUTC(),PAIR);
        var phases=new ArrayList<String>();
        var nonces=new HashSet<String>();
        var returned=new AtomicReference<>(new LegacyMcpProtectedDeliveryObserver.Observation(D,List.of(B,C)));
        when(transport.post(anyMap(),any(),eq(Duration.ofSeconds(23)))).thenAnswer(call->{
            Map<String,Object> request=call.getArgument(0);
            phases.add((String)request.get("phase"));
            assertTrue(nonces.add((String)request.get("nonce")),"every read requires a new challenge");
            assertEquals(scope.jobId(),request.get("jobId"));
            assertEquals(D,request.get("ownerConfigSha256"));
            assertEquals(PAIR.digest(),request.get("replicaPairSha256"));
            var response=new LinkedHashMap<>(request);
            response.put("ownerEpoch",returned.get().ownerEpoch());response.put("instances",returned.get().instances());
            @SuppressWarnings("unchecked") HttpResponse<byte[]> http=mock(HttpResponse.class);
            when(http.statusCode()).thenReturn(200);
            when(http.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type",List.of("application/json")),(key,value)->true));
            when(http.body()).thenReturn(JSON.writeValueAsBytes(response));
            return http;
        });
        var delivery=observer.retirementDelivery(returned.get());
        var fences=new AtomicInteger();
        delivery.requireClosedAfterWithdrawal(binding,fences::incrementAndGet);
        delivery.requireNarrowed(binding,fences::incrementAndGet);
        delivery.requireRetired(binding,fences::incrementAndGet);
        assertEquals(List.of("mounted","narrowed","retired"),phases);
        assertEquals(6,fences.get());
        returned.set(new LegacyMcpProtectedDeliveryObserver.Observation(A,List.of(B,C)));
        rejected(()->delivery.requireClosedAfterWithdrawal(binding,fences::incrementAndGet));
        returned.set(new LegacyMcpProtectedDeliveryObserver.Observation(D,List.of(B,A)));
        rejected(()->delivery.requireRetired(binding,fences::incrementAndGet));
        assertEquals(10,fences.get());
        var lost=new IllegalStateException("writer lost");
        assertSame(lost,assertThrows(IllegalStateException.class,()->delivery.requireNarrowed(binding,()->{throw lost;})));
        assertEquals(5,phases.size(),"lost pre-observation fence must prevent any request");
    }

}
