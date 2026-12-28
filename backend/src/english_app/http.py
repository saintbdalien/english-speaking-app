"""HTTP is an adapter only. No inference runs in request handlers."""

import hashlib
from contextlib import contextmanager
from typing import Annotated
from uuid import UUID, uuid4

import psycopg
from fastapi import (
    APIRouter,
    Depends,
    FastAPI,
    Header,
    Query,
    Request,
    Response,
    Security,
)
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from . import dto, reviews
from .conversation import (
    Consent,
    Conversation,
    Destination,
    Failure,
    Start,
    SubmitTurn,
    required,
)
from .database import connect
from .inference import InferenceError
from .media import MAX_BYTES, allowed, measure
from .schedule import Scheduler

Key = Annotated[UUID, Header(alias="Idempotency-Key")]
bearer = HTTPBearer(auto_error=False, scheme_name="bearer")


def problem(status, code, details=None):
    retryable = status >= 500 or code == "RATE_LIMITED"
    headers = {"Cache-Control": "no-store"}
    if status == 401:
        headers["WWW-Authenticate"] = "Bearer"
    if retryable:
        headers["Retry-After"] = "2"
    return JSONResponse(
        {
            "error": {
                "code": code,
                "retryable": retryable,
                "details": details or {},
                "request_id": str(uuid4()),
            }
        },
        status_code=status,
        headers=headers,
    )


