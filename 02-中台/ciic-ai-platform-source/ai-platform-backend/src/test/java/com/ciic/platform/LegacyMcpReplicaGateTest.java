package com.ciic.platform;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpReplicaGateTest {
 private static final String A="https://gateway-1.invalid:443",B="https://gateway-2.invalid:443";
 private static final String GATEWAY="https://gateway-service.invalid",API="https://cluster.invalid";
 private static final String CHECK="/mcp-servers/example|mcp-upstream.dns:8080|fixture.invalid|HTTP|/legacy/sse|/sse";
 private static final String PREVIEW="platform-probe-1234567890abcdef1234567890abcdef";
 private static final LegacyMcpIngress.Target TARGET=new LegacyMcpIngress.Target("mcp-upstream.dns:8080","fixture.invalid",false);

 private LegacyMcpReplicaGate gate(String endpoints,String permit){return new LegacyMcpReplicaGate(true,GATEWAY,API,endpoints,permit);}
 private LegacyMcpIngress.Routes render(String name,String path,String suffix,LegacyMcpIngress.Target target){
  var connection=new NativeGatewayConnection(NativeGatewayConnection.review("http://127.0.0.1:18874","http://127.0.0.1:18322"));
  var formal=LegacyMcpRoute.forPublication(name,path,suffix);
  return new LegacyMcpIngress(connection).routes(new LegacyMcpPublication.Plan(formal,new LegacyMcpPublication.NativeSuffix("cfg-test",suffix)),
   target,"capability-fixture","revision-fixture",PREVIEW);
 }
 @Test void legacyPermissionIsOffByDefaultAndIndependentOfExactHttp(){
  var routes=render("example","/legacy/sse","/sse",TARGET);
  assertFalse(gate("","").enabled());
  assertTrue(new NativePublicationReplicaGate(true,GATEWAY,API,A+","+B,"/mcp-servers/example|fixture.invalid|8080|/legacy/sse").enabled());
  assertDenied(gate("",""),routes);
  assertThrows(IllegalArgumentException.class,()->new LegacyMcpReplicaGate(false,GATEWAY,API,A+","+B,CHECK));
  assertThrows(IllegalArgumentException.class,()->gate(A+","+B,""));
  assertThrows(IllegalArgumentException.class,()->gate("",CHECK));
 }
 @Test void distinctTrustedTlsEndpointsRequiredAndAliasesDoNotCount(){
  for(String invalid:List.of(A,A+","+A,A+",https://GATEWAY-1.invalid",A+",",A+",http://gateway-2.invalid",
    A+",https://gateway-2.invalid/path",A+",https://user@gateway-2.invalid",A+",https://gateway-2.invalid:65536",
    A+",https://gateway-service.invalid:443",A+",https://CLUSTER.invalid"))
   assertThrows(IllegalArgumentException.class,()->gate(invalid,CHECK));
 }
 @Test void permitRequiresAnExactNativeDnsDestinationAndConcreteMountedPaths(){
  for(String invalid:List.of(CHECK+",",CHECK+","+CHECK,CHECK.replace("/example","/EXAMPLE"),CHECK.replace("/example","/example/other"),
    CHECK.replace("/example","/"+PREVIEW),CHECK.replace("fixture.invalid",""),CHECK.replace("fixture.invalid","*.invalid"),
    CHECK.replace(".dns:8080",".static:8080"),CHECK.replace(".dns:8080",".dns:65536"),CHECK.replace("|HTTP|","|TCP|"),
    CHECK.replace("/legacy/sse","/legacy/.."),CHECK.replace("|/sse","|/other")))
   assertThrows(IllegalArgumentException.class,()->gate(A+","+B,invalid));
 }
 @Test void approvalPinsBothMountsSameTargetAndCurrentNativeSuffix(){
  var gate=gate(A+","+B,CHECK);
  var routes=render("example","/legacy/sse","/sse",TARGET);
  var permitted=gate.requireAllowed(routes);
  assertEquals(List.of(URI.create(A),URI.create(B)),permitted.origins());
  assertEquals("/mcp-servers/example/sse",permitted.formal().publicSsePath());
  assertEquals("/mcp-servers/"+PREVIEW+"/sse",permitted.preview().publicSsePath());
  for(var changed:List.of(render("neighbor","/legacy/sse","/sse",TARGET),render("example","/different/sse","/sse",TARGET),
    render("example","/legacy/sse/v2","/sse/v2",TARGET),render("example","/legacy/sse","/sse",
      new LegacyMcpIngress.Target(TARGET.destination(),TARGET.dnsHost(),true)),render("example","/legacy/sse","/sse",
      new LegacyMcpIngress.Target(TARGET.destination(),"other.invalid",false)),render("example","/legacy/sse","/sse",
      new LegacyMcpIngress.Target("mcp-upstream.dns:8081",TARGET.dnsHost(),false)),
    new LegacyMcpIngress.Routes(routes.formal(),routes.formal(),TARGET)))assertDenied(gate,changed);
 }
 private void assertDenied(LegacyMcpReplicaGate gate,LegacyMcpIngress.Routes routes){
  assertEquals("LEGACY_MCP_READ_ONLY_PROBE_UNAVAILABLE",assertThrows(ApiException.class,()->gate.requireAllowed(routes)).code);
 }
}
