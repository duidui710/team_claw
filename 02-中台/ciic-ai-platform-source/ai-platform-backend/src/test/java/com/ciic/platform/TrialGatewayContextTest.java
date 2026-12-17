package com.ciic.platform;
import java.time.Instant;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TrialGatewayContextTest {
 @Test void signedContextContainsTrustedIdentityAndDoesNotExposeSecret(){var a=new TrialPermissions.Admission("call-"+"1".repeat(32),"2026-10-12T00:00:00Z","permit_test","user_test","cap_test","interface_test","revision_test","/formal",CapturePlans.Protocol.HTTP,1024);var h=new TrialGatewayContext("a".repeat(64)).headers(a,"/_platform_trial/interface_test","POST","session",Instant.parse(a.startedAt()));assertEquals(2,h.size());assertEquals(64,h.get("X-Platform-Trial-Signature").length());String decoded=new String(Base64.getUrlDecoder().decode(h.get("X-Platform-Trial-Context")),StandardCharsets.UTF_8);assertTrue(decoded.contains(a.callId())&&decoded.contains(a.userId())&&decoded.contains(a.revisionId()));assertFalse(decoded.contains("a".repeat(64)));assertFalse(decoded.contains("/formal"));}
 @Test void unsafeSigningScopeAndKeyAreRejected(){assertThrows(IllegalArgumentException.class,()->new TrialGatewayContext("not-a-key"));assertThrows(IllegalArgumentException.class,()->new TrialGatewayContext("aa"));var signer=new TrialGatewayContext("a".repeat(64));assertThrows(IllegalArgumentException.class,()->signer.headers(null,"/formal","POST","",Instant.now()));}
 @Test void publishedSignatureIsLimitedToAdmittedPathAndSeparateFromLegacy() throws Exception {
  var now=Instant.parse("2026-12-13T11:00:00Z");
  var a=new TrialPermissions.Admission("call-"+"1".repeat(32),now.toString(),"permit_test","user_test","cap_test","interface_test","revision_test","/v1/chat/completions",CapturePlans.Protocol.MODEL,1024);
  var signer=new TrialGatewayContext("a".repeat(64));
  var headers=signer.publishedHeaders(a,a.path(),"POST","session",now);
  var mac=javax.crypto.Mac.getInstance("HmacSHA256");
  mac.init(new javax.crypto.spec.SecretKeySpec(HexFormat.of().parseHex("a".repeat(64)),"HmacSHA256"));
  var value=headers.get("X-Platform-Trial-Context");
  assertEquals(HexFormat.of().formatHex(mac.doFinal(("published-trial-context-v1\n"+value).getBytes(StandardCharsets.US_ASCII))),headers.get("X-Platform-Trial-Signature"));
  assertThrows(IllegalArgumentException.class,()->signer.publishedHeaders(a,"/v1/embeddings","POST","session",now));
  assertThrows(IllegalArgumentException.class,()->signer.publishedHeaders(a,a.path()+"?model=other","GET","session",now));
  assertThrows(IllegalArgumentException.class,()->signer.headers(a,a.path(),"POST","session",now));
 }
 @Test void publishedRealtimeBindsExactWebSocketTarget() {
  var now=Instant.parse("2026-12-13T11:00:00Z");
  var a=new TrialPermissions.Admission("call-"+"1".repeat(32),now.toString(),"permit_test","user_test","cap_test","interface_test","revision_test","/v1/realtime",CapturePlans.Protocol.OPENAI_REALTIME,1024);
  var signer=new TrialGatewayContext("a".repeat(64));
  assertEquals(2,signer.publishedHeaders(a,a.path()+"?model=model+a%2Fb","GET","",now).size());
  assertThrows(IllegalArgumentException.class,()->signer.publishedHeaders(a,a.path()+"?model=model&other=x","GET","",now));
 }
}
