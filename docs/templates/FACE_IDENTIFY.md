# FACE_IDENTIFY — "who is this?"

For other apps (AmiWest Faces, a photo app) that want people who only label to answer identification questions.
Each item shows a few face images, an optional context image and a short list of **per-item** candidate names.

![Worker view, desktop](../images/17-worker-face-identify-desktop.png)
![Worker view, phone](../images/18-worker-face-identify-phone.png)

## Config

```json
{ "allowNewName": true, "extraChoices": ["different_people", "not_a_face"], "maxImages": 12 }
```

All keys optional (these are the defaults). `maxImages` is 1–50.

## Item payload

```json
{
  "images": ["https://.../f1.jpg", "https://.../f2.jpg"],
  "contextImage": "https://.../group.jpg",
  "caption": "Birthday 2019",
  "candidates": [{ "id": "p17", "name": "Ada" }, { "id": "p23", "name": "Grace" }]
}
```

* `images`: 1..`maxImages` URLs. **The worker's browser loads them**, so use short-lived signed URLs that outlive the
  time workers may take. A failed image shows "Couldn't load image N" in the worker view.
* `candidates`: up to 8, ids unique within the item (string or integer), non-blank names. May be omitted.
* Import with `POST /api/jobs/{id}/units/bulk` and an `externalId` per item; bad payloads are reported per row.

## Answer

Exactly one of:

| shape | meaning |
|---|---|
| `{"candidateId": "p17"}` | one of this item's candidates (an id not in the payload is rejected) |
| `{"newName": "Linus T"}` | typed name, 1–200 chars after trimming; only when `allowNewName` is true |
| `{"choice": "not_a_face"}` | one of `extraChoices` |
| `{"skip": true}` | no answer. On a **light job** a skip is not a judgment (see below); on any other job it is stored like any answer |

Equality is normalised (ids as text; names trimmed, whitespace-collapsed, case-insensitive). The consensus is the
majority answer (with one judgment, that answer; ties break on the lowest normalised key so it is deterministic).

## Worker view

Face grid, context image, one button per candidate (keys **1–8**), a name box, extra-choice buttons and Skip. Buttons
are at least 44 px high and stack on a phone.

## Light job

```json
{ "templateType": "FACE_IDENTIFY", "goldCadence": 0, "minJudgments": 1, "maxJudgments": 1 }
```

No gold is needed or mixed in, no trust score or quarantine applies, no auto-promotion, and each item is done after
one answer. See `sdk/python/examples/09_face_identify_light_job.py`.

## Reading answers and archiving

* `GET /api/jobs/{id}/results?since=<cursor>&limit=N` — judgments `{cursor, judgment_id, unit_id, external_id,
  answer, worker, was_gold, created_at}` oldest first, plus `next_cursor`. `worker` is an opaque per-job pseudonym;
  `worker_sub` / `worker_username` are added only for admin sessions and tokens created with
  `includeWorkerIdentity=true` (see `docs/AUTH.md`). Start with `since=`
  (empty). Each judgment appears exactly once, even while workers answer: the cursor is a per-job sequence assigned
  while the job row is locked until commit, so it cannot skip a late-committing judgment. An empty page returns the
  cursor you sent. A malformed cursor, or one ahead of the job's last result, is a 400 (cursors are per job: do not
  reuse one across jobs). **Deleted judgments**: when an admin reverts a judgment or worker, or a concern edit discards a
  unit's judgments, the feed gets a tombstone row `{cursor, deleted: true, judgment_id, unit_id, external_id,
  created_at}` (no answer, no worker) at its own position in the same sequence; drop that answer on your side. The
  unit is open again, so a later answer arrives as a new row. **Skips**: on a light job `{skip: true}` is *omitted* from
  the feed: it is not a judgment, does not count toward completion, and the unit stays open and is served to other
  workers (the skipper is not served it again). A malformed cursor is a 400. Allowed for a read-only job token (its own job) and for the service
  token that created the job. Without `since` the route returns the unchanged consensus report.
* `POST /api/jobs/{id}/units/archive` `{"externalIds": [...]}` (max 5000) — the items are no longer served and
  further answers are rejected; their existing judgments stay in the feed. Idempotent. Returns `{archived,
  alreadyArchived, notFound}`. Service token (own job) or an admin session; a read-only token gets 403.
* `POST /api/jobs/{id}/units/unarchive` `{"externalIds": [...]}` (max 5000) — reverses an archive: the item is served
  again. Its status is derived from its judgments (`COMPLETED` when a non-gold item already has its target number,
  else `OPEN`). Idempotent: items that are not archived are counted in `notArchived`. Returns `{unarchived, notArchived,
  notFound}`. Same access as archive. An archived item is never reopened by anything else: `POST /units/bulk` leaves it
  untouched and reports it in `archived` (only present when > 0), a worker or judgment revert and a concern edit keep it
  archived, and **cloning a job carries archived items over as archived** (so externalIds stay unique; un-archive them in
  the clone if you want them).
* **Items every worker skipped.** On a light job a skip is not a judgment, so an item that every eligible worker skipped
  stays open and is never completed. `GET /api/jobs/{id}/results` reports it as `progress.skippedNoJudgment`: the
  number of non-archived items with at least one skip and no judgment. It is a count only (no per-item list). Poll it; when
  the job has run dry and it is above 0, re-queue those items (for example archive and re-import them under new ids in
  a fresh job) or resolve them elsewhere. It drops when an item gets a judgment, is archived, or the skipper's work is
  reverted (reverting a worker also clears that worker's skips, so they are served those items again).
