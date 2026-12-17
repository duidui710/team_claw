package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

class AiPoolContractTest {
    AiRouting pool(){return new AiRouting("logical",List.of(new AiDeployment("a","up-a","/v1/chat/completions","deployment-a",40),new AiDeployment("b","up-b","/v1/chat/completions","deployment-b",60)));}
    InterfaceInput input(AiRouting pool){return new InterfaceInput("chat","/test/v1/chat/completions",CapturePlans.Protocol.MODEL,null,null,new Probe("POST","{\"model\":\"logical\",\"messages\":[]}",200,true),pool);}
    @Test void oldSnapshotAndIdempotencyPayloadRoundTripByteForByte(){
        String old="{\"interfaces\":[{\"interfaceId\":\"entry-id\",\"key\":\"entry\",\"path\":\"/old\",\"protocol\":\"HTTP\",\"upstreamId\":\"up\",\"upstreamPath\":\"/echo\",\"probe\":{\"method\":\"POST\",\"body\":\"{}\",\"expectedStatus\":200,\"readOnly\":true}}]}";
        assertEquals(old,encode(decode(old)));
        assertFalse(encode(List.of(new InterfaceInput("entry","/old",CapturePlans.Protocol.HTTP,"up","/echo",new Probe("POST","{}",200,true)))).contains("aiRouting"));
    }
    @Test void newSnapshotRoundTripsWithoutCredentials(){
        validate(List.of(input(pool())));
        var snapshot=new Snapshot(List.of(new Interface("id","chat","/test/v1/chat/completions",CapturePlans.Protocol.MODEL,null,null,input(pool()).probe(),pool())));
        assertEquals(snapshot,decode(encode(snapshot)));assertEquals(List.of("up-a","up-b"),upstreamIds(snapshot.interfaces().getFirst()));
    }
    @Test void mixedLegacyConfigurationAndNonAiProtocolsRejected(){
        var i=input(pool());
        assertThrows(ApiException.class,()->validate(List.of(new InterfaceInput(i.key(),i.path(),i.protocol(),"up",null,i.probe(),pool()))));
        assertThrows(ApiException.class,()->validate(List.of(new InterfaceInput(i.key(),i.path(),CapturePlans.Protocol.MCP_STREAMABLE_HTTP,null,null,i.probe(),pool()))));
    }
    @Test void duplicateDeploymentsAndIncorrectWeightsRejected(){
        var a=pool().deployments().getFirst();
        assertThrows(ApiException.class,()->validate(List.of(input(new AiRouting("logical",List.of(a,a))))));
        assertThrows(ApiException.class,()->validate(List.of(input(new AiRouting("logical",List.of(a))))));
        assertThrows(ApiException.class,()->validate(List.of(input(new AiRouting("logical",Arrays.asList(a,null))))));
    }
    @Test void heterogeneousPathsAndWrongProbeModelRejected(){
        var a=pool().deployments().getFirst();
        assertThrows(ApiException.class,()->validate(List.of(input(new AiRouting("logical",List.of(a,new AiDeployment("b","up-b","/other/v1/chat/completions","deployment-b",60)))))));
        var i=input(pool());assertThrows(ApiException.class,()->validate(List.of(new InterfaceInput(i.key(),i.path(),i.protocol(),null,null,new Probe("POST","{\"model\":\"other\"}",200,true),pool()))));
    }
    @Test void deploymentInputCannotBeMutatedAfterConstruction(){
        var deployments=new ArrayList<>(pool().deployments());var routing=new AiRouting("logical",deployments);deployments.clear();assertEquals(2,routing.deployments().size());assertThrows(UnsupportedOperationException.class,()->routing.deployments().clear());
    }
    @Test void affinityIsOptionalAndInvalidNullSwitchRejected(){assertFalse(encode(pool()).contains("sessionAffinity"));var on=new AiRouting(pool().logicalModel(),pool().deployments(),new AiSessionAffinity(true));validate(List.of(input(on)));assertEquals(on,decode(encode(new Snapshot(List.of(new Interface("i","chat","/test/v1/chat/completions",CapturePlans.Protocol.MODEL,null,null,input(on).probe(),on))))).interfaces().getFirst().aiRouting());assertThrows(ApiException.class,()->validate(List.of(input(new AiRouting(pool().logicalModel(),pool().deployments(),new AiSessionAffinity(null))))));}

}
