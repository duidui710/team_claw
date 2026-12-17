-- MDM batch receive log. One row per received batch; failures are item-level
-- and never reject the whole batch, so counts are the primary audit evidence.
CREATE TABLE mate_mdm_batch_log (
    id BIGINT NOT NULL PRIMARY KEY,
    batch_id VARCHAR(128) NOT NULL,
    entity_kind VARCHAR(32) NOT NULL,
    total_count INT NOT NULL,
    success_count INT NOT NULL,
    failure_count INT NOT NULL,
    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_mdm_batch_log_time ON mate_mdm_batch_log(received_at);
