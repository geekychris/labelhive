# SURVEY-9 merge notes

**Merge blockers (must be done on a Docker-capable runner; the sandbox has no Docker)**
- Run `mvn -f backend/pom.xml verify` and attach the report showing `LightJobIT` (4 tests: light job, concurrent
  paging, racing workers, archive) and `JudgmentSeqMigrationIT` passing. They are skipped without Docker.
- Re-check V12 is still the next free Flyway number on origin/main right before merge (V11 is latest today).

**Behaviour changes to call out**
- Every judgment submit takes a per-job row lock (`bumpJudgmentSeq`) held to commit, so seq order equals commit
  order. Submits for one job are serialised, for all templates. The unit lock is taken first, so lock order is
  always unit then job (no deadlock). Promotion and event publishing run inside the same transaction.
- Answers to ARCHIVED units are rejected for every template. `IllegalStateException` maps to HTTP 409
  in `RestExceptionHandler`, so the worker UI and the race-test loser see 409, not 500.
- `Job.goldCadence` is now `Integer` (omitted = 3, 0 = light). JSON for existing callers is unchanged.
- V12 backfills `judgment.job_id/seq` and builds a unique index non-concurrently, which locks `judgment` briefly.
- `k8s/20-backend.yaml` uses `strategy: Recreate` (replicas 1) so an old pod cannot insert judgments with null
  `job_id`/`seq` during a rolling deploy after V12 has run.
