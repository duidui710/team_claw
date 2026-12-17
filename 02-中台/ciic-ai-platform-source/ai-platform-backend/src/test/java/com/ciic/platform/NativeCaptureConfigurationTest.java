package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class NativeCaptureConfigurationTest {
 @Test void identicalSpecOnRecreatedResourceDoesNotMatchFrozenIdentity(){
  var adapter=new NativeCaptureConfiguration(false,"");var spec=Map.<String,Object>of("defaultConfig",Map.of("synthetic_probe",true));
  assertTrue(adapter.matches(new NativeCaptureConfiguration.Observation("2","original",spec,"unused"),"original",adapter.digest(spec)));
  assertFalse(adapter.matches(new NativeCaptureConfiguration.Observation("3","recreated",spec,"unused"),"original",adapter.digest(spec)));
 }
 @Test void disabledAdapterCannotReadOrAcceptArbitraryProxy(){
  assertEquals("CAPTURE_ADAPTER_UNAVAILABLE",assertThrows(ApiException.class,()->new NativeCaptureConfiguration(false,"").read()).code);
  assertThrows(IllegalArgumentException.class,()->new NativeCaptureConfiguration(true,"http://127.0.0.1:18080"));
 }
 @Test void canonicalDigestIgnoresObjectFieldOrderButDetectsSemanticChanges(){
  var adapter=new NativeCaptureConfiguration(false,"");var a=new LinkedHashMap<String,Object>();a.put("z",Map.of("b",2,"a",1));a.put("x",List.of(1,2));
  assertEquals(adapter.digest(a),adapter.digest(Map.of("x",List.of(1,2),"z",Map.of("a",1,"b",2))));
  assertNotEquals(adapter.digest(a),adapter.digest(Map.of("x",List.of(2,1),"z",Map.of("a",1,"b",2))));
 }
 @Test void desiredSpecPreservesNativeSettingsAndConsumerIdentity(){
  var adapter=new NativeCaptureConfiguration(false,"");var spec=Map.<String,Object>of("url","frozen.wasm","defaultConfig",Map.of("synthetic_probe",true,"consumers",Map.of("native-consumer","app-1")));
  var plan=new CapturePlans().preview(List.of(new CapturePlans.Binding("mcp_1","/mcp",CapturePlans.Protocol.MCP_STREAMABLE_HTTP)));
  var result=adapter.desired(new NativeCaptureConfiguration.Observation("1","uid",spec,"digest"),plan,"revision-1");
  assertEquals("frozen.wasm",result.get("url"));assertEquals(Map.of("synthetic_probe",true,"consumers",Map.of("native-consumer","app-1")),spec.get("defaultConfig"));
  var config=(Map<?,?>)result.get("defaultConfig");assertEquals(Map.of("/mcp","mcp_1"),config.get("routes"));assertEquals(Map.of("/mcp",true),config.get("mcp_routes"));assertEquals("revision-1",config.get("platform_revision"));
 }
}
