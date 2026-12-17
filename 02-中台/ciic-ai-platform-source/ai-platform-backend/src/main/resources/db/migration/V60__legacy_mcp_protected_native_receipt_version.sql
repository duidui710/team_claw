-- For the protected journal only: the version from an explicit create/update reply,
-- or the exact request precondition after DELETE explicitly succeeds. Older work
-- must not invent a receipt from a later GET, so there is no backfill.
ALTER TABLE capability_native_step
 ADD COLUMN protected_receipt_version VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin;
