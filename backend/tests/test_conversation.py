import asyncio
import io
import os
import secrets
import wave
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import AsyncMock
from uuid import uuid4

import psycopg
import pytest
from fastapi.testclient import TestClient

from english_app.config import Settings
from english_app.inference import Fake, Pipeline, Transient
from english_app.main import create_app
from english_app.provision import provision
from english_app.queue import claim, run_one

pytestmark = pytest.mark.skipif(
    "TEST_DATABASE_URL" not in os.environ, reason="disposable PostgreSQL required"
)


def key():
    return str(uuid4())


def wav():
    buf = io.BytesIO()
    with wave.open(buf, "wb") as stream:
        stream.setparams((1, 2, 16000, 0, "NONE", ""))
        stream.writeframes(b"\x00\x10" * 32000)
    return buf.getvalue()


class Client:
    def __init__(self, client, token):
        self.client = client
        self.auth = {"Authorization": "Bearer " + token}

    def get(self, path, status=200):
        response = self.client.get("/v1" + path, headers=self.auth)
        assert response.status_code == status, response.text
        return response.json()

    def post(self, path, body=None, status=200, idem=None):
        response = self.client.post(
            "/v1" + path,
            headers={
                **self.auth,
                "Idempotency-Key": idem
                or (body or {}).get("client_session_id")
                or key(),
            },
            json=body,
        )
        assert response.status_code == status, response.text
        return response.json()

    def consent(self, accepted=True, idem=None):
        return self.post(
            "/consents",
            {
                "policy_version": "pilot-1",
                "accepted": accepted,
                "optional_analytics": False,
            },
            201,
            idem,
        )

    def start(self):
        return self.post(
            "/sessions",
            {
                "client_session_id": key(),
                "mode": "free_conversation",
                "topic": "daily_routine",
            },
            201,
        )["id"]

    def upload(self, data):
        dest = self.post(
            "/uploads",
            {
                "content_type": "audio/wav",
                "size_bytes": len(data),
                "purpose": "user_voice",
            },
            201,
        )
        return dest, self.client.put(
            dest["upload_url"], headers=dest["headers"], content=data
        )

    def send(self, sid, payload, status=202):
        return self.post(
            f"/sessions/{sid}/turns", payload, status, payload["client_turn_id"]
        )


def turn(upload=None):
    value = (
        {"kind": "voice", "audio_upload_id": upload}
        if upload
        else {"kind": "text", "text": "Yesterday I go to work."}
    )
    return {"client_turn_id": key(), "input": value, "request_tts": True}


@pytest.fixture
def db():
    url = os.environ["TEST_DATABASE_URL"]
    with psycopg.connect(url, autocommit=True) as db:
        for i in ("001_jobs", "002_conversation", "003_reviews"):
            db.execute(Path(f"migrations/{i}.up.sql").read_text())
        try:
            yield db
        finally:
            for i in ("003_reviews", "002_conversation", "001_jobs"):
                db.execute(Path(f"migrations/{i}.down.sql").read_text())


@pytest.fixture
def settings(db):
    return Settings(os.environ["TEST_DATABASE_URL"], media_origin="https://testserver")


@pytest.fixture
def users(db, settings):
    with TestClient(create_app(settings)) as client:
        clients = []
        for _ in range(2):
            token = secrets.token_urlsafe(32)
            provision(db, token, "Europe/Moscow")
            clients.append(Client(client, token))
        yield clients


def drain(settings, adapter=None):
    fake = adapter or Fake()
    assert asyncio.run(run_one(settings, Pipeline(fake, fake, fake)))


def test_policy(users, settings):
    user, other = users
    assert user.client.get("/v1/practice/today").status_code == 401
    assert not user.get("/consents/current")["accepted"]
    assert (
        user.post(
            "/sessions",
            {
                "client_session_id": key(),
                "mode": "free_conversation",
                "topic": "daily_routine",
            },
            403,
        )["error"]["code"]
        == "CONSENT_REQUIRED"
    )
    receipt = key()
    assert user.consent(idem=receipt) == user.consent(idem=receipt)
    sid = user.start()
    completed = user.send(sid, turn())
    other.consent()
    other.get(f"/sessions/{sid}", 404)
    other.get("/turns/" + completed["id"], 404)
    other.send(sid, turn(), 404)
    user.consent(False)
    user.send(sid, turn(), 403)
    assert not asyncio.run(run_one(settings, Pipeline(Fake(), Fake(), Fake())))
    user.consent()
    assert user.get("/turns/" + completed["id"])["status"] == "cancelled"


