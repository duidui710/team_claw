-- MDM source snapshots. Business linkage is implemented by the ingestion service;
-- the snapshot schema itself has no cascading deletes.
-- Parent/person references are external codes: out-of-order arrivals are allowed.
CREATE TABLE mate_mdm_organization (
    code VARCHAR(100) NOT NULL PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    management_unit VARCHAR(255),
    org_dimensions VARCHAR(255) NOT NULL,
    sys_status VARCHAR(255) NOT NULL,
    cn_simple_name VARCHAR(255),
    management_order VARCHAR(255),
    virtual_institution VARCHAR(255),
    company VARCHAR(255),
    version_number DECIMAL(38,0) NOT NULL,
    last_batch_id VARCHAR(128) NOT NULL,
    last_pk_id VARCHAR(128) NOT NULL,
    last_op_type VARCHAR(64),
    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_mdm_org_parent ON mate_mdm_organization(management_unit);

CREATE TABLE mate_mdm_person (
    code VARCHAR(100) NOT NULL PRIMARY KEY,
    username VARCHAR(255) NOT NULL,
    name VARCHAR(255) NOT NULL,
    company VARCHAR(255) NOT NULL,
    department VARCHAR(255) NOT NULL,
    emp_status VARCHAR(255) NOT NULL,
    sys_delete VARCHAR(255) NOT NULL,
    emp_no VARCHAR(255),
    email VARCHAR(255),
    emp_category VARCHAR(255),
    last_working_day VARCHAR(255),
    version_number DECIMAL(38,0) NOT NULL,
    last_batch_id VARCHAR(128) NOT NULL,
    last_pk_id VARCHAR(128) NOT NULL,
    last_op_type VARCHAR(64),
    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_mdm_person_username ON mate_mdm_person(username);
CREATE INDEX idx_mdm_person_department ON mate_mdm_person(department);
