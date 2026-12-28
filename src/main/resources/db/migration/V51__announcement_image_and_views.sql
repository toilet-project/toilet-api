-- The sanitized attachment belongs to its notice and is read only for detail requests.
ALTER TABLE announcement ADD COLUMN image_bytes MEDIUMBLOB NULL;
ALTER TABLE announcement ADD COLUMN image_alt VARCHAR(100) NULL;
ALTER TABLE announcement ADD COLUMN view_count BIGINT NOT NULL DEFAULT 0;
ALTER TABLE announcement ADD CONSTRAINT ck_announcement_image CHECK (
    (image_bytes IS NULL AND image_alt IS NULL) OR
    (image_bytes IS NOT NULL AND OCTET_LENGTH(image_bytes) BETWEEN 1 AND 524288
        AND image_alt IS NOT NULL AND CHAR_LENGTH(TRIM(image_alt)) BETWEEN 1 AND 100)
);
ALTER TABLE announcement ADD CONSTRAINT ck_announcement_views CHECK (view_count >= 0);
CREATE INDEX idx_announcement_views ON announcement (visible, view_count, published_at, announcement_id);
