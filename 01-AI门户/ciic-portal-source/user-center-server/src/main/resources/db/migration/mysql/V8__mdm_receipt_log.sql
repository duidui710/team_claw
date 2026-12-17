CREATE TABLE uc_mdm_receipt (
 request_id varchar(36) PRIMARY KEY,
 batch_id varchar(128),
 received_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
 kind varchar(32) NOT NULL,
 item_count integer NOT NULL,
 http_status integer NOT NULL,
 overall_status varchar(1) NOT NULL,
 results_json longtext NOT NULL
);
CREATE INDEX idx_uc_mdm_receipt_batch ON uc_mdm_receipt(batch_id);
CREATE INDEX idx_uc_mdm_receipt_time ON uc_mdm_receipt(received_at);
