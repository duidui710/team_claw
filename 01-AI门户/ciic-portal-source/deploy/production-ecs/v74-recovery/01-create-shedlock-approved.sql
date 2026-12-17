-- Submit through the approved production DDL change workflow.
-- Preconditions: portal scaled to 0, mateclaw_prod selected, shedlock absent.
-- No IF NOT EXISTS: stop if another process has already created a table.
CREATE TABLE mateclaw_prod.shedlock (
    name VARCHAR(64) NOT NULL,
    lock_until TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    locked_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    locked_by VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
