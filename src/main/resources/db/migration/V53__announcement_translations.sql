-- Korean remains on announcement. A missing locale falls back to that entire row.
CREATE TABLE announcement_translation (
    announcement_id BIGINT NOT NULL,
    locale VARCHAR(5) NOT NULL,
    title VARCHAR(100) NOT NULL,
    content TEXT NOT NULL,
    image_alt VARCHAR(100) NULL,
    PRIMARY KEY (announcement_id, locale),
    CONSTRAINT fk_announcement_translation FOREIGN KEY (announcement_id)
        REFERENCES announcement (announcement_id) ON DELETE CASCADE,
    CONSTRAINT ck_announcement_locale CHECK (
        CASE locale WHEN 'en' THEN 1 WHEN 'ja' THEN 1 WHEN 'zh-CN' THEN 1
                    WHEN 'zh-TW' THEN 1 WHEN 'zh-HK' THEN 1 ELSE 0 END = 1
    ),
    CONSTRAINT ck_announcement_translation_text CHECK (
        CHAR_LENGTH(TRIM(title)) BETWEEN 1 AND 100
        AND CHAR_LENGTH(TRIM(content)) BETWEEN 1 AND 5000
        AND (image_alt IS NULL OR CHAR_LENGTH(TRIM(image_alt)) BETWEEN 1 AND 100)
    )
);
