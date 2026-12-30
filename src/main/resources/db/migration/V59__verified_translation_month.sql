-- No seed. Both facility and display-group calls remain closed without fresh evidence.
CREATE TABLE translation_month_control (
    budget_month CHAR(7) NOT NULL PRIMARY KEY,
    call_start BIGINT UNSIGNED NOT NULL,
    call_limit INT UNSIGNED NOT NULL,
    character_limit INT UNSIGNED NOT NULL,
    approved_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_translation_month FOREIGN KEY (budget_month)
        REFERENCES translation_nmt_allowance(budget_month),
    CONSTRAINT chk_translation_month_calls CHECK (call_limit BETWEEN 1 AND 3000),
    CONSTRAINT chk_translation_month_chars CHECK (character_limit BETWEEN 1 AND 30000)
);
