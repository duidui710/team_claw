CREATE TABLE capability_native_target (
 id INT PRIMARY KEY,
 target_digest CHAR(64) NOT NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT single_capability_target CHECK (id=1)
);
