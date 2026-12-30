-- Manual opt-in after V58. Both the API and the public data batch write Korean sources.
-- A new token supersedes any in-flight work. The worker checks visibility before translation.
CREATE TRIGGER facility_refresh_ko_insert AFTER INSERT ON toilet_translation
FOR EACH ROW
INSERT INTO facility_translation_queue (toilet_id, token, due_at, attempts, state, last_error)
SELECT NEW.toilet_id, UUID(), UTC_TIMESTAMP(6) + INTERVAL 5 SECOND, 0, 'READY', NULL
WHERE NEW.locale = 'ko'
ON DUPLICATE KEY UPDATE
    previous_hash = NULL, name_unchanged = FALSE, address_unchanged = FALSE, is_backfill = FALSE,
    token = VALUES(token), due_at = VALUES(due_at), attempts = 0, state = 'READY', last_error = NULL;

CREATE TRIGGER facility_refresh_ko_update AFTER UPDATE ON toilet_translation
FOR EACH ROW
INSERT INTO facility_translation_queue
    (toilet_id, token, due_at, previous_hash, name_unchanged, address_unchanged)
SELECT NEW.toilet_id, UUID(), UTC_TIMESTAMP(6) + INTERVAL 5 SECOND, OLD.source_hash,
       CAST(TRIM(OLD.name) AS BINARY) <=> CAST(TRIM(NEW.name) AS BINARY),
       (CAST(TRIM(OLD.road_address) AS BINARY) <=> CAST(TRIM(NEW.road_address) AS BINARY))
       AND (CAST(TRIM(OLD.jibun_address) AS BINARY) <=> CAST(TRIM(NEW.jibun_address) AS BINARY))
WHERE NEW.locale = 'ko' AND NOT (OLD.source_hash <=> NEW.source_hash)
ON DUPLICATE KEY UPDATE
    previous_hash = VALUES(previous_hash), name_unchanged = VALUES(name_unchanged),
    address_unchanged = VALUES(address_unchanged), is_backfill = FALSE,
    token = VALUES(token), due_at = VALUES(due_at), attempts = 0, state = 'READY', last_error = NULL;

-- Restoring visibility can happen without another Korean source write.
CREATE TRIGGER facility_refresh_visible AFTER UPDATE ON toilet
FOR EACH ROW
INSERT INTO facility_translation_queue (toilet_id, token, due_at, attempts, state, last_error)
SELECT NEW.toilet_id, UUID(), UTC_TIMESTAMP(6) + INTERVAL 5 SECOND, 0, 'READY', NULL
WHERE NEW.visibility_status = 'VISIBLE' AND NOT (OLD.visibility_status <=> NEW.visibility_status)
ON DUPLICATE KEY UPDATE
    previous_hash = NULL, name_unchanged = FALSE, address_unchanged = FALSE, is_backfill = FALSE,
    token = VALUES(token), due_at = VALUES(due_at), attempts = 0, state = 'READY', last_error = NULL;
