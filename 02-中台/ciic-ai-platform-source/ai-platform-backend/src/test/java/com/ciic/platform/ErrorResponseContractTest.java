package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;
class ErrorResponseContractTest {
 @Test void selectedErrorsKeepStatusAndOptionalBodyContract(){var p=new ErrorResponse(List.of(401,429,503),Map.of("error",Map.of("code","UPSTREAM_FAILURE")),null);ErrorResponseNative.validate(p,CapturePlans.Protocol.HTTP,null);assertEquals(1048576,ErrorResponseNative.config(p).get("max_response_bytes"));assertTrue(ErrorResponseNative.config(p).get("body").toString().contains("UPSTREAM_FAILURE"));assertFalse(encode(new Snapshot(List.of(new Interface("i","k","/p",CapturePlans.Protocol.HTTP,"up","/",new Probe("GET",null,200,true))))).contains("errorResponse"));}
 @Test void rejectsSuccessfulStatusMcpUnboundedAndConflictingBodyTransforms(){for(var p:List.of(new ErrorResponse(List.of(200),null,null),new ErrorResponse(List.of(503),null,100),new ErrorResponse(List.of(),null,null),new ErrorResponse(List.of(503),Map.of("large","x".repeat(65536)),null)))assertThrows(ApiException.class,()->ErrorResponseNative.validate(p,CapturePlans.Protocol.HTTP,null));var p=new ErrorResponse(List.of(503),null,null);assertThrows(ApiException.class,()->ErrorResponseNative.validate(p,CapturePlans.Protocol.MCP_STREAMABLE_HTTP,null));assertThrows(ApiException.class,()->ErrorResponseNative.validate(p,CapturePlans.Protocol.HTTP,new MessageTransform(null,List.of(new TransformRule(TransformOperation.REMOVE,TransformTarget.BODY,"usage",null,null)),null)));}
 @Test void missingFourViewsOrArtifactFailsBeforeAnyNativeWrite(){var n=new CapabilityNativeAdapter(null,null,false,"","");assertEquals("ERROR_RESPONSE_CAPTURE_REQUIRED",assertThrows(ApiException.class,()->new ErrorResponseNative(n).verifyArtifact()).code);n.captureFourViewsEnabled=true;assertEquals("ERROR_RESPONSE_ARTIFACT_INVALID",assertThrows(ApiException.class,()->new ErrorResponseNative(n).verifyArtifact()).code);}
}
