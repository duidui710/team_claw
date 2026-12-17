package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeDomainScopeTest {
 Map<String,Object> route(String name){return Map.of("ingress",List.of(name),"configDisable",false,"config",Map.of("allow",List.of("old")));}
 Map<String,Object> domain(String name){return Map.of("domain",List.of(name),"configDisable",false,"config",Map.of("allow",List.of("other")));}
 @Test void onlyExplicitRouteBeforeDomainIsAccepted(){
  assertTrue(NativeDomainScope.supports(List.of(route("a"),route("b"),domain("a.test")),List.of("b")));
  assertFalse(NativeDomainScope.supports(List.of(domain("a.test"),route("b")),List.of("b")));
  assertFalse(NativeDomainScope.supports(List.of(route("a"),domain("a.test")),List.of("b")));
  assertFalse(NativeDomainScope.supports(List.of(route("a"),domain("a.test"),Map.of("service",List.of("svc"),"config",Map.of())),List.of("a")));
 }
 @Test void ambiguousSelectorsAreRejectedEvenWhenRouteComesFirst(){
  assertTrue(NativeDomainScope.supports(List.of(route("b"),route("a"),domain("a.test")),List.of("a")));
  assertFalse(NativeDomainScope.supports(List.of(route("a"),route("a"),domain("a.test")),List.of("a")));
  assertFalse(NativeDomainScope.supports(List.of(Map.of("ingress",List.of("a","b"),"config",Map.of("allow",List.of("old"))),domain("a.test")),List.of("a")));
  assertFalse(NativeDomainScope.supports(List.of(Map.of("ingress",List.of("a"),"domain",List.of("a.test"),"config",Map.of()),domain("b.test")),List.of("a")));
  assertFalse(NativeDomainScope.supports(List.of(Map.of("ingress",List.of("a"),"config",Map.of("allow",List.of("old"))),domain("b.test")),List.of("a")));
  assertFalse(NativeDomainScope.supports(List.of(Map.of("ingress",List.of("a"),"configDisable",false,"config",Map.of("allow",List.of())),domain("b.test")),List.of("a")));
 }
}
