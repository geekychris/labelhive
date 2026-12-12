-- SURVEY-7: account API tokens. A READ_ONLY or READ_WRITE token belongs to a user (owner) and acts with that
-- user's current role on /api/**. Existing JOB_READ and SERVICE rows are untouched and never expire (expires_at NULL).
ALTER TABLE api_token ADD COLUMN owner_user_id      BIGINT REFERENCES app_user(id) ON DELETE CASCADE;
ALTER TABLE api_token ADD COLUMN created_by_user_id BIGINT REFERENCES app_user(id) ON DELETE SET NULL;
ALTER TABLE api_token ADD COLUMN revoked_by_user_id BIGINT REFERENCES app_user(id) ON DELETE SET NULL;
ALTER TABLE api_token ADD COLUMN expires_at         TIMESTAMPTZ;

ALTER TABLE api_token DROP CONSTRAINT api_token_scope_job;
ALTER TABLE api_token ADD CONSTRAINT api_token_scope_job CHECK (
       (scope = 'JOB_READ' AND job_id IS NOT NULL AND owner_user_id IS NULL)
    OR (scope = 'SERVICE'  AND job_id IS NULL     AND owner_user_id IS NULL)
    OR (scope IN ('READ_ONLY', 'READ_WRITE') AND job_id IS NULL AND owner_user_id IS NOT NULL));
