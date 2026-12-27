-- Apply only with the approved public disclosure. ON is a preference, never consent.
ALTER TABLE app_user ADD COLUMN ranking_enabled BOOLEAN NOT NULL DEFAULT TRUE;

INSERT INTO policy_document (policy_key, version, title, required, effective_at, content_path)
VALUES ('RANKING_PUBLICATION', '1.0', '경험치 랭킹 집계 및 닉네임 공개 동의', FALSE,
        CURRENT_DATE, '/policies/privacy#ranking');
