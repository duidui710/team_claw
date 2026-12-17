package com.ciic.platform;

import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrialUpstreamKeyCheckTest {
 @Test void gatewayOnlyResponseDoesNotActivateTheCandidate(){
  var gatewayOnly=HttpHeaders.of(Map.of("X-Platform-Revision",List.of("r1")),(name,value)->true);
  assertEquals("TRIAL_UPSTREAM_UNCONFIRMED",assertThrows(ApiException.class,
      ()->TrialUpstreamKeyCheck.verifyResponse(200,gatewayOnly,"r1",200)).code);
 }

 @Test void distinguishesUpstreamCredentialRejectionFromSuccessfulVerification(){
  var upstream=HttpHeaders.of(Map.of("X-Platform-Revision",List.of("r1"),
      "X-Envoy-Upstream-Service-Time",List.of("0")),(name,value)->true);
  assertEquals("TRIAL_UPSTREAM_HTTP_401",assertThrows(ApiException.class,
      ()->TrialUpstreamKeyCheck.verifyResponse(401,upstream,"r1",200)).code);
  assertDoesNotThrow(()->TrialUpstreamKeyCheck.verifyResponse(200,upstream,"r1",200));
  assertEquals("TRIAL_UPSTREAM_UNCONFIRMED",assertThrows(ApiException.class,
      ()->TrialUpstreamKeyCheck.verifyResponse(200,upstream,"r2",200)).code);
 }
}
