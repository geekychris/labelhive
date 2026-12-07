-- SURVEY-8: API tokens for service callers (Data Steward, survey app). Only the SHA-256 of a
-- token is stored; each token is scoped to one job and read-only.
CREATE TABLE api_token (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    token_hash  VARCHAR(64)  NOT NULL UNIQUE,
    job_id      BIGINT       NOT NULL REFERENCES job(id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ
);
