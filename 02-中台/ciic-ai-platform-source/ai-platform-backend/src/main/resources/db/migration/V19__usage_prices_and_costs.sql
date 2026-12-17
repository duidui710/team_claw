CREATE TABLE price_version (
 id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY, capability_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 effective_at DATETIME(6) NOT NULL, enabled BOOLEAN NOT NULL,
 unit VARCHAR(16) NOT NULL, currency CHAR(3) NOT NULL, basis BIGINT NOT NULL,
 input_price DECIMAL(28,8) NOT NULL, output_price DECIMAL(28,8) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY price_effective(capability_id,effective_at)
);
CREATE TABLE usage_cost_work (
 call_id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY, next_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 lease_token VARCHAR(64) COLLATE utf8mb4_bin, lease_until TIMESTAMP(6), INDEX cost_work(next_at,lease_until)
);
CREATE TABLE usage_cost (
 call_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL, calculation_version INT NOT NULL,
 price_version_id VARCHAR(64) COLLATE utf8mb4_bin, currency CHAR(3), amount DECIMAL(28,8),
 state VARCHAR(32) NOT NULL, fact_digest CHAR(64) NOT NULL, usage_json JSON,
 reason VARCHAR(32) NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY(call_id,calculation_version)
);
