"""One bounded worker. Account locks precede job locks, never span inference."""

import asyncio
import json
from dataclasses import dataclass
from uuid import UUID, uuid4

from psycopg.types.json import Jsonb

from .config import Settings
from .database import connect
from .inference import InferenceError, Pipeline, Reply
from .reviews import maybe_create_card


@dataclass(frozen=True)
class Lease:
    turn: UUID
    owner: UUID
    token: UUID
    phase: str


def cleanup(db):
    db.execute(
        "UPDATE uploads SET payload=NULL WHERE payload IS NOT NULL AND expires_at<=now()"
    )
    db.execute(
        "UPDATE turns SET playback=NULL WHERE playback IS NOT NULL AND playback_until<=now()"
    )


def claim(settings: Settings) -> Lease | None:
    with connect(settings) as db:
        row = db.execute(
            """SELECT t.id,t.learner,t.phase,t.upload_id,j.attempts,
            u.accepted AND u.policy_version=%s consent
            FROM jobs j JOIN turns t ON j.turn_id=t.id JOIN learners u ON u.id=t.learner
            WHERE (j.status='queued' AND j.available_at<=now()) OR (j.status='leased' AND j.lease_until<=now())
            ORDER BY j.available_at,j.id LIMIT 1 FOR UPDATE OF u SKIP LOCKED""",
            (settings.policy_version,),
        ).fetchone()
        if not row:
            return None
        # Re-read after acquiring the account lock to avoid stale joined state.
        token = uuid4()
        job = db.execute(
            """UPDATE jobs SET status='leased', attempts=attempts+1,lease_token=%s,
            lease_until=now()+interval '30 seconds' WHERE turn_id=%s AND
            ((status='queued' AND available_at<=now()) OR (status='leased' AND lease_until<=now()))
            RETURNING attempts""",
            (token, row["id"]),
        ).fetchone()
        if not job:
            return None
        phase = row["phase"] or ("stt" if row["upload_id"] else "llm")
        lease = Lease(row["id"], row["learner"], token, phase)
        db.execute(
            "UPDATE turns SET status='processing',phase=%s,updated_at=now() WHERE id=%s",
            (phase, row["id"]),
        )
        if not row["consent"] or job["attempts"] > 3:
            finish(
                db,
                lease,
                "cancelled" if not row["consent"] else "failed",
                error=None if not row["consent"] else "TURN_TIMEOUT",
            )
            return None
        return lease


def finish(db, lease, status, *, error=None, result=None):
    payload = (
        {
            "code": error,
            "retryable": error in {"TURN_TIMEOUT", "LLM_FAILED", "STT_FAILED"},
            "request_id": str(lease.turn),
            "details": {},
        }
        if error
        else None
    )
    db.execute(
        """UPDATE turns SET status=%s,phase=NULL,updated_at=now(),result=%s,error=%s,
        transcript=NULL,reply=NULL,playback=CASE WHEN %s THEN playback END WHERE id=%s""",
        (
            status,
            Jsonb(result) if result else None,
            Jsonb(payload) if payload else None,
            status == "completed",
            lease.turn,
        ),
    )
    db.execute(
        """UPDATE jobs SET status=%s,lease_token=NULL,lease_until=NULL WHERE turn_id=%s AND lease_token=%s""",
        ("done" if result else status, lease.turn, lease.token),
    )
    db.execute(
        "UPDATE uploads SET payload=NULL WHERE id=(SELECT upload_id FROM turns WHERE id=%s)",
        (lease.turn,),
    )


def persisted_result(db, owner, row, reply):
    corrections = []
    for item in reply.corrections:
        correction = item.model_dump(exclude={"card_eligible"})
        source = uuid4()
        card_id = maybe_create_card(db, owner, source, item)
        corrections.append(
            {
                **correction,
                "id": str(source),
                "card_id": str(card_id) if card_id else None,
            }
        )
    state = (
        "ready"
        if row["has_audio"]
        else ("unavailable" if row["request_tts"] else "not_requested")
    )
    return {
        "user_text": row["transcript"],
        "user_speech_seconds": row["voiced_ms"] / 1000,
        "speech_duration_quality": "estimated_voiced"
        if row["upload_id"]
        else "not_applicable",
        "reply_text": reply.reply_text,
        "corrections": corrections,
        "audio": {"state": state, "url": None, "expires_at": None},
    }


