package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

class RequestValidationContractTest {
    final Map<String,Object> body=Map.of("type","object","required",List.of("name"),"properties",Map.of("name",Map.of("type","string","minLength",3)),"additionalProperties",false);
    @Test void disabledAndBoundedCommonSchemasAreAccepted(){
        RequestValidationNative.validate(null,CapturePlans.Protocol.MCP_STREAMABLE_HTTP);
        RequestValidationNative.validate(new RequestValidation(body,null),CapturePlans.Protocol.OCR);
        RequestValidationNative.validate(new RequestValidation(null,Map.of("type","object","properties",Map.of("x-project",Map.of("type","string")))),CapturePlans.Protocol.HTTP);
    }
    @Test void incompatibleOrUnsupportedSchemasAreRejected(){
        for(var bad:List.of(Map.<String,Object>of("type","object","$ref","https://internal.example/schema"),Map.<String,Object>of("type","object","unknown",true),Map.<String,Object>of("type","string"),Map.<String,Object>of("type","object","required",List.of("name","name"))))
            assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(bad,null),CapturePlans.Protocol.HTTP));
        assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(body,null),CapturePlans.Protocol.MCP_STREAMABLE_HTTP));
        assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(null,null),CapturePlans.Protocol.HTTP));
        for(int bound:List.of(1023,16777217))assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(body,null,bound),CapturePlans.Protocol.HTTP));
    }
    @Test void numericalBoundariesAndHeaderNamesCannotSlipThrough(){
        for(var bad:List.of(Map.<String,Object>of("type","string","minLength",-1),Map.<String,Object>of("type","string","minLength",2.5),Map.<String,Object>of("type","string","minLength",3,"maxLength",2),Map.<String,Object>of("type","integer","minimum",3,"maximum",2)))
            assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(Map.of("type","object","properties",Map.of("field",bad)),null),CapturePlans.Protocol.HTTP));
        assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(null,Map.of("type","object","properties",Map.of("X-Project",Map.of("type","string")))),CapturePlans.Protocol.HTTP));
    }
    @Test void schemaSizeAndDepthAreBounded(){
        assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(Map.of("type","object","description","a".repeat(40000)),null),CapturePlans.Protocol.HTTP));
        Map<String,Object> nested=Map.of("type","string");
        for(int depth=0;depth<18;depth++)nested=Map.of("type","object","properties",Map.of("node",nested));
        var tooDeep=nested;assertThrows(ApiException.class,()->RequestValidationNative.validate(new RequestValidation(tooDeep,null),CapturePlans.Protocol.HTTP));
    }
    @Test void oldSnapshotsRemainByteCompatibleAndNewPolicyRoundTrips(){
        var old=new Interface("interface-1","entry","/sample",CapturePlans.Protocol.HTTP,"upstream-1","/echo",new Probe("POST","{}",200,true));
        var legacy=encode(new Snapshot(List.of(old)));assertFalse(legacy.contains("requestValidation"));assertEquals(legacy,encode(decode(legacy)));
        var enriched=new Interface(old.interfaceId(),old.key(),old.path(),old.protocol(),old.upstreamId(),old.upstreamPath(),old.probe(),null,null,null,null,null,new RequestValidation(body,null));
        assertEquals(body,decode(encode(new Snapshot(List.of(enriched)))).interfaces().getFirst().requestValidation().bodySchema());
    }
}
