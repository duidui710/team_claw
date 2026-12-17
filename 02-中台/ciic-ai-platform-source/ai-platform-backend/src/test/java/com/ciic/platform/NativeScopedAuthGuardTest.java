package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeScopedAuthGuardTest {
 @Test void capabilityPublishingRejectsScopedAuthenticationBeforeAnyNativeMutation(){
  var db=mock(JdbcTemplate.class);
  when(db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?", String.class, "fixture-revision"))
      .thenReturn(CapabilityModels.encode(new CapabilityModels.Snapshot(List.of())));
  var catalog=new CapabilityCatalog(db,null,null,mock(PlatformTransactionManager.class));
  var n=new CapabilityNativeAdapter(catalog,new NativeCaptureConfiguration(false,""),false,"",""){
   @Override void bindTarget(){}
   @Override Map<String,Object> request(String path,String method,Object body){assertEquals("GET",method);return Map.of("spec",Map.of("matchRules",List.of(Map.of("service",List.of("foreign.dns")))));}
  };
  var job=Map.<String,Object>of("kind","RELEASE","phase","PREPARE","revision_id","fixture-revision");
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->n.execute(job,()->{})).code);
 }

 @Test void unrelatedPluginsAndPlainRouteRulesDoNotBlockNormalWrites(){
  var other=Map.<String,Object>of("metadata",Map.of("name","rate-limit"),"spec",Map.of("matchRules",List.of(Map.of("domain",List.of("a.example")))));
  var auth=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(Map.of("ingress",List.of("sample")))));
  assertDoesNotThrow(()->NativeScopedAuthGuard.requireSafe(List.of(other,auth)));
  var malformed=Map.<String,Object>of("matchRules",List.of(Map.of("domain","not-a-list")));
  assertEquals("NATIVE_AUTH_SCOPE_CONFLICT",assertThrows(ApiException.class,()->NativeScopedAuthGuard.requireSafeSpec(malformed)).code);
  assertFalse(NativeScopedAuthGuard.unknown(List.of(other,auth)));
  assertTrue(NativeScopedAuthGuard.unknown(List.of()));
  assertTrue(NativeScopedAuthGuard.unknown(List.of(auth,auth)));
  assertTrue(NativeScopedAuthGuard.unknown(List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(Map.of("domain",List.of("other.invalid"))))))));
 }
 @Test void nativeSdkCannotSilentlyReplaceFailClosedAuthentication(){
  var plugin=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("failStrategy","FAIL_CLOSE","matchRules",List.of()));
  assertEquals("NATIVE_AUTH_FAILURE_STRATEGY_CONFLICT",assertThrows(ApiException.class,()->NativeScopedAuthGuard.requireNativeSdkSafe(List.of(plugin))).code);
  var open=Map.<String,Object>of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("failStrategy","FAIL_OPEN","matchRules",List.of()));
  assertDoesNotThrow(()->NativeScopedAuthGuard.requireNativeSdkSafe(List.of(open)));
 }
}
