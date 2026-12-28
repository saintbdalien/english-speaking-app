"""Worker composition root. The API never imports native inference libraries."""

import asyncio
import sys
from pathlib import Path

from .inference import Fake, InferenceError, Pipeline


class LocalProcess:
    """Kill native inference on cancellation; pass payloads via private pipes."""

    def __init__(self, root: Path):
        self.root = root.resolve()

    async def _invoke(self, stage: str, data: bytes) -> bytes:
        child = await asyncio.create_subprocess_exec(
            str(self.root / ".venv/bin/python"),
            "-m",
            "english_app.local",
            stage,
            str(self.root),
            cwd=self.root,
            env={
                "PYTHONPATH": str(Path(__file__).resolve().parents[1]),
                "PYTHONDONTWRITEBYTECODE": "1",
            },
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
        )
        try:
            output, _ = await child.communicate(data)
            if child.returncode:
                raise RuntimeError("Local provider unavailable")
            return output
        finally:
            if child.returncode is None:
                try:
                    child.kill()
                except ProcessLookupError:
                    pass
                await child.wait()

    async def transcribe(self, audio: bytes) -> str:
        return (await self._invoke("stt", audio)).decode()

    async def respond(self, transcript: str) -> str:
        return (await self._invoke("llm", transcript.encode())).decode()

    async def synthesize(self, text: str) -> bytes:
        return await self._invoke("tts", text.encode())


def local_pipeline(env_dir: str | Path) -> Pipeline:
    local = LocalProcess(Path(env_dir))
    return Pipeline(local, local, local, attempt_timeout=15)


async def probe() -> None:
    fake = Fake()
    result = await Pipeline(fake, fake, fake).run(text="Yesterday I go to work.")
    if not result.audio or not result.reply.corrections:
        raise InferenceError("PROBE_FAILED")
    print("ok")


if __name__ == "__main__":
    if len(sys.argv) == 1:
        asyncio.run(probe())
    else:
        # Explicit local diagnostic with a synthetic text input only.
        result = asyncio.run(local_pipeline(sys.argv[1]).run(text="How are you?"))
        print("reply_valid=true", "audio_available=", result.audio is not None)
