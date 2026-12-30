-- Shared NMT budget. No default credit or automatic rollover.
CREATE TABLE translation_nmt_allowance (
    budget_month CHAR(7) NOT NULL PRIMARY KEY,
    allocation INT UNSIGNED NOT NULL DEFAULT 0,
    reserved INT UNSIGNED NOT NULL DEFAULT 0,
    budget_day DATE NULL,
    day_reserved INT UNSIGNED NULL,
    CONSTRAINT chk_translation_nmt_allocation CHECK (allocation <= 450000),
    CONSTRAINT chk_translation_day_reserved CHECK (
        (budget_day IS NULL AND day_reserved IS NULL)
        OR (budget_day IS NOT NULL AND day_reserved IS NOT NULL
            AND day_reserved <= 15000 AND day_reserved <= reserved)
    )
);
