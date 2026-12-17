CREATE TABLE capability_operation_path_lock (
    path VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY
);

CREATE TABLE capability_operation_claim (
    path VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    selector_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    capability_id VARCHAR(64) NOT NULL,
    selector_json TEXT NOT NULL,
    PRIMARY KEY (path, selector_digest),
    KEY capability_operation_owner (capability_id)
);
