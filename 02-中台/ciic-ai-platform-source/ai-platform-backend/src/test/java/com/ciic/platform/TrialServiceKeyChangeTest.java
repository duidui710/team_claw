package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TrialServiceKeyChangeTest {
 @Test void handoverPreservesOtherRoutesAndKeepsOldAuthorizationUntilRetirement(){
  var other=rule("other-trial",List.of("old"));
  var routes=new ArrayList<Object>(List.of(rule("rotating-trial",List.of("old")),other));
  TrialServiceKeyChange.updateRule(routes,"rotating-trial","old","new",true);
  assertEquals(rule("rotating-trial",List.of("new","old")),routes.getFirst());
  assertEquals(other,routes.getLast());
  TrialServiceKeyChange.updateRule(routes,"rotating-trial","old","new",false);
  assertEquals(rule("rotating-trial",List.of("new")),routes.getFirst());
  assertEquals(other,routes.getLast());
 }

 @Test void groupedRulesAndUnownedPreviousAuthorizationCannotBeChanged(){
  var shared=Map.of("ingress",List.of("rotating-trial","other-trial"),"config",Map.of("allow",List.of("old")));
  var routes=new ArrayList<Object>(List.of(shared));
  assertEquals("TRIAL_KEY_SCOPE_CONFLICT",assertThrows(ApiException.class,
      ()->TrialServiceKeyChange.updateRule(routes,"rotating-trial","old","new",true)).code);
  assertEquals(shared,routes.getFirst());
  var replacement=rule("rotating-trial",List.of("different"));
  routes.set(0,replacement);
  assertThrows(ApiException.class,()->TrialServiceKeyChange.updateRule(routes,"rotating-trial","old","new",true));
  TrialServiceKeyChange.updateRule(routes,"rotating-trial","old","new",false);
  assertEquals(replacement,routes.getFirst());
 }

 @Test void rejectingTheCandidateKeepsOldAndUnrelatedSharedAuthorizations(){
  var other=rule("other-trial",List.of("new"));
  var routes=new ArrayList<Object>(List.of(rule("rotating-trial",List.of("old")),other));
  TrialServiceKeyChange.updateRule(routes,"rotating-trial","old","new",true);
  TrialServiceKeyChange.updateRule(routes,"rotating-trial","new","old",false);
  assertEquals(rule("rotating-trial",List.of("old")),routes.getFirst());
  assertEquals(other,routes.getLast());
 }

 private static Map<String,Object> rule(String route,List<String> allow){
  return Map.of("ingress",List.of(route),"configDisable",false,"config",Map.of("allow",allow));
 }
}
