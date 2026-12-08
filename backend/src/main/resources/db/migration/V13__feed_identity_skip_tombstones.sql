-- SURVEY-9 rework: worker-identity flag on tokens, light-job skips, feed tombstones, pseudonym secret. All additive.

ALTER TABLE api_token ADD COLUMN include_worker_identity BOOLEAN NOT NULL DEFAULT false;

-- A worker skipped a unit of a light job. Not a judgment: never counted, never in the feed.
CREATE TABLE unit_skip (
    unit_id    BIGINT NOT NULL REFERENCES unit(id) ON DELETE CASCADE,
    user_id    BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (unit_id, user_id)
);

-- A judgment was hard-deleted (worker/judgment revert, concern EDIT). seq comes from job.judgment_seq, the same
-- counter as judgments, so feed readers see the deletion in order.
CREATE TABLE judgment_tombstone (
    id          BIGSERIAL PRIMARY KEY,
    job_id      BIGINT NOT NULL REFERENCES job(id) ON DELETE CASCADE,
    seq         BIGINT NOT NULL,
    judgment_id BIGINT NOT NULL,
    unit_id     BIGINT NOT NULL,
    external_id VARCHAR(200),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_tombstone_job_seq UNIQUE (job_id, seq)
);

-- Server-side secrets generated on first use (the feed's worker-pseudonym HMAC key).
CREATE TABLE server_secret (
    name  VARCHAR(64) PRIMARY KEY,
    value VARCHAR(256) NOT NULL
);
