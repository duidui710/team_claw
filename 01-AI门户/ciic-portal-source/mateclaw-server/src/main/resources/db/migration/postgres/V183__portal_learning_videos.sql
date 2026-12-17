CREATE TABLE mate_learning_video (
    id BIGINT NOT NULL PRIMARY KEY,
    title VARCHAR(160) NOT NULL,
    description TEXT NOT NULL,
    cover_path VARCHAR(128),
    video_path VARCHAR(1024),
    created_at BIGINT NOT NULL
);
CREATE INDEX idx_learning_video_created ON mate_learning_video (created_at);
