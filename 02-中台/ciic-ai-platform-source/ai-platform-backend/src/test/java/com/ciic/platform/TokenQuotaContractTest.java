package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.Test;import static org.junit.jupiter.api.Assertions.*;import static com.ciic.platform.CapabilityModels.*;
class TokenQuotaContractTest {
 @Test void optInOnlyModelAndFrozenContract(){assertThrows(ApiException.class,()->TokenQuotaNative.validate(new TokenQuota(true),CapturePlans.Protocol.HTTP));assertThrows(ApiException.class,()->TokenQuotaNative.validate(new TokenQuota(null),CapturePlans.Protocol.MODEL));var i=new Interface("iface","chat","/model",CapturePlans.Protocol.MODEL,"up","/up",null,null,null,null,null,new TokenQuota(true));assertEquals(i,decode(encode(new Snapshot(List.of(i)))).interfaces().getFirst());assertFalse(encode(new Interface("iface","chat","/model",CapturePlans.Protocol.MODEL,"up","/up",null)).contains("tokenQuota"));assertTrue(NativeGatewayConnection.ownedPlugin("platform-quota-"+"a".repeat(32)));assertFalse(NativeGatewayConnection.ownedPlugin("platform-quota-x"));}
}
