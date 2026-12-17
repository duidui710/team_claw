-- Identity for business requests against an administrator-created resource.
-- This table contains no route, upstream, credential, or effective policy configuration.
CREATE TABLE native_capability_business_identity (
 capability_id VARCHAR(64) PRIMARY KEY,
 route_kind VARCHAR(16) NOT NULL,
 route_name VARCHAR(253) NOT NULL,
 route_uid VARCHAR(64) NOT NULL,
 UNIQUE KEY native_business_resource(route_kind,route_name,route_uid)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
