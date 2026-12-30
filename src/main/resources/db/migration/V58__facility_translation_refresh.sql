-- Empty by design. Capture only changes after the opt-in triggers are installed.
CREATE TABLE facility_translation_queue (
    toilet_id BIGINT NOT NULL PRIMARY KEY,
    token CHAR(36) NOT NULL,
    previous_hash CHAR(64) NULL,
    name_unchanged BOOLEAN NOT NULL DEFAULT FALSE,
    address_unchanged BOOLEAN NOT NULL DEFAULT FALSE,
    is_backfill BOOLEAN NOT NULL DEFAULT FALSE,
    due_at DATETIME(6) NOT NULL,
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL DEFAULT 'READY',
    last_error VARCHAR(32) NULL,
    KEY idx_facility_translation_due (state, due_at, toilet_id),
    KEY idx_facility_translation_priority (is_backfill, due_at, toilet_id),
    CONSTRAINT fk_facility_translation_queue FOREIGN KEY (toilet_id)
        REFERENCES toilet(toilet_id) ON DELETE CASCADE
);

-- References only. Never seed this from legacy, manually edited or reused translations.
CREATE TABLE facility_translation_reference (
    toilet_id BIGINT NOT NULL,
    locale VARCHAR(12) NOT NULL,
    source_hash CHAR(64) NOT NULL,
    translation_version BIGINT UNSIGNED NOT NULL,
    pivot_version BIGINT UNSIGNED NULL,
    PRIMARY KEY (toilet_id, locale),
    KEY idx_facility_reference (source_hash, locale, toilet_id),
    CONSTRAINT fk_facility_translation_reference FOREIGN KEY (toilet_id)
        REFERENCES toilet(toilet_id) ON DELETE CASCADE
);

-- Reserve before sending, including timeouts. Restarting the API never replenishes the allowance.
CREATE TABLE facility_translation_usage (
    id TINYINT PRIMARY KEY,
    budget_day DATE NOT NULL,
    day_calls INT UNSIGNED NOT NULL,
    total_calls BIGINT UNSIGNED NOT NULL
);
INSERT INTO facility_translation_usage VALUES (1, UTC_DATE(), 0, 0);
