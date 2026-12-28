-- V54 created one Korean guide and five translations. Never republish a hidden
-- guide or replace editorial changes. The API stores publication times in KST.
SET @home_guide_id = (
    SELECT a.announcement_id
    FROM announcement a
    WHERE a.announcement_id = 1 AND a.visible = TRUE AND a.version = 3 AND a.image_bytes IS NULL
      AND a.title = '[업데이트]26.12.28 신규 기능 추가'
      AND a.content LIKE '%](/notices/home-20261228/nearest.png)%'
      AND 5 = (
          SELECT COUNT(*) FROM announcement_translation t
          WHERE t.announcement_id = a.announcement_id AND t.image_alt IS NULL
            AND t.content LIKE '%](/notices/home-20261228/nearest.png)%'
            AND t.title = CASE t.locale
                WHEN 'en' THEN '[Update] Dec 28, 2026 · New features'
                WHEN 'ja' THEN '[アップデート] 2026年12月28日 新機能の追加'
                ELSE '[更新] 2026年12月28日 新增功能'
            END
      )
);

UPDATE announcement
SET title = '[업데이트]26.12.29 신규 기능 추가',
    published_at = '2026-12-29 00:00:00', updated_at = CURRENT_TIMESTAMP(6), version = version + 1
WHERE announcement_id = @home_guide_id;

UPDATE announcement_translation
SET title = CASE locale
    WHEN 'en' THEN '[Update] Dec 29, 2026 · New features'
    WHEN 'ja' THEN '[アップデート] 2026年12月29日 新機能の追加'
    ELSE '[更新] 2026年12月29日 新增功能'
END
WHERE announcement_id = @home_guide_id;

UPDATE announcement_revision SET revision = revision + 1
WHERE singleton_id = 1 AND @home_guide_id IS NOT NULL;
