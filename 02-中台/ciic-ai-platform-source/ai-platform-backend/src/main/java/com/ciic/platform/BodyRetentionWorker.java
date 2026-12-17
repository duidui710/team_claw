package com.ciic.platform;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
/** Deletes expired ciphertext in bounded batches, preserving call metadata and audit records. */
@Component
public class BodyRetentionWorker {
    private final JdbcTemplate db;private final CallContentStore store;
    BodyRetentionWorker(JdbcTemplate db,CallContentStore store) { this.db = db;this.store=store; }
    @Scheduled(fixedDelayString="${platform.body-retention-interval-ms:3600000}")
    public void purge() {
        store.purgeExpired(500);
        db.update("UPDATE call_content SET state='EXPIRED' WHERE expires_at<=CURRENT_TIMESTAMP(6) AND state<>'EXPIRED' ORDER BY expires_at LIMIT 500");
        db.update("UPDATE call_record SET capture_state='EXPIRED' WHERE body_expires_at<=CURRENT_TIMESTAMP(6) AND capture_state<>'EXPIRED' ORDER BY body_expires_at LIMIT 500");
        db.update("UPDATE call_record SET encrypted_body=NULL,capture_state='EXPIRED' WHERE encrypted_body IS NOT NULL AND body_expires_at<=CURRENT_TIMESTAMP(6) ORDER BY body_expires_at LIMIT 500");
    }
}
