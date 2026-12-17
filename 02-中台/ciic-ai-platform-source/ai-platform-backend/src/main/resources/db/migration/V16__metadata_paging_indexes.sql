CREATE INDEX capability_page_time ON capability(created_at,id);
CREATE INDEX upstream_page_time ON upstream(created_at,id);
CREATE INDEX upstream_owner_page ON upstream(owner_id,created_at,id);
CREATE INDEX call_page_time ON call_record(started_at,call_id);
