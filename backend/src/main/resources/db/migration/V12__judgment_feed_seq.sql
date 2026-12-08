-- SURVEY-9: a commit-ordered, per-job sequence on judgments for the incremental results feed.
-- judgment.id is assigned at INSERT but becomes visible at COMMIT, so an id cursor can skip rows that commit late.
-- seq is taken from job.judgment_seq while that job row is locked until commit, so seq order == commit order.
-- The app takes the seq itself as its last write before commit (short lock); the BEFORE INSERT trigger below
-- makes the guarantee hold for any other writer too (an old pod after a rollback, ad-hoc SQL).

ALTER TABLE job ADD COLUMN judgment_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE judgment ADD COLUMN job_id BIGINT;
ALTER TABLE judgment ADD COLUMN seq BIGINT;

-- One backfill statement: job_id from the unit, seq = rank by id within the job.
WITH d AS (
    SELECT j.id, u.job_id, row_number() OVER (PARTITION BY u.job_id ORDER BY j.id) AS rn
      FROM judgment j JOIN unit u ON u.id = j.unit_id
)
UPDATE judgment j SET job_id = d.job_id, seq = d.rn FROM d WHERE j.id = d.id;

UPDATE job SET judgment_seq = COALESCE((SELECT max(seq) FROM judgment WHERE judgment.job_id = job.id), 0);

CREATE UNIQUE INDEX uq_judgment_job_seq ON judgment (job_id, seq);

CREATE FUNCTION judgment_assign_seq() RETURNS trigger AS $$
BEGIN
    IF NEW.job_id IS NULL THEN
        SELECT job_id INTO NEW.job_id FROM unit WHERE id = NEW.unit_id;
        IF NEW.job_id IS NULL THEN
            RAISE EXCEPTION 'judgment %: unit % has no job', NEW.id, NEW.unit_id;
        END IF;
    END IF;
    IF NEW.seq IS NULL THEN
        UPDATE job SET judgment_seq = judgment_seq + 1 WHERE id = NEW.job_id RETURNING judgment_seq INTO NEW.seq;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER judgment_assign_seq_trg BEFORE INSERT ON judgment
    FOR EACH ROW EXECUTE FUNCTION judgment_assign_seq();
