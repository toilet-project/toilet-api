-- A single owner may read the facility only during this specific private visibility period.
CREATE TABLE IF NOT EXISTS toilet_private_access (
    toilet_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    visibility_version BIGINT NOT NULL,
    UNIQUE KEY uq_toilet_private_access_owner (user_id, toilet_id),
    CONSTRAINT fk_private_access_toilet FOREIGN KEY (toilet_id) REFERENCES toilet(toilet_id) ON DELETE CASCADE,
    CONSTRAINT fk_private_access_user FOREIGN KEY (user_id) REFERENCES app_user(user_id) ON DELETE CASCADE
);
