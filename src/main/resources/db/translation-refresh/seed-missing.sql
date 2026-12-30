-- One-time opt-in for up to 409 existing facilities, after V58 and install.sql.
-- In a fresh autocommit session, preview the WITH block through its closing
-- parenthesis followed by SELECT COUNT(*) FROM candidates. Recheck after seeding.
-- Keep the worker paused during the count comparison. A concurrent trigger wins.
-- Only the queue is written. The worker preserves manual values per locale.
SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
INSERT INTO facility_translation_queue (toilet_id, token, due_at, is_backfill)
WITH candidates AS (
    SELECT ko.toilet_id, ROW_NUMBER() OVER (ORDER BY ko.toilet_id) AS position_in_batch,
           COUNT(*) OVER () AS batch_size
      FROM toilet t
      JOIN toilet_translation ko ON ko.toilet_id=t.toilet_id AND ko.locale='ko'
      LEFT JOIN (
            SELECT tr.toilet_id, SUM(tr.source_hash=kor.source_hash) AS matches_source
              FROM toilet_translation tr
              JOIN toilet_translation kor ON kor.toilet_id=tr.toilet_id AND kor.locale='ko'
             WHERE tr.locale IN ('en','ja','zh-cn','zh-hk','zh-tw')
             GROUP BY tr.toilet_id
      ) x ON x.toilet_id=t.toilet_id
      LEFT JOIN facility_translation_queue existing ON existing.toilet_id=t.toilet_id
     WHERE t.visibility_status='VISIBLE' AND COALESCE(x.matches_source,0)=0 AND existing.toilet_id IS NULL
       AND ko.source_hash=SHA2(CONCAT(COALESCE(TRIM(t.name), ''), CHAR(31),
                                      COALESCE(TRIM(t.road_address), ''), CHAR(31),
                                      COALESCE(TRIM(t.jibun_address), '')), 256)
       AND (CAST(ko.name AS BINARY) <=> CAST(t.name AS BINARY))
       AND (CAST(ko.road_address AS BINARY) <=> CAST(t.road_address AS BINARY))
       AND (CAST(ko.jibun_address AS BINARY) <=> CAST(t.jibun_address AS BINARY))
)
SELECT toilet_id, UUID(), TIMESTAMPADD(SECOND, 4 + position_in_batch, UTC_TIMESTAMP(6)), TRUE
  FROM candidates
 WHERE batch_size <= 409
 ORDER BY toilet_id
ON DUPLICATE KEY UPDATE token=facility_translation_queue.token;