def test_replay_and_account_deletion(users, settings, db):
    user, other = users
    user.consent()
    sid = user.start()
    body = turn()
    with ThreadPoolExecutor(2) as pool:
        first, replay = list(pool.map(lambda _: user.send(sid, body), range(2)))
    assert first["id"] == replay["id"]
    user.send(sid, turn(), 409)
    user.send(sid, dict(body, request_tts=False), 409)
    assert db.execute("SELECT COUNT(*) FROM jobs").fetchone() == (1,)
    drain(settings)
    done = user.send(sid, body)
    assert done["status"] == "completed"
    assert done["result"]["user_speech_seconds"] == 0
    assert user.get("/practice/today")["completed_text_turns"] == 1
    assert user.get("/practice/today")["confirmed_voice_seconds"] == 0
    assert user.get("/practice/today")["estimated_voice_seconds"] == 0
    assert user.post("/turns/" + done["id"] + "/cancel")["status"] == "completed"
    assert user.post(f"/sessions/{sid}/end")["status"] == "ended"
    assert user.send(sid, body)["id"] == first["id"]
    user.send(sid, turn(), 409)
    assert (
        user.client.delete(
            "/v1/me", headers={**user.auth, "Idempotency-Key": key()}
        ).status_code
        == 202
    )
    user.get("/practice/today", 401)
    for table in ("sessions", "turns", "jobs", "uploads", "receipts"):
        assert db.execute("SELECT count(*) FROM " + table).fetchone() == (0,)
    other.get("/practice/today")


def test_voice(users, settings, db):
    user, other = users
    for person in users:
        person.consent()
    sid = user.start()
    dest, put = user.upload(wav())
    from urllib.parse import urlsplit

    from english_app.media import signature

    address = dest["upload_url"]
    target = urlsplit(address).path.split("/")
    owner, resource = target[-4:-2]
    another = db.execute("SELECT id FROM learners WHERE id!=%s", (owner,)).fetchone()[0]
    assert (
        user.client.put(
            address.replace(owner, str(another)), headers=dest["headers"], content=wav()
        ).status_code
        == 404
    )
    assert (
        user.client.put(
            address[:-1] + ("a" if address[-1] != "a" else "b"),
            headers=dest["headers"],
            content=wav(),
        ).status_code
        == 404
    )
    from psycopg.rows import dict_row

    with db.cursor(row_factory=dict_row) as cursor:
        learner = cursor.execute(
            "SELECT id,media_key FROM learners WHERE id=%s", (owner,)
        ).fetchone()
    expired_mac = signature(learner, "input", resource, 1)
    expired = address.rsplit("/", 2)[0] + "/1/" + expired_mac
    assert (
        user.client.put(expired, headers=dest["headers"], content=wav()).status_code
        == 404
    )
    assert put.status_code == 204
    assert (
        user.client.put(
            dest["upload_url"], headers=dest["headers"], content=wav()
        ).status_code
        == 204
    )
    body = turn(dest["id"])
    other.send(other.start(), body, 404)
    item = user.send(sid, body)
    assert (
        user.client.put(address, headers=dest["headers"], content=wav()).status_code
        == 409
    )
    drain(settings)
    done = user.send(sid, body)
    assert done["id"] == item["id"]
    assert done["status"] == "completed"
    assert done["result"]["speech_duration_quality"] == "estimated_voiced"
    progress = user.get("/practice/today")
    assert progress["estimated_voice_seconds"] == 2
    assert progress["confirmed_voice_seconds"] == 0
    assert other.get("/practice/today")["estimated_voice_seconds"] == 0
    audio = done["result"]["audio"]
    assert user.client.get(audio["url"]).content.startswith(b"RIFF")
    assert db.execute("SELECT payload IS NULL FROM uploads").fetchone() == (True,)
    other_owner = audio["url"].replace(owner, str(another))
    assert user.client.get(other_owner).status_code == 404
    user.consent(False)
    assert user.client.get(audio["url"]).status_code != 200
    user.consent()
    assert user.client.get(audio["url"]).status_code == 404
    assert (
        user.client.delete(
            "/v1/me", headers={**user.auth, "Idempotency-Key": key()}
        ).status_code
        == 202
    )
    assert user.client.get(audio["url"]).status_code == 404


