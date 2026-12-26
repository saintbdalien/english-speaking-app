"""Offline worker wiring probe; no API imports or live queue consumption."""

import asyncio
from typing import Protocol


class SpeechToText(Protocol):
    async def transcribe(self, audio_ref: str) -> str: ...


class ConversationModel(Protocol):
    async def respond(self, transcript: str) -> str: ...


class TextToSpeech(Protocol):
    async def synthesize(self, text: str) -> str: ...


class StubInference:
    async def transcribe(self, audio_ref: str) -> str:
        return "Good morning!"

    async def respond(self, transcript: str) -> str:
        return "How are you today?"

    async def synthesize(self, text: str) -> str:
        return "stub://reply"


async def run_probe(
    stt: SpeechToText, model: ConversationModel, tts: TextToSpeech
) -> str:
    transcript = await stt.transcribe("stub://input")
    reply = await model.respond(transcript)
    return await tts.synthesize(reply)


if __name__ == "__main__":
    fake = StubInference()
    print(asyncio.run(run_probe(fake, fake, fake)))
