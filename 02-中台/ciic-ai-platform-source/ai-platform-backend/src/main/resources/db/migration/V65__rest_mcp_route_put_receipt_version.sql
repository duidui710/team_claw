-- Scoped intermediate Ingress PUTs are not stable market route intents.
-- A later GET must not be used to invent a missing write receipt.
ALTER TABLE capability_native_step
 ADD COLUMN rest_mcp_route_put_version VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin;
