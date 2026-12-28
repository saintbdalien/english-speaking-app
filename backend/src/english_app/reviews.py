"""Learning commands run in the same transaction and learner lock as turns."""

import hashlib
import json
from datetime import UTC, datetime
from uuid import UUID

from pydantic import Field

from .conversation import Command, Conversation, Failure, required
from .inference import Correction
from .schedule import Grade, Scheduler, normalized_pair


class Attempt(Command):
    attempt_id: UUID
    grade: Grade
    expected_version: int = Field(strict=True, ge=1, le=2_147_483_647)


class ReviewIntent(Attempt):
    card_id: UUID


def maybe_create_card(db, owner: UUID, source: UUID, item: Correction) -> UUID | None:
    """An eligible validated correction may reference a previously scheduled card."""
    if not item.card_eligible:
        return None
    pair = normalized_pair(item.original, item.corrected)
    if not all(pair) or pair[0] == pair[1]:
        return None
    digest = hashlib.sha256(json.dumps(pair, ensure_ascii=False).encode()).digest()
    created = db.execute(
        """INSERT INTO flashcards
        (learner,source_correction_id,normalized_key,front,back,explanation)
        VALUES (%s,%s,%s,%s,%s,%s)
        ON CONFLICT(learner,normalized_key) DO NOTHING RETURNING id""",
        (owner, source, digest, item.original, item.corrected, item.explanation),
    ).fetchone()
    if created:
        return created["id"]
    existing = db.execute(
        "SELECT id FROM flashcards WHERE learner=%s AND normalized_key=%s",
        (owner, digest),
    ).fetchone()
    return existing["id"]


def page_position(cursor: str) -> tuple[datetime, UUID]:
    try:
        when, identifier = cursor.split("_", 1)
        moment = datetime.fromisoformat(when)
        if moment.utcoffset() is None:
            raise ValueError
        return moment.astimezone(UTC), UUID(identifier)
    except (ValueError, OverflowError):
        raise Failure(422, "VALIDATION_ERROR") from None


def due(actor: Conversation, limit: int, cursor: str | None):
    actor.gate()
    params = [actor.uid]
    clause = ""
    if cursor is not None:
        params.extend(page_position(cursor))
        clause = " AND (due_at,id)>(%s,%s)"
    rows = actor.db.execute(
        """SELECT id, front, back, explanation, source_correction_id, due_at, version, state FROM flashcards
            WHERE learner=%s AND state='active' AND due_at<=now()"""
        + clause
        + " ORDER BY due_at,id LIMIT %s",
        (*params, limit + 1),
    ).fetchall()
    next_cursor = None
    if len(rows) > limit:
        last = rows[limit - 1]
        stamp = last["due_at"].astimezone(UTC).isoformat().replace("+00:00", "Z")
        next_cursor = f"{stamp}_{last['id']}"
    return {"items": rows[:limit], "next_cursor": next_cursor}


def get_card(actor: Conversation, card_id: UUID):
    actor.gate()
    return required(
        actor.one(
            """SELECT id, front, back, explanation, source_correction_id, due_at, version, state
        FROM flashcards WHERE learner=%s AND id=%s""",
            actor.uid,
            card_id,
        )
    )


def dismiss(actor: Conversation, card_id: UUID, key: UUID):
    actor.gate()

    def change():
        actor.db.execute(
            """UPDATE flashcards SET state='dismissed',version=version+1
             WHERE learner=%s AND id=%s AND state='active'""",
            (actor.uid, card_id),
        )
        return card_id, None

    return actor.command(
        "dismiss:" + str(card_id),
        key,
        None,
        change,
        lambda resource: get_card(actor, resource),
    )


def review(
    actor: Conversation, card_id: UUID, key: UUID, body: Attempt, scheduler: Scheduler
):
    actor.gate()
    intent = ReviewIntent(card_id=card_id, **body.model_dump())

    def read(resource):
        row = required(
            actor.one(
                """SELECT id AS review_id, attempt_id, grade, reviewed_at, card_id
                   FROM reviews WHERE learner=%s AND id=%s""",
                actor.uid,
                resource,
            )
        )
        row["card"] = get_card(actor, row.pop("card_id"))
        return row

    def apply():
        if key != body.attempt_id:
            raise Failure(422, "VALIDATION_ERROR")
        # Reviews are retained with the card. Replays remain safe even if a
        # shorter-lived generic receipt has been removed.
        prior = actor.one(
            """SELECT id,card_id,grade,prior_version FROM reviews
               WHERE learner=%s AND attempt_id=%s""",
            actor.uid,
            key,
        )
        if prior:
            if (prior["card_id"], prior["grade"], prior["prior_version"]) != (
                card_id,
                body.grade,
                body.expected_version,
            ):
                raise Failure(409, "IDEMPOTENCY_CONFLICT")
            return prior["id"], None
        card = required(
            actor.one(
                """SELECT state, due_at, version, stage, clock_timestamp() reviewed_at
                   FROM flashcards WHERE learner=%s AND id=%s FOR UPDATE""",
                actor.uid,
                card_id,
            )
        )
        if card["version"] != body.expected_version:
            raise Failure(409, "STALE_CARD_VERSION", current_version=card["version"])
        if card["state"] != "active":
            raise Failure(409, "CARD_DISMISSED")
        reviewed_at = card["reviewed_at"]
        stage, due_at = scheduler.schedule(card["stage"], body.grade, reviewed_at)
        # The account row lock excludes parallel grade, dismiss, finalize and deletion.
        actor.db.execute(
            """UPDATE flashcards SET stage=%s, due_at=%s, scheduler_version=%s, version=version+1
               WHERE learner=%s AND id=%s""",
            (stage, due_at, scheduler.version, actor.uid, card_id),
        )
        saved = actor.one(
            """INSERT INTO reviews
            (learner, card_id, attempt_id, grade, reviewed_at,prior_version,
             prior_stage,next_stage,prior_due_at,next_due_at,scheduler_version)
          VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) RETURNING id""",
            actor.uid,
            card_id,
            key,
            body.grade,
            reviewed_at,
            card["version"],
            card["stage"],
            stage,
            card["due_at"],
            due_at,
            scheduler.version,
        )
        return saved["id"], None

    return actor.command("grade", key, intent, apply, read)
