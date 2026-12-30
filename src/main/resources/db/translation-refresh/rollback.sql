-- Stop capturing new work. Preserve queued jobs and the independent cache triggers.
DROP TRIGGER IF EXISTS facility_refresh_visible;
DROP TRIGGER IF EXISTS facility_refresh_ko_update;
DROP TRIGGER IF EXISTS facility_refresh_ko_insert;
