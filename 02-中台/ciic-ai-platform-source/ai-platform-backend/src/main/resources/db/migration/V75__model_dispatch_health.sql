CREATE TABLE market_model_health (
    scope CHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    capability_id VARCHAR(64) NOT NULL,
    revision_id VARCHAR(64) NOT NULL,
    upstream_id VARCHAR(64) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    generation BIGINT NOT NULL DEFAULT 1,
    INDEX model_health_release(capability_id,revision_id)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE market_model_health_target (
    scope CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    excluded BOOLEAN NOT NULL DEFAULT FALSE,
    streak SMALLINT NOT NULL DEFAULT 0,
    observed VARCHAR(8),
    observed_at TIMESTAMP(6) NULL,
    next_probe_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (scope,model),
    INDEX model_health_due(next_probe_at,scope),
    FOREIGN KEY (scope) REFERENCES market_model_health(scope) ON DELETE CASCADE
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE market_model_health_budget (
    id INT PRIMARY KEY,
    next_probe_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
INSERT INTO market_model_health_budget(id) VALUES (1);
