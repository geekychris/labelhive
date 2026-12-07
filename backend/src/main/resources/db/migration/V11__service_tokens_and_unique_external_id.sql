-- SURVEY-5: service tokens (create and drive their own jobs) and idempotent unit import.

-- 1. Token scope. Every existing token stays a read-only, single-job token.
ALTER TABLE api_token ADD COLUMN scope VARCHAR(16) NOT NULL DEFAULT 'JOB_READ';
ALTER TABLE api_token ALTER COLUMN job_id DROP NOT NULL;
ALTER TABLE api_token ADD CONSTRAINT api_token_scope_job
    CHECK ((scope = 'JOB_READ' AND job_id IS NOT NULL) OR (scope = 'SERVICE' AND job_id IS NULL));

-- 2. A job remembers the service token that created it; only that token may act on it.
ALTER TABLE job ADD COLUMN created_by_token_id BIGINT REFERENCES api_token(id) ON DELETE SET NULL;

-- 3. external_id becomes unique per job. Duplicates that exist today must not fail the deploy:
--    keep the oldest unit's id and suffix the others with '#dup<unit id>'.
UPDATE unit u
   SET external_id = left(u.external_id, 150) || '#dup' || u.id
  FROM (SELECT id, row_number() OVER (PARTITION BY job_id, external_id ORDER BY id) AS rn
          FROM unit WHERE external_id IS NOT NULL) d
 WHERE u.id = d.id AND d.rn > 1;

CREATE UNIQUE INDEX uq_unit_job_external_id ON unit (job_id, external_id) WHERE external_id IS NOT NULL;
