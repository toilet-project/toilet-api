CREATE TABLE announcement (
    announcement_id BIGINT NOT NULL AUTO_INCREMENT,
    title VARCHAR(100) NOT NULL,
    content TEXT NOT NULL,
    visible BOOLEAN NOT NULL DEFAULT FALSE,
    published_at DATETIME(6) NULL,
    updated_at DATETIME(6) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (announcement_id),
    INDEX idx_announcement_public (visible, published_at, announcement_id),
    INDEX idx_announcement_updated (updated_at, announcement_id),
    CONSTRAINT ck_announcement_publication CHECK (NOT visible OR published_at IS NOT NULL)
);
