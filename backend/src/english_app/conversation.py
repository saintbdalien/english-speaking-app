"""Per-account transactional commands. The caller locks the learner first."""

import hashlib
import json
from typing import Annotated, Literal
from uuid import UUID, uuid4

from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field, StrictBool, StringConstraints

from .media import MAX_BYTES, media_link


class Command(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Consent(Command):
    policy_version: str = Field(min_length=1, max_length=64)
    accepted: StrictBool
    optional_analytics: StrictBool


class Start(Command):
    client_session_id: UUID
    mode: Literal["free_conversation"]
    topic: Annotated[
        str,
        StringConstraints(
            strip_whitespace=True,
            min_length=1,
            max_length=120,
            pattern=r"^[^\x00-\x1f]+$",
        ),
    ]


class Destination(Command):
    content_type: Literal["audio/wav"]
    size_bytes: int = Field(strict=True, ge=76, le=MAX_BYTES)
    purpose: Literal["user_voice"]


class Voice(Command):
    kind: Literal["voice"]
    audio_upload_id: UUID


class Text(Command):
    kind: Literal["text"]
    text: Annotated[
        str, StringConstraints(min_length=1, max_length=2000, pattern=r"^[^\x00]+$")
    ]


class SubmitTurn(Command):
    client_turn_id: UUID
    input: Voice | Text = Field(discriminator="kind")
    request_tts: StrictBool


class Failure(Exception):
    def __init__(self, status, code, **details):
        super().__init__(code)
        self.status = status
        self.code = code
        self.details = details


def required(row):
    if not row:
        raise Failure(404, "NOT_FOUND")
    return row


class Conversation:
    def __init__(self, db, user, settings):
        self.db = db
        self.user = user
        self.uid = user["id"]
        self.settings = settings

    def one(self, sql, *params):
        return self.db.execute(sql, params).fetchone()

    def gate(self):
        if (
            not self.user["accepted"]
            or self.user["policy_version"] != self.settings.policy_version
        ):
            raise Failure(403, "CONSENT_REQUIRED")

    def command(self, operation, key, body, create, read):
        # The account row lock spans replay lookup, quota reservation and job insertion.
        payload = body.model_dump(mode="json") if body else {}
        fingerprint = hashlib.sha256(
            json.dumps(payload, sort_keys=True).encode()
        ).digest()
        old = self.one(
            "SELECT * FROM receipts WHERE learner=%s AND operation=%s AND key=%s",
            self.uid,
            operation,
            key,
        )
        if old:
            if old["fingerprint"] != fingerprint:
                raise Failure(409, "IDEMPOTENCY_CONFLICT")
            return (
                old["receipt"] if old["receipt"] is not None else read(old["resource"])
            )
        resource, receipt = create()
        self.db.execute(
            "INSERT INTO receipts (learner,operation,key,fingerprint,resource,receipt) VALUES (%s,%s,%s,%s,%s,%s)",
            (
                self.uid,
                operation,
                key,
                fingerprint,
                resource,
                Jsonb(receipt) if receipt is not None else None,
            ),
        )
        return receipt if receipt is not None else read(resource)

    def current(self):
        accepted = (
            self.user["accepted"]
            and self.user["policy_version"] == self.settings.policy_version
        )
        return {
            "policy_version": self.settings.policy_version,
            "accepted": accepted,
            "optional_analytics": accepted and self.user["optional_analytics"],
            "accepted_at": self.user["accepted_at"] if accepted else None,
        }

    def consent(self, key, body):
        def create():
            if body.policy_version != self.settings.policy_version or (
                not body.accepted and body.optional_analytics
            ):
                raise Failure(422, "VALIDATION_ERROR")
            row = self.one(
                """UPDATE learners SET policy_version=%s,accepted=%s,optional_analytics=%s,
            accepted_at=CASE WHEN %s THEN now() END WHERE id=%s RETURNING accepted_at""",
                body.policy_version,
                body.accepted,
                body.optional_analytics,
                body.accepted,
                self.uid,
            )
            if not body.accepted:
                for turn in self.db.execute(
                    "SELECT id FROM turns WHERE learner=%s AND status IN ('queued','processing')",
                    (self.uid,),
                ).fetchall():
                    self.cancel(turn["id"])
                self.db.execute(
                    "UPDATE uploads SET payload=NULL,expires_at=now() WHERE learner=%s",
                    (self.uid,),
                )
                self.db.execute(
                    "UPDATE turns SET playback=NULL WHERE learner=%s", (self.uid,)
                )
            return uuid4(), {
                "policy_version": body.policy_version,
                "accepted_at": row["accepted_at"].isoformat()
                if body.accepted
                else None,
                "optional_analytics": body.optional_analytics,
            }

        return self.command("consent", key, body, create, None)

    def session(self, id):
        row = required(
            self.one(
                """SELECT id,client_session_id,mode,topic,started_at,ended_at,
            CASE WHEN ended_at IS NULL THEN 'active' ELSE 'ended' END status
            FROM sessions WHERE learner=%s AND id=%s""",
                self.uid,
                id,
            )
        )
        return row

    def start(self, key, body):
        self.gate()

        def create():
            if body.client_session_id != key:
                raise Failure(422, "VALIDATION_ERROR")
            row = self.one(
                """INSERT INTO sessions(learner,client_session_id,mode,topic)
                VALUES (%s,%s,%s,%s) ON CONFLICT DO NOTHING RETURNING id""",
                self.uid,
                body.client_session_id,
                body.mode,
                body.topic,
            )
            if not row:
                raise Failure(409, "IDEMPOTENCY_CONFLICT")
            return row["id"], None

        return self.command("session", key, body, create, self.session)

    def ensure_idle(self, id):
        if self.one(
            "SELECT id FROM turns WHERE session_id=%s AND learner=%s AND status IN ('queued','processing')",
            id,
            self.uid,
        ):
            raise Failure(409, "TURN_IN_PROGRESS")

    def end(self, id, key):
        def create():
            self.session(id)
            self.ensure_idle(id)
            self.db.execute(
                "UPDATE sessions SET ended_at=coalesce(ended_at,now()) WHERE id=%s AND learner=%s",
                (id, self.uid),
            )
            return id, None

        return self.command(f"end:{id}", key, None, create, self.session)

    def upload(self, key, body):
        self.gate()

        def create():
            if (
                self.one(
                    "SELECT count(*) n FROM uploads WHERE learner=%s AND expires_at>now() AND NOT EXISTS(SELECT 1 FROM turns WHERE turns.upload_id=uploads.id)",
                    self.uid,
                )["n"]
                >= 10
            ):
                raise Failure(429, "RATE_LIMITED")
            row = self.one(
                "INSERT INTO uploads(learner,size_bytes) VALUES (%s,%s) RETURNING id",
                self.uid,
                body.size_bytes,
            )
            return row["id"], None

        def read(id):
            row = required(
                self.one(
                    "SELECT expires_at>now() live FROM uploads WHERE learner=%s AND id=%s",
                    self.uid,
                    id,
                )
            )
            if not row["live"]:
                raise Failure(410, "UPLOAD_EXPIRED")
            url, expires = media_link(self.settings, self.user, "input", id)
            return {
                "id": id,
                "upload_url": url,
                "method": "PUT",
                "headers": {"Content-Type": "audio/wav"},
                "expires_at": expires,
                "max_bytes": MAX_BYTES,
            }

        return self.command("upload", key, body, create, read)

    def submit(self, id, key, body):
        self.gate()

        def create():
            if body.client_turn_id != key:
                raise Failure(422, "VALIDATION_ERROR")
            session = self.session(id)
            if session["ended_at"]:
                raise Failure(409, "SESSION_ENDED")
            if self.one(
                "SELECT id FROM turns WHERE learner=%s AND client_turn_id=%s",
                self.uid,
                body.client_turn_id,
            ):
                raise Failure(409, "IDEMPOTENCY_CONFLICT")
            self.ensure_idle(id)
            upload_id = None
            milliseconds = 0
            text = None
            if isinstance(body.input, Voice):
                upload_id = body.input.audio_upload_id
                upload = required(
                    self.one(
                        """SELECT voiced_ms, expires_at<=now() expired,payload IS NOT NULL ready,
                    EXISTS(SELECT 1 FROM turns WHERE upload_id=%s) used FROM uploads WHERE learner=%s AND id=%s""",
                        upload_id,
                        self.uid,
                        upload_id,
                    )
                )
                if upload["used"]:
                    raise Failure(409, "IDEMPOTENCY_CONFLICT")
                if upload["expired"]:
                    raise Failure(410, "UPLOAD_EXPIRED")
                if not upload["ready"]:
                    raise Failure(422, "UNSUPPORTED_AUDIO")
                milliseconds = upload["voiced_ms"]
            else:
                text = body.input.text.strip()
                if not text or len(body.input.text) > 2000:
                    raise Failure(422, "VALIDATION_ERROR")
            usage = self.one(
                """SELECT count(*) n FROM turns WHERE learner=%s AND
                (status IN ('queued','processing') OR (created_at>=now()-interval '24 hours' AND status='completed'))""",
                self.uid,
            )
            if usage["n"] >= self.settings.daily_limit:
                raise Failure(429, "USAGE_LIMITED")
            turn = self.one(
                """INSERT INTO turns(learner,session_id,client_turn_id,upload_id,transcript,voiced_ms,request_tts)
                VALUES (%s,%s,%s,%s,%s,%s,%s) RETURNING id""",
                self.uid,
                id,
                body.client_turn_id,
                upload_id,
                text,
                milliseconds,
                body.request_tts,
            )
            self.db.execute("INSERT INTO jobs(turn_id) VALUES (%s)", (turn["id"],))
            return turn["id"], None

        return self.command("turn", key, body, create, self.turn)

    def turn(self, id):
        row = required(
            self.one(
                """SELECT id, session_id,client_turn_id,status,phase,created_at,updated_at,result,error,
            playback IS NOT NULL AND playback_until>now() playable FROM turns WHERE learner=%s AND id=%s""",
                self.uid,
                id,
            )
        )
        playable = row.pop("playable")
        if row["result"]:
            audio = row["result"]["audio"]
            if playable and self.current()["accepted"]:
                audio["url"], audio["expires_at"] = media_link(
                    self.settings, self.user, "output", id
                )
            elif audio["state"] == "ready":
                audio["state"] = "unavailable"
        return row

    def cancel(self, id):
        row = required(
            self.one(
                "SELECT status,upload_id FROM turns WHERE learner=%s AND id=%s FOR UPDATE",
                self.uid,
                id,
            )
        )
        if row["status"] in ("queued", "processing"):
            self.db.execute(
                "UPDATE jobs SET status='cancelled',lease_token=NULL,lease_until=NULL WHERE turn_id=%s",
                (id,),
            )
            self.db.execute(
                "UPDATE turns SET status='cancelled',phase=NULL,updated_at=now(),transcript=NULL,reply=NULL,playback=NULL WHERE id=%s",
                (id,),
            )
            self.db.execute(
                "UPDATE uploads SET payload=NULL WHERE id=%s", (row["upload_id"],)
            )
        return id, None

    def history(self, session_id, cursor):
        if session_id:
            self.session(session_id)
        scope = "session_id=%s AND " if session_id else ""
        table = "turns" if session_id else "sessions"
        params = [session_id] if session_id else []
        order = "created_at" if session_id else "started_at"
        position = ""
        if cursor:
            marker = required(
                self.one(
                    f"SELECT {order} FROM {table} WHERE {scope} learner=%s AND id=%s",
                    *params,
                    self.uid,
                    cursor,
                )
            )
            position = f"AND ({order},id)<(%s,%s)"
            tail = [marker[order], cursor]
        else:
            tail = []
        ids = self.db.execute(
            f"SELECT id FROM {table} WHERE {scope} learner=%s {position} ORDER BY {order} DESC,id DESC LIMIT 21",
            (*params, self.uid, *tail),
        ).fetchall()
        lookup = self.turn if session_id else self.session
        return {
            "items": [lookup(r["id"]) for r in ids[:20]],
            "next_cursor": ids[19]["id"] if len(ids) > 20 else None,
        }

    def today(self):
        zone = self.user["timezone"]
        row = self.one(
            """WITH day AS (SELECT (now() AT TIME ZONE %s)::date local_date)
          SELECT local_date,coalesce(sum(voiced_ms),0)/1000 estimated_voice_seconds,
            count(*) FILTER(WHERE upload_id IS NULL) completed_text_turns
          FROM day LEFT JOIN turns ON learner=%s AND status='completed'
            AND (updated_at AT TIME ZONE %s)::date=local_date GROUP BY local_date""",
            zone,
            self.uid,
            zone,
        )
        return dict(
            **row, timezone=zone, goal_voice_seconds=600, confirmed_voice_seconds=0
        )
