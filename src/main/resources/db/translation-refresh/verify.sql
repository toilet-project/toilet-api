-- Read-only after V58. Run with the API database role. Expect five rows, no facility data.
SELECT TRIGGER_NAME, EVENT_OBJECT_TABLE, ACTION_TIMING, EVENT_MANIPULATION
FROM information_schema.TRIGGERS
WHERE TRIGGER_SCHEMA = DATABASE() AND TRIGGER_NAME IN (
    'facility_refresh_ko_insert', 'facility_refresh_ko_update', 'facility_refresh_visible',
    'cache_toilet_translation_insert', 'cache_toilet_translation_update'
)
ORDER BY TRIGGER_NAME;

SELECT is_backfill, state, last_error, COUNT(*) AS jobs,
       SUM(state = 'READY' AND due_at <= UTC_TIMESTAMP(6)) AS due_local,
       SUM(state = 'WAITING' AND due_at <= UTC_TIMESTAMP(6)) AS waiting_for_permission
FROM facility_translation_queue
GROUP BY is_backfill, state, last_error
ORDER BY is_backfill, state, last_error;

-- Registration counts only. Current status and uniqueness are checked at use time.
SELECT locale, COUNT(*) AS registered_references
FROM facility_translation_reference GROUP BY locale ORDER BY locale;

SELECT UTC_DATE() AS utc_day, IF(budget_day = UTC_DATE(), day_calls, 0) AS calls_today, total_calls
FROM facility_translation_usage WHERE id = 1;

-- budget_day is the last reserved Pacific day. NULL means usage has not been verified.
SELECT budget_month, allocation, reserved, budget_day, day_reserved
FROM translation_nmt_allowance ORDER BY budget_month DESC LIMIT 2;

SELECT budget_month, call_start, call_limit, character_limit, approved_at
FROM translation_month_control ORDER BY budget_month DESC LIMIT 2;
