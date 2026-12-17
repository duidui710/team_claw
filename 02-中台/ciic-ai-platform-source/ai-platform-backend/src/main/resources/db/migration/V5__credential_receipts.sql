CREATE TABLE credential_receipt (
    id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY,
    app_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    credential_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    recipient_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6),
    INDEX receipt_expiry(expires_at)
) DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
