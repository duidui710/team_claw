package com.ciic.platform;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import static com.ciic.platform.LegacyMcpObserverTransport.*;

/** Private delivery and preview attribution evidence. Does not send privileged preview traffic. */
final class LegacyMcpProtectedDeliveryObserver implements LegacyMcpProtectedMountStage.Protection,
                                                           LegacyMcpProtectedNativeJournal.RecoveryObservation {
    static final String PATH="/v1/legacy-mcp-protected-delivery";
    private static final String ENROLLMENT="resolve-enrollment";
    private final String cluster, namespace;
    private final LegacyMcpObserverTransport transport;
    private final Clock clock;
    private final LegacyMcpProtectedReplicaPair pair;

    LegacyMcpProtectedDeliveryObserver(NativeGatewayConnection connection,String origin,String ca,String token,LegacyMcpProtectedReplicaPair pair) {
        this(connection.clusterId,connection.namespace,new LegacyMcpObserverTransport(
            connection.mode==NativeGatewayConnection.Mode.KUBERNETES,connection.base,connection.gateway,origin,ca,token,PATH),Clock.systemUTC(),pair);
    }

    LegacyMcpProtectedDeliveryObserver(String cluster,String namespace,LegacyMcpObserverTransport transport,Clock clock) {
        this(cluster,namespace,transport,clock,null);
    }

    LegacyMcpProtectedDeliveryObserver(String cluster,String namespace,LegacyMcpObserverTransport transport,Clock clock,
                                       LegacyMcpProtectedReplicaPair pair) {
        this.cluster=cluster;this.namespace=namespace;this.pair=pair;
        this.transport=Objects.requireNonNull(transport);this.clock=Objects.requireNonNull(clock);
    }

    void requireReplicaPair(){if(pair==null||!transport.enabled()) throw unavailable();}

    /** Resolve deployment-owned assignment before planning any native write. The caller supplies
     * the independently observed owner for a frozen, approved revision, never a form value. */
    String resolveEnrollment(LegacyMcpProtectedReleaseBinding.Owner owner,Runnable stillHeld){
        requireReplicaPair();
        stillHeld.run();
        var challenge=challenge(owner,ENROLLMENT,clock.instant().getEpochSecond(),nonce());
        var response=transport.post(challenge,LegacyMcpProtectedDeliveryObserver::unavailable,Duration.ofSeconds(23));
        if(!jsonOk(response)) throw unavailable();
        String job=enrolledJob(response.body(),challenge);
        stillHeld.run();
        return job;
    }

    void requireEnrolled(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld){
        if(!binding.job().jobId().equals(resolveEnrollment(binding.owner(),stillHeld))) throw unavailable();
    }

    enum Phase {
        BEFORE_NATIVE_WRITE("before-native-write"), MOUNTED("mounted"), NARROWED("narrowed"), RETIRED("retired"),
        PREVIEW_TARGET("preview-target"), RECOVERY_DRAIN("recovery-drain"),
        CANCEL_ROUTES_ABSENT("cancel-routes-absent"), CANCELED("canceled");
        final String wire;
        Phase(String wire){this.wire=wire;}
    }

    enum DialoguePhase {
        BEFORE("before-dialogue"), AFTER("after-dialogue");
        final String wire;
        DialoguePhase(String wire){this.wire=wire;}
    }

    record Observation(String ownerEpoch,List<String> instances) {
        Observation {
            if(!pin(ownerEpoch)||instances==null||instances.size()!=2||!pin(instances.get(0))
                ||!pin(instances.get(1))||instances.get(0).equals(instances.get(1))) throw unavailable();
            instances=List.copyOf(instances);
        }
        /** Expected evidence must come from this job's own active, fenced stage. */
        void requireSameGeneration(Observation next){if(!equals(next))throw unavailable();}
        @Override public String toString(){return "Protected legacy MCP delivery observation";}
    }

    Observation observe(LegacyMcpProtectedReleaseBinding binding,Phase phase,Runnable stillHeld) {
        if(!replicaPhase(phase.wire))throw unavailable();
        requireReplicaPair();
        return perform(binding,phase,stillHeld,LegacyMcpProtectedDeliveryObserver::evidence);
    }

    @Override public void requireIndependent(LegacyMcpProtectedReleaseBinding binding,String ownerEpoch,Runnable stillHeld) {
        var seen=perform(binding,Phase.BEFORE_NATIVE_WRITE,stillHeld,LegacyMcpProtectedDeliveryObserver::independentEvidence);
        if(!seen.equals(ownerEpoch))throw unavailable();
    }

    @Override public Observation requireMountedDelivery(LegacyMcpProtectedReleaseBinding binding,String ownerEpoch,Runnable stillHeld) {
        var seen=observe(binding,Phase.MOUNTED,stillHeld);
        if(!seen.ownerEpoch().equals(ownerEpoch))throw unavailable();
        return seen;
    }

    /** Origins must come from independent, fixed deployment settings, never the market request. */
    LegacyMcpProtectedPreviewStage.Delivery previewDelivery(Observation expectedMounted) {
        requireReplicaPair();
        var pinned=pair.origins();
        Objects.requireNonNull(expectedMounted);
        return (binding,stillHeld)->{
            var mounted=observe(binding,Phase.MOUNTED,stillHeld);
            expectedMounted.requireSameGeneration(mounted);
            var challenge=targetChallenge(binding,Phase.PREVIEW_TARGET,mounted.ownerEpoch());
            var target=perform(challenge,stillHeld,LegacyMcpProtectedDeliveryObserver::targetEvidence);
            return new LegacyMcpProtectedPreviewStage.Mounted(pinned,target,(attempt,fence)->{
                dialogue(binding,attempt,mounted,DialoguePhase.BEFORE,fence);
                return ()->dialogue(binding,attempt,mounted,DialoguePhase.AFTER,fence);
            });
        };
    }

    /** A fresh target is not evidence that the original target drained. Only send the
     * owner and listener generation persisted with the canceled attempt. */
    void requireRecoveryDrain(LegacyMcpProtectedReleaseBinding binding,
                              LegacyMcpProtectedNativeJournal.RecoveryPreview canceled,Runnable stillHeld) {
        requireReplicaPair();
        var expected=canceled.target();
        var challenge=new LinkedHashMap<>(targetChallenge(binding,Phase.RECOVERY_DRAIN,expected.ownerEpoch()));
        challenge.put("attemptId",canceled.attempt());
        challenge.put("targetGeneration",expected.generation());
        perform(Map.copyOf(challenge),stillHeld,LegacyMcpProtectedDeliveryObserver::targetEvidence);
    }

    @Override public void requireDrain(LegacyMcpProtectedReleaseBinding binding,
                                       LegacyMcpProtectedNativeJournal.RecoveryPreview canceled,Runnable stillHeld) {
        requireRecoveryDrain(binding,canceled,stillHeld);
    }

    @Override public void requireRoutesAbsent(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld) {
        observe(binding,Phase.CANCEL_ROUTES_ABSENT,stillHeld);
    }

    @Override public void requireCanceled(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld) {
        observe(binding,Phase.CANCELED,stillHeld);
    }

    private Map<String,Object> targetChallenge(LegacyMcpProtectedReleaseBinding binding,Phase phase,String ownerEpoch) {
        var challenge=new LinkedHashMap<>(challenge(binding,phase,clock.instant().getEpochSecond(),nonce()));
        challenge.put("ownerEpoch",ownerEpoch);
        return Map.copyOf(challenge);
    }

    static LegacyMcpProtectedPreviewStage.Target targetEvidence(byte[] raw,Map<String,Object> challenge){
        if(raw==null||raw.length>LIMIT||!(challenge.get("ownerEpoch") instanceof String epoch))throw unavailable();
        try {
            var payload=new LinkedHashMap<>(JSON.readValue(raw,Map.class));
            var generation=payload.get("targetGeneration");
            if(!(generation instanceof String value)||!LegacyMcpPrivateHttp.validGeneration(value))throw unavailable();
            if(Phase.PREVIEW_TARGET.wire.equals(challenge.get("phase"))){
                if(challenge.containsKey("targetGeneration"))throw unavailable();
                payload.remove("targetGeneration");
            } else if(!Phase.RECOVERY_DRAIN.wire.equals(challenge.get("phase"))
                ||!(challenge.get("attemptId") instanceof String attempt)||!attempt.matches("probe-[0-9a-f]{32}"))throw unavailable();
            if(!challenge.equals(payload))throw unavailable();
            return new LegacyMcpProtectedPreviewStage.Target(epoch,value);
        } catch(RuntimeException invalid){throw unavailable();}
    }

    /** Bind all retirement reads to the original mounted owner and ordered replica generations.
     * A fresh successful read is not a substitute for the mounted generation of this job. */
    LegacyMcpProtectedRetirementStage.Delivery retirementDelivery(Observation expectedMounted) {
        Objects.requireNonNull(expectedMounted);
        return new LegacyMcpProtectedRetirementStage.Delivery(){
            @Override public void requireClosedAfterWithdrawal(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld){
                verify(binding,Phase.MOUNTED,stillHeld);
            }
            @Override public void requireNarrowed(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld){
                verify(binding,Phase.NARROWED,stillHeld);
            }
            @Override public void requireRetired(LegacyMcpProtectedReleaseBinding binding,Runnable stillHeld){
                verify(binding,Phase.RETIRED,stillHeld);
            }
            private void verify(LegacyMcpProtectedReleaseBinding binding,Phase phase,Runnable stillHeld){
                expectedMounted.requireSameGeneration(observe(binding,phase,stillHeld));
            }
        };
    }

    private void dialogue(LegacyMcpProtectedReleaseBinding binding,String attempt,Observation mounted,
                          DialoguePhase phase,Runnable stillHeld){
        stillHeld.run();
        var challenge=dialogueChallenge(challenge(binding,Phase.MOUNTED,clock.instant().getEpochSecond(),nonce()),attempt,mounted,phase);
        var response=transport.post(challenge,LegacyMcpProtectedDeliveryObserver::unavailable,Duration.ofSeconds(23));
        if(!jsonOk(response))throw unavailable();
        requireDialogueReceipt(response.body(),challenge);
        stillHeld.run();
    }

    static Map<String,Object> dialogueChallenge(Map<String,Object> mountedChallenge,String attempt,
                                                 Observation mounted,DialoguePhase phase){
        if(attempt==null||!attempt.matches("probe-[0-9a-f]{32}")||mounted==null||phase==null
            ||!Phase.MOUNTED.wire.equals(mountedChallenge.get("phase")))throw unavailable();
        var request=new LinkedHashMap<>(mountedChallenge);
        request.put("phase",phase.wire);
        request.put("attemptId",attempt);
        request.put("ownerEpoch",mounted.ownerEpoch());
        request.put("instances",mounted.instances());
        return Map.copyOf(request);
    }

    static void requireDialogueReceipt(byte[] raw,Map<String,Object> challenge){
        if(raw==null||raw.length>LIMIT||(!DialoguePhase.BEFORE.wire.equals(challenge.get("phase"))
            &&!DialoguePhase.AFTER.wire.equals(challenge.get("phase"))))throw unavailable();
        try{
            if(!challenge.equals(JSON.readValue(raw,Map.class)))throw unavailable();
        }catch(RuntimeException invalid){throw unavailable();}
    }

    private <T> T perform(LegacyMcpProtectedReleaseBinding binding,Phase phase,Runnable stillHeld,
                          java.util.function.BiFunction<byte[],Map<String,Object>,T> parser) {
        return perform(challenge(binding,phase,clock.instant().getEpochSecond(),nonce()),stillHeld,parser);
    }

    private <T> T perform(Map<String,Object> challenge,Runnable stillHeld,
                          java.util.function.BiFunction<byte[],Map<String,Object>,T> parser) {
        stillHeld.run();
        var response=transport.post(challenge,LegacyMcpProtectedDeliveryObserver::unavailable,Duration.ofSeconds(23));
        if(!jsonOk(response)) throw unavailable();
        T result=parser.apply(response.body(),challenge);
        stillHeld.run();
        return result;
    }

    Map<String,Object> challenge(LegacyMcpProtectedReleaseBinding binding,Phase phase,long issued,String nonce){
        var request=new LinkedHashMap<>(challenge(binding.owner(),phase.wire,issued,nonce));
        request.put("jobId",binding.job().jobId());
        return Map.copyOf(request);
    }

    private Map<String,Object> challenge(LegacyMcpProtectedReleaseBinding.Owner owner,String phase,long issued,String nonce){
        var mount=owner.mount();
        // Keep a JSON-compatible boxed Integer where possible so exact echo checks
        // don't reject the same integer before 2038. Values beyond 32 bits stay long.
        Number stamp=issued;
        if(issued<=Integer.MAX_VALUE&&issued>=Integer.MIN_VALUE)stamp=Integer.valueOf((int)issued);
        var core=Map.<String,Object>ofEntries(Map.entry("version",1),Map.entry("cluster",cluster),Map.entry("namespace",namespace),
            Map.entry("nonce",nonce),Map.entry("issuedAt",stamp),Map.entry("phase",phase),
            Map.entry("capabilityId",mount.capabilityId()),Map.entry("revisionId",mount.revisionId()),
            Map.entry("interfaceId",mount.interfaceId()),Map.entry("publicPath",mount.publicPath()),
            Map.entry("ownerConfigSha256",owner.configSha256()));
        if(pair==null)return core;
        var bound=new LinkedHashMap<>(core);
        bound.put("replicaPairSha256",pair.digest());
        return Map.copyOf(bound);
    }

    static String enrolledJob(byte[] raw,Map<String,Object> challenge){
        if(raw==null||raw.length>LIMIT||!ENROLLMENT.equals(challenge.get("phase"))
            ||challenge.containsKey("jobId")||!(challenge.get("replicaPairSha256") instanceof String digest)||!pin(digest))
            throw unavailable();
        try{
            var payload=new LinkedHashMap<>(JSON.readValue(raw,Map.class));
            if(!(payload.remove("jobId") instanceof String job)||!job.matches("release-[0-9a-f]{32}")
                ||!(payload.remove("ownerEpoch") instanceof String epoch)||!pin(epoch)||!challenge.equals(payload))
                throw unavailable();
            return job;
        }catch(RuntimeException invalid){throw unavailable();}
    }

    static String independentEvidence(byte[] raw,Map<String,Object> challenge){
        if(raw==null||raw.length>LIMIT||!Phase.BEFORE_NATIVE_WRITE.wire.equals(challenge.get("phase")))throw unavailable();
        try{
            var payload=new LinkedHashMap<>(JSON.readValue(raw,Map.class));
            if(!(payload.remove("ownerEpoch") instanceof String epoch)||!pin(epoch)||!challenge.equals(payload))throw unavailable();
            return epoch;
        }catch(RuntimeException invalid){throw unavailable();}
    }

    static Observation evidence(byte[] raw,Map<String,Object> challenge){
        if(raw==null||raw.length>LIMIT||!(challenge.get("phase") instanceof String phase)
            ||!replicaPhase(phase))
            throw unavailable();
        try{
            var payload=new LinkedHashMap<>(JSON.readValue(raw,Map.class));
            Object owner=payload.remove("ownerEpoch"), replicas=payload.remove("instances");
            if(!challenge.equals(payload)||!(owner instanceof String epoch)||!(replicas instanceof List<?> pair)||pair.size()!=2
              ||!(pair.get(0) instanceof String first)||!(pair.get(1) instanceof String second))throw unavailable();
            return new Observation(epoch,List.of(first,second));
        }catch(RuntimeException invalid){throw unavailable();}
    }

    private static boolean replicaPhase(String phase){
        return List.of(Phase.MOUNTED.wire,Phase.NARROWED.wire,Phase.RETIRED.wire,Phase.CANCEL_ROUTES_ABSENT.wire,
            Phase.CANCELED.wire).contains(phase);
    }

    private static boolean pin(String value){return value!=null&&HEX.matcher(value).matches();}
    private static ApiException unavailable(){
        return new ApiException(503,"LEGACY_MCP_PROTECTED_DELIVERY_UNAVAILABLE","暂时无法确认旧版 MCP 的访问保护是否生效。本次操作未继续");
    }
}
