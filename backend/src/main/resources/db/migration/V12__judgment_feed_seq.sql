-- SURVEY-9: a commit-ordered, per-job sequence on judgments for the incremental results feed.
-- judgment.id is assigned at INSERT but becomes visible at COMMIT, so an id cursor can skip rows that commit late.
-- seq is taken from job.judgment_seq while that job row is locked until commit, so seq order == commit order.

ALTER TABLE job ADD COLUMN judgment_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE judgment ADD COLUMN job_id BIGINT;
ALTER TABLE judgment ADD COLUMN seq BIGINT;

UPDATE judgment j SET job_id = u.job_id FROM unit u WHERE u.id = j.unit_id;

UPDATE judgment j SET seq = d.rn
  FROM (SELECT id, row_number() OVER (PARTITION BY job_id ORDER BY id) AS rn FROM judgment WHERE job_id IS NOT NULL) d
 WHERE j.id = d.id;

UPDATE job SET judgment_seq = COALESCE((SELECT max(seq) FROM judgment WHERE judgment.job_id = job.id), 0);

CREATE UNIQUE INDEX uq_judgment_job_seq ON judgment (job_id, seq) WHERE seq IS NOT NULL;
