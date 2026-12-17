package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;
class EntryProtectionContractTest {
 @Test void allowOrDenyAreExplicitAndNoDnsOrAmbiguousAddressIsAccepted(){
  EntryProtectionNative.validate(new IpAccess(List.of("0.0.0.0/0","127.0.0.1","10.1.2.0/24"),null),null);
  EntryProtectionNative.validate(new IpAccess(null,List.of("10.0.0.0/8","2001:db8::/32")),null);
  for(String bad:List.of("example.com","::1/129","127.01.0.1","256.1.1.1","1.2.3","1.2.3.4/33","1.2.3.4/","1.2.3.4/01"))assertThrows(ApiException.class,()->EntryProtectionNative.validate(new IpAccess(List.of(bad),null),null));
  assertThrows(ApiException.class,()->EntryProtectionNative.validate(new IpAccess(List.of("1.2.3.4"),List.of("1.2.3.4")),null));
  assertThrows(ApiException.class,()->EntryProtectionNative.validate(new IpAccess(null,null),null));
 }
 @Test void emptyDuplicateOrOversizedRulesCannotBeFrozen(){
  EntryProtectionNative.validate(null,new RequestBlocking(List.of("debug=true"),List.of("/private?debug=true"),List.of("synthetic-denied"),false));
  for(var bad:List.of(new RequestBlocking(null,null,null,null),new RequestBlocking(List.of(""),null,null,null),new RequestBlocking(List.of("same","same"),null,null,null),new RequestBlocking(null,List.of("https://server/path"),null,null),new RequestBlocking(null,null,List.of("bad\nheader"),null)))assertThrows(ApiException.class,()->EntryProtectionNative.validate(null,bad));
  assertThrows(ApiException.class,()->EntryProtectionNative.validate(null,new RequestBlocking(List.of("a".repeat(257)),null,null,null)));
 }
 @Test void publishedPolicyCannotSilentlyIgnoreAStandaloneExactUrl(){
  var exact=new RequestBlocking(null,List.of("/private"),List.of("x-block"),true);
  assertDoesNotThrow(()->EntryProtectionNative.validate(null,exact));
  var rules=EntryProtectionNative.blockRules(exact);
  assertEquals(List.of("/private"),rules.exact().get("block_exact_urls"));
  assertEquals(List.of("x-block"),rules.official().get("block_headers"));
  assertFalse(rules.official().containsKey("block_exact_urls"));
 }
 @Test void oldNullPoliciesAreOmittedAndNewSnapshotRoundTrips(){
  var probe=new Probe("POST","{}",200,true);var old=new Interface("interface-1","entry","/path",CapturePlans.Protocol.HTTP,"up","/echo",probe);String raw=encode(new Snapshot(List.of(old)));assertFalse(raw.contains("ipAccess"));assertFalse(raw.contains("requestBlocking"));assertEquals(raw,encode(decode(raw)));
  var ip=new IpAccess(List.of("10.0.0.0/8"),null);var block=new RequestBlocking(List.of("blocked=1"),null,null,null);var next=new Interface(old.interfaceId(),old.key(),old.path(),old.protocol(),old.upstreamId(),old.upstreamPath(),probe,null,null,null,null,null,null,ip,block);var decoded=decode(encode(new Snapshot(List.of(next)))).interfaces().getFirst();assertEquals(ip,decoded.ipAccess());assertEquals(block,decoded.requestBlocking());
 }
}
