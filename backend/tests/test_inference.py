import asyncio
import io
import json
import wave
from unittest.mock import AsyncMock

import pytest

from english_app.inference import Fake, InferenceError, Pipeline, Transient, parse_reply


def voice():
    stream = io.BytesIO()
    with wave.open(stream, "wb") as file:
        file.setparams((1, 2, 16000, 0, "NONE", ""))
        file.writeframes(b"\x00\x10" * 16000)
    return stream.getvalue()


def test_fake():
    fake = Fake()
    pipeline = Pipeline(fake, fake, fake)
    a = asyncio.run(pipeline.run(audio=voice()))
    assert a == asyncio.run(pipeline.run(audio=voice()))
    assert a.reply.corrections[0].original in a.transcript
    assert a.audio.startswith(b"RIFF")
    assert asyncio.run(pipeline.run(text="Hello", request_tts=False)).audio is None


def test_bad_input():
    fake = Fake()
    pipeline = Pipeline(fake, fake, fake)
    for data in (
        {},
        {"text": " "},
        {"text": "x" * 2001},
        {"audio": b"broken"},
        {"audio": voice(), "text": "a"},
    ):
        with pytest.raises(InferenceError):
            asyncio.run(pipeline.run(**data))


def test_invalid_model_output():
    for value in (
        "not json",
        "[]",
        '{"reply_text":"x","corrections":[],"command":"run"}',
        '{"reply_text":" ","corrections":[]}',
    ):
        with pytest.raises(InferenceError):
            parse_reply(value, "Hello")


def test_retry_limit():
    model = AsyncMock()
    model.respond.side_effect = Transient()
    with pytest.raises(InferenceError, match="LLM_FAILED"):
        asyncio.run(Pipeline(Fake(), model, Fake()).run(text="Hello"))
    assert model.respond.await_count == 3


def test_timeout():
    model = AsyncMock()

    async def hang(text):
        await asyncio.sleep(10)

    model.respond.side_effect = hang
    with pytest.raises(InferenceError, match="TURN_TIMEOUT"):
        asyncio.run(Pipeline(Fake(), model, Fake(), deadline=0.01).run(text="Hello"))
    assert model.respond.await_count == 1


def test_cancel():
    async def exercise():
        model = AsyncMock()
        started = asyncio.Event()

        async def hold(text):
            started.set()
            await asyncio.sleep(10)

        model.respond.side_effect = hold
        tts = AsyncMock()
        job = asyncio.create_task(Pipeline(Fake(), model, tts).run(text="hello"))
        await started.wait()
        job.cancel()
        with pytest.raises(asyncio.CancelledError):
            await job
        tts.synthesize.assert_not_awaited()

    asyncio.run(exercise())


def test_tts_degraded():
    fake = Fake()
    tts = AsyncMock()
    tts.synthesize.side_effect = ValueError("private")
    assert asyncio.run(Pipeline(fake, fake, tts).run(text="hi")).audio is None


def test_malformed_retry():
    model = AsyncMock()
    model.respond.return_value = json.dumps(
        {
            "reply_text": "yes",
            "corrections": [
                {
                    "original": "made up",
                    "corrected": "hello",
                    "explanation": "example",
                    "category": "grammar",
                    "card_eligible": True,
                }
            ],
        }
    )
    with pytest.raises(InferenceError, match="LLM_FAILED"):
        asyncio.run(Pipeline(Fake(), model, Fake()).run(text="hi"))
    assert model.respond.await_count == 2


@pytest.mark.parametrize(
    "data,code",
    [
        (voice()[:-1], "UNSUPPORTED_AUDIO"),
        (voice()[:44] + bytes(32000), "NO_SPEECH"),
        (bytes(10_000_001), "AUDIO_TOO_LARGE"),
    ],
)
def test_audio_validation_before_provider(data, code):
    stt = AsyncMock()
    with pytest.raises(InferenceError, match=code):
        asyncio.run(Pipeline(stt, Fake(), Fake()).run(audio=data))
    stt.transcribe.assert_not_awaited()


def test_timeout_retry_and_stage_isolation():
    fake = Fake()
    stt = AsyncMock()
    stt.transcribe.return_value = "Hello"
    model = AsyncMock()
    model.respond.side_effect = [
        TimeoutError(),
        Transient(),
        asyncio.run(fake.respond("Hello")),
    ]
    result = asyncio.run(Pipeline(stt, model, fake).run(audio=voice()))
    assert result.transcript == "Hello"
    assert model.respond.await_count == 3
    stt.transcribe.assert_awaited_once()


def test_unexpected_error_is_sanitized():
    stt = AsyncMock()
    stt.transcribe.side_effect = ValueError("private audio")
    with pytest.raises(InferenceError, match="STT_FAILED") as exc:
        asyncio.run(Pipeline(stt, Fake(), Fake()).run(audio=voice()))
    assert "private" not in str(exc.value)
    stt.transcribe.assert_awaited_once()


def test_tts_deadline_keeps_reply():
    async def hang(text):
        await asyncio.sleep(10)

    tts = AsyncMock()
    tts.synthesize.side_effect = hang
    result = asyncio.run(
        Pipeline(Fake(), Fake(), tts, tts_timeout=0.01).run(text="Hello")
    )
    assert result.reply.reply_text
    assert result.audio is None
    tts.synthesize.assert_awaited_once()


def test_native_worker_cancel(monkeypatch, tmp_path):
    from unittest.mock import Mock

    from english_app.worker import local_pipeline

    async def exercise():
        started = asyncio.Event()

        async def hold(data):
            started.set()
            await asyncio.sleep(10)

        child = Mock(
            returncode=None, communicate=AsyncMock(side_effect=hold), wait=AsyncMock()
        )
        monkeypatch.setattr(
            asyncio, "create_subprocess_exec", AsyncMock(return_value=child)
        )
        job = asyncio.create_task(local_pipeline(tmp_path).run(text="Hello"))
        await started.wait()
        job.cancel()
        with pytest.raises(asyncio.CancelledError):
            await job
        child.kill.assert_called_once()
        child.wait.assert_awaited_once()

    asyncio.run(exercise())


def test_unexpected_provider_error_is_private_and_never_retried():
    adapter = AsyncMock()
    adapter.respond.side_effect = KeyError("private phrase")
    with pytest.raises(InferenceError) as error:
        asyncio.run(Pipeline(Fake(), adapter, Fake()).run(text="Hello"))
    assert error.value.code == "LLM_FAILED"
    assert "private phrase" not in str(error.value)
    adapter.respond.assert_awaited_once()


def test_unexpected_tts_error_keeps_reply():
    tts = AsyncMock()
    tts.synthesize.side_effect = KeyError("private phrase")
    result = asyncio.run(Pipeline(Fake(), Fake(), tts).run(text="Hello"))
    assert result.reply.reply_text and result.audio is None
    tts.synthesize.assert_awaited_once()


def test_transient_failure_does_not_consume_the_single_repair():
    model = AsyncMock()
    model.respond.side_effect = [
        Transient(),
        "not-json",
        '{"reply_text":"How are you?","corrections":[]}',
    ]
    reply = asyncio.run(Pipeline(Fake(), model, Fake()).respond("Hello"))
    assert reply.reply_text == "How are you?"
    assert model.respond.await_count == 3
