"""Public responses separate from inference and persistence."""

from datetime import date, datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel

from .schedule import Grade


class Error(BaseModel):
    code: str
    message: str | None = None
    retryable: bool
    request_id: str
    details: dict


class ErrorEnvelope(BaseModel):
    error: Error


class Receipt(BaseModel):
    policy_version: str
    accepted_at: datetime | None
    optional_analytics: bool


class ConsentState(Receipt):
    accepted: bool


class Session(BaseModel):
    id: UUID
    client_session_id: UUID
    mode: str
    topic: str
    status: Literal["active", "ended"]
    started_at: datetime
    ended_at: datetime | None


class Upload(BaseModel):
    id: UUID
    upload_url: str
    method: Literal["PUT"]
    headers: dict[str, str]
    expires_at: datetime
    max_bytes: int


class Playback(BaseModel):
    state: Literal["ready", "unavailable", "not_requested"]
    url: str | None
    expires_at: datetime | None


class CorrectionDTO(BaseModel):
    id: UUID
    original: str
    corrected: str
    explanation: str
    category: str
    card_id: UUID | None


class ResultDTO(BaseModel):
    user_text: str
    user_speech_seconds: float | None
    speech_duration_quality: Literal[
        "estimated_voiced", "not_applicable", "unknown", "recording_length_proxy"
    ]
    reply_text: str
    corrections: list[CorrectionDTO]
    audio: Playback


class Turn(BaseModel):
    id: UUID
    session_id: UUID
    client_turn_id: UUID
    status: Literal["queued", "processing", "completed", "cancelled", "failed"]
    phase: Literal["stt", "llm", "tts", "commit"] | None
    created_at: datetime
    updated_at: datetime
    result: ResultDTO | None
    error: Error | None


class Page[T](BaseModel):
    items: list[T]
    next_cursor: UUID | None


class Today(BaseModel):
    local_date: date
    timezone: str
    confirmed_voice_seconds: int
    estimated_voice_seconds: int
    goal_voice_seconds: int
    completed_text_turns: int


class Card(BaseModel):
    id: UUID
    front: str
    back: str
    explanation: str
    source_correction_id: UUID
    due_at: datetime
    version: int
    state: Literal["active", "dismissed"]


class Due(BaseModel):
    items: list[Card]
    next_cursor: str | None


class Review(BaseModel):
    review_id: UUID
    attempt_id: UUID
    grade: Grade
    reviewed_at: datetime
    card: Card
