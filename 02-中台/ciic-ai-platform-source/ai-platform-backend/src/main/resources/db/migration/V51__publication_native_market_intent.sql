-- Keep the market's requested route separate from the merged, effective Kubernetes object.
-- Encrypted with the same job/step context as the existing encrypted write journal.
ALTER TABLE capability_native_step
 ADD COLUMN encrypted_market_intent LONGTEXT,
 ADD INDEX capability_native_step_route_history (resource_path, step_key, sequence_id);
