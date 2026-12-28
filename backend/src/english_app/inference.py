"""Provider-independent worker contracts and bounded inference."""

import asyncio
import io
import random
import wave
from dataclasses import dataclass
from typing import Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field, ValidationError


class InferenceError(Exception):
    def __init__(self, code: str):
        super().__init__(code)
        self.code = code


class Transient(Exception):
    """Only for provider 429/5xx or equivalent transient failures."""


class SpeechToText(Protocol):
    async def transcribe(self, audio: bytes) -> str: ...


class ConversationModel(Protocol):
    async def respond(self, transcript: str) -> str: ...


class TextToSpeech(Protocol):
    async def synthesize(self, text: str) -> bytes: ...


class Correction(BaseModel):
    model_config = ConfigDict(
        extra="forbid", str_strip_whitespace=True, frozen=True, strict=True
    )
    original: str = Field(min_length=1, max_length=500)
    corrected: str = Field(min_length=1, max_length=500)
    explanation: str = Field(min_length=1, max_length=500)
    category: Literal["grammar", "vocabulary", "spelling", "style"]
    card_eligible: bool


class Reply(BaseModel):
    model_config = ConfigDict(
        extra="forbid", str_strip_whitespace=True, frozen=True, strict=True
    )
    reply_text: str = Field(min_length=1, max_length=2000)
    corrections: tuple[Correction, ...] = Field(max_length=3)


@dataclass(frozen=True)
class Result:
    transcript: str
    reply: Reply
    audio: bytes | None


def parse_reply(raw: str, transcript: str) -> Reply:
    if not isinstance(raw, str) or len(raw) > 16000:
        raise InferenceError("LLM_FAILED")
    try:
        reply = Reply.model_validate_json(raw)
    except ValidationError:
        raise InferenceError("LLM_FAILED") from None
    if "\x00" in reply.reply_text:
        raise InferenceError("LLM_FAILED")
    seen = set()
    for correction in reply.corrections:
        if (
            any(
                "\x00" in field
                for field in (
                    correction.original,
                    correction.corrected,
                    correction.explanation,
                )
            )
            or correction.original not in transcript
            or correction.original == correction.corrected
            or correction.original in seen
        ):
            raise InferenceError("LLM_FAILED")
        seen.add(correction.original)
    return reply


def _duration(audio: bytes, input_voice: bool) -> float:
    if isinstance(audio, bytes) and len(audio) > 10_000_000:
        raise InferenceError("AUDIO_TOO_LARGE")
    if not isinstance(audio, bytes):
        raise InferenceError("UNSUPPORTED_AUDIO")
    try:
        with wave.open(io.BytesIO(audio)) as file:
            rate = file.getframerate()
            frames = file.getnframes()
            if frames > 60 * rate:
                raise InferenceError("AUDIO_TOO_LARGE")
            if (
                file.getparams()[:2] != (1, 2)
                or (input_voice and rate != 16000)
                or not 8000 <= rate <= 48000
            ):
                raise InferenceError("UNSUPPORTED_AUDIO")
            pcm = file.readframes(frames)
            if len(pcm) != 2 * frames:
                raise InferenceError("UNSUPPORTED_AUDIO")
            if not any(pcm):
                raise InferenceError("NO_SPEECH")
            return frames / rate
    except (wave.Error, EOFError, ValueError, RuntimeError):
        raise InferenceError("UNSUPPORTED_AUDIO") from None


def inspect_audio(audio: bytes) -> float:
    """Recording length only. Never count this as confirmed voiced speech."""
    return _duration(audio, True)


def checked_text(value, code):
    if (
        not isinstance(value, str)
        or not value.strip()
        or len(value) > 2000
        or "\x00" in value
    ):
        raise InferenceError(code)
    return value.strip()


class Pipeline:
    def __init__(
        self,
        stt: SpeechToText,
        model: ConversationModel,
        tts: TextToSpeech,
        *,
        deadline: float = 15,
        attempt_timeout: float = 8,
        tts_timeout: float = 2,
    ):
        self.stt = stt
        self.model = model
        self.tts = tts
        self.deadline = deadline
        self.attempt_timeout = attempt_timeout
        self.tts_timeout = tts_timeout

    async def _call(self, operation, value, code, validate):
        repaired = False
        for attempt in range(3):
            try:
                async with asyncio.timeout(self.attempt_timeout):
                    output = await operation(value)
            except (Transient, TimeoutError) as error:
                if attempt == 2:
                    raise InferenceError(
                        "TURN_TIMEOUT" if isinstance(error, TimeoutError) else code
                    ) from None
                await asyncio.sleep(random.uniform(0.01, 0.05) * (2**attempt))
                continue
            except Exception:  # noqa: BLE001
                # The adapter may include user input in its exceptions.
                # CancelledError inherits BaseException and still propagates.
                raise InferenceError(code) from None
            try:
                return validate(output)
            except InferenceError:
                if code != "LLM_FAILED" or repaired or attempt == 2:
                    raise
                repaired = True

    async def transcribe(self, audio: bytes) -> str:
        inspect_audio(audio)
        return await self._call(
            self.stt.transcribe,
            audio,
            "STT_FAILED",
            lambda value: checked_text(value, "NO_SPEECH"),
        )

    async def respond(self, transcript: str) -> Reply:
        text = checked_text(transcript, "VALIDATION_ERROR")
        return await self._call(
            self.model.respond,
            text,
            "LLM_FAILED",
            lambda value: parse_reply(value, text),
        )

    async def synthesize(self, text: str) -> bytes | None:
        text = checked_text(text, "VALIDATION_ERROR")

        def validate(data):
            _duration(data, False)
            return data

        try:
            async with asyncio.timeout(self.tts_timeout):
                return await self._call(
                    self.tts.synthesize, text, "TTS_FAILED", validate
                )
        except (InferenceError, TimeoutError):
            return None

    async def run(
        self,
        *,
        text: str | None = None,
        audio: bytes | None = None,
        request_tts: bool = True,
    ) -> Result:
        if (text is None) == (audio is None):
            raise InferenceError("VALIDATION_ERROR")
        end = asyncio.get_running_loop().time() + self.deadline
        try:
            async with asyncio.timeout_at(end):
                transcript = (
                    await self.transcribe(audio)
                    if audio is not None
                    else checked_text(text, "VALIDATION_ERROR")
                )
                reply = await self.respond(transcript)
        except TimeoutError:
            raise InferenceError("TURN_TIMEOUT") from None
        playback = None
        if request_tts:
            try:
                async with asyncio.timeout_at(end):
                    playback = await self.synthesize(reply.reply_text)
            except TimeoutError:
                pass
        return Result(transcript, reply, playback)


class Fake:
    async def transcribe(self, audio: bytes) -> str:
        return "Yesterday I go to work."

    async def respond(self, transcript: str) -> str:
        corrections = []
        if "Yesterday I go" in transcript:
            corrections.append(
                Correction(
                    original="Yesterday I go",
                    corrected="Yesterday I went",
                    explanation="Use the past tense for yesterday.",
                    category="grammar",
                    card_eligible=True,
                )
            )
        return Reply(
            reply_text="What did you do next?", corrections=tuple(corrections)
        ).model_dump_json()

    async def synthesize(self, text: str) -> bytes:
        stream = io.BytesIO()
        with wave.open(stream, "wb") as file:
            file.setparams((1, 2, 22050, 0, "NONE", ""))
            file.writeframes(b"\x00\x10" * 2205)
        return stream.getvalue()