def checkpoint(
    settings, lease, *, transcript=None, reply=None, playback=None, error=None
):
    """Fence stale workers, check cancellation/consent and persist successful stages."""
    with connect(settings) as db:
        owner = db.execute(
            "SELECT accepted,policy_version FROM learners WHERE id=%s FOR UPDATE",
            (lease.owner,),
        ).fetchone()
        if not owner:
            return None
        row = db.execute(
            """SELECT t.id,t.phase,t.upload_id,t.voiced_ms,t.transcript,t.request_tts,t.reply,
              (t.playback IS NOT NULL AND octet_length(t.playback)>0) has_audio,
              CASE WHEN t.phase='stt' AND u.expires_at>now() THEN u.payload END source
              FROM turns t JOIN jobs j ON t.id=j.turn_id LEFT JOIN uploads u ON u.id=t.upload_id
              WHERE t.learner=%s AND t.id=%s AND j.lease_token=%s AND j.lease_until>now()""",
            (lease.owner, lease.turn, lease.token),
        ).fetchone()
        if not row:
            return None
        if not owner["accepted"] or owner["policy_version"] != settings.policy_version:
            finish(db, lease, "cancelled")
            return None
        if error:
            finish(db, lease, "failed", error=error)
            return None
        if row["phase"] == "stt" and not row["source"]:
            finish(db, lease, "failed", error="UPLOAD_EXPIRED")
            return None
        if transcript is not None:
            row.update(phase="llm", transcript=transcript)
            db.execute(
                "UPDATE turns SET transcript=%s,phase='llm',updated_at=now() WHERE id=%s",
                (transcript, lease.turn),
            )
            db.execute(
                "UPDATE uploads SET payload=NULL WHERE id=%s", (row["upload_id"],)
            )
        if reply is not None:
            phase = "tts" if row["request_tts"] else "commit"
            row.update(phase=phase, reply=reply.model_dump(mode="json"))
            db.execute(
                "UPDATE turns SET reply=%s,phase=%s,updated_at=now() WHERE id=%s",
                (Jsonb(row["reply"]), phase, lease.turn),
            )
        if playback is not None:
            db.execute(
                "UPDATE turns SET playback=NULLIF(%s, ''::bytea),playback_until=now()+interval '24 hours',phase='commit',updated_at=now() WHERE id=%s",
                (playback, lease.turn),
            )
            row.update(phase="commit", has_audio=bool(playback))
        if row["phase"] == "commit":
            parsed = Reply.model_validate_json(json.dumps(row["reply"]))
            finish(
                db,
                lease,
                "completed",
                result=persisted_result(db, lease.owner, row, parsed),
            )
            return None
        return row


async def run_one(settings: Settings, pipeline: Pipeline) -> bool:
    lease = await asyncio.to_thread(claim, settings)
    if not lease:
        return False

    async def save(**fields):
        return await asyncio.to_thread(checkpoint, settings, lease, **fields)

    row = await save()
    if not row:
        return True
    try:
        async with asyncio.timeout(min(pipeline.deadline, 20)):
            if row["phase"] == "stt":
                row = await save(transcript=await pipeline.transcribe(row["source"]))
            if row and row["phase"] == "llm":
                row = await save(reply=await pipeline.respond(row["transcript"]))
            if row and row["phase"] == "tts":
                data = await pipeline.synthesize(row["reply"]["reply_text"])
                await save(playback=data or b"")
    except (InferenceError, TimeoutError) as error:
        if row and row["phase"] == "tts":
            await save(playback=b"")
        else:
            await save(
                error=error.code
                if isinstance(error, InferenceError)
                else "TURN_TIMEOUT"
            )
    return True


async def serve(settings, pipeline):
    while True:
        with connect(settings) as db:
            cleanup(db)
        for _ in range(20):
            if not await run_one(settings, pipeline):
                await asyncio.sleep(1)
                break


if __name__ == "__main__":
    from argparse import ArgumentParser

    from .worker import local_pipeline

    cli = ArgumentParser(description="Run offline model worker")
    cli.add_argument("model_directory")
    args = cli.parse_args()
    asyncio.run(serve(Settings.load(), local_pipeline(args.model_directory)))
