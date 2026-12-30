-- Only widen the upper bounds for separately verified monthly approvals.
-- Keep existing limits, call baselines, reservations and operator stops intact.
ALTER TABLE translation_month_control
    DROP CHECK chk_translation_month_calls,
    DROP CHECK chk_translation_month_chars,
    ADD CONSTRAINT chk_translation_month_calls_v60 CHECK (call_limit BETWEEN 1 AND 15000),
    ADD CONSTRAINT chk_translation_month_chars_v60 CHECK (character_limit BETWEEN 1 AND 450000);
