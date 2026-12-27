-- Manual, approved release only. Confirm the new API on every instance, GROWTH_ENABLED=true,
-- the public notice and the KST session time zone before running. Never grant member consent.
-- DISTINCT prevents the MySQL optimizer from merging the target-table read into the UPDATE.
UPDATE policy_document
   SET active = TRUE, effective_at = CURRENT_DATE
 WHERE policy_key = 'RANKING_PUBLICATION'
   AND version = '1.0'
   AND required = FALSE
   AND content_path = '/policies/privacy#ranking'
   AND active = FALSE
   AND EXISTS (SELECT 1 FROM growth_policy_snapshot WHERE policy_version = '2026-10-v1')
   AND NOT EXISTS (
       SELECT 1 FROM (
           SELECT DISTINCT policy_key FROM policy_document WHERE active = TRUE
       ) AS live_policies
       WHERE live_policies.policy_key = 'RANKING_PUBLICATION'
   );
