package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

class McpRestContractTest {
 RestMcp tool(){return new RestMcp("echo","Echo fixture",List.of(new RestMcpArgument("file","string","Base64",true)));}
 @Test void legacyJsonStaysUnchangedAndConvertedProbeIsSystemOwned(){
  var old=new InterfaceInput("entry","/mcp",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"up","/sample",null);
  assertFalse(encode(old).contains("restMcp"));var converted=old.withRestMcp(tool());assertDoesNotThrow(()->validate(List.of(converted)));
  assertEquals(tool(),decode(encode(new Snapshot(List.of(new Interface("iface","entry","/mcp",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"up","/sample",McpRestNative.probeDefinition()).withRestMcp(tool()))))).interfaces().getFirst().restMcp());
  assertThrows(ApiException.class,()->McpRestNative.validate(tool(),CapturePlans.Protocol.MCP_STREAMABLE_HTTP,new Probe("POST","{}",200,true)));
 }
 @Test void onlyMcpAndBoundedJsonArgumentsAreAccepted(){
  assertThrows(ApiException.class,()->McpRestNative.validate(tool(),CapturePlans.Protocol.HTTP,null));
  for(var bad:List.of(new RestMcp("bad{{url}}","bad",List.of()),new RestMcp("x","bad",List.of(new RestMcpArgument("url.path","string","x",true))),new RestMcp("x","bad",List.of(new RestMcpArgument("x","unsupported","x",true))),new RestMcp("x","bad",List.of(new RestMcpArgument("x","string","x",true),new RestMcpArgument("x","string","duplicate",false)))))assertThrows(ApiException.class,()->McpRestNative.validate(bad,CapturePlans.Protocol.MCP_STREAMABLE_HTTP,null));
  assertThrows(UnsupportedOperationException.class,()->tool().arguments().clear());
 }
 RestMcpTool spec(String name,String path){return new RestMcpTool(name,"fixture",path,List.of());}
 RestMcp perTool(RestMcpTool... tools){return new RestMcp(null,null,null,List.of(tools));}
 @Test void multiToolUsesOneUpstreamAndDistinctExactPathsWithoutChangingLegacyWireShape(){
  var config=perTool(spec("lookup","/lookup"),spec("estimate","/estimate"));
  var converted=new InterfaceInput("entry","/mcp",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"up",null,null).withRestMcp(config);
  assertDoesNotThrow(()->validate(List.of(converted)));
  assertEquals("{\"toolName\":\"echo\",\"description\":\"Echo fixture\",\"arguments\":[{\"name\":\"file\",\"type\":\"string\",\"description\":\"Base64\",\"required\":true}]}",encode(tool()));
  var headers=List.of(Map.<String,Object>of("key","Authorization","value",""));
  var rows=McpRestNative.nativeTools(config,null,"http://shared:80",headers);
  assertEquals(List.of("lookup","estimate"),rows.stream().map(x->x.get("name")).toList());
  assertEquals(List.of("http://shared:80/lookup","http://shared:80/estimate"),rows.stream().map(x->((Map<?,?>)x.get("requestTemplate")).get("url")).toList());
  rows.forEach(x->{var req=(Map<?,?>)x.get("requestTemplate");assertEquals("POST",req.get("method"));assertEquals(true,req.get("argsToJsonBody"));assertEquals(headers,req.get("headers"));});
  assertEquals("http://shared:80/legacy",((Map<?,?>)McpRestNative.nativeTools(tool(),"/legacy","http://shared:80",headers).getFirst().get("requestTemplate")).get("url"));
 }
 @Test void toolSourcesRoundTripAndOmittedSourcesPreserveLegacyWireShape(){
  var same=new RestMcpTool("first","First","/first",List.of(),"default-source");
  var extra=new RestMcpTool("second","Second","/second",List.of(),"other-source");
  var third=new RestMcpTool("third","Third","/third",List.of(),"other-source");
  var config=perTool(same,extra,third,spec("fallback","/fallback"));
  var iface=new Interface("iface","entry","/mcp",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,"default-source",null,
    McpRestNative.probeDefinition()).withRestMcp(config);
  var read=decode(encode(new Snapshot(List.of(iface)))).interfaces().getFirst();
  assertEquals(config,read.restMcp());
  assertEquals(List.of("default-source","other-source"),upstreamIds(read));
  assertEquals("{\"name\":\"fallback\",\"description\":\"fixture\",\"path\":\"/fallback\",\"arguments\":[]}",encode(read.restMcp().tools().getLast()));
  var reduced=omitRedundantRestUpstreams("default-source",read.restMcp());
  assertNull(reduced.tools().getFirst().upstreamId());
  assertEquals(extra,reduced.tools().get(1));
  assertEquals(List.of("default-source","other-source"),upstreamIds(read.withRestMcp(reduced)));
  assertEquals(McpRestNative.MULTI_SOURCE_UNVERIFIED,assertThrows(ApiException.class,
    ()->new McpRestNative(null).config(Map.of(),read)).code);
  assertDoesNotThrow(()->McpRestNative.requireSharedUpstream(iface.withRestMcp(perTool(same))));
  for(String id:List.of("", " ", " up", "https://source.test", "a".repeat(65))){
   var invalid=perTool(new RestMcpTool("named","Example","/named",List.of(),id));
   assertThrows(ApiException.class,()->McpRestNative.validate(invalid,iface.protocol(),null));
  }
 }
 @Test void disallowsAmbiguousPathsAndBadToolListsWithoutSilentlyChangingNativeRules(){
  var protocol=CapturePlans.Protocol.MCP_STREAMABLE_HTTP;
  var valid=perTool(spec("lookup","/lookup"));
  var base=new InterfaceInput("entry","/mcp",protocol,"up","/shared",null);
  assertThrows(ApiException.class,()->validate(List.of(base.withRestMcp(valid))));
  for(var bad:List.of(perTool(),perTool(spec("a","/one"),spec("a","/two")),perTool(spec("a","https://other.test/one")),
       perTool(spec("a","/one/../two")),perTool(spec("a","/one?a=b")),new RestMcp("old","Old",List.of(),valid.tools())))
   assertThrows(ApiException.class,()->McpRestNative.validate(bad,protocol,null));
  assertDoesNotThrow(()->ConsoleRouteOptions.validateRestMcpRewrite(valid,Map.of("rewrite",Map.of("enabled",false))));
  assertDoesNotThrow(()->ConsoleRouteOptions.validateRestMcpRewrite(tool(),Map.of("rewrite",Map.of("enabled",true))));
  for(var conflicting:List.<Map<String,Object>>of(Map.of("rewrite",Map.of("enabled",true)),Map.of("rewrite",Map.of("host","external.test")),Map.of("customConfigs",Map.of("higress.io/rewrite-path","/other"))))
   assertEquals("REST_MCP_REWRITE_CONFLICT",assertThrows(ApiException.class,()->ConsoleRouteOptions.validateRestMcpRewrite(valid,conflicting)).code);
 }
 private static boolean ready(String wire,String expected){return RestMcpInitialization.matches(wire,"platform-readiness",expected);}
 @Test void readinessRequiresActualRpcIdentityAndExactRevisionInJsonOrSse(){
  String rpc="{\"jsonrpc\":\"2.0\",\"id\":\"platform-readiness\",\"result\":{\"serverInfo\":{\"name\":\"expected\"}}}";
  assertTrue(ready(rpc,"expected"));assertTrue(ready("event: message\ndata: "+rpc+"\n\n","expected"));
  assertFalse(ready(rpc,"different-revision"));assertFalse(ready("{\"echo\":200}","expected"));assertFalse(ready(rpc.replace("platform-readiness","other-id"),"expected"));assertFalse(ready("{\"error\":{\"code\":-32600}}","expected"));
 }
 @Test void readinessRejectsAmbiguousOrIncompleteRpcEvidence(){
  String rpc="{\"jsonrpc\":\"2.0\",\"id\":\"platform-readiness\",\"result\":{\"serverInfo\":{\"name\":\"expected\"}}}";
  String event="event: message\r\ndata: "+rpc+"\r\n\r\n";
  String older=rpc.replace("\"expected\"","\"old\"");
  for(String invalid:List.of(event+event,event+"data: "+older+"\n\n",rpc+" {}",
   rpc.replace("\"result\":","\"error\":{\"code\":-32603},\"result\":"),
   rpc.replace("\"name\":","\"name\":\"old\",\"name\":"),"data: "+rpc+"\n"))
   assertFalse(ready(invalid,"expected"),invalid);
  assertTrue(ready("data: "+older.replace("platform-readiness","unrelated")+"\n\n"+event,"expected"));
  assertTrue(ready("data: "+rpc.replace(",\"result\":",",\r\ndata: \"result\":")+"\r\n\r\n","expected"));
 }
 @Test void wireAttemptsNeverReuseTheArchivedProbeIdentifierOrAcceptAnOldReply(){
  var one=RestMcpInitialization.attempt();var two=RestMcpInitialization.attempt();
  assertNotEquals(one.id(),two.id());assertNotEquals("platform-readiness",one.id());
  assertEquals(McpRestNative.probeDefinition().body(),one.body().replace(one.id(),"platform-readiness"));
  String wire=encode(Map.of("jsonrpc","2.0","id",one.id(),"result",Map.of("serverInfo",Map.of("name","expected"))));
  assertTrue(one.ready(wire,"expected"));assertFalse(two.ready(wire,"expected"));
 }
 @Test void fixedArtifactAndFullOriginalRequirementsFailBeforeNativeWrites(){
  var n=new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),false,"","");var module=new McpRestNative(n);
  assertEquals("REST_MCP_ARTIFACT_UNCONFIGURED",assertThrows(ApiException.class,module::verifyConfiguration).code);
  n.mcpRestPluginUrl="https://plugins.test/"+McpRestNative.SHA+".wasm";assertEquals("REST_MCP_CAPTURE_UNCONFIGURED",assertThrows(ApiException.class,module::verifyConfiguration).code);
  n.mcpRestPluginUrl="https://plugins.test/latest.wasm";assertThrows(ApiException.class,module::verifyConfiguration);
 }
 @Test void generatedFormatterNamesDoNotOpenGenericWasmWriteScope(){assertTrue(NativeGatewayConnection.ownedPlugin("platform-mcprest-"+"a".repeat(32)));assertFalse(NativeGatewayConnection.ownedPlugin("platform-mcprest-arbitrary"));assertFalse(NativeGatewayConnection.ownedPlugin("mcp-server"));}
}
