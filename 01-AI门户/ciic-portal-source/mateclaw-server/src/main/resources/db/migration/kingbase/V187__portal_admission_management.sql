CREATE TABLE mate_center_admission_lock (id INTEGER NOT NULL PRIMARY KEY);
INSERT INTO mate_center_admission_lock(id) VALUES (1);
CREATE TABLE mate_center_admission_audit (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    actor_user_id BIGINT NOT NULL,
    center_user_id VARCHAR(36) NOT NULL,
    admitted BOOLEAN NOT NULL,
    recorded_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX mate_center_admission_subject ON mate_center_admission_audit(center_user_id,recorded_at);