def test_recover_cancel(users, settings, db):
    user, _ = users
    user.consent()
    sid = user.start()
    queued = user.send(sid, turn())
    assert claim(settings)
    db.execute("UPDATE jobs SET lease_until=now()-interval '1 second'")
    drain(settings)
    assert user.get("/turns/" + queued["id"])["status"] == "completed"
    running = user.send(sid, turn())

    class Canceller(Fake):
        async def respond(self, transcript):
            user.post("/turns/" + running["id"] + "/cancel")
            return await super().respond(transcript)

    drain(settings, Canceller())
    assert user.get("/turns/" + running["id"])["status"] == "cancelled"
    assert user.get("/practice/today")["completed_text_turns"] == 1


def test_limits(users, settings):
    user, _ = users
    user.consent()
    sid = user.start()
    assert user.upload(wav()[:-2])[1].status_code == 422
    body = turn()
    user.send(sid, dict(body, input={"kind": "text", "text": "A" * 2001}), 422)
    item = user.send(sid, body)
    broken = AsyncMock()
    broken.respond.side_effect = Transient()
    drain(settings, broken)
    assert broken.respond.await_count == 3
    assert user.get("/turns/" + item["id"])["error"]["code"] == "LLM_FAILED"


def test_stale_worker_and_timeout(users, settings, db):
    from english_app.queue import checkpoint

    user, _ = users
    user.consent()
    sid = user.start()
    dest, _ = user.upload(wav())
    item = user.send(sid, turn(dest["id"]))
    stale = claim(settings)
    assert (
        checkpoint(settings, stale, transcript="Yesterday I go to work.")["phase"]
        == "llm"
    )
    db.execute("UPDATE jobs SET lease_until=now()-interval '1 second'")

    class Recovered(Fake):
        async def transcribe(self, audio):
            raise AssertionError("STT must be checkpointed")

        async def respond(self, transcript):
            assert checkpoint(settings, stale, error="TURN_TIMEOUT") is None
            return await super().respond(transcript)

        async def synthesize(self, text):
            raise ValueError("unavailable")

    drain(settings, Recovered())
    done = user.get("/turns/" + item["id"])
    assert done["status"] == "completed"
    assert done["result"]["reply_text"]
    assert done["result"]["audio"] == {
        "state": "unavailable",
        "url": None,
        "expires_at": None,
    }
    timeout = user.send(sid, turn())

    class Slow(Fake):
        async def respond(self, transcript):
            await asyncio.sleep(10)

    fake = Slow()
    assert asyncio.run(run_one(settings, Pipeline(fake, fake, fake, deadline=0.01)))
    assert user.get("/turns/" + timeout["id"])["error"]["code"] == "TURN_TIMEOUT"


def test_replay_after_restart_and_quota(users, settings):
    from dataclasses import replace

    user, _ = users
    user.consent()
    sid = user.start()
    body = turn()
    item = user.send(sid, body)
    with TestClient(create_app(replace(settings, daily_limit=1))) as second:
        new = Client(second, user.auth["Authorization"].split()[1])
        assert new.send(sid, body)["id"] == item["id"]
        new.send(sid, dict(body, request_tts=False), 409)
        other = new.start()
        new.send(other, turn(), 429)
        new.post("/turns/" + item["id"] + "/cancel")
        new.send(other, turn())


def test_upload_ttl_and_ownership(users, settings, db):
    a, b = users
    for person in users:
        person.consent()
    sid = a.start()
    dest, _ = a.upload(wav())
    item = turn(dest["id"])
    b.send(b.start(), item, 404)
    db.execute("UPDATE uploads SET expires_at=now()-interval '1 second'")
    a.send(sid, item, 410)
    renewed, _ = a.upload(wav())
    item["input"]["audio_upload_id"] = renewed["id"]
    turn_id = a.send(sid, item)["id"]
    b.get("/turns/" + turn_id, 404)
    b.post("/turns/" + turn_id + "/cancel", status=404)
    a.consent(False)
    assert db.execute(
        "SELECT count(*) FROM uploads WHERE payload IS NOT NULL"
    ).fetchone() == (0,)
    assert db.execute("SELECT status FROM jobs").fetchone() == ("cancelled",)
    assert (
        a.client.put(
            renewed["upload_url"], headers=renewed["headers"], content=wav()
        ).status_code
        != 204
    )
    assert (
        a.client.delete(
            "/v1/me", headers={**a.auth, "Idempotency-Key": key()}
        ).status_code
        == 202
    )
    assert db.execute("SELECT count(*) FROM uploads").fetchone() == (0,)


