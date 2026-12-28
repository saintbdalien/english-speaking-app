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
        for i in ("001_jobs", "002_conversation"):
            db.execute(Path(f"migrations/{i}.up.sql").read_text())
        try:
            yield db
        finally:
            for i in ("002_conversation", "001_jobs"):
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
