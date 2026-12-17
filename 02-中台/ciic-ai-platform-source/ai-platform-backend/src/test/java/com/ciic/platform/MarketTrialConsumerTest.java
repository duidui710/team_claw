package com.ciic.platform;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ciic.platform.CapabilityModels.*;

class MarketTrialConsumerTest {
 @Test void aSharedMarketKeyIsAllowedOnlyWhenEveryUpstreamKeepsItInsideTheGateway() {
  var db=mock(JdbcTemplate.class);
  var catalog=new CapabilityCatalog(db,null,null,mock(PlatformTransactionManager.class));
  var route=mock(Interface.class);
  var routing=mock(AiRouting.class);
  when(route.aiRouting()).thenReturn(routing);
  when(routing.deployments()).thenReturn(List.of(
    new AiDeployment("first","upstream-first","/v1/chat/completions","fixture",50),
    new AiDeployment("second","upstream-second","/v1/chat/completions","fixture",50)));
  String eligible="SELECT COUNT(*) FROM upstream WHERE auth_mode IN ('GATEWAY_ONLY','FIXED_UPSTREAM_CREDENTIAL') AND id IN (?,?)";
  when(db.queryForObject(eligible,Integer.class,"upstream-first","upstream-second")).thenReturn(1,2);
  assertFalse(MarketTrialConsumer.allowed(catalog,route));
  assertTrue(MarketTrialConsumer.allowed(catalog,route));
 }

 @Test void routeWithoutAnUpstreamIsNotGrantedTheSharedMarketKey(){
  var db=mock(JdbcTemplate.class);
  var catalog=new CapabilityCatalog(db,null,null,mock(PlatformTransactionManager.class));
  assertFalse(MarketTrialConsumer.allowed(catalog,mock(Interface.class)));
  verifyNoInteractions(db);
 }
}