@pytest.mark.skipif(
    "LOCAL_MODEL_ENV" not in os.environ, reason="offline models required"
)
def test_local_smoke(users, settings):
    from english_app.worker import local_pipeline

    user, _ = users
    user.consent()
    dest, response = user.upload(Path(os.environ["LICENSED_SAMPLE_WAV"]).read_bytes())
    assert response.status_code == 204
    sid = user.start()
    item = user.send(sid, turn(dest["id"]))
    assert asyncio.run(run_one(settings, local_pipeline(os.environ["LOCAL_MODEL_ENV"])))
    done = user.get("/turns/" + item["id"])
    assert done["status"] == "completed", done["error"]
    result = done["result"]
    assert result["user_text"] and result["reply_text"]
    assert result["audio"]["state"] == "ready"
    assert user.client.get(result["audio"]["url"]).content.startswith(b"RIFF")
    print("STT LLM TTS completed")


def test_invalid_timezone(db):
    for zone in ("Mars/Unknown", "../etc", ""):
        with pytest.raises(ValueError):
            provision(db, secrets.token_urlsafe(32), zone)
    assert db.execute("SELECT count(*) FROM learners").fetchone() == (0,)


def test_review_migration_roundtrip(users, settings, db):
    user, _ = users
    user.consent()
    sid = user.start()
    pending = user.send(sid, turn())
    drain(settings)
    card = user.get("/turns/" + pending["id"])["result"]["corrections"][0]["card_id"]
    assert card
    body = grade()
    user.post(f"/cards/{card}/reviews", body, 201, body["attempt_id"])
    db.execute(Path("migrations/003_reviews.down.sql").read_text())
    try:
        assert user.client.get("/ready").status_code == 503
        assert db.execute(
            "SELECT to_regclass('reviews'),to_regclass('flashcards')"
        ).fetchone() == (None, None)
        assert not db.execute(
            "SELECT 1 FROM receipts WHERE operation='grade'"
        ).fetchone()
        retained = user.get("/turns/" + pending["id"])["result"]["corrections"][0]
        assert retained["card_id"] is None
        assert retained["corrected"]
    finally:
        db.execute(Path("migrations/003_reviews.up.sql").read_text())
    assert user.client.get("/ready").status_code == 200


def complete_card(user, settings, sid, adapter=None):
    item = user.send(sid, turn())
    drain(settings, adapter)
    return user.get("/turns/" + item["id"])["result"]["corrections"][0]


def grade(version=1, value="good"):
    return {"attempt_id": key(), "grade": value, "expected_version": version}


def test_review_idempotency_scope_and_privacy(users, settings, db):
    a, b = users
    for learner in users:
        learner.consent()
    sid = a.start()
    source = complete_card(a, settings, sid)
    assert source["card_id"]
    path = "/cards/" + source["card_id"]
    due = a.get("/reviews/due?limit=1")
    assert due["next_cursor"] is None
    assert due["items"] == [a.get(path)]
    assert b.get("/reviews/due")["items"] == []
    assert due["items"][0]["source_correction_id"] == source["id"]
    b.get(path, 404)
    b.post(path + "/dismiss", status=404)
    b_attempt = grade()
    b.post(path + "/reviews", b_attempt, 404, b_attempt["attempt_id"])
    body = grade()

    def apply(_):
        return a.post(path + "/reviews", body, 201, body["attempt_id"])

    with ThreadPoolExecutor(2) as pool:
        first, replay = pool.map(apply, range(2))
    assert first == replay
    assert a.get("/practice/today")["completed_text_turns"] == 1
    assert a.get("/practice/today")["confirmed_voice_seconds"] == 0
    assert first["card"]["version"] == 2
    assert a.get("/reviews/due")["items"] == []
    assert complete_card(a, settings, sid)["card_id"] == source["card_id"]
    assert a.get(path) == first["card"]
    a.post(path + "/reviews", {**body, "grade": "again"}, 409, body["attempt_id"])
    stale = grade()
    issue = a.post(path + "/reviews", stale, 409, stale["attempt_id"])["error"]
    assert issue["code"] == "STALE_CARD_VERSION"
    assert issue["details"] == {"current_version": 2}
    assert a.get(path) == first["card"]
    assert db.execute("SELECT COUNT(*) FROM reviews").fetchone() == (1,)
    assert db.execute("SELECT COUNT(*) FROM flashcards").fetchone() == (1,)
    other = complete_card(b, settings, b.start())
    assert other["card_id"] != source["card_id"]
    a.post("/cards/" + other["card_id"] + "/reviews", body, 409, body["attempt_id"])
    a.client.delete("/v1/me", headers={**a.auth, "Idempotency-Key": key()})
    assert db.execute("SELECT COUNT(*) FROM reviews").fetchone() == (0,)
    assert db.execute("SELECT COUNT(*) FROM flashcards").fetchone() == (1,)
    assert db.execute(
        "SELECT COUNT(*) FROM receipts WHERE operation='grade'"
    ).fetchone() == (0,)
    assert b.get("/cards/" + other["card_id"])["version"] == 1


