ALTER TABLE mate_user ADD COLUMN token_version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE mate_auth_session (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX idx_auth_session_user ON mate_auth_session (user_id);
CREATE INDEX idx_auth_session_expiry ON mate_auth_session (expires_at);
