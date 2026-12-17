package com.ciic.platform;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** A short-lived challenge, acknowledged only via the authenticated collector endpoint. */
final class PublicationCaptureCheck {
 static final String USER="platform-publication-capture-check";
 private static final Duration WAIT=Duration.ofSeconds(8);
 private final JdbcTemplate db;
 PublicationCaptureCheck(JdbcTemplate db){this.db=db;}

 static boolean applies(Map<String,Object> job, CapabilityModels.Interface iface, NativeGatewayConnection.Mode mode){
  return mode==NativeGatewayConnection.Mode.KUBERNETES&&"RELEASE".equals(job.get("kind"))
      && MarketNativeAiRoute.uses(iface)&&!iface.protocol().realtime();
 }

 void register(String job, TrialPermissions.Admission expected){
  db.update("DELETE FROM capability_publication_capture_check WHERE expires_at<=CURRENT_TIMESTAMP(6)");
  db.update("DELETE FROM capability_publication_capture_check WHERE job_id=? AND interface_id=?",job,expected.interfaceId());
  db.update("""
      INSERT INTO capability_publication_capture_check(call_id,job_id,capability_id,interface_id,revision_id,expires_at)
      VALUES(?,?,?,?,?,TIMESTAMPADD(SECOND,45,CURRENT_TIMESTAMP(6)))
      """,expected.callId(),job,expected.capabilityId(),expected.interfaceId(),expected.revisionId());
 }

 void receive(CallController.Event event){
  if(!USER.equals(event.userId())||!"START".equals(event.type())||!"TRIAL".equals(event.source())||event.applicationId()!=null||event.metadata()==null
      ||!(event.metadata().get("configurationRevisionId") instanceof String revision))return;
  db.update("""
      UPDATE capability_publication_capture_check SET received=TRUE
      WHERE call_id=? AND capability_id=? AND interface_id=? AND revision_id=? AND expires_at>CURRENT_TIMESTAMP(6)
      """,event.callId(),event.capabilityId(),event.interfaceId(),revision);
 }

 void await(String call,Runnable lease) throws InterruptedException {
  await(call,lease,WAIT);
 }

 void await(String call,Runnable lease,Duration wait) throws InterruptedException {
  long until=System.nanoTime()+wait.toNanos();
  do {
   lease.run();
   if(Boolean.TRUE.equals(db.queryForObject("""
       SELECT EXISTS(SELECT 1 FROM capability_publication_capture_check
       WHERE call_id=? AND received=TRUE AND expires_at>CURRENT_TIMESTAMP(6))
       """,Boolean.class,call)))return;
   if(System.nanoTime()>=until)break;
   Thread.sleep(250);
  }while(System.nanoTime()<until);
  throw new ApiException(503,"RELEASE_CAPTURE_PENDING","路由已响应，但采集端尚未确认收到新版请求；不会将新版标记为已上线");
 }

 void remove(String call){db.update("DELETE FROM capability_publication_capture_check WHERE call_id=?",call);}
}