def test_dismissed_card_survives_repeat(users, settings, db):
    user, _ = users
    user.consent()
    sid = user.start()
    correction = complete_card(user, settings, sid)
    path = "/cards/" + correction["card_id"]
    token = key()
    dismissed = user.post(path + "/dismiss", idem=token)
    assert dismissed["state"] == "dismissed"
    assert dismissed["version"] == 2
    assert user.post(path + "/dismiss", idem=token) == dismissed
    assert user.post(path + "/dismiss") == dismissed
    assert complete_card(user, settings, sid)["card_id"] == correction["card_id"]
    assert user.get("/reviews/due")["items"] == []
    assert user.get(path) == dismissed
    assert (
        user.get(f"/sessions/{sid}/turns")["items"][1]["result"]["corrections"][0]
        == correction
    )
    body = grade(2)
    user.post(path + "/reviews", body, 409, body["attempt_id"])
    assert db.execute("SELECT COUNT(*) FROM reviews").fetchone() == (0,)


def test_card_creation_gate_and_paging(users, settings, db):
    from english_app.inference import Reply

    class Model(Fake):
        async def respond(self, transcript):
            if transcript.startswith("Already"):
                return Reply(reply_text="Yes.", corrections=()).model_dump_json()
            sample = Reply.model_validate_json(
                await super().respond(transcript)
            ).corrections[0]
            options = [
                sample.model_copy(update={"card_eligible": False}),
                sample.model_copy(update={"original": "work", "corrected": "worked"}),
                sample.model_copy(
                    update={"original": "go to work", "corrected": "went to work"}
                ),
            ]
            return Reply(
                reply_text="Great.", corrections=tuple(options)
            ).model_dump_json()

    user, _ = users
    user.consent()
    sid = user.start()
    item = user.send(sid, turn())
    drain(settings, Model())
    corrections = user.get("/turns/" + item["id"])["result"]["corrections"]
    assert corrections[0]["card_id"] is None
    assert corrections[1]["card_id"] and corrections[2]["card_id"]
    # Both rows are issued by a single commit with the same due_at.
    tied = db.execute("SELECT id,due_at FROM flashcards ORDER BY id").fetchall()
    assert len(tied) == 2 and tied[0][1] == tied[1][1]
    first = user.get("/reviews/due?limit=1")
    assert str(tied[0][0]) == first["items"][0]["id"]
    assert first["next_cursor"]
    path = "/cards/" + first["items"][0]["id"]
    response = grade()
    user.post(path + "/reviews", response, 201, response["attempt_id"])
    params = {"limit": 1, "cursor": first["next_cursor"]}
    page = user.client.get("/v1/reviews/due", params=params, headers=user.auth).json()
    assert page["next_cursor"] is None
    assert len(page["items"]) == 1
    assert page["items"][0]["id"] == str(tied[1][0])
    assert page["items"][0]["id"] != first["items"][0]["id"]
    body = turn()
    body["input"]["text"] = "Already correct."
    user.send(sid, body)
    drain(settings, Model())
    assert db.execute("SELECT count(*) FROM flashcards").fetchone() == (2,)
    user.get("/reviews/due?cursor=invalid", 422)
    user.get("/reviews/due?limit=0", 422)
    user.get("/reviews/due?limit=101", 422)
    user.consent(False)
    user.get("/reviews/due", 403)


