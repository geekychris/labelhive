"""A service creates a *light* FACE_IDENTIFY job ("who is this?"), pushes items with per-item candidate names,
polls the answers incrementally, and archives items it resolved elsewhere.

Light = one answer per item, no gold, no trust floor, no auto-promotion.

    LABELHIVE_URL=https://labelhive.example LABELHIVE_API_KEY=<your-api-key> python examples/09_face_identify_light_job.py

The token is a SERVICE token (created by an admin under /api/tokens). Image URLs are loaded by the *worker's
browser*, so give short-lived signed URLs that are valid for as long as workers may take.
"""
import os
import time

from labelhive import LabelHive


def main() -> None:
    url = os.environ.get("LABELHIVE_URL", "http://localhost:8080")
    with LabelHive(url, token=os.environ.get("LABELHIVE_API_KEY") or os.environ["LABELHIVE_TOKEN"]) as hive:
        job = hive.create_job(
            name="AmiWest: who is this?",
            description="Pick who is in the photos. If the faces are different people or it isn't a face, say so.",
            template_type="FACE_IDENTIFY",
            template_config={"allowNewName": True, "extraChoices": ["different_people", "not_a_face"], "maxImages": 12},
            gold_cadence=0,          # no gold mixed in, none needed to start
            min_judgments=1,
            max_judgments=1,         # each item is done after one answer
        )
        job_id = job["id"]
        print("job", job_id)

        items = [
            {
                "externalId": f"face-cluster-{n}",          # your id; the key for results and archiving
                "payload": {
                    "images": [f"https://photos.example/sig/{n}/a.jpg", f"https://photos.example/sig/{n}/b.jpg"],
                    "contextImage": f"https://photos.example/sig/{n}/group.jpg",
                    "caption": "Birthday 2019",
                    "candidates": [{"id": "p17", "name": "Ada"}, {"id": "p23", "name": "Grace"}],   # per item, up to 8
                },
            }
            for n in range(1, 4)
        ]
        print(hive.bulk_import_units(job_id, items))      # safe to re-run

        # Poll incrementally. Persist `cursor` between runs; every judgment is delivered exactly once.
        cursor = ""
        for _ in range(3):
            page = hive.judgments_since(job_id, cursor, limit=100)
            for j in page["judgments"]:
                if j.get("deleted"):                          # tombstone: an admin removed that judgment
                    print(f'{j["external_id"]}: judgment {j["judgment_id"]} was deleted; forget its answer')
                    continue
                a = j["answer"]
                kind = next(iter(a))                          # candidateId | newName | choice  (skips never arrive)
                # `worker` is an opaque per-job pseudonym; worker_sub/worker_username only if the token has includeWorkerIdentity
                who = j.get("worker_username") or j["worker"]
                print(f'{j["external_id"]}: {kind}={a[kind]} by {who} at {j["created_at"]}')
            cursor = page["next_cursor"]
            time.sleep(5)

        # Resolved elsewhere? Stop serving it (idempotent; unknown ids are reported, not an error).
        print(hive.archive_units(job_id, ["face-cluster-1", "face-cluster-9"]))


if __name__ == "__main__":
    main()
