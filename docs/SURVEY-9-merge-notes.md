# SURVEY-9 merge notes

**Merge blockers (a Docker-capable runner; the sandbox that built this had no Docker, so every IT was skipped there)**
- Run `mvn -B -f backend/pom.xml verify` and require **0 skipped** Testcontainers ITs: `LightJobIT` (7: light job, racing
  workers, concurrent paging, archive, skip, tombstone, pseudonym), `JudgmentFeedOrderingIT` (1), `JudgmentSeqMigrationIT` (1),
  plus the existing `EndToEndIT` (2) and `UniqueExternalIdIT` (1). They have never executed against Postgres.
- Re-check that V12 and V13 are still the next free Flyway numbers on origin/main right before merge (V11 is latest today). V12 was
  edited in place because it is unmerged; V13 is new.
- The only existing test changed: `JudgmentServiceTest.announcesTheJobFinishedOnlyWhenNoOpenNonGoldUnitIsLeft` now stubs
  `existsOpenNonGoldOtherThan` instead of `findByJobIdAndStatus`, because the OPEN-units scan it stubbed was replaced by an
  existence query (review item 3).

**Migrations (all additive)**
- V12: `job.judgment_seq`, `judgment.job_id/seq`, one backfill statement, unique `(job_id, seq)`, and a `BEFORE INSERT` trigger on
  `judgment` that fills `job_id` from the unit and takes `seq` with `UPDATE job SET judgment_seq = judgment_seq + 1 ... RETURNING`
  when either is null. So exactly-once is enforced in the database: old code after a rollback, or ad-hoc SQL, still gets a seq. The
  app sets its own seq (trigger then does nothing). The unique index build briefly locks `judgment`.
- V13: `api_token.include_worker_identity` (default false), `unit_skip`, `judgment_tombstone`, `server_secret`.
- `k8s/20-backend.yaml` is unchanged from main (the earlier `Recreate` strategy is gone: the trigger makes a rolling deploy safe).

**Behaviour changes to call out**
- **Locking.** `JudgmentService.submit` locks the unit row, does every read and unit/promotion write, and only then takes the job
  row lock (`bumpJudgmentSeq`) and inserts the judgment, as the last writes before commit. The job lock is held for those two
  statements, not for the whole request. Lock order is unit then job everywhere (tombstones too). "Job finished" detection is an
  `exists` query, not a scan of OPEN units. Auto-promotion now runs on the in-memory answer list before the insert, and fills
  `promotedFromJudgmentId` right after it. That one single-row `units.save` (PROMOTED answers only) therefore runs after the job
  lock is taken; the unit row is already locked by this transaction, so it cannot deadlock, but it is a write after the seq bump.
- **Worker identity.** `/results?since=` rows carry an opaque per-job pseudonym `worker`; `worker_sub`/`worker_username` only for
  admin sessions and tokens created with `includeWorkerIdentity=true` (docs/AUTH.md). AmiWest's token must set the flag.
  `/export` is still denied to SERVICE tokens; consensus `/results` is unchanged.
- **Skip in light jobs** (`goldCadence = 0`): `{skip:true}` goes to `unit_skip`, not `judgment`. The unit stays OPEN, is not counted
  and is not completed, is not served to that worker again, and is **omitted** from the feed (decision: a skip carries nothing the
  caller can act on). The submit endpoint answers `{ok:true, skipped:true}`. Other jobs: unchanged.
- **Tombstones.** `revertWorker`, `revertJudgment` and concern EDIT write a `judgment_tombstone` per deleted judgment, with a seq
  from the same counter, so the feed shows `{deleted:true, judgment_id, unit_id, external_id}`. Cascade deletes (job or unit
  deletion) write none: the feed's job is gone too.
- **Cursor.** A `since` ahead of the job's current seq is a 400. The cursor is still a plain number, so a foreign cursor that is
  not ahead is not detectable; cursors are per job.
- **Quarantine** is not checked for light jobs (they have no trust score). Other jobs unchanged.
- **Worker UI.** Answers are submitted per task; a 409 (another worker answered that item first) counts as done, and the page is
  refetched whatever happens. No 60 s lease on light-job units was added (optional; duplicates are now harmless).
- Answers to ARCHIVED units are rejected (409) for every template. `IllegalStateException` -> 409 already existed in
  `RestExceptionHandler`; it is not new.
- `Job.goldCadence` is `Integer` (omitted = 3, 0 = light). The job builder and settings panel send 3 for an empty box, never 0.
- Every judgment submit still takes the per-job row lock (briefly, at the end), for all templates.