def test_parallel_attempts_and_offline_replay(users, settings, db):
    user, _ = users
    user.consent()
    sid = user.start()
    data = turn()
    item = user.send(sid, data)
    drain(settings)
    correction = user.send(sid, data)["result"]["corrections"][0]
    assert correction["card_id"]
    assert item["id"] == user.send(sid, data)["id"]
    path = "/cards/" + correction["card_id"]
    attempts = [grade(), grade(value="easy")]

    def submit(payload):
        return user.client.post(
            "/v1" + path + "/reviews",
            headers={**user.auth, "Idempotency-Key": payload["attempt_id"]},
            json=payload,
        )

    with ThreadPoolExecutor(2) as pool:
        results = list(pool.map(submit, attempts))
    assert sorted(result.status_code for result in results) == [201, 409]
    winner = next(result for result in results if result.status_code == 201)
    stale = next(result for result in results if result.status_code == 409)
    assert stale.json()["error"]["details"] == {"current_version": 2}
    assert db.execute("SELECT COUNT(*) FROM reviews").fetchone() == (1,)
    assert db.execute("SELECT version FROM flashcards").fetchone() == (2,)
    user.post(path + "/reviews", grade(2), 422, key())
    update = grade(2, "again")
    second = user.post(path + "/reviews", update, 201, update["attempt_id"])
    original = winner.json()
    replay = submit(attempts[results.index(winner)]).json()
    assert replay["review_id"] == original["review_id"]
    assert replay["reviewed_at"] == original["reviewed_at"]
    assert replay["card"] == second["card"]
    assert replay["grade"] == original["grade"]
    assert replay["attempt_id"] == original["attempt_id"]
    db.execute("DELETE FROM receipts WHERE operation='grade'")
    assert submit(attempts[results.index(winner)]).json() == replay
    assert (
        submit({**attempts[results.index(winner)], "grade": "hard"}).status_code == 409
    )
    assert db.execute("SELECT COUNT(*) FROM reviews").fetchone() == (2,)
    assert db.execute("SELECT COUNT(*) FROM flashcards").fetchone() == (1,)


def test_card_creation_is_atomic(users, settings, db):
    user, _ = users
    user.consent()
    sid = user.start()
    sent = user.send(sid, turn())
    # A DB failure during terminal publication must roll back card creation too.
    db.execute(
        "ALTER TABLE turns ADD CONSTRAINT fail_finalize CHECK(status!='completed')"
    )
    with pytest.raises(psycopg.errors.CheckViolation):
        drain(settings)
    assert db.execute("SELECT count(*) FROM flashcards").fetchone() == (0,)
    db.execute("ALTER TABLE turns DROP CONSTRAINT fail_finalize")
    db.execute("UPDATE jobs SET lease_until=now()-interval '1 second'")
    drain(settings)
    done = user.get("/turns/" + sent["id"])
    assert done["result"]["corrections"][0]["card_id"]
    assert db.execute("SELECT count(*) FROM flashcards").fetchone() == (1,)


def test_normalized_repeat_policy_and_stored_intervals(users, settings, db):
    from english_app.inference import Reply

    class Variation(Fake):
        async def respond(self, transcript):
            base = Reply.model_validate_json(
                await super().respond(turn()["input"]["text"])
            )
            first = base.corrections[0]
            variants = (
                first.model_copy(
                    update={
                        "original": transcript,
                        "corrected": "  " + first.corrected.swapcase() + "  ",
                    }
                ),
            )
            return Reply(
                reply_text="Try again.", corrections=variants
            ).model_dump_json()

    user, _ = users
    user.consent()
    sid = user.start()
    original = complete_card(user, settings, sid)
    path = "/cards/" + original["card_id"]
    attempt = grade()
    reviewed = user.post(path + "/reviews", attempt, 201, attempt["attempt_id"])
    record = db.execute("""
        SELECT prior_stage,next_stage,prior_version,scheduler_version,
               next_due_at-reviewed_at
        FROM reviews""").fetchone()
    from datetime import timedelta

    assert record == (0, 1, 1, 1, timedelta(days=1))
    first = original["original"]
    body = turn()
    body["input"]["text"] = "   ".join(first.upper().split())
    sent = user.send(sid, body)
    drain(settings, Variation())
    done = user.get("/turns/" + sent["id"])
    again = done["result"]["corrections"][0]
    assert again["id"] != original["id"]
    assert again["card_id"] == original["card_id"]
    assert user.get(path) == reviewed["card"]
    assert db.execute("SELECT COUNT(*) FROM flashcards").fetchone() == (1,)
    assert db.execute("SELECT COUNT(*) FROM reviews").fetchone() == (1,)
    assert user.get("/practice/today")["completed_text_turns"] == 2