def install(app: FastAPI, settings):
    api = APIRouter(
        prefix="/v1",
        responses={
            "default": {"model": dto.ErrorEnvelope},
            "422": {"model": dto.ErrorEnvelope},
        },
    )

    @app.middleware("http")
    async def private_responses(request, call_next):
        response = await call_next(request)
        response.headers["Cache-Control"] = "private, no-store"
        return response

    @app.exception_handler(Failure)
    async def failure(request, error):
        return problem(error.status, error.code, error.details)

    @app.exception_handler(RequestValidationError)
    async def validation(request, error):
        return problem(422, "VALIDATION_ERROR")

    @app.exception_handler(psycopg.Error)
    async def unavailable(request, error):
        return problem(503, "SERVICE_BUSY")

    def current(
        credentials: Annotated[HTTPAuthorizationCredentials | None, Security(bearer)],
    ):
        if not credentials or not credentials.credentials:
            raise Failure(401, "AUTH_REQUIRED")
        digest = hashlib.sha256(credentials.credentials.encode()).digest()
        with connect(settings) as db:
            user = db.execute(
                """SELECT * FROM learners WHERE token_hash=%s AND valid_until>now() FOR UPDATE""",
                (digest,),
            ).fetchone()
            if not user:
                raise Failure(401, "AUTH_REQUIRED")
            yield Conversation(db, user, settings)

    Auth = Annotated[Conversation, Depends(current, scope="function")]

    @api.get("/consents/current", response_model=dto.ConsentState)
    def current_consent(actor: Auth):
        return actor.current()

    @api.post("/consents", response_model=dto.Receipt, status_code=201)
    def consent(actor: Auth, key: Key, body: Consent):
        return actor.consent(key, body)

    @api.delete("/me", status_code=202)
    def delete(actor: Auth, key: Key):
        actor.db.execute("DELETE FROM learners WHERE id=%s", (actor.uid,))
        return {"status": "deleted"}

    @api.post("/sessions", response_model=dto.Session, status_code=201)
    def start(actor: Auth, key: Key, body: Start):
        return actor.start(key, body)

    @api.get("/sessions", response_model=dto.Page[dto.Session])
    def sessions(actor: Auth, cursor: UUID | None = None):
        return actor.history(None, cursor)

    @api.get("/sessions/{id}", response_model=dto.Session)
    def session(actor: Auth, id: UUID):
        return actor.session(id)

    @api.post("/sessions/{id}/end", response_model=dto.Session)
    def end(actor: Auth, id: UUID, key: Key):
        return actor.end(id, key)

    @api.post("/uploads", response_model=dto.Upload, status_code=201)
    def upload(actor: Auth, key: Key, body: Destination):
        return actor.upload(key, body)

    @api.get("/sessions/{id}/turns", response_model=dto.Page[dto.Turn])
    def turns(actor: Auth, id: UUID, cursor: UUID | None = None):
        return actor.history(id, cursor)

    @api.post("/sessions/{id}/turns", response_model=dto.Turn, status_code=202)
    def submit(actor: Auth, id: UUID, key: Key, body: SubmitTurn, response: Response):
        turn = actor.submit(id, key, body)
        response.headers["Location"] = f"/v1/turns/{turn['id']}"
        return turn

    @api.get("/turns/{id}", response_model=dto.Turn)
    def get_turn(actor: Auth, id: UUID):
        return actor.turn(id)

    @api.post("/turns/{id}/cancel", response_model=dto.Turn)
    def cancel(actor: Auth, id: UUID, key: Key):
        return actor.command(
            f"cancel:{id}", key, None, lambda: actor.cancel(id), actor.turn
        )

    @api.get("/practice/today", response_model=dto.Today)
    def progress(actor: Auth):
        return actor.today()

    scheduler = Scheduler()

    @api.get("/reviews/due", response_model=dto.Due)
    def due(
        actor: Auth,
        limit: Annotated[int, Query(ge=1, le=100)] = 20,
        cursor: Annotated[str | None, Query(max_length=80)] = None,
    ):
        return reviews.due(actor, limit, cursor)

    @api.get("/cards/{id}", response_model=dto.Card)
    def card(actor: Auth, id: UUID):
        return reviews.get_card(actor, id)

    @api.post("/cards/{id}/dismiss", response_model=dto.Card)
    def dismiss(actor: Auth, id: UUID, key: Key):
        return reviews.dismiss(actor, id, key)

    @api.post(
        "/cards/{id}/reviews",
        response_model=dto.Review,
        status_code=201,
        responses={
            409: {
                "model": dto.ErrorEnvelope,
                "description": "Stale card version, dismissed card or attempt conflict",
            }
        },
    )
    def grade(actor: Auth, id: UUID, key: Key, body: reviews.Attempt):
        return reviews.review(actor, id, key, body, scheduler)

    app.include_router(api)

    @contextmanager
    def media_db(kind, owner, id, until, mac):
        with connect(settings) as db:
            user = required(
                db.execute(
                    "SELECT * FROM learners WHERE id=%s FOR UPDATE", (owner,)
                ).fetchone()
            )
            if not allowed(user, kind, id, until, mac):
                raise Failure(404, "NOT_FOUND")
            actor = Conversation(db, user, settings)
            actor.gate()
            yield actor

    @app.put(
        "/media/input/{owner}/{id}/{until}/{mac}",
        status_code=204,
        openapi_extra={
            "requestBody": {
                "required": True,
                "content": {
                    "audio/wav": {"schema": {"type": "string", "format": "binary"}}
                },
            }
        },
    )
    async def put(owner: UUID, id: UUID, until: int, mac: str, request: Request):
        if request.headers.get("content-type") != "audio/wav":
            raise Failure(422, "UNSUPPORTED_AUDIO")
        if (
            not 1 <= len(request.headers.get("content-length", "")) <= 12
            or not request.headers.get("content-length", "").isdecimal()
        ):
            raise Failure(400, "VALIDATION_ERROR")
        if int(request.headers["content-length"]) > MAX_BYTES:
            raise Failure(413, "AUDIO_TOO_LARGE")
        from starlette.concurrency import run_in_threadpool

        def destination():
            with media_db("input", owner, id, until, mac) as actor:
                dest = required(
                    actor.one(
                        """SELECT size_bytes,expires_at<=now() expired
                    FROM uploads WHERE id=%s AND learner=%s""",
                        id,
                        owner,
                    )
                )
                if dest["expired"]:
                    raise Failure(410, "UPLOAD_EXPIRED")
            return dest

        dest = await run_in_threadpool(destination)
        data = bytearray()
        async for part in request.stream():
            if len(data) + len(part) > dest["size_bytes"]:
                raise Failure(413, "AUDIO_TOO_LARGE")
            data.extend(part)
        if len(data) != dest["size_bytes"]:
            raise Failure(422, "UNSUPPORTED_AUDIO")
        payload = bytes(data)

        def store():
            try:
                active = measure(payload)
            except InferenceError as error:
                raise Failure(
                    413 if error.code == "AUDIO_TOO_LARGE" else 422, error.code
                ) from None
            with media_db("input", owner, id, until, mac) as actor:
                if not actor.one(
                    """UPDATE uploads SET payload=%s, voiced_ms=%s
                   WHERE learner=%s AND id=%s AND expires_at>now() AND (payload IS NULL OR payload=%s)
                   AND NOT EXISTS(SELECT 1 FROM turns WHERE upload_id=%s) RETURNING id""",
                    payload,
                    active,
                    owner,
                    id,
                    payload,
                    id,
                ):
                    raise Failure(409, "IDEMPOTENCY_CONFLICT")

        await run_in_threadpool(store)
        return Response(status_code=204)

    @app.get(
        "/media/output/{owner}/{id}/{until}/{mac}",
        response_class=Response,
        responses={
            200: {
                "content": {
                    "audio/wav": {"schema": {"type": "string", "format": "binary"}}
                }
            }
        },
    )
    def play(owner: UUID, id: UUID, until: int, mac: str):
        with media_db("output", owner, id, until, mac) as actor:
            result = required(
                actor.one(
                    """SELECT playback FROM turns WHERE learner=%s AND id=%s
                AND status='completed' AND playback IS NOT NULL AND playback_until>now()""",
                    owner,
                    id,
                )
            )
            return Response(
                content=result["playback"],
                media_type="audio/wav",
                headers={"Cache-Control": "private, no-store"},
            )
