import asyncio
import json
import os
from pathlib import Path
from uuid import uuid4

import psycopg
import pytest
from fastapi.testclient import TestClient

from english_app.config import Settings
from english_app.main import create_app
from english_app.worker import probe


@pytest.mark.parametrize(
    "value",
    [
        "",
        "mysql://localhost/app",
        "postgresql://host",
        "postgresql://user:secret@host:bad/db",
    ],
)
def test_invalid_config(monkeypatch, value):
    monkeypatch.setenv("DATABASE_URL", value)
    with pytest.raises(ValueError) as error:
        Settings.load()
    assert "secret" not in str(error.value)


def test_liveness_and_unavailable_database():
    with TestClient(
        create_app(Settings("postgresql://127.0.0.1:1/unreachable"))
    ) as client:
        assert client.get("/health").json() == {"status": "ok"}
        response = client.get("/ready")
        assert response.status_code == 503
        assert response.json() == {"status": "unavailable"}
        assert client.post(f"/v1/sessions/{uuid4()}/turns").status_code == 401


def test_worker_probe(capsys):
    asyncio.run(probe())
    assert capsys.readouterr().out == "ok\n"


def test_openapi_snapshot():
    from contract import generate

    schema = generate()
    assert json.loads(Path("openapi.json").read_text()) == schema
    submit = schema["paths"]["/v1/sessions/{id}/turns"]["post"]
    for path, method in [
        ("/cards/{id}", "get"),
        ("/cards/{id}/dismiss", "post"),
        ("/cards/{id}/reviews", "post"),
        ("/reviews/due", "get"),
    ]:
        operation = schema["paths"]["/v1" + path][method]
        assert operation["x-implemented"]
        assert operation["security"] == [{"bearer": []}]
    assert "409" in schema["paths"]["/v1/cards/{id}/reviews"]["post"]["responses"]
    assert submit["security"] == [{"bearer": []}]
    assert "202" in submit["responses"]
    receipt = schema["paths"]["/v1/consents"]["post"]["responses"]["201"]
    example = receipt["content"]["application/json"]["examples"]["success"]["value"]
    assert set(example) == {"policy_version", "accepted_at", "optional_analytics"}
    for path in (
        "/v1/sessions/{id}/end",
        "/v1/turns/{id}/cancel",
        "/v1/cards/{id}/dismiss",
    ):
        assert any(
            p["name"] == "Idempotency-Key"
            for p in schema["paths"][path]["post"]["parameters"]
        )
    assert submit["parameters"][1]["name"] == "Idempotency-Key"
    examples = submit["requestBody"]["content"]["application/json"]["examples"]
    assert {e["value"]["input"]["kind"] for e in examples.values()} == {"voice", "text"}


@pytest.mark.skipif(
    "TEST_DATABASE_URL" not in os.environ, reason="requires disposable PostgreSQL"
)
def test_migration_roundtrip():
    settings = Settings(os.environ["TEST_DATABASE_URL"])
    with (
        psycopg.connect(settings.database_url) as conn,
        TestClient(create_app(settings)) as client,
    ):
        assert conn.execute("SELECT to_regclass('jobs')").fetchone() == (None,)
        assert client.get("/ready").status_code == 503
        conn.execute(Path("migrations/001_jobs.up.sql").read_text())
        conn.commit()
        try:
            assert client.get("/ready").status_code == 503  # T004 still pending
            turn_id = uuid4()
            conn.execute("INSERT INTO jobs(turn_id) VALUES (%s)", (turn_id,))
            with pytest.raises(psycopg.errors.UniqueViolation), conn.transaction():
                conn.execute("INSERT INTO jobs(turn_id) VALUES (%s)", (turn_id,))
            for invalid in (
                "status = 'leased'",
                "status = 'leased', lease_token = gen_random_uuid()",
                "status = 'leased', lease_until = now()",
                "lease_token = gen_random_uuid(), lease_until = now()",
            ):
                with pytest.raises(psycopg.errors.CheckViolation), conn.transaction():
                    conn.execute("UPDATE jobs SET " + invalid)
            assert conn.execute("SELECT status FROM jobs").fetchone() == ("queued",)
            conn.execute(
                "UPDATE jobs SET status = 'leased', lease_token = gen_random_uuid(), lease_until = now() + interval '30 seconds'"
            )
            assert conn.execute("SELECT status FROM jobs").fetchone() == ("leased",)
        finally:
            conn.rollback()
            conn.execute(Path("migrations/001_jobs.down.sql").read_text())
            conn.commit()
        assert client.get("/ready").status_code == 503
        assert conn.execute("SELECT to_regclass('jobs')").fetchone() == (None,)
