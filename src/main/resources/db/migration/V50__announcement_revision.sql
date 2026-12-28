-- All API instances check this single row before reusing a public result.
-- Any future migration that changes announcements must also increment this revision.
CREATE TABLE announcement_revision (
    singleton_id TINYINT NOT NULL PRIMARY KEY,
    revision BIGINT NOT NULL,
    CONSTRAINT ck_announcement_singleton CHECK (singleton_id = 1)
);
INSERT INTO announcement_revision (singleton_id, revision) VALUES (1, 0);
