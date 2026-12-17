CREATE TABLE token_quota_account (
 app_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL, interface_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 remaining_tokens BIGINT NOT NULL DEFAULT 0, version BIGINT NOT NULL DEFAULT 1,
 projected_version BIGINT NOT NULL DEFAULT 0, projected_at TIMESTAMP(6), projection_error VARCHAR(64),
 PRIMARY KEY(app_id,interface_id), INDEX quota_projection(projected_version,version)
);
CREATE TABLE token_quota_ledger (
 id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY, app_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 interface_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL, delta_tokens BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, reason VARCHAR(200), call_id VARCHAR(64) COLLATE utf8mb4_bin UNIQUE, actor_id VARCHAR(64) COLLATE utf8mb4_bin,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), INDEX quota_history(app_id,interface_id,created_at,id)
);
CREATE TABLE token_quota_work (
 call_id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY, next_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX quota_work(next_at)
);
