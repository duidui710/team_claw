package com.ciic.platform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
/** A lost terminal event is explicit; a later real FINAL may still supply the facts. */
@Component
public class CallReconciliationWorker {
 private final JdbcTemplate db;private final int idleSeconds;private boolean recoveredTrialSummaries;
 CallReconciliationWorker(JdbcTemplate db,@Value("${platform.call-idle-timeout-seconds:3600}") int idleSeconds){this.db=db;this.idleSeconds=idleSeconds;if(idleSeconds<60)throw new IllegalArgumentException("Call idle timeout too short");}
 @Scheduled(fixedDelay=30000) public void tick(){
  if(!recoveredTrialSummaries)recoveredTrialSummaries=TrialCallBindings.recoverMissingSummaries(db);
  db.update("UPDATE call_record SET status='INCOMPLETE',capture_state=CASE WHEN capture_state='PERSISTED_PREFIX' THEN capture_state ELSE 'PARTIAL' END WHERE final_received=FALSE AND status='IN_PROGRESS' AND last_event_at<TIMESTAMPADD(SECOND,-?,CURRENT_TIMESTAMP(6)) ORDER BY last_event_at LIMIT 500",idleSeconds);}
}
