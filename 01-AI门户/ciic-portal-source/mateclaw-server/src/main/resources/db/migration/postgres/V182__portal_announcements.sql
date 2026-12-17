-- Announcements are global to authenticated portal users, not workspace-scoped.
CREATE TABLE mate_announcement (
    id BIGINT NOT NULL PRIMARY KEY,
    title VARCHAR(160) NOT NULL,
    content TEXT NOT NULL,
    media_json TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    author_id BIGINT NOT NULL,
    created_at BIGINT NOT NULL,
    published_at BIGINT
);
CREATE INDEX idx_announcement_status ON mate_announcement (status, created_at);
CREATE TABLE mate_announcement_shown (
    announcement_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    shown_at BIGINT NOT NULL,
    PRIMARY KEY (announcement_id, user_id)
);
CREATE INDEX idx_announcement_shown_user ON mate_announcement_shown (user_id);
