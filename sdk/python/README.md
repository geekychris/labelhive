# LabelHive Python SDK

Thin client over the LabelHive REST API. Single file, one dependency
(`httpx`).

## Install

```sh
cd sdk/python
pip install -e .
```

Or just copy `labelhive/client.py` into your project — it has no internal
imports beyond `httpx`.

## Quickstart

```python
from labelhive import LabelHive

with LabelHive("http://localhost:8080", user="demo") as hive:
    # Browse the catalog of registered template types and their schemas.
    for entry in hive.list_templates():
        schema = hive.get_template(entry["type"])
        print(schema["type"], "→ requires:", schema["payloadSchema"]["requiredFields"])

    # Build a sentiment job.
    job = hive.create_job(
        name="Beta sentiment dataset",
        template_type="MULTIPLE_CHOICE",
        template_config={"choices": ["positive", "neutral", "negative"]},
        gold_cadence=3,
        tasks_per_page=1,
    )

    # Upload some units.
    hive.upload_units(job["id"], [
        {"payload": {"text": "Loved the launch!"}, "goldAnswer": {"choice": "positive"}},
        {"payload": {"text": "Eh, fine I guess."}},
        {"payload": {"text": "Hated every minute."}, "goldAnswer": {"choice": "negative"}},
    ])

    # Later: pull labeled data for training.
    dump = hive.export_job(job["id"])
    for unit in dump["units"]:
        print(unit["payload"], "→", unit.get("goldAnswer"), unit["judgments"])
```

## Examples

| File | What it shows |
|---|---|
| [`examples/01_inspect_templates.py`](examples/01_inspect_templates.py) | Catalog templates and print payload schemas (use these to format datasets). |
| [`examples/02_build_job.py`](examples/02_build_job.py) | Create a job from scratch. |
| [`examples/03_upload_with_validation.py`](examples/03_upload_with_validation.py) | Validate a dataset against the template *before* uploading. |
| [`examples/04_run_as_worker.py`](examples/04_run_as_worker.py) | Pretend to be a worker — fetch a page, submit judgments. |
| [`examples/05_pull_reports.py`](examples/05_pull_reports.py) | Agreement / monitor / per-worker gold mistakes. |
| [`examples/06_export_for_training.py`](examples/06_export_for_training.py) | Pull every unit + every judgment for a job. |
| [`examples/07_clone_job.py`](examples/07_clone_job.py) | Clone with each combination of include-units / include-gold. |
| [`examples/09_face_identify_light_job.py`](examples/09_face_identify_light_job.py) | A service token creates a light `FACE_IDENTIFY` job, pushes items, polls answers with `since`, archives by external id. |

## Auth model

In **debug profile** the server resolves identity from an `X-User-Id` header
(value can be a numeric id or a username). The SDK adds it for you when you
pass `user=`.

Against a **deployed** (OIDC) or **standalone** instance, pass an account API
token: `LabelHive(url, token=os.environ["LABELHIVE_API_KEY"])`, or just set `LABELHIVE_API_KEY` (legacy alias
`LABELHIVE_TOKEN`; an explicit `token=` wins). An admin issues it with `POST /api/account-tokens` (scope
`READ_ONLY` or `READ_WRITE`); a read-only token gets 403 on writes, and a
401/403 raises `LabelHiveError`. See `docs/AUTH.md`.

For the MCP server, send the same token as a header from your MCP client, e.g.
`{"url": "https://labelhive.example/mcp", "headers": {"Authorization": "Bearer ${LABELHIVE_API_KEY}"}}`
(a `READ_WRITE` token owned by an admin).

## Type and payload schemas — your dataset contract

Every template advertises its config schema (knobs the job admin sets) and
its payload schema (the JSON shape each unit must conform to):

```python
schema = hive.get_template("SEARCH_RELEVANCE")
print(schema["payloadSchema"]["description"])
print("required fields:", schema["payloadSchema"]["requiredFields"])
print("example unit:", schema["payloadSchema"]["exampleUnit"])
```

The `validate_dataset` method runs a candidate dataset through the same
checks the upload endpoint will run — useful as a guardrail before a long
upload:

```python
result = hive.validate_dataset(
    "MULTIPLE_CHOICE",
    config={"choices": ["yes", "no"]},
    units=[
        {"payload": {"text": "ok"}, "goldAnswer": {"choice": "yes"}},
        {"payload": {"text": "bad"}, "goldAnswer": {"choice": "maybe"}},  # fails — not in choices
    ],
)
print(result["summary"])         # {'total': 2, 'valid': 1, 'invalid': 1, 'withGold': 1}
for err in result["errors"]:
    print(err)                    # {'index': 1, 'error': 'invalid choice: maybe'}
```

## Service callers: light jobs, incremental results, archive

```python
hive = LabelHive("https://labelhive.example", token=os.environ["LABELHIVE_API_KEY"])  # service token (Bearer)
hive.bulk_import_units(job_id, items)                                    # idempotent, keyed by externalId
page = hive.judgments_since(job_id, "", limit=500)                       # {judgments: [...], next_cursor}
page = hive.judgments_since(job_id, page["next_cursor"])                 # each judgment exactly once
hive.archive_units(job_id, ["photo-1"])                                  # no longer served; idempotent
```

Rows carry `worker`, an opaque per-job pseudonym. `worker_sub` / `worker_oidc` / `worker_username` appear only if the token was
created with `includeWorkerIdentity=true` (`POST /api/tokens {"name": "...", "includeWorkerIdentity": true}` in an
admin session; see `docs/AUTH.md`). `worker_oidc` is `true` when `worker_sub` is an OIDC subject; for a local account it is `false` and
`worker_sub` is `null` (use `worker_username`). A row with `deleted: true` is a tombstone: that judgment was removed, forget its
answer. A worker's skip on a light job is not a judgment and never appears (the item stays open for others).

`gold_cadence=0` with `min_judgments=max_judgments=1` makes a *light* job. A read-only (`JOB_READ`) token can call
`judgments_since` / `results` for its own job.
