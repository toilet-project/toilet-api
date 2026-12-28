-- ON is only a preference. Keep the document hidden until all API instances support its enums.
ALTER TABLE app_user ADD COLUMN ranking_enabled BOOLEAN NOT NULL DEFAULT TRUE;

INSERT INTO policy_document (policy_key, version, title, required, effective_at, content_path, active)
VALUES ('RANKING_PUBLICATION', '1.0', '경험치 랭킹 집계 및 닉네임 공개 동의', FALSE,
        CURRENT_DATE, '/policies/privacy#ranking', FALSE);
