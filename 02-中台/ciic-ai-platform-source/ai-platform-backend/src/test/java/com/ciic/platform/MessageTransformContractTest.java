package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.*;import static org.junit.jupiter.api.Assertions.*;import static com.ciic.platform.CapabilityModels.*;
class MessageTransformContractTest {
 MessageTransform policy(TransformRule... r){return new MessageTransform(List.of(r),null,null);}
 TransformRule rule(TransformOperation op,TransformTarget target,String key,String rename,Object value){return new TransformRule(op,target,key,rename,value);}
 @Test void orderedTypedRulesTranslateWithoutNativeDtoLeaking(){
  var p=policy(rule(TransformOperation.REMOVE,TransformTarget.BODY,"old",null,null),rule(TransformOperation.RENAME,TransformTarget.BODY,"from","to",null),rule(TransformOperation.REPLACE,TransformTarget.BODY,"count",null,7),rule(TransformOperation.ADD,TransformTarget.HEADER,"x-business",null,"value"));MessageTransformNative.validate(p,CapturePlans.Protocol.HTTP,false);
  var cfg=MessageTransformNative.config(p);var rules=(List<?>)cfg.get("reqRules");assertEquals("remove",((Map<?,?>)rules.get(0)).get("operate"));assertEquals("rename",((Map<?,?>)rules.get(1)).get("operate"));var field=(Map<?,?>)((List<?>)((Map<?,?>)rules.get(2)).get("body")).getFirst();assertEquals("number",field.get("value_type"));assertEquals("7",field.get("newValue"));assertFalse(encode(p).contains("reqRules"));
 }
 @Test void headersProtocolAndModelIdentityCannotBeBypassed(){
  for(String header:List.of("authorization","cookie","host","content-length","x-platform-internal-capture-link","x-mse-consumer","mcp-session-id"))assertThrows(ApiException.class,()->MessageTransformNative.validate(policy(rule(TransformOperation.REMOVE,TransformTarget.HEADER,header,null,null)),CapturePlans.Protocol.HTTP,false));
  assertThrows(ApiException.class,()->MessageTransformNative.validate(policy(rule(TransformOperation.RENAME,TransformTarget.HEADER,"x-business","authorization",null)),CapturePlans.Protocol.HTTP,false));
  var p=policy(rule(TransformOperation.REPLACE,TransformTarget.BODY,"model",null,"other"));assertThrows(ApiException.class,()->MessageTransformNative.validate(p,CapturePlans.Protocol.MODEL,true));assertThrows(ApiException.class,()->MessageTransformNative.validate(p,CapturePlans.Protocol.MCP_STREAMABLE_HTTP,false));
 }
 @Test void unknownPathsTypesAndBoundsReject(){
  for(var r:List.of(rule(TransformOperation.ADD,TransformTarget.BODY,"a.b",null,"bad"),rule(TransformOperation.ADD,TransformTarget.HEADER,"x-business",null,7),rule(TransformOperation.REMOVE,TransformTarget.BODY,"old",null,"bad"),rule(TransformOperation.RENAME,TransformTarget.BODY,"old",null,null)))assertThrows(ApiException.class,()->MessageTransformNative.validate(policy(r),CapturePlans.Protocol.HTTP,false));
  assertThrows(ApiException.class,()->MessageTransformNative.validate(new MessageTransform(List.of(),List.of(),null),CapturePlans.Protocol.HTTP,false));assertThrows(ApiException.class,()->MessageTransformNative.validate(new MessageTransform(null,List.of(rule(TransformOperation.ADD,TransformTarget.QUERY,"a",null,"x")),null),CapturePlans.Protocol.HTTP,false));
 }
 @Test void oldSnapshotsAndConstructorsRemainAbsentAndBodyPolicyIsDerived(){
  var old=new Interface("iface","key","/call",CapturePlans.Protocol.HTTP,"upstream","/echo",new Probe("POST","{}",200,true));assertNull(old.messageTransform());assertFalse(encode(old).contains("messageTransform"));assertNull(decode(encode(new Snapshot(List.of(old)))).interfaces().getFirst().messageTransform());
  var p=policy(rule(TransformOperation.REPLACE,TransformTarget.BODY,"input",null,"converted"));var current=new Interface(old.interfaceId(),old.key(),old.path(),old.protocol(),old.upstreamId(),old.upstreamPath(),old.probe(),null,null,null,null,null,null,null,null,p);var effective=RequestValidationNative.effective(current);assertEquals(1048576,effective.maxRequestBytes());assertEquals("object",effective.bodySchema().get("type"));assertTrue(effective.headerSchema().toString().contains("content-type"));
 }
 @Test void conversionCannotRelaxExistingSchemaDefaultBodyLimit(){
  var transform=policy(rule(TransformOperation.REPLACE,TransformTarget.BODY,"input",null,"converted"));var large=new MessageTransform(transform.requestRules(),null,16777216);
  var iface=new Interface("iface","entry","/call",CapturePlans.Protocol.HTTP,"upstream","/echo",new Probe("POST","{}",200,true),null,null,null,null,null,new RequestValidation(Map.of("type","object"),null),null,null,large);
  assertEquals(1048576,RequestValidationNative.effective(iface).maxRequestBytes());
 }

}
