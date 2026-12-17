package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class PublicationCaptureCheckTest {
 private final JdbcTemplate db=mock(JdbcTemplate.class);
 private final PublicationCaptureCheck check=new PublicationCaptureCheck(db);
 private CallController.Event event(String type,String source,String app,Map<String,Object> metadata){
  return new CallController.Event("event","call",type,app,"cap","iface",source,PublicationCaptureCheck.USER,
      null,null,"2026-12-14T07:02:08Z",null,null,null,metadata,null,null,4,null,null,null);
 }
 @Test void onlyMatchingUnexpiredChallengeCanReceiveStart(){
  check.receive(event("FINAL","TRIAL",null,Map.of("configurationRevisionId","rev")));
  check.receive(event("START","FORMAL",null,Map.of("configurationRevisionId","rev")));
  check.receive(event("START","TRIAL","app",Map.of("configurationRevisionId","rev")));
  check.receive(event("START","TRIAL",null,Map.of("revisionId","rev")));
  verifyNoInteractions(db);
  check.receive(event("START","TRIAL",null,Map.of("configurationRevisionId","rev")));
  verify(db).update(argThat(sql->sql.contains("call_id=? AND capability_id=? AND interface_id=? AND revision_id=?")
      && sql.contains("expires_at>CURRENT_TIMESTAMP(6)")),eq("call"),eq("cap"),eq("iface"),eq("rev"));
 }
 @Test void routeSuccessAloneCannotPass(){
  when(db.queryForObject(anyString(),eq(Boolean.class),eq("call"))).thenReturn(false);
  assertEquals("RELEASE_CAPTURE_PENDING",assertThrows(ApiException.class,
      ()->check.await("call",()->{},Duration.ZERO)).code);
 }
 @Test void matchingReceiptPasses(){
  when(db.queryForObject(anyString(),eq(Boolean.class),eq("call"))).thenReturn(true);
  assertDoesNotThrow(()->check.await("call",()->{},Duration.ZERO));
 }
}
