ALTER TABLE operation ADD COLUMN previous_credential_id VARCHAR(64), ADD COLUMN execution_phase VARCHAR(16) NOT NULL DEFAULT 'RETIRE';
UPDATE operation o JOIN application a ON a.id=o.app_id SET o.previous_credential_id=a.current_credential_id WHERE o.kind='KEY_CHANGE' AND o.state<>'SUCCEEDED';
